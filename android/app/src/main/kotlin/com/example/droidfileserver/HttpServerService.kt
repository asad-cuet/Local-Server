package com.example.droidfileserver

import android.app.Service
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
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

    private var activeAddress: Inet4Address? = null
    private var reusingHealthyListener = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastWifiAddress: String? = null
    private var retryCount = 0
    private var retryRunnable: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        registerWifiCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!ServerPreferences.serverEnabled(this)) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        scheduleReconcile(resetRetries = true)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopping = true
        retryRunnable?.let(mainHandler::removeCallbacks)
        retryRunnable = null
        unregisterWifiCallback()
        recoveryExecutor.shutdownNow()
        synchronized(this) {
            closeActiveServer()
        }
        ServerRuntime.update(
            "stopped",
            WifiAddress.get(this),
            clearAddress = WifiAddress.get(this) == null,
        )
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun registerWifiCallback() {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                updateWifiNetwork(network, forceRetryReset = false)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    updateWifiNetwork(network, forceRetryReset = false)
                }
            }

            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: android.net.LinkProperties,
            ) {
                val address = WifiAddress.get(this@HttpServerService, network)?.hostAddress
                val changed = address != lastWifiAddress
                lastWifiAddress = address
                updateWifiNetwork(network, forceRetryReset = changed)
            }

            override fun onLost(network: Network) {
                if (trackedWifiNetwork == network) {
                    trackedWifiNetwork = null
                    lastWifiAddress = null
                    handleNetworkChange(resetRetries = true)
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
        } catch (error: RuntimeException) {
            Log.e(TAG, "Unable to monitor Wi-Fi network changes", error)
            ServerRuntime.update(
                "error",
                errorMessage = "Unable to monitor Wi-Fi changes: ${error.localizedMessage ?: "network callback registration failed"}",
                clearAddress = true,
            )
        }
    }

    private fun updateWifiNetwork(network: Network, forceRetryReset: Boolean) {
        val changedNetwork = trackedWifiNetwork != network
        trackedWifiNetwork = network
        val address = WifiAddress.get(this, network)?.hostAddress
        val changedAddress = address != lastWifiAddress
        lastWifiAddress = address
        handleNetworkChange(resetRetries = forceRetryReset || changedNetwork || changedAddress)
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
        if (stopping || !ServerPreferences.serverEnabled(this)) return
        if (resetRetries) {
            retryCount = 0
            cancelRetry()
        }
        try {
            recoveryExecutor.execute { reconcile() }
        } catch (error: RuntimeException) {
            if (!stopping) Log.e(TAG, "Unable to queue server recovery", error)
        }
    }

    @Synchronized
    private fun reconcile() {
        if (stopping || !ServerPreferences.serverEnabled(this)) return
        val network = trackedWifiNetwork
        val address = if (network == null) {
            WifiAddress.get(this)
        } else {
            WifiAddress.get(this, network)
        }
        if (address == null) {
            closeActiveServer()
            activeAddress = null
            reusingHealthyListener = false
            ServerRuntime.update("waitingForWifi", clearAddress = true)
            return
        }

        val currentServer = activeServer
        if (currentServer != null && activeAddress == address) {
            val isHealthy = currentServer.isListenerAlive() &&
                ServerHealthCheck.probe(address, SERVER_PORT, network) == ListenerProbe.HEALTHY
            if (stopping) return
            if (isHealthy) {
                ServerRuntime.update("running", address)
                return
            }
            closeActiveServer()
        } else if (currentServer != null) {
            closeActiveServer()
        }

        if (reusingHealthyListener && activeAddress == address) {
            val isHealthy =
                ServerHealthCheck.probe(address, SERVER_PORT, network) == ListenerProbe.HEALTHY
            if (stopping) return
            if (isHealthy) {
                ServerRuntime.update("running", address)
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
                ServerRuntime.update("running", address)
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
            ServerRuntime.update("running", address)
            monitorServer(server)
        } catch (error: BindException) {
            if (ServerHealthCheck.probe(address, SERVER_PORT, network) == ListenerProbe.HEALTHY) {
                activeAddress = address
                reusingHealthyListener = true
                ServerRuntime.update("running", address)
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
        ServerRuntime.update("error", address, message)
        mainHandler.post {
            if (stopping || !ServerPreferences.serverEnabled(this)) return@post
            if (retryCount >= MAX_RETRIES) {
                Log.e(TAG, "HTTP server recovery stopped after $MAX_RETRIES retries")
                return@post
            }
            val delay = RETRY_BASE_DELAY_MILLIS shl retryCount
            retryCount += 1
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
        private const val TAG = "DroidFileService"
        private const val MAX_RETRIES = 5
        private const val RETRY_BASE_DELAY_MILLIS = 1_000L
    }
}
