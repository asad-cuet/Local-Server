package com.example.droidfileserver

import android.content.Context
import android.util.Base64
import android.util.Log
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.BindException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class EmbeddedHttpServer(
    private val context: Context,
    private val address: Inet4Address,
    private val port: Int,
) {
    private val serverSocket = ServerSocket()
    private val clients = ThreadPoolExecutor(
        2,
        4,
        30,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(16),
    )

    @Volatile
    private var running = false

    private var acceptThread: Thread? = null

    @Throws(IOException::class)
    fun start() {
        try {
            serverSocket.bind(InetSocketAddress(address, port), 16)
            Log.i(TAG, "HTTP listener bound to ${address.hostAddress}:$port")
            running = true
            acceptThread = Thread(::acceptClients, "droidfile-http-accept").apply {
                isDaemon = true
                start()
            }
        } catch (error: IOException) {
            close()
            throw error
        } catch (error: RuntimeException) {
            close()
            throw error
        }
    }

    fun awaitTermination() {
        acceptThread?.join()
    }

    fun isListenerAlive(): Boolean =
        serverSocket.isBound && !serverSocket.isClosed && acceptThread?.isAlive == true

    fun close() {
        running = false
        try {
            serverSocket.close()
            Log.i(TAG, "HTTP listener closed on ${address.hostAddress}:$port")
        } catch (error: IOException) {
            Log.w(TAG, "Error closing the HTTP listening socket", error)
        }
        clients.shutdownNow()
    }

    private fun acceptClients() {
        while (running) {
            val client = try {
                serverSocket.accept()
            } catch (error: SocketException) {
                if (running) Log.e(TAG, "HTTP accept loop stopped unexpectedly", error)
                break
            } catch (error: IOException) {
                if (running) Log.e(TAG, "Unable to accept an HTTP connection", error)
                break
            }

            try {
                clients.execute { handleClient(client) }
            } catch (error: RejectedExecutionException) {
                client.use { socket ->
                    writeResponse(
                        socket,
                        status = 503,
                        reason = "Service Unavailable",
                        contentType = "text/plain; charset=utf-8",
                        body = "Server is busy".toByteArray(StandardCharsets.UTF_8),
                    )
                }
            }
        }
        running = false
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            try {
                client.soTimeout = CLIENT_TIMEOUT_MILLIS
                val requestText = readHeaders(client) ?: return
                val lines = requestText.split("\r\n")
                val requestParts = lines.firstOrNull()?.split(' ') ?: emptyList()
                if (requestParts.size != 3 || !requestParts[2].startsWith("HTTP/1.")) {
                    writeResponse(
                        client,
                        400,
                        "Bad Request",
                        "text/plain; charset=utf-8",
                        "Malformed HTTP request".toByteArray(StandardCharsets.UTF_8),
                    )
                    return
                }

                val headers = lines.drop(1)
                    .filter { it.isNotBlank() }
                    .mapNotNull { line ->
                        val separator = line.indexOf(':')
                        if (separator <= 0) null
                        else line.substring(0, separator).trim().lowercase() to
                            line.substring(separator + 1).trim()
                    }
                    .toMap()

                if (!isAuthorized(headers["authorization"])) {
                    val isApiRequest = requestParts[1].startsWith("/api/v1")
                    val body = if (isApiRequest) {
                        """{"success":false,"message":"Authentication required.","data":null}"""
                    } else {
                        "Authentication required"
                    }
                    writeResponse(
                        client,
                        401,
                        "Unauthorized",
                        if (isApiRequest) "application/json; charset=utf-8" else "text/plain; charset=utf-8",
                        body.toByteArray(StandardCharsets.UTF_8),
                        mapOf(
                            "WWW-Authenticate" to "Basic realm=\"DroidFile Server\", charset=\"UTF-8\"",
                        ),
                    )
                    return
                }

                val method = requestParts[0]
                val target = requestParts[1]
                val path = target.substringBefore('?')
                when {
                    path == "/health" && method == "GET" -> writeResponse(
                        client,
                        200,
                        "OK",
                        "application/json; charset=utf-8",
                        """{"status":"ok","service":"DroidFile Server"}"""
                            .toByteArray(StandardCharsets.UTF_8),
                    )
                    path == "/api/v1" || path.startsWith("/api/v1/") -> FileApi(context).handle(
                        method = method,
                        target = target,
                        headers = headers,
                        input = client.getInputStream(),
                        socket = client,
                        sendResponse = ::writeResponse,
                        sendStreamResponse = ::writeStreamResponse,
                    )
                    method != "GET" -> writeResponse(
                        client,
                        405,
                        "Method Not Allowed",
                        "text/plain; charset=utf-8",
                        "Only GET is supported".toByteArray(StandardCharsets.UTF_8),
                        mapOf("Allow" to "GET"),
                    )
                    else -> serveWebAsset(client, path)
                }
            } catch (error: IOException) {
                Log.w(TAG, "HTTP client connection ended with an I/O error", error)
            }
        }
    }

    @Throws(IOException::class)
    private fun readHeaders(socket: Socket): String? {
        val input = socket.getInputStream()
        val output = ByteArrayOutputStream()
        var terminatorProgress = 0

        while (output.size() < MAX_HEADER_BYTES) {
            val value = input.read()
            if (value == -1) return if (output.size() == 0) null else throw IOException(
                "Incomplete HTTP request headers",
            )
            output.write(value)
            terminatorProgress = when (value.toChar()) {
                '\r' -> if (terminatorProgress == 2) 3 else 1
                '\n' -> when (terminatorProgress) {
                    1 -> 2
                    3 -> 4
                    else -> 0
                }
                else -> 0
            }
            if (terminatorProgress == 4) {
                return output.toByteArray().toString(StandardCharsets.ISO_8859_1)
            }
        }
        throw IOException("HTTP request headers exceed the size limit")
    }

    private fun isAuthorized(header: String?): Boolean {
        val parts = header?.trim()?.split(' ', limit = 2) ?: return false
        if (parts.size != 2 || !parts[0].equals("Basic", ignoreCase = true)) return false

        val supplied = try {
            Base64.decode(parts[1], Base64.DEFAULT)
        } catch (_: IllegalArgumentException) {
            return false
        }
        val expected = "$USERNAME:$PASSWORD".toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(expected, supplied)
    }

    private fun writeResponse(
        socket: Socket,
        status: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val output = BufferedOutputStream(socket.getOutputStream())
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n")
            if (extraHeaders.keys.none { it.equals("Cache-Control", ignoreCase = true) }) {
                append("Cache-Control: no-store\r\n")
            }
            append("X-Content-Type-Options: nosniff\r\n")
            extraHeaders.forEach { (name, value) -> append("$name: $value\r\n") }
            append("\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.ISO_8859_1))
        output.write(body)
        output.flush()
    }

    private fun writeStreamResponse(
        socket: Socket,
        status: Int,
        reason: String,
        contentType: String,
        contentLength: Long?,
        extraHeaders: Map<String, String> = emptyMap(),
        body: (OutputStream) -> Unit,
    ) {
        val output = BufferedOutputStream(socket.getOutputStream())
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType\r\n")
            if (contentLength == null) {
                append("Transfer-Encoding: chunked\r\n")
            } else {
                append("Content-Length: $contentLength\r\n")
            }
            append("Connection: close\r\n")
            if (extraHeaders.keys.none { it.equals("Cache-Control", ignoreCase = true) }) {
                append("Cache-Control: no-store\r\n")
            }
            append("X-Content-Type-Options: nosniff\r\n")
            extraHeaders.forEach { (name, value) -> append("$name: $value\r\n") }
            append("\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.ISO_8859_1))
        val responseBody = if (contentLength == null) ChunkedOutputStream(output) else output
        try {
            body(responseBody)
            if (responseBody is ChunkedOutputStream) responseBody.finish()
            output.flush()
        } catch (error: IOException) {
            Log.w(TAG, "Streaming HTTP response ended with an I/O error", error)
        }
    }

    private fun serveWebAsset(socket: Socket, path: String) {
        if (path.contains('\\') || path.split('/').any { it == ".." }) {
            writeResponse(
                socket,
                400,
                "Bad Request",
                "text/plain; charset=utf-8",
                "Invalid asset path".toByteArray(StandardCharsets.UTF_8),
            )
            return
        }

        val assetPath = if (path == "/" || !path.startsWith("/assets/")) {
            "web/index.html"
        } else {
            "web$path"
        }
        val content = try {
            context.assets.open(assetPath).use { it.readBytes() }
        } catch (_: IOException) {
            if (assetPath != "web/index.html") {
                writeResponse(
                    socket,
                    404,
                    "Not Found",
                    "text/plain; charset=utf-8",
                    "Asset not found".toByteArray(StandardCharsets.UTF_8),
                )
                return
            }
            HOME_PAGE.toByteArray(StandardCharsets.UTF_8)
        }
        val contentType = when (assetPath.substringAfterLast('.', "").lowercase()) {
            "html" -> "text/html; charset=utf-8"
            "js" -> "text/javascript; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "ico" -> "image/x-icon"
            "json" -> "application/json; charset=utf-8"
            else -> "application/octet-stream"
        }
        writeResponse(socket, 200, "OK", contentType, content)
    }

    private class ChunkedOutputStream(private val output: OutputStream) : OutputStream() {
        private var finished = false

        override fun write(value: Int) {
            write(byteArrayOf(value.toByte()), 0, 1)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (length == 0) return
            output.write(length.toString(16).toByteArray(StandardCharsets.US_ASCII))
            output.write(CRLF)
            output.write(buffer, offset, length)
            output.write(CRLF)
        }

        override fun flush() = output.flush()

        fun finish() {
            if (finished) return
            output.write(END_CHUNK)
            finished = true
        }

        private companion object {
            val CRLF = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte())
            val END_CHUNK = "0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)
        }
    }

    internal companion object {
        const val TAG = "CalculatorServer"
        const val MAX_HEADER_BYTES = 16 * 1024
        const val CLIENT_TIMEOUT_MILLIS = 5_000
        const val USERNAME = "local-server@404"
        const val PASSWORD = "local@#$500"
        const val HOME_PAGE = """
            <!doctype html>
            <html lang="en">
              <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <meta name="theme-color" content="#f5f8f6">
                <title>DroidFile Server</title>
                <style>
                  :root { color-scheme: light; font-family: system-ui, sans-serif; color: #172321; background: #f5f8f6; }
                  body { min-height: 100vh; margin: 0; display: grid; place-items: center; padding: 24px; box-sizing: border-box; }
                  main { width: min(100%, 560px); padding: 40px 32px; box-sizing: border-box; text-align: center; background: #fff; border: 1px solid #e1e9e5; border-radius: 20px; box-shadow: 0 16px 48px #12382b12; }
                  .mark { margin: 0 auto 20px; width: 56px; height: 56px; display: grid; place-items: center; border-radius: 16px; background: #e4f2ee; color: #176b5b; font-size: 30px; }
                  h1 { margin: 0; font-size: clamp(1.6rem, 6vw, 2.2rem); }
                  p { margin: 12px 0 0; color: #5b6865; line-height: 1.6; }
                  .badge { display: inline-flex; align-items: center; gap: 8px; margin-top: 24px; padding: 9px 14px; border-radius: 999px; background: #e8f5ed; color: #21663d; font-size: .9rem; }
                  .dot { width: 8px; height: 8px; border-radius: 50%; background: #29954b; }
                </style>
              </head>
              <body>
                <main>
                  <div class="mark" aria-hidden="true">▰</div>
                  <h1>Calculator Server is Running</h1>
                  <p>The local server is reachable. Choose a shared folder in the Android app to browse files.</p>
                  <div class="badge"><span class="dot"></span>Connected</div>
                </main>
              </body>
            </html>
        """
    }
}
