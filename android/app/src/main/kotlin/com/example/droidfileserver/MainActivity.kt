package com.example.droidfileserver

import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.android.FlutterActivity
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var statusObserver: ((ServerSnapshot) -> Unit)? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        MethodChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            METHOD_CHANNEL,
        ).setMethodCallHandler { call, result ->
            when (call.method) {
                "getServerStatus" -> result.success(ServerRuntime.snapshot(this).toMap())
                "startServer" -> {
                    try {
                        val address = WifiAddress.get(this)
                        if (address == null) {
                            result.error(
                                "WIFI_UNAVAILABLE",
                                "Connect to Wi-Fi before starting the server.",
                                null,
                            )
                        } else {
                            ServerRuntime.update("starting", address)
                            val intent = Intent(this, FileServerService::class.java)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                startForegroundService(intent)
                            } else {
                                startService(intent)
                            }
                            result.success(ServerRuntime.snapshot(this).toMap())
                        }
                    } catch (error: Exception) {
                        result.error(
                            "SERVER_START_FAILED",
                            error.localizedMessage ?: "Unable to start the server.",
                            null,
                        )
                    }
                }
                "stopServer" -> {
                    try {
                        val stopped = stopService(Intent(this, FileServerService::class.java))
                        if (!stopped) ServerRuntime.update("stopped", WifiAddress.get(this))
                        result.success(ServerRuntime.snapshot(this).toMap())
                    } catch (error: Exception) {
                        result.error(
                            "SERVER_STOP_FAILED",
                            error.localizedMessage ?: "Unable to stop the server.",
                            null,
                        )
                    }
                }
                else -> result.notImplemented()
            }
        }

        EventChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            EVENT_CHANNEL,
        ).setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink) {
                val observer: (ServerSnapshot) -> Unit = { snapshot ->
                    mainHandler.post { events.success(snapshot.toMap()) }
                }
                statusObserver = observer
                ServerRuntime.addObserver(observer)
                events.success(ServerRuntime.snapshot(this@MainActivity).toMap())
            }

            override fun onCancel(arguments: Any?) {
                statusObserver?.let(ServerRuntime::removeObserver)
                statusObserver = null
            }
        })
    }

    override fun onDestroy() {
        statusObserver?.let(ServerRuntime::removeObserver)
        statusObserver = null
        super.onDestroy()
    }

    private companion object {
        const val METHOD_CHANNEL = "com.example.droidfileserver/server"
        const val EVENT_CHANNEL = "com.example.droidfileserver/server_status"
    }
}
