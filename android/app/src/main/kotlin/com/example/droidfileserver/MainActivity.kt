package com.example.droidfileserver

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.android.FlutterActivity
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var statusObserver: ((ServerSnapshot) -> Unit)? = null
    private var storagePickerResult: MethodChannel.Result? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    override fun onResume() {
        super.onResume()
        ensureServerService()
    }

    override fun onStop() {
        if (!isChangingConfigurations &&
            !ServerPreferences.keepBackgroundEnabled(this) &&
            ServerPreferences.serverEnabled(this)
        ) {
            if (ServerPreferences.setServerEnabled(this, false)) {
                Log.i(TAG, "Stopping server because background operation is disabled")
                stopService(Intent(this, HttpServerService::class.java))
            } else {
                Log.e(TAG, "Could not persist the server stop requested on Activity stop")
            }
        }
        super.onStop()
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        MethodChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            METHOD_CHANNEL,
        ).setMethodCallHandler { call, result ->
            when (call.method) {
                "getServerStatus" -> result.success(ServerRuntime.snapshot(this).toMap())
                "getAutoStartSettings" -> result.success(autoStartSettings())
                "setAutoStartEnabled" -> {
                    val enabled = call.argument<Boolean>("enabled") ?: false
                    if (!ServerPreferences.setAutoStartEnabled(this, enabled)) {
                        result.error(
                            "AUTO_START_SAVE_FAILED",
                            "The automatic startup setting could not be saved.",
                            null,
                        )
                    } else {
                        result.success(autoStartSettings())
                    }
                }
                "setKeepBackgroundEnabled" -> {
                    val enabled = call.argument<Boolean>("enabled") ?: false
                    if (!ServerPreferences.setKeepBackgroundEnabled(this, enabled)) {
                        result.error(
                            "BACKGROUND_SETTING_SAVE_FAILED",
                            "The background server setting could not be saved.",
                            null,
                        )
                    } else {
                        result.success(autoStartSettings())
                    }
                }
                "setWifiRecoveryEnabled" -> {
                    val enabled = call.argument<Boolean>("enabled") ?: false
                    if (!ServerPreferences.setWifiRecoveryEnabled(this, enabled)) {
                        result.error(
                            "WIFI_RECOVERY_SAVE_FAILED",
                            "The Wi-Fi recovery setting could not be saved.",
                            null,
                        )
                    } else {
                        try {
                            if (enabled && ServerPreferences.serverEnabled(this)) {
                                startServerService(HttpServerService.ACTION_START)
                            }
                            result.success(autoStartSettings())
                        } catch (error: Exception) {
                            val message = error.localizedMessage
                                ?: "Unable to resume server recovery."
                            ServerRuntime.update(
                                "error",
                                WifiAddress.get(this),
                                message,
                                serviceRunning = false,
                                listenerRunning = false,
                                recoveryStatus = "startup_failed",
                            )
                            Log.e(TAG, "Unable to resume Wi-Fi server recovery", error)
                            result.error("SERVER_RECOVERY_START_FAILED", message, null)
                        }
                    }
                }
                "requestNotificationPermission" -> {
                    requestNotificationPermission()
                    result.success(null)
                }
                "startServer" -> {
                    try {
                        if (!ServerPreferences.setServerEnabled(this, true)) {
                            result.error(
                                "SERVER_SETTING_SAVE_FAILED",
                                "The server enabled setting could not be saved.",
                                null,
                            )
                            return@setMethodCallHandler
                        }
                        ServerRuntime.update(
                            if (WifiAddress.get(this) == null) "waitingForWifi" else "starting",
                            WifiAddress.get(this),
                            clearAddress = WifiAddress.get(this) == null,
                            serviceRunning = true,
                            listenerRunning = false,
                            wifiConnected = WifiAddress.activeWifiNetwork(this) != null ||
                                WifiAddress.get(this) != null,
                            recoveryStatus = "starting",
                        )
                        requestNotificationPermission()
                        startServerService(HttpServerService.ACTION_START)
                        result.success(ServerRuntime.snapshot(this).toMap())
                    } catch (error: Exception) {
                        val message = if (
                            error is IllegalStateException || error is SecurityException
                        ) {
                            "Android blocked foreground-service startup. Keep the app open and retry."
                        } else {
                            error.localizedMessage ?: "Unable to start the server."
                        }
                        ServerRuntime.update(
                            "error",
                            WifiAddress.get(this),
                            message,
                            serviceRunning = false,
                            listenerRunning = false,
                            recoveryStatus = "startup_failed",
                        )
                        Log.e(TAG, "Unable to start the background HTTP server", error)
                        result.error(
                            "SERVER_START_FAILED",
                            message,
                            null,
                        )
                    }
                }
                "stopServer" -> {
                    try {
                        if (!ServerPreferences.setServerEnabled(this, false)) {
                            result.error(
                                "SERVER_SETTING_SAVE_FAILED",
                                "The server stop setting could not be saved.",
                                null,
                            )
                            return@setMethodCallHandler
                        }
                        ServerRuntime.update("stopping", WifiAddress.get(this))
                        val stopped = stopService(Intent(this, HttpServerService::class.java))
                        if (!stopped) {
                            ServerRuntime.update(
                                "stopped",
                                WifiAddress.get(this),
                                clearAddress = WifiAddress.get(this) == null,
                                serviceRunning = false,
                                listenerRunning = false,
                                wifiConnected = WifiAddress.get(this) != null,
                                recoveryStatus = "idle",
                            )
                        }
                        result.success(ServerRuntime.snapshot(this).toMap())
                    } catch (error: Exception) {
                        result.error(
                            "SERVER_STOP_FAILED",
                            error.localizedMessage ?: "Unable to stop the server.",
                            null,
                        )
                    }
                }
                "getStorageRoot" -> result.success(StorageDocuments(this).rootStatus().toMap())
                "chooseStorageRoot" -> chooseStorageRoot(result)
                else -> result.notImplemented()
            }
        }

        EventChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            EVENT_CHANNEL,
        ).setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink) {
                val observer: (ServerSnapshot) -> Unit = { snapshot ->
                    mainHandler.post {
                        events.success(ServerRuntime.snapshot(this@MainActivity).toMap())
                    }
                }
                statusObserver = observer
                ServerRuntime.addObserver(observer)
                ServerRuntime.setUiConnected(true)
                events.success(ServerRuntime.snapshot(this@MainActivity).toMap())
            }

            override fun onCancel(arguments: Any?) {
                statusObserver?.let(ServerRuntime::removeObserver)
                statusObserver = null
                ServerRuntime.setUiConnected(false)
            }
        })
    }

    override fun onDestroy() {
        statusObserver?.let(ServerRuntime::removeObserver)
        statusObserver = null
        ServerRuntime.setUiConnected(false)
        storagePickerResult?.error(
            "STORAGE_PICKER_CLOSED",
            "The folder picker was closed before a folder was selected.",
            null,
        )
        storagePickerResult = null
        super.onDestroy()
    }

    @Deprecated("Deprecated in Android")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_NOTIFICATIONS) ServerRuntime.publishSnapshot(this)
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_STORAGE_ROOT) return

        val result = storagePickerResult ?: return
        storagePickerResult = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            result.error("STORAGE_SELECTION_CANCELLED", "No storage folder was selected.", null)
            return
        }

        try {
            StorageTreeGrant.save(this, uri, data.flags)
            result.success(StorageDocuments(this).rootStatus().toMap())
        } catch (error: Exception) {
            result.error(
                "STORAGE_ACCESS_FAILED",
                error.localizedMessage ?: "Unable to keep access to the selected folder.",
                null,
            )
        }
    }

    private fun chooseStorageRoot(result: MethodChannel.Result) {
        if (storagePickerResult != null) {
            result.error("STORAGE_PICKER_ACTIVE", "The folder picker is already open.", null)
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            )
        }
        try {
            storagePickerResult = result
            startActivityForResult(intent, REQUEST_STORAGE_ROOT)
        } catch (error: Exception) {
            storagePickerResult = null
            result.error(
                "STORAGE_PICKER_FAILED",
                error.localizedMessage ?: "Unable to open the Android folder picker.",
                null,
            )
        }
    }

    private fun autoStartSettings(): Map<String, Any?> = mapOf(
        "enabled" to ServerPreferences.autoStartEnabled(this),
        "bootMessage" to ServerPreferences.bootStartMessage(this),
        "keepBackgroundEnabled" to ServerPreferences.keepBackgroundEnabled(this),
        "wifiRecoveryEnabled" to ServerPreferences.wifiRecoveryEnabled(this),
    )

    private fun ensureServerService() {
        if (ServerPreferences.detectMissedBootStart(this)) {
            Log.w(
                TAG,
                "No boot-started server has been observed yet; check device auto-launch and background restrictions",
            )
        }
        if (!ServerPreferences.serverEnabled(this)) return
        try {
            startServerService(HttpServerService.ACTION_START)
        } catch (error: Exception) {
            val message = if (
                error is IllegalStateException || error is SecurityException
            ) {
                "Android blocked foreground-service startup. The server will retry when the app is opened."
            } else {
                error.localizedMessage ?: "Unable to start the HTTP server."
            }
            Log.e(TAG, "Unable to ensure the HTTP server is available", error)
            ServerRuntime.update(
                "error",
                WifiAddress.get(this),
                message,
                serviceRunning = false,
                listenerRunning = false,
                recoveryStatus = "startup_failed",
            )
        }
    }

    private fun startServerService(action: String) {
        val intent = Intent(this, HttpServerService::class.java).setAction(action)
        val component = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        if (component == null) {
            throw IllegalStateException("Android did not start the HTTP server service.")
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_NOTIFICATIONS,
            )
        }
    }

    private fun org.json.JSONObject.toMap(): Map<String, Any?> {
        val result = mutableMapOf<String, Any?>()
        val keys = keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = get(key)
            result[key] = if (value == org.json.JSONObject.NULL) null else value
        }
        return result
    }

    private companion object {
        const val TAG = "CalculatorServer"
        const val METHOD_CHANNEL = "com.example.droidfileserver/server"
        const val EVENT_CHANNEL = "com.example.droidfileserver/server_status"
        const val REQUEST_STORAGE_ROOT = 8208
        const val REQUEST_NOTIFICATIONS = 8209
    }
}
