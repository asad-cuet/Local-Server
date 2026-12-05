package com.example.droidfileserver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.io.IOException
import java.net.BindException
import java.net.Inet4Address

class FileServerService : Service() {
    private val serverLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var stopping = false

    @Volatile
    private var failureMessage: String? = null

    @Volatile
    private var activeServer: EmbeddedHttpServer? = null

    @Volatile
    private var waitingForWifi = false

    @Volatile
    private var startedAfterBoot = false

    private var serverThread: Thread? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            mainHandler.post { stopSelfResult(startId) }
            return START_NOT_STICKY
        }

        val waitForWifi = intent?.getBooleanExtra(EXTRA_WAIT_FOR_WIFI, false) == true
        startedAfterBoot = waitForWifi
        startAsForeground("Starting server…")
        if (serverThread?.isAlive == true || waitingForWifi) return START_NOT_STICKY

        val address = WifiAddress.get(this)
        if (address == null) {
            if (waitForWifi) {
                waitForWifi(startId)
                return START_NOT_STICKY
            }
            fail(
                "Connect to a Wi-Fi network with a private IPv4 address, then try again.",
                startId,
            )
            return START_NOT_STICKY
        }

        stopping = false
        failureMessage = null
        ServerPreferences.setBootStartMessage(this, null)
        launchServer(address, startId)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        waitingForWifi = false
        unregisterWifiCallback()
        synchronized(serverLock) {
            stopping = true
            activeServer?.close()
            activeServer = null
        }
        serverThread = null

        val error = failureMessage
        if (error == null) {
            ServerRuntime.update("stopped", WifiAddress.get(this))
        } else {
            ServerRuntime.update("error", WifiAddress.get(this), error)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAsForeground(message: String) {
        val notification = buildNotification(message)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun waitForWifi(startId: Int) {
        waitingForWifi = true
        ServerRuntime.update("waitingForWifi")
        val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(NOTIFICATION_ID, buildNotification("Waiting for Wi-Fi"))

        val connectivityManager =
            getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                mainHandler.post { startWhenWifiIsAvailable(startId) }
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: android.net.NetworkCapabilities,
            ) {
                mainHandler.post { startWhenWifiIsAvailable(startId) }
            }
        }
        try {
            networkCallback = callback
            connectivityManager.registerDefaultNetworkCallback(callback)
            mainHandler.post { startWhenWifiIsAvailable(startId) }
        } catch (error: RuntimeException) {
            networkCallback = null
            waitingForWifi = false
            Log.e(TAG, "Unable to wait for Wi-Fi after reboot", error)
            fail(
                "Automatic startup is waiting for Wi-Fi. Open the app and start the server manually.",
                startId,
            )
        }
    }

    private fun startWhenWifiIsAvailable(startId: Int) {
        if (!waitingForWifi || stopping) return
        val address = WifiAddress.get(this) ?: return
        waitingForWifi = false
        unregisterWifiCallback()
        ServerPreferences.setBootStartMessage(this, null)
        launchServer(address, startId)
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

    private fun launchServer(address: Inet4Address, startId: Int) {
        stopping = false
        failureMessage = null
        ServerRuntime.update("starting", address)
        serverThread = Thread({ runServer(address, startId) }, "droidfile-http-server").apply {
            isDaemon = true
            start()
        }
    }

    private fun runServer(address: Inet4Address, startId: Int) {
        val server = EmbeddedHttpServer(this, address, SERVER_PORT)
        try {
            synchronized(serverLock) {
                if (stopping) return
                server.start()
                activeServer = server
                ServerRuntime.update("running", address)
            }
            val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if (!stopping) {
                notificationManager.notify(
                    NOTIFICATION_ID,
                    buildNotification("http://${address.hostAddress}:$SERVER_PORT"),
                )
                ServerPreferences.setBootStartMessage(this@FileServerService, null)
            }
            server.awaitTermination()
            if (!stopping) fail("The HTTP server stopped unexpectedly.", startId)
        } catch (error: BindException) {
            if (!stopping) {
                Log.e(TAG, "Port $SERVER_PORT is already occupied on ${address.hostAddress}", error)
                fail(
                    "Port $SERVER_PORT is already in use. Stop the other server and try again.",
                    startId,
                )
            }
        } catch (error: IOException) {
            if (!stopping) {
                Log.e(TAG, "Unable to bind the HTTP server to ${address.hostAddress}", error)
                fail(
                    "Unable to start the HTTP server: ${error.localizedMessage ?: "network error"}",
                    startId,
                )
            }
        } catch (error: RuntimeException) {
            if (!stopping) {
                Log.e(TAG, "Unexpected HTTP server failure", error)
                fail(
                    "Unable to start the HTTP server: ${error.localizedMessage ?: "unexpected error"}",
                    startId,
                )
            }
        } finally {
            synchronized(serverLock) {
                server.close()
                if (activeServer === server) activeServer = null
            }
        }
    }

    private fun fail(message: String, startId: Int) {
        synchronized(serverLock) {
            if (stopping) return
            failureMessage = message
            ServerRuntime.update("error", WifiAddress.get(this), message)
        }
        if (startedAfterBoot && ServerPreferences.autoStartEnabled(this)) {
            ServerPreferences.setBootStartMessage(
                this,
                "Automatic server startup failed. $message Open the app to start it manually.",
            )
        }
        mainHandler.post { stopSelfResult(startId) }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                SERVER_NOTIFICATION_CHANNEL_ID,
                "DroidFile Server",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shows when the local HTTP server is running"
            }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val stopIntent = Intent(this, FileServerService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val contentPendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                1,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, SERVER_NOTIFICATION_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("DroidFile Server")
            .setContentText(message)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop Server", stopPendingIntent)
            .build()
    }

    companion object {
        const val TAG = "DroidFileService"
        const val NOTIFICATION_ID = 8080
        internal const val ACTION_STOP = "com.example.droidfileserver.action.STOP_SERVER"
        internal const val EXTRA_WAIT_FOR_WIFI = "wait_for_wifi"
    }
}
