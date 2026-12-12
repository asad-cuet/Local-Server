package com.example.droidfileserver

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress

internal object WifiAddress {
    fun activeWifiNetwork(context: Context): Network? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNetwork = connectivityManager.activeNetwork
        if (activeNetwork != null &&
            connectivityManager.getNetworkCapabilities(activeNetwork)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        ) {
            return activeNetwork
        }
        return connectivityManager.allNetworks.firstOrNull { network ->
            connectivityManager.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                connectivityManager.getLinkProperties(network)
                    ?.linkAddresses
                    ?.any { linkAddress ->
                        (linkAddress.address as? Inet4Address)?.let(::isPrivateIpv4) == true
                    } == true
        }
    }

    fun get(context: Context, network: Network? = null): Inet4Address? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val connectivityManager =
                context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val activeNetwork = network ?: connectivityManager.activeNetwork ?: return null
            val capabilities =
                connectivityManager.getNetworkCapabilities(activeNetwork) ?: return null
            if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null

            return connectivityManager.getLinkProperties(activeNetwork)
                ?.linkAddresses
                ?.mapNotNull { it.address as? Inet4Address }
                ?.firstOrNull(::isPrivateIpv4)
        }

        @Suppress("DEPRECATION")
        val ipAddress = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .connectionInfo
            .ipAddress
        if (ipAddress == 0) return null

        val address = InetAddress.getByAddress(
            byteArrayOf(
                ipAddress.toByte(),
                (ipAddress shr 8).toByte(),
                (ipAddress shr 16).toByte(),
                (ipAddress shr 24).toByte(),
            ),
        ) as? Inet4Address
        return address?.takeIf(::isPrivateIpv4)
    }

    private fun isPrivateIpv4(address: Inet4Address): Boolean =
        address.isSiteLocalAddress && !address.isLoopbackAddress && !address.isLinkLocalAddress
}
