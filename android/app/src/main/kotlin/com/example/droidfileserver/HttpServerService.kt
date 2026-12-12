package com.example.droidfileserver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.io.IOException
import java.net.BindException
import java.net.Inet4Address
import java.util.concurrent.Executors

class HttpServerService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recoveryExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "droidfile-server-recovery").apply { isDaemon = true }
    }

    @Volatile
    private var stopping = false

    @Volatile
    private var activeServer: EmbeddedHttpServer? = null

    @Volatile
    private var trackedWifiNetwork: Network? = null

    @Volatile
    private var retryCount = 0

    private var activeAddress: Inet4Address? = null
    private var reusingHealthyListener = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastWifiAddress: String? = null
    private var wifiWasAvailable = false
    private var manualRecoveryRequired = false
    private var retryRunnable: Runnable? = null
    private var healthCheckScheduled = false
    private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Service created (pid=${android.os.Process.myPid()})")
        ServerRuntime.update(
            "starting",
            serviceRunning = true,
            listenerRunning = false,
            recoveryStatus = "starting",
        )
        registerWifiCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val bootStart = intent?.action == ACTION_BOOT_START
        Log.i(
            TAG,
            "Service start requested: action=${intent?.action} startId=$startId flags=$flags boot=$bootStart",
        )
        try {
            if (!foregroundStarted) {
                promoteToForeground()
                foregroundStarted = true
                Log.i(TAG, "Foreground notification started successfully")
            }
            if (bootStart) ServerPreferences.recordBootStart(this)
        } catch (error: Exception) {
            Log.e(TAG, "Foreground-service startup failed: ${error.javaClass.simpleName}", error)
            val message = if (
                error is IllegalStateException || error is SecurityException
            ) {
                "Android blocked foreground server startup. Open Calculator and start the server while the app is visible."
            } else {
                error.localizedMessage ?: "Unable to start the foreground server."
            }
            if (bootStart) ServerPreferences.setBootStartMessage(this, message)
            ServerRuntime.update(
                "error",
                errorMessage = message,
                serviceRunning = false,
                listenerRunning = false,
                recoveryStatus = "startup_failed",
            )
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_STOP) {
            if (!ServerPreferences.setServerEnabled(this, false)) {
                ServerRuntime.update(
                    "error",
                    errorMessage = "The server stop setting could not be saved.",
                    serviceRunning = true,
                    recoveryStatus = "stop_failed",
                )
                return START_STICKY
            }
            Log.i(TAG, "Server stop requested from the foreground notification")
            ServerRuntime.update(
                "stopping",
                serviceRunning = true,
                listenerRunning = false,
                recoveryStatus = "stopping",
            )
            stopServer()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        if (!ServerPreferences.serverEnabled(this)) {
            Log.i(TAG, "Not starting listener because serverEnabled=false")
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_START) manualRecoveryRequired = false
        Log.i(TAG, "Reconciling HTTP listener after service start (boot=$bootStart)")
        scheduleReconcile(resetRetries = true)
        scheduleHealthCheck()
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val keepBackground = ServerPreferences.keepBackgroundEnabled(this)
        Log.i(TAG, "Calculator task removed (keepBackground=$keepBackground)")
        if (!keepBackground) {
            Log.i(TAG, "Stopping server because background operation is disabled")
            if (ServerPreferences.setServerEnabled(this, false)) {
                ServerRuntime.update(
                    "stopping",
                    serviceRunning = true,
                    listenerRunning = false,
                    recoveryStatus = "stopping",
                )
                stopSelf()
            } else {
                Log.e(TAG, "Could not persist the server stop requested by task removal")
            }
        } else {
            Log.i(TAG, "Keeping the foreground Calculator running after task removal")
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        Log.i(TAG, "Service destroying")
        stopping = true
        retryRunnable?.let(mainHandler::removeCallbacks)
        retryRunnable = null
        mainHandler.removeCallbacksAndMessages(null)
        unregisterWifiCallback()
        recoveryExecutor.shutdownNow()
        stopServer()
        if (foregroundStarted) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            foregroundStarted = false
        }
        val wifiAddress = WifiAddress.get(this)
        ServerRuntime.update(
            "stopped",
            wifiAddress,
            clearAddress = wifiAddress == null,
            serviceRunning = false,
            listenerRunning = false,
            wifiConnected = wifiAddress != null,
            recoveryStatus = "idle",
        )
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground() {
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL,
                "Calculator",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shown while the local Calculator is running."
                setShowBadge(false)
            },
        )
    }

    private fun buildNotification(): Notification {
        val immutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE
        } else {
            0
        }
        val openApp = PendingIntent.getActivity(
            this,
            OPEN_APP_REQUEST,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag,
        )
        val stopService = PendingIntent.getService(
            this,
            STOP_SERVER_REQUEST,
            Intent(this, HttpServerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag,
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, NOTIFICATION_CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }.setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Calculator is running")
            .setContentText("The local file server is available on port $SERVER_PORT.")
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Stop Server",
                    stopService,
                ).build(),
            )
            .build()
    }

    private fun registerWifiCallback() {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                updateWifiNetwork(network)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    updateWifiNetwork(network)
                }
            }

            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: android.net.LinkProperties,
            ) {
                val address = WifiAddress.get(this@HttpServerService, network)?.hostAddress
                val changed = address != lastWifiAddress
                lastWifiAddress = address
                trackedWifiNetwork = network
                wifiWasAvailable = true
                Log.i(TAG, "Wi-Fi link properties changed (addressChanged=$changed)")
                handleNetworkChange(resetRetries = changed)
            }

            override fun onLost(network: Network) {
                if (trackedWifiNetwork == network) {
                    Log.i(TAG, "Tracked Wi-Fi network disconnected")
                    trackedWifiNetwork = null
                    lastWifiAddress = null
                    wifiWasAvailable = false
                    if (manualRecoveryRequired) {
                        ServerRuntime.update(
                            "waitingForWifi",
                            clearAddress = true,
                            serviceRunning = true,
                            listenerRunning = false,
                            wifiConnected = false,
                            recoveryStatus = "wifi_recovery_disabled",
                        )
                    } else {
                        handleNetworkChange(resetRetries = true)
                    }
                }
            }
        }
        try {
            (getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager)
                .registerNetworkCallback(
                    NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .build(),
                    callback,
                )
            networkCallback = callback
            trackedWifiNetwork = WifiAddress.activeWifiNetwork(this)
            lastWifiAddress = trackedWifiNetwork
                ?.let { WifiAddress.get(this, it)?.hostAddress }
            wifiWasAvailable = trackedWifiNetwork != null
            Log.i(TAG, "Wi-Fi callback registered (available=$wifiWasAvailable)")
        } catch (error: RuntimeException) {
            Log.e(TAG, "Unable to monitor Wi-Fi network changes", error)
            ServerRuntime.update(
                "error",
                errorMessage = "Unable to monitor Wi-Fi changes: ${error.localizedMessage ?: "network callback registration failed"}",
                serviceRunning = true,
                listenerRunning = activeServer?.isListenerAlive() == true,
                recoveryStatus = "network_monitor_failed",
            )
        }
    }

    private fun updateWifiNetwork(network: Network) {
        val changedNetwork = trackedWifiNetwork != network
        val wasAvailable = wifiWasAvailable
        val previousAddress = lastWifiAddress
        trackedWifiNetwork = network
        val address = WifiAddress.get(this, network)?.hostAddress
        val changedAddress = address != previousAddress
        lastWifiAddress = address
        wifiWasAvailable = true
        Log.i(
            TAG,
            "Wi-Fi available (networkChanged=$changedNetwork, addressChanged=$changedAddress)",
        )

        if (!wasAvailable && !ServerPreferences.wifiRecoveryEnabled(this)) {
            manualRecoveryRequired = true
            ServerRuntime.update(
                "waitingForRecovery",
                address = WifiAddress.get(this, network),
                clearAddress = address == null,
                serviceRunning = true,
                listenerRunning = activeServer?.isListenerAlive() == true,
                wifiConnected = true,
                recoveryStatus = "wifi_recovery_disabled",
            )
            try {
                recoveryExecutor.execute {
                    synchronized(this) {
                        closeActiveServer()
                        activeAddress = null
                        reusingHealthyListener = false
                        ServerRuntime.update(
                            "waitingForRecovery",
                            address = WifiAddress.get(this@HttpServerService, network),
                            clearAddress = WifiAddress.get(this@HttpServerService, network) == null,
                            serviceRunning = true,
                            listenerRunning = false,
                            wifiConnected = true,
                            recoveryStatus = "wifi_recovery_disabled",
                        )
                    }
                }
            } catch (error: RuntimeException) {
                if (!stopping) Log.e(TAG, "Unable to close listener after Wi-Fi reconnect", error)
            }
            return
        }
        handleNetworkChange(
            resetRetries = changedNetwork || changedAddress || !wasAvailable,
        )
    }

    private fun handleNetworkChange(resetRetries: Boolean) {
        mainHandler.post {
            if (stopping || !ServerPreferences.serverEnabled(this)) return@post
            if (resetRetries) {
                retryCount = 0
                cancelRetry()
            }
            scheduleReconcile()
        }
    }

    private fun scheduleReconcile(resetRetries: Boolean = false) {
        if (stopping || manualRecoveryRequired || !ServerPreferences.serverEnabled(this)) return
        if (resetRetries) {
            retryCount = 0
            cancelRetry()
        }
        try {
            recoveryExecutor.execute { startServer() }
        } catch (error: RuntimeException) {
            if (!stopping) Log.e(TAG, "Unable to queue server recovery", error)
        }
    }

    private fun scheduleHealthCheck() {
        if (healthCheckScheduled) return
        healthCheckScheduled = true
        mainHandler.postDelayed(object : Runnable {
            override fun run() {
                if (stopping || !ServerPreferences.serverEnabled(this@HttpServerService)) {
                    healthCheckScheduled = false
                    return
                }
                if (retryCount < MAX_RETRIES && !manualRecoveryRequired) {
                    scheduleReconcile()
                }
                mainHandler.postDelayed(this, HEALTH_CHECK_INTERVAL_MILLIS)
            }
        }, HEALTH_CHECK_INTERVAL_MILLIS)
    }

    @Synchronized
    private fun startServer() {
        if (stopping || !ServerPreferences.serverEnabled(this)) return
        val network = trackedWifiNetwork ?: WifiAddress.activeWifiNetwork(this)
        val address = network?.let { WifiAddress.get(this, it) } ?: WifiAddress.get(this)
        if (address == null) {
            closeActiveServer()
            activeAddress = null
            reusingHealthyListener = false
            ServerRuntime.update(
                "waitingForWifi",
                clearAddress = true,
                serviceRunning = true,
                listenerRunning = false,
                wifiConnected = network != null || address != null,
                recoveryStatus = "waiting_for_wifi",
            )
            return
        }

        val currentServer = activeServer
        if (currentServer != null && activeAddress == address) {
            val isHealthy = currentServer.isListenerAlive() &&
                ServerHealthCheck.probe(address, SERVER_PORT, network) == ListenerProbe.HEALTHY
            if (stopping) return
            if (isHealthy) {
                retryCount = 0
                ServerRuntime.update(
                    "running",
                    address,
                    serviceRunning = true,
                    listenerRunning = true,
                    wifiConnected = true,
                    recoveryStatus = "healthy",
                )
                return
            }
            Log.w(TAG, "Listener failed health check; closing it before recovery")
            closeActiveServer()
        } else if (currentServer != null) {
            Log.i(TAG, "Wi-Fi address changed; rebinding the HTTP listener")
            closeActiveServer()
        }

        if (reusingHealthyListener && activeAddress == address) {
            val isHealthy =
                ServerHealthCheck.probe(address, SERVER_PORT, network) == ListenerProbe.HEALTHY
            if (stopping) return
            if (isHealthy) {
                retryCount = 0
                ServerRuntime.update(
                    "running",
                    address,
                    serviceRunning = true,
                    listenerRunning = true,
                    wifiConnected = true,
                    recoveryStatus = "healthy",
                )
                return
            }
            reusingHealthyListener = false
        }

        val existingListener = ServerHealthCheck.probe(address, SERVER_PORT, network)
        if (stopping) return
        when (existingListener) {
            ListenerProbe.HEALTHY -> {
                activeAddress = address
                reusingHealthyListener = true
                retryCount = 0
                Log.i(TAG, "Reusing the healthy HTTP listener on port $SERVER_PORT")
                ServerRuntime.update(
                    "running",
                    address,
                    serviceRunning = true,
                    listenerRunning = true,
                    wifiConnected = true,
                    recoveryStatus = "healthy",
                )
                return
            }
            ListenerProbe.OCCUPIED -> {
                failAndRetry(
                    IOException(
                        "Port $SERVER_PORT is occupied by a listener that failed the DroidFile health check.",
                    ),
                    address,
                )
                return
            }
            ListenerProbe.UNREACHABLE -> Unit
        }

        try {
            Log.i(TAG, "Starting HTTP listener on ${address.hostAddress}:$SERVER_PORT")
            val server = EmbeddedHttpServer(this, address, SERVER_PORT)
            server.start()
            if (stopping) {
                server.close()
                return
            }
            activeServer = server
            activeAddress = address
            reusingHealthyListener = false
            val newListenerHealthy =
                ServerHealthCheck.probe(address, SERVER_PORT, network) == ListenerProbe.HEALTHY
            if (stopping) {
                closeActiveServer()
                return
            }
            if (!newListenerHealthy) {
                closeActiveServer()
                throw IOException("The new HTTP listener failed its /health check.")
            }
            retryCount = 0
            ServerRuntime.update(
                "running",
                address,
                serviceRunning = true,
                listenerRunning = true,
                wifiConnected = true,
                recoveryStatus = "healthy",
            )
            monitorServer(server)
        } catch (error: BindException) {
            if (ServerHealthCheck.probe(address, SERVER_PORT, network) == ListenerProbe.HEALTHY) {
                activeAddress = address
                reusingHealthyListener = true
                retryCount = 0
                ServerRuntime.update(
                    "running",
                    address,
                    serviceRunning = true,
                    listenerRunning = true,
                    wifiConnected = true,
                    recoveryStatus = "healthy",
                )
                return
            }
            failAndRetry(
                IOException(
                    "Port $SERVER_PORT is occupied on ${address.hostAddress}, but the existing listener is not a healthy DroidFile server.",
                    error,
                ),
                address,
            )
        } catch (error: IOException) {
            failAndRetry(error, address)
        } catch (error: RuntimeException) {
            failAndRetry(error, address)
        }
    }

    private fun monitorServer(server: EmbeddedHttpServer) {
        Thread({
            try {
                server.awaitTermination()
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (!stopping && activeServer === server) {
                Log.e(TAG, "HTTP listener accept thread terminated unexpectedly")
                mainHandler.post {
                    if (!stopping && activeServer === server) {
                        try {
                            recoveryExecutor.execute {
                                if (!stopping && activeServer === server) {
                                    closeActiveServer()
                                    failAndRetry(
                                        IOException("The HTTP listener stopped unexpectedly."),
                                        activeAddress,
                                    )
                                }
                            }
                        } catch (error: RuntimeException) {
                            if (!stopping) {
                                Log.e(TAG, "Unable to queue listener recovery", error)
                            }
                        }
                    }
                }
            }
        }, "droidfile-server-monitor").apply {
            isDaemon = true
            start()
        }
    }

    private fun failAndRetry(error: Exception, address: Inet4Address?) {
        if (stopping || !ServerPreferences.serverEnabled(this)) return
        Log.e(TAG, "HTTP server recovery failed", error)
        val message = error.localizedMessage ?: "Unable to start the HTTP server."
        ServerRuntime.update(
            "error",
            address,
            message,
            serviceRunning = true,
            listenerRunning = false,
            wifiConnected = trackedWifiNetwork != null || WifiAddress.activeWifiNetwork(this) != null,
            recoveryStatus = "retrying",
        )
        mainHandler.post {
            if (stopping || !ServerPreferences.serverEnabled(this)) return@post
            if (retryCount >= MAX_RETRIES) {
                Log.e(TAG, "HTTP server recovery stopped after $MAX_RETRIES retries")
                ServerRuntime.update(
                    "error",
                    address,
                    message,
                    serviceRunning = true,
                    listenerRunning = false,
                    recoveryStatus = "retry_limit_reached",
                )
                return@post
            }
            val delay = RETRY_BASE_DELAY_MILLIS shl retryCount
            retryCount += 1
            Log.i(TAG, "Scheduling listener recovery attempt $retryCount in ${delay}ms")
            cancelRetry()
            val retry = Runnable {
                retryRunnable = null
                scheduleReconcile()
            }
            retryRunnable = retry
            mainHandler.postDelayed(retry, delay)
        }
    }

    private fun cancelRetry() {
        retryRunnable?.let(mainHandler::removeCallbacks)
        retryRunnable = null
    }

    @Synchronized
    private fun stopServer() {
        cancelRetry()
        closeActiveServer()
        activeAddress = null
        reusingHealthyListener = false
    }

    private fun closeActiveServer() {
        val server = activeServer
        activeServer = null
        server?.close()
    }

    private fun unregisterWifiCallback() {
        val callback = networkCallback ?: return
        networkCallback = null
        try {
            (getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager)
                .unregisterNetworkCallback(callback)
        } catch (error: IllegalArgumentException) {
            Log.w(TAG, "The Wi-Fi callback was already unregistered", error)
        }
    }

    companion object {
        internal const val ACTION_START = "com.example.droidfileserver.START_SERVER"
        internal const val ACTION_STOP = "com.example.droidfileserver.STOP_SERVER"
        internal const val ACTION_BOOT_START = "com.example.droidfileserver.BOOT_START_SERVER"

        private const val TAG = "CalculatorServer"
        private const val NOTIFICATION_CHANNEL = "droidfile_server_foreground"
        private const val NOTIFICATION_ID = 8080
        private const val OPEN_APP_REQUEST = 8081
        private const val STOP_SERVER_REQUEST = 8082
        private const val MAX_RETRIES = 5
        private const val RETRY_BASE_DELAY_MILLIS = 1_000L
        private const val HEALTH_CHECK_INTERVAL_MILLIS = 30_000L
    }
}
