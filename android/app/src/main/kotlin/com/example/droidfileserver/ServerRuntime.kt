package com.example.droidfileserver

import android.content.Context
import android.os.Build
import android.Manifest
import java.net.Inet4Address
import java.util.concurrent.CopyOnWriteArraySet

internal const val SERVER_PORT = 8080

internal data class ServerSnapshot(
    val status: String,
    val address: String?,
    val port: Int = SERVER_PORT,
    val errorMessage: String? = null,
    val serviceRunning: Boolean = false,
    val listenerRunning: Boolean = false,
    val wifiConnected: Boolean = false,
    val recoveryStatus: String = "idle",
    val uiConnected: Boolean = false,
    val notificationPermissionGranted: Boolean = true,
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "status" to status,
        "ipAddress" to address,
        "port" to port,
        "url" to address?.let { "http://$it:$port" },
        "errorMessage" to errorMessage,
        "serviceRunning" to serviceRunning,
        "listenerRunning" to listenerRunning,
        "wifiConnected" to wifiConnected,
        "recoveryStatus" to recoveryStatus,
        "uiConnected" to uiConnected,
        "notificationPermissionGranted" to notificationPermissionGranted,
    )
}

internal object ServerRuntime {
    @Volatile
    private var current = ServerSnapshot(status = "stopped", address = null)

    private val observers = CopyOnWriteArraySet<(ServerSnapshot) -> Unit>()

    @Synchronized
    fun update(
        status: String,
        address: Inet4Address? = null,
        errorMessage: String? = null,
        clearAddress: Boolean = false,
        serviceRunning: Boolean? = null,
        listenerRunning: Boolean? = null,
        wifiConnected: Boolean? = null,
        recoveryStatus: String? = null,
    ) {
        val previous = current
        val snapshot = ServerSnapshot(
            status = status,
            address = address?.hostAddress ?: if (clearAddress) null else previous.address,
            errorMessage = errorMessage,
            serviceRunning = serviceRunning ?: previous.serviceRunning,
            listenerRunning = listenerRunning ?: previous.listenerRunning,
            wifiConnected = wifiConnected ?: previous.wifiConnected,
            recoveryStatus = recoveryStatus ?: previous.recoveryStatus,
            uiConnected = previous.uiConnected,
            notificationPermissionGranted = previous.notificationPermissionGranted,
        )
        current = snapshot
        observers.forEach { it(snapshot) }
    }

    fun snapshot(context: Context): ServerSnapshot {
        val currentSnapshot = current
        val activeWifi = WifiAddress.activeWifiNetwork(context)
        val activeAddress = activeWifi?.let { WifiAddress.get(context, it) }
            ?: WifiAddress.get(context)
        val notificationPermissionGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        return currentSnapshot.copy(
            address = activeAddress?.hostAddress,
            wifiConnected = activeWifi != null || activeAddress != null,
            notificationPermissionGranted = notificationPermissionGranted,
        )
    }

    @Synchronized
    fun setUiConnected(connected: Boolean) {
        current = current.copy(uiConnected = connected)
        observers.forEach { it(current) }
    }

    fun addObserver(observer: (ServerSnapshot) -> Unit) {
        observers.add(observer)
    }

    fun removeObserver(observer: (ServerSnapshot) -> Unit) {
        observers.remove(observer)
    }

    fun publishSnapshot(context: Context) {
        val snapshot = snapshot(context)
        current = snapshot
        observers.forEach { it(snapshot) }
    }
}
