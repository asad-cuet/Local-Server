package com.example.droidfileserver

import android.app.Service
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.io.IOException
import java.net.BindException
import java.net.Inet4Address

class HttpServerService : Service() {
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val waitForWifi = intent?.getBooleanExtra(EXTRA_WAIT_FOR_WIFI, false) == true
        startedAfterBoot = waitForWifi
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

    private fun waitForWifi(startId: Int) {
        waitingForWifi = true
        ServerRuntime.update("waitingForWifi")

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
            if (!stopping) {
                ServerPreferences.setBootStartMessage(this@HttpServerService, null)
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

    companion object {
        const val TAG = "DroidFileService"
        internal const val EXTRA_WAIT_FOR_WIFI = "wait_for_wifi"
    }
}
