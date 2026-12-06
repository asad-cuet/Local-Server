package com.example.droidfileserver

import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import android.Manifest
import android.content.pm.PackageManager
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.android.FlutterActivity
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var statusObserver: ((ServerSnapshot) -> Unit)? = null
    private var cameraStatusObserver: ((Map<String, Any?>) -> Unit)? = null
    private var storagePickerResult: MethodChannel.Result? = null
    private var cameraPermissionResult: MethodChannel.Result? = null
    private var cameraPermissionGrantedWaitingForResume = false
    private lateinit var cameraStreamManager: CameraStreamManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraStreamManager = CameraStreamManager(this)
        CameraStreamRuntime.attach(cameraStreamManager)
        removeLegacyServerNotification()
    }

    override fun onResume() {
        super.onResume()
        cameraStreamManager.setAppVisible(true)
        if (cameraPermissionGrantedWaitingForResume) completeCameraPermissionEnable()
        ensureServerService()
    }

    override fun onPause() {
        cameraStreamManager.setAppVisible(false)
        super.onPause()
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
                        )
                        startServerService()
                        result.success(ServerRuntime.snapshot(this).toMap())
                    } catch (error: Exception) {
                        val message = if (
                            error is IllegalStateException || error is SecurityException
                        ) {
                            "Android blocked notification-free background startup. Keep the app open and retry."
                        } else {
                            error.localizedMessage ?: "Unable to start the server."
                        }
                        ServerRuntime.update("error", WifiAddress.get(this), message)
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
                "getCameraStreamStatus" -> result.success(cameraStreamManager.snapshot())
                "enableCameraStream" -> enableCameraStream(result)
                "stopCameraStream" -> result.success(cameraStreamManager.disarm())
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

        EventChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            CAMERA_EVENT_CHANNEL,
        ).setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink) {
                val observer: (Map<String, Any?>) -> Unit = { status ->
                    mainHandler.post { events.success(status) }
                }
                cameraStatusObserver = observer
                cameraStreamManager.addObserver(observer)
                events.success(cameraStreamManager.snapshot())
            }

            override fun onCancel(arguments: Any?) {
                cameraStatusObserver?.let(cameraStreamManager::removeObserver)
                cameraStatusObserver = null
            }
        })
    }

    override fun onDestroy() {
        statusObserver?.let(ServerRuntime::removeObserver)
        statusObserver = null
        cameraStatusObserver?.let(cameraStreamManager::removeObserver)
        cameraStatusObserver = null
        if (::cameraStreamManager.isInitialized) {
            cameraStreamManager.close()
            CameraStreamRuntime.detach(cameraStreamManager)
        }
        cameraPermissionResult?.error(
            "CAMERA_PERMISSION_REQUEST_CLOSED",
            "The activity closed before camera permission was resolved.",
            null,
        )
        cameraPermissionResult = null
        storagePickerResult?.error(
            "STORAGE_PICKER_CLOSED",
            "The folder picker was closed before a folder was selected.",
            null,
        )
        storagePickerResult = null
        super.onDestroy()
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

    @Deprecated("Deprecated in Android")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CAMERA_PERMISSION) return
        val result = cameraPermissionResult ?: return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            cameraPermissionGrantedWaitingForResume = true
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                completeCameraPermissionEnable()
            }
        } else {
            cameraPermissionResult = null
            result.success(
                cameraStreamManager.snapshot() + mapOf(
                    "state" to "permissionDenied",
                    "message" to if (
                        shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
                    ) {
                        "Camera permission is required. Allow access to enable Live Camera."
                    } else {
                        "Camera permission was denied. Allow it in Android app settings to use Live Camera."
                    },
                ),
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

    private fun enableCameraStream(result: MethodChannel.Result) {
        if (cameraPermissionResult != null) {
            result.error(
                "CAMERA_PERMISSION_REQUEST_ACTIVE",
                "A camera permission request is already active.",
                null,
            )
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            try {
                result.success(cameraStreamManager.arm())
            } catch (error: CameraStreamException) {
                result.error("CAMERA_ENABLE_FAILED", error.message, null)
            }
            return
        }
        cameraPermissionResult = result
        try {
            requestPermissions(
                arrayOf(Manifest.permission.CAMERA),
                REQUEST_CAMERA_PERMISSION,
            )
        } catch (error: RuntimeException) {
            cameraPermissionResult = null
            result.error(
                "CAMERA_PERMISSION_REQUEST_FAILED",
                error.localizedMessage ?: "Unable to request camera permission.",
                null,
            )
        }
    }

    private fun completeCameraPermissionEnable() {
        cameraPermissionGrantedWaitingForResume = false
        val result = cameraPermissionResult ?: return
        cameraPermissionResult = null
        try {
            result.success(cameraStreamManager.arm())
        } catch (error: CameraStreamException) {
            result.error("CAMERA_ENABLE_FAILED", error.message, null)
        }
    }

    private fun autoStartSettings(): Map<String, Any?> = mapOf(
        "enabled" to ServerPreferences.autoStartEnabled(this),
        "bootMessage" to ServerPreferences.bootStartMessage(this),
    )

    private fun ensureServerService() {
        if (!ServerPreferences.serverEnabled(this)) return
        try {
            startServerService()
        } catch (error: Exception) {
            val message = if (
                error is IllegalStateException || error is SecurityException
            ) {
                "Android blocked notification-free background startup. The server will retry when the app is opened."
            } else {
                error.localizedMessage ?: "Unable to start the HTTP server."
            }
            Log.e(TAG, "Unable to ensure the HTTP server is available", error)
            ServerRuntime.update("error", WifiAddress.get(this), message)
        }
    }

    private fun startServerService() {
        val intent = Intent(this, HttpServerService::class.java)
        if (startService(intent) == null) {
            throw IllegalStateException("Android did not start the HTTP server service.")
        }
    }

    private fun removeLegacyServerNotification() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(LEGACY_SERVER_NOTIFICATION_ID)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.deleteNotificationChannel(LEGACY_SERVER_NOTIFICATION_CHANNEL)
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
        const val TAG = "DroidFileActivity"
        const val METHOD_CHANNEL = "com.example.droidfileserver/server"
        const val EVENT_CHANNEL = "com.example.droidfileserver/server_status"
        const val CAMERA_EVENT_CHANNEL = "com.example.droidfileserver/camera_status"
        const val REQUEST_STORAGE_ROOT = 8208
        const val REQUEST_CAMERA_PERMISSION = 8209
        const val LEGACY_SERVER_NOTIFICATION_ID = 8080
        const val LEGACY_SERVER_NOTIFICATION_CHANNEL = "droidfile_server"
    }
}
