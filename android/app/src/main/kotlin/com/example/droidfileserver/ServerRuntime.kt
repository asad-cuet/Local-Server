package com.example.droidfileserver

import android.content.Context
import java.net.Inet4Address
import java.util.concurrent.CopyOnWriteArraySet

internal const val SERVER_PORT = 8080

internal data class ServerSnapshot(
    val status: String,
    val address: String?,
    val port: Int = SERVER_PORT,
    val errorMessage: String? = null,
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "status" to status,
        "ipAddress" to address,
        "port" to port,
        "url" to address?.let { "http://$it:$port" },
        "errorMessage" to errorMessage,
    )
}

internal object ServerRuntime {
    @Volatile
    private var current = ServerSnapshot(status = "stopped", address = null)

    private val observers = CopyOnWriteArraySet<(ServerSnapshot) -> Unit>()

    fun update(
        status: String,
        address: Inet4Address? = null,
        errorMessage: String? = null,
        clearAddress: Boolean = false,
    ) {
        val snapshot = ServerSnapshot(
            status = status,
            address = address?.hostAddress ?: if (clearAddress) null else current.address,
            errorMessage = errorMessage,
        )
        current = snapshot
        observers.forEach { it(snapshot) }
    }

    fun snapshot(context: Context): ServerSnapshot {
        val currentSnapshot = current
        val activeAddress = WifiAddress.get(context)?.hostAddress
        val address = activeAddress ?: currentSnapshot.address.takeIf {
            currentSnapshot.status == "running" || currentSnapshot.status == "starting"
        }
        return currentSnapshot.copy(address = address)
    }

    fun addObserver(observer: (ServerSnapshot) -> Unit) {
        observers.add(observer)
    }

    fun removeObserver(observer: (ServerSnapshot) -> Unit) {
        observers.remove(observer)
    }
}
