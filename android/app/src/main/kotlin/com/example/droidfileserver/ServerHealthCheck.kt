package com.example.droidfileserver

import android.net.Network
import android.util.Base64
import java.io.BufferedInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

internal enum class ListenerProbe {
    HEALTHY,
    UNREACHABLE,
    OCCUPIED,
}

internal object ServerHealthCheck {
    private const val TIMEOUT_MILLIS = 750
    private const val MAX_HEADER_BYTES = 8 * 1024
    private const val HEALTH_BODY = """{"status":"ok","service":"DroidFile Server"}"""

    fun probe(address: Inet4Address, port: Int, network: Network? = null): ListenerProbe {
        var connected = false
        return try {
            val socket = network?.socketFactory?.createSocket() ?: Socket()
            socket.use {
                socket.connect(InetSocketAddress(address, port), TIMEOUT_MILLIS)
                connected = true
                socket.soTimeout = TIMEOUT_MILLIS

                val credentials = Base64.encodeToString(
                    "${EmbeddedHttpServer.USERNAME}:${EmbeddedHttpServer.PASSWORD}"
                        .toByteArray(StandardCharsets.UTF_8),
                    Base64.NO_WRAP,
                )
                socket.getOutputStream().apply {
                    write(
                        ("GET /health HTTP/1.1\r\n" +
                            "Host: ${address.hostAddress}:$port\r\n" +
                            "Authorization: Basic $credentials\r\n" +
                            "Connection: close\r\n\r\n")
                            .toByteArray(StandardCharsets.US_ASCII),
                    )
                    flush()
                }

                val input = BufferedInputStream(socket.getInputStream())
                val status = input.readHttpLine() ?: return ListenerProbe.OCCUPIED
                var contentLength: Int? = null
                var headerBytes = status.length
                while (true) {
                    val line = input.readHttpLine() ?: return ListenerProbe.OCCUPIED
                    headerBytes += line.length
                    if (headerBytes > MAX_HEADER_BYTES) return ListenerProbe.OCCUPIED
                    if (line.isEmpty()) break
                    val separator = line.indexOf(':')
                    if (separator > 0 &&
                        line.substring(0, separator).equals("Content-Length", ignoreCase = true)
                    ) {
                        contentLength = line.substring(separator + 1).trim().toIntOrNull()
                    }
                }

                val expectedLength = HEALTH_BODY.toByteArray(StandardCharsets.UTF_8).size
                if (!status.startsWith("HTTP/1.") || !status.contains(" 200 ") ||
                    contentLength != expectedLength
                ) {
                    return ListenerProbe.OCCUPIED
                }
                val body = ByteArray(expectedLength)
                var offset = 0
                while (offset < body.size) {
                    val count = input.read(body, offset, body.size - offset)
                    if (count < 0) return ListenerProbe.OCCUPIED
                    offset += count
                }
                if (body.toString(StandardCharsets.UTF_8) == HEALTH_BODY) {
                    ListenerProbe.HEALTHY
                } else {
                    ListenerProbe.OCCUPIED
                }
            }
        } catch (_: IOException) {
            if (connected) ListenerProbe.OCCUPIED else ListenerProbe.UNREACHABLE
        }
    }

    private fun BufferedInputStream.readHttpLine(): String? {
        val line = StringBuilder()
        while (line.length <= MAX_HEADER_BYTES) {
            val value = read()
            if (value == -1) return null
            if (value == '\n'.code) {
                if (line.isNotEmpty() && line.last() == '\r') line.setLength(line.length - 1)
                return line.toString()
            }
            line.append(value.toChar())
        }
        throw IOException("HTTP health response headers exceed the size limit")
    }
}
