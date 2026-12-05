package com.example.droidfileserver

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.android.FlutterActivity
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var statusObserver: ((ServerSnapshot) -> Unit)? = null
    private var storagePickerResult: MethodChannel.Result? = null
    private var notificationPermissionResult: MethodChannel.Result? = null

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
                    if (enabled && !ServerNotificationAccess.canShow(this)) {
                        result.error(
                            "NOTIFICATION_PERMISSION_REQUIRED",
                            "Allow server notifications before enabling automatic startup.",
                            null,
                        )
                    } else if (!ServerPreferences.setAutoStartEnabled(this, enabled)) {
                        result.error(
                            "AUTO_START_SAVE_FAILED",
                            "The automatic startup setting could not be saved.",
                            null,
                        )
                    } else {
                        result.success(autoStartSettings())
                    }
                }
                "requestNotificationPermission" -> requestNotificationPermission(result)
                "openNotificationSettings" -> openNotificationSettings(result)
                "startServer" -> {
                    try {
                        if (!ServerNotificationAccess.canShow(this)) {
                            result.error(
                                "NOTIFICATION_PERMISSION_REQUIRED",
                                "Allow notifications so the running server remains visible.",
                                null,
                            )
                            return@setMethodCallHandler
                        }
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
        storagePickerResult?.error(
            "STORAGE_PICKER_CLOSED",
            "The folder picker was closed before a folder was selected.",
            null,
        )
        storagePickerResult = null
        notificationPermissionResult?.error(
            "NOTIFICATION_PERMISSION_REQUEST_CLOSED",
            "The notification permission request was interrupted.",
            null,
        )
        notificationPermissionResult = null
        super.onDestroy()
    }

    @Deprecated("Deprecated in Android")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_NOTIFICATIONS) return

        val result = notificationPermissionResult ?: return
        notificationPermissionResult = null
        val permissionGranted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        result.success(permissionGranted && ServerNotificationAccess.canShow(this))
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

    private fun requestNotificationPermission(result: MethodChannel.Result) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            result.success(ServerNotificationAccess.canShow(this))
            return
        }
        if (notificationPermissionResult != null) {
            result.error(
                "NOTIFICATION_PERMISSION_REQUEST_ACTIVE",
                "A notification permission request is already active.",
                null,
            )
            return
        }
        notificationPermissionResult = result
        requestPermissions(
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            REQUEST_NOTIFICATIONS,
        )
    }

    private fun openNotificationSettings(result: MethodChannel.Result) {
        try {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            } else {
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName"),
                )
            }
            startActivity(intent)
            result.success(null)
        } catch (error: Exception) {
            result.error(
                "NOTIFICATION_SETTINGS_FAILED",
                error.localizedMessage ?: "Unable to open notification settings.",
                null,
            )
        }
    }

    private fun autoStartSettings(): Map<String, Any?> = mapOf(
        "enabled" to ServerPreferences.autoStartEnabled(this),
        "notificationsEnabled" to ServerNotificationAccess.canShow(this),
        "bootMessage" to ServerPreferences.bootStartMessage(this),
    )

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
        const val METHOD_CHANNEL = "com.example.droidfileserver/server"
        const val EVENT_CHANNEL = "com.example.droidfileserver/server_status"
        const val REQUEST_STORAGE_ROOT = 8208
        const val REQUEST_NOTIFICATIONS = 8209
    }
}
