package com.example.droidfileserver

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal class FileApi(context: Context) {
    private val appContext = context.applicationContext
    private val storage = StorageDocuments(context)

    fun handle(
        method: String,
        target: String,
        headers: Map<String, String>,
        input: InputStream,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
        sendStreamResponse: (
            Socket,
            Int,
            String,
            String,
            Long?,
            Map<String, String>,
            (OutputStream) -> Unit,
        ) -> Unit,
    ) {
        val requestUri = Uri.parse(target)
        val path = requestUri.path ?: "/"

        try {
            when {
                path == "/api/v1/storage/status" && method == "GET" ->
                    sendJson(socket, 200, storage.rootStatus(), sendResponse)
                path == "/api/v1/camera/status" && method == "GET" ->
                    sendJson(socket, 200, cameraStatus(), sendResponse)
                path == "/api/v1/camera/session" && method == "POST" ->
                    startCameraSession(readJson(input, headers), socket, sendResponse)
                path == "/api/v1/camera/session" && method == "DELETE" ->
                    throw ApiRequestException(400, "A camera session ID is required.")
                path.matches(CAMERA_CANDIDATES_PATH) && method == "GET" ->
                    cameraCandidates(requestUri, path, socket, sendResponse)
                path.matches(CAMERA_CANDIDATES_PATH) && method == "POST" ->
                    addCameraCandidates(path, readJson(input, headers), socket, sendResponse)
                path.matches(CAMERA_SESSION_PATH) && method == "DELETE" ->
                    stopCameraSession(path, socket, sendResponse)
                path == "/api/v1/files/list" && method == "GET" ->
                    list(requestUri, socket, sendResponse)
                path == "/api/v1/files/info" && method == "GET" ->
                    sendJson(socket, 200, storage.info(requestUri.getQueryParameter("path")).toJson(), sendResponse)
                path == "/api/v1/files/search" && method == "GET" ->
                    search(requestUri, socket, sendResponse)
                path == "/api/v1/files/download" && method == "GET" ->
                    download(requestUri, headers, socket, sendResponse, sendStreamResponse)
                path == "/api/v1/files/preview" && method == "GET" ->
                    download(
                        requestUri,
                        headers,
                        socket,
                        sendResponse,
                        sendStreamResponse,
                        inline = true,
                    )
                path == "/api/v1/files/thumbnail" && method == "GET" ->
                    thumbnail(requestUri, headers, socket, sendResponse)
                path == "/api/v1/files/upload" && method == "POST" ->
                    upload(requestUri, headers, input, socket, sendResponse)
                path == "/api/v1/files/create-folder" && method == "POST" ->
                    createFolder(readJson(input, headers), socket, sendResponse)
                path == "/api/v1/files/rename" && method == "POST" ->
                    rename(readJson(input, headers), socket, sendResponse)
                path == "/api/v1/files/copy" && method == "POST" ->
                    copy(readJson(input, headers), socket, sendResponse)
                path == "/api/v1/files/move" && method == "POST" ->
                    move(readJson(input, headers), socket, sendResponse)
                path == "/api/v1/files/delete" && method == "DELETE" ->
                    delete(readJson(input, headers), socket, sendResponse)
                path.startsWith("/api/v1/") -> {
                    val allowed = when (path) {
                        "/api/v1/storage/status",
                        "/api/v1/camera/status",
                        "/api/v1/files/list",
                        "/api/v1/files/info",
                        "/api/v1/files/search",
                        "/api/v1/files/download",
                        "/api/v1/files/preview",
                        "/api/v1/files/thumbnail" -> "GET"
                        "/api/v1/files/delete" -> "DELETE"
                        "/api/v1/camera/session" -> "POST, DELETE"
                        else -> "POST"
                    }
                    sendError(
                        socket,
                        statusCode = if (path in ROUTES) 405 else 404,
                        message = if (path in ROUTES) "Method not allowed." else "API endpoint not found.",
                        sendResponse = sendResponse,
                        extraHeaders = if (path in ROUTES) mapOf("Allow" to allowed) else emptyMap(),
                    )
                }
                else -> sendError(socket, 404, "API endpoint not found.", sendResponse)
            }
        } catch (error: StorageAccessException) {
            sendError(socket, error.statusCode, error.message, sendResponse)
        } catch (error: CameraStreamException) {
            sendError(socket, error.statusCode, error.message, sendResponse)
        } catch (error: ApiRequestException) {
            sendError(socket, error.statusCode, error.message, sendResponse, error.extraHeaders)
        } catch (error: JSONException) {
            sendError(socket, 400, "The request body is not valid JSON.", sendResponse)
        } catch (error: SecurityException) {
            sendError(socket, 403, "Storage access is not available.", sendResponse)
        } catch (error: IOException) {
            Log.w(TAG, "File API operation failed", error)
            val statusCode = if (path == "/api/v1/files/upload" ||
                path == "/api/v1/files/copy" ||
                path == "/api/v1/files/move"
            ) 507 else 500
            val message = if (statusCode == 507) {
                "The storage operation could not finish. Check available space and folder permissions."
            } else {
                "The storage operation could not be completed."
            }
            sendError(socket, statusCode, message, sendResponse)
        } catch (error: RuntimeException) {
            Log.e(TAG, "Unexpected file API failure", error)
            sendError(socket, 500, "The storage operation could not be completed.", sendResponse)
        }
    }

    private fun cameraStatus(): JSONObject {
        val manager = CameraStreamRuntime.manager()
        if (manager != null) return JSONObject(manager.snapshot())
        return JSONObject()
            .put("available", false)
            .put("armed", false)
            .put("permissionGranted", false)
            .put("appVisible", false)
            .put("state", "unavailable")
            .put("message", "Open Live Camera in the Android app to enable camera streaming.")
            .put("sessionId", JSONObject.NULL)
            .put("facing", JSONObject.NULL)
            .put("quality", JSONObject.NULL)
    }

    private fun startCameraSession(
        request: JSONObject,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        val manager = CameraStreamRuntime.manager()
            ?: throw CameraStreamException(
                503,
                "Open Live Camera in the Android app and enable it before starting a stream.",
            )
        val offer = request.optString("sdp", "")
        val facing = request.optString("facing", "")
        val quality = request.optString("quality", "")
        sendJson(socket, 201, manager.createSession(offer, facing, quality), sendResponse)
    }

    private fun cameraCandidates(
        requestUri: Uri,
        path: String,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        val sessionId = cameraSessionId(path, CAMERA_CANDIDATES_PATH)
        val after = requestUri.getQueryParameter("after")?.toIntOrNull() ?: 0
        val manager = CameraStreamRuntime.manager()
            ?: throw CameraStreamException(404, "Camera session not found.")
        sendJson(socket, 200, manager.localCandidates(sessionId, after), sendResponse)
    }

    private fun addCameraCandidates(
        path: String,
        request: JSONObject,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        val sessionId = cameraSessionId(path, CAMERA_CANDIDATES_PATH)
        val candidates = request.optJSONArray("candidates")
            ?: throw ApiRequestException(400, "An ICE candidate list is required.")
        val manager = CameraStreamRuntime.manager()
            ?: throw CameraStreamException(404, "Camera session not found.")
        manager.addRemoteCandidates(sessionId, candidates)
        sendJson(
            socket,
            200,
            JSONObject().put("accepted", candidates.length()),
            sendResponse,
        )
    }

    private fun stopCameraSession(
        path: String,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        val sessionId = cameraSessionId(path, CAMERA_SESSION_PATH)
        val manager = CameraStreamRuntime.manager()
            ?: throw CameraStreamException(404, "Camera session not found.")
        manager.stopSession(sessionId)
        sendJson(socket, 200, JSONObject().put("stopped", true), sendResponse)
    }

    private fun cameraSessionId(path: String, pattern: Regex): String =
        pattern.matchEntire(path)?.groupValues?.getOrNull(1)
            ?: throw ApiRequestException(404, "Camera session not found.")

    private fun list(
        requestUri: Uri,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        val offset = queryInt(requestUri, "offset", DEFAULT_OFFSET)
        val limit = queryInt(requestUri, "limit", DEFAULT_LIMIT)
        val sortOrder = FileSortOrder.fromQuery(requestUri.getQueryParameter("sort"))
        val page = storage.list(
            requestUri.getQueryParameter("path"),
            offset,
            limit,
            sortOrder,
        )
        val items = JSONArray()
        page.items.forEach { items.put(it.toJson()) }
        val data = JSONObject()
            .put("path", requestUri.getQueryParameter("path") ?: "")
            .put("items", items)
            .put("offset", page.offset)
            .put("limit", page.limit)
            .put("total", page.total)
            .put("hasMore", page.offset + page.items.size < page.total)
        sendJson(socket, 200, data, sendResponse)
    }

    private fun search(
        requestUri: Uri,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        val query = requestUri.getQueryParameter("q")
            ?: throw ApiRequestException(400, "Search text is required.")
        val offset = queryInt(requestUri, "offset", DEFAULT_OFFSET)
        val limit = queryInt(requestUri, "limit", DEFAULT_LIMIT)
        val sortOrder = FileSortOrder.fromQuery(requestUri.getQueryParameter("sort"))
        val page = storage.search(
            query,
            requestUri.getQueryParameter("path"),
            offset,
            limit,
            sortOrder,
        )
        val items = JSONArray()
        page.items.forEach { items.put(it.toJson()) }
        val data = JSONObject()
            .put("query", query)
            .put("items", items)
            .put("offset", page.offset)
            .put("limit", page.limit)
            .put("total", page.total)
            .put("truncated", page.truncated)
        sendJson(socket, 200, data, sendResponse)
    }

    private fun download(
        requestUri: Uri,
        headers: Map<String, String>,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
        sendStreamResponse: (
            Socket,
            Int,
            String,
            String,
            Long?,
            Map<String, String>,
            (OutputStream) -> Unit,
        ) -> Unit,
        inline: Boolean = false,
    ) {
        val (record, input) = storage.openRead(requestUri.getQueryParameter("path"))
        input.use { stream ->
            val range = parseRange(headers["range"], record.size)
            val contentLength = if (range == null) record.size else range.length
            val responseHeaders = mutableMapOf(
                "Accept-Ranges" to "bytes",
                "Content-Disposition" to contentDisposition(record.name, inline),
            )
            if (range != null) {
                responseHeaders["Content-Range"] = "bytes ${range.start}-${range.end}/${record.size}"
            }
            val mimeType = record.mimeType.takeIf { MIME_TYPE.matches(it) }
                ?: "application/octet-stream"
            sendStreamResponse(
                socket,
                if (range == null) 200 else 206,
                if (range == null) "OK" else "Partial Content",
                mimeType,
                contentLength,
                responseHeaders,
            ) { output ->
                if (range == null) {
                    if (contentLength == null) stream.copyTo(output, BUFFER_SIZE)
                    else copyExactly(stream, output, contentLength)
                } else {
                    skipExactly(stream, range.start)
                    copyExactly(stream, output, range.length)
                }
            }
        }
    }

    private fun thumbnail(
        requestUri: Uri,
        headers: Map<String, String>,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        val size = queryInt(requestUri, "size", ThumbnailCache.DEFAULT_SIZE)
        if (size !in ThumbnailCache.MIN_SIZE..ThumbnailCache.MAX_SIZE) {
            throw ApiRequestException(
                400,
                "Thumbnail size must be from ${ThumbnailCache.MIN_SIZE} to ${ThumbnailCache.MAX_SIZE} pixels.",
            )
        }
        val record = storage.info(requestUri.getQueryParameter("path"))
        if (record.isDirectory || !record.mimeType.startsWith("image/", ignoreCase = true)) {
            throw StorageAccessException(415, "This file type cannot be previewed.")
        }
        val etag = if (ThumbnailCache.isCacheable(record)) {
            ThumbnailCache.etag(record, size)
        } else {
            null
        }
        val responseHeaders = mutableMapOf(
            "Cache-Control" to if (etag == null) "private, no-store" else "private, max-age=0, must-revalidate",
            "Vary" to "Authorization",
        )
        if (etag != null) responseHeaders["ETag"] = etag
        if (etag != null && matchesEtag(headers["if-none-match"], etag)) {
            sendResponse(
                socket,
                304,
                "Not Modified",
                "image/jpeg",
                ByteArray(0),
                responseHeaders,
            )
            return
        }

        val image = ThumbnailCache.get(appContext, record, size)
        sendResponse(socket, 200, "OK", "image/jpeg", image, responseHeaders)
    }

    private fun matchesEtag(header: String?, etag: String): Boolean =
        header?.split(',')?.any { value ->
            val candidate = value.trim()
            candidate == "*" || candidate == etag || candidate.removePrefix("W/") == etag
        } == true

    private fun upload(
        requestUri: Uri,
        headers: Map<String, String>,
        input: InputStream,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        if (headers["transfer-encoding"] != null) {
            throw ApiRequestException(501, "Chunked upload requests are not supported.")
        }
        val length = contentLength(headers)
        val name = requestUri.getQueryParameter("name")
            ?: throw ApiRequestException(400, "The uploaded filename is required.")
        val parentPath = requestUri.getQueryParameter("path")
        val mimeType = headers["content-type"]?.substringBefore(';') ?: "application/octet-stream"
        val (record, output) = storage.openWrite(parentPath, name, mimeType)
        try {
            output.use { copyExactly(input, it, length) }
        } catch (error: Exception) {
            storage.deleteIncomplete(record.uri)
            throw error
        }
        sendJson(socket, 201, record.toJson(), sendResponse)
    }

    private fun createFolder(
        request: JSONObject,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        val record = storage.createFolder(request.optString("path", ""), requiredString(request, "name"))
        sendJson(socket, 201, record.toJson(), sendResponse)
    }

    private fun rename(
        request: JSONObject,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        val record = storage.rename(requiredString(request, "path"), requiredString(request, "name"))
        sendJson(socket, 200, record.toJson(), sendResponse)
    }

    private fun copy(
        request: JSONObject,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        val record = storage.copy(
            requiredString(request, "source"),
            requiredString(request, "destination"),
        )
        sendJson(socket, 201, record.toJson(), sendResponse)
    }

    private fun move(
        request: JSONObject,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        val record = storage.move(
            requiredString(request, "source"),
            requiredString(request, "destination"),
        )
        sendJson(socket, 200, record.toJson(), sendResponse)
    }

    private fun delete(
        request: JSONObject,
        socket: Socket,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        storage.delete(requiredString(request, "path"))
        sendJson(socket, 200, JSONObject().put("deleted", true), sendResponse)
    }

    private fun readJson(input: InputStream, headers: Map<String, String>): JSONObject {
        val length = contentLength(headers)
        if (length > MAX_JSON_BODY_BYTES) {
            throw ApiRequestException(413, "The request body is too large.")
        }
        val bytes = ByteArray(length.toInt())
        var offset = 0
        while (offset < bytes.size) {
            val count = input.read(bytes, offset, bytes.size - offset)
            if (count < 0) throw ApiRequestException(400, "The request body ended unexpectedly.")
            offset += count
        }
        return try {
            JSONObject(bytes.toString(StandardCharsets.UTF_8))
        } catch (_: JSONException) {
            throw ApiRequestException(400, "The request body is not valid JSON.")
        }
    }

    private fun contentLength(headers: Map<String, String>): Long {
        val value = headers["content-length"]
            ?: throw ApiRequestException(411, "Content-Length is required.")
        return value.toLongOrNull()?.takeIf { it >= 0 }
            ?: throw ApiRequestException(400, "Content-Length is invalid.")
    }

    private fun requiredString(request: JSONObject, field: String): String {
        val value = request.optString(field, "")
        if (value.isBlank()) throw ApiRequestException(400, "The '$field' field is required.")
        return value
    }

    private fun queryInt(requestUri: Uri, name: String, default: Int): Int {
        val value = requestUri.getQueryParameter(name) ?: return default
        return value.toIntOrNull()
            ?: throw ApiRequestException(400, "The '$name' query parameter must be an integer.")
    }

    private fun parseRange(header: String?, size: Long?): ByteRange? {
        if (header == null) return null
        if (size == null || size == 0L || !header.startsWith("bytes=")) {
            throw ApiRequestException(
                416,
                "The requested byte range is not satisfiable.",
                size?.let { mapOf("Content-Range" to "bytes */$it") } ?: emptyMap(),
            )
        }
        val range = header.removePrefix("bytes=")
        if (range.contains(',')) {
            throw ApiRequestException(
                416,
                "Only one byte range is supported.",
                mapOf("Content-Range" to "bytes */$size"),
            )
        }
        val parts = range.split('-', limit = 2)
        if (parts.size != 2) {
            throw ApiRequestException(
                416,
                "The requested byte range is invalid.",
                mapOf("Content-Range" to "bytes */$size"),
            )
        }
        val start: Long
        val end: Long
        if (parts[0].isEmpty()) {
            val suffixLength = parts[1].toLongOrNull()
                ?.takeIf { it > 0 }
                ?: throw ApiRequestException(
                    416,
                    "The requested byte range is invalid.",
                    mapOf("Content-Range" to "bytes */$size"),
                )
            start = (size - suffixLength).coerceAtLeast(0)
            end = size - 1
        } else {
            start = parts[0].toLongOrNull()
                ?: throw ApiRequestException(
                    416,
                    "The requested byte range is invalid.",
                    mapOf("Content-Range" to "bytes */$size"),
                )
            end = parts[1].takeIf { it.isNotEmpty() }?.toLongOrNull() ?: (size - 1)
            if (start >= size || start > end) {
                throw ApiRequestException(
                    416,
                    "The requested byte range is not satisfiable.",
                    mapOf("Content-Range" to "bytes */$size"),
                )
            }
        }
        return ByteRange(start, end.coerceAtMost(size - 1))
    }

    private fun copyExactly(input: InputStream, output: OutputStream, length: Long) {
        val buffer = ByteArray(BUFFER_SIZE)
        var remaining = length
        while (remaining > 0) {
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count < 0) throw IOException("Request or storage stream ended unexpectedly")
            output.write(buffer, 0, count)
            remaining -= count
        }
    }

    private fun skipExactly(input: InputStream, length: Long) {
        var remaining = length
        val buffer = ByteArray(BUFFER_SIZE)
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (count < 0) throw IOException("The storage stream ended unexpectedly")
                remaining -= count
            }
        }
    }

    private fun contentDisposition(name: String, inline: Boolean = false): String {
        val encoded = URLEncoder.encode(name, StandardCharsets.UTF_8.name()).replace("+", "%20")
        val disposition = if (inline) "inline" else "attachment"
        return "$disposition; filename*=UTF-8''$encoded"
    }

    private fun sendJson(
        socket: Socket,
        statusCode: Int,
        data: JSONObject,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
    ) {
        val body = JSONObject()
            .put("success", true)
            .put("message", JSONObject.NULL)
            .put("data", data)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
        sendResponse(
            socket,
            statusCode,
            reason(statusCode),
            "application/json; charset=utf-8",
            body,
            emptyMap(),
        )
    }

    private fun sendError(
        socket: Socket,
        statusCode: Int,
        message: String,
        sendResponse: (
            Socket,
            Int,
            String,
            String,
            ByteArray,
            Map<String, String>,
        ) -> Unit,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val body = JSONObject()
            .put("success", false)
            .put("message", message)
            .put("data", JSONObject.NULL)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
        sendResponse(
            socket,
            statusCode,
            reason(statusCode),
            "application/json; charset=utf-8",
            body,
            extraHeaders,
        )
    }

    private fun reason(statusCode: Int): String = when (statusCode) {
        200 -> "OK"
        201 -> "Created"
        304 -> "Not Modified"
        206 -> "Partial Content"
        400 -> "Bad Request"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        409 -> "Conflict"
        411 -> "Length Required"
        413 -> "Payload Too Large"
        415 -> "Unsupported Media Type"
        416 -> "Range Not Satisfiable"
        503 -> "Service Unavailable"
        501 -> "Not Implemented"
        507 -> "Insufficient Storage"
        else -> "Internal Server Error"
    }

    private data class ByteRange(val start: Long, val end: Long) {
        val length: Long get() = end - start + 1
    }

    private class ApiRequestException(
        val statusCode: Int,
        override val message: String,
        val extraHeaders: Map<String, String> = emptyMap(),
    ) : Exception(message)

    private companion object {
        const val TAG = "DroidFileApi"
        const val DEFAULT_OFFSET = 0
        const val DEFAULT_LIMIT = 100
        const val MAX_JSON_BODY_BYTES = 1024 * 1024
        const val BUFFER_SIZE = 64 * 1024
        val CAMERA_CANDIDATES_PATH = Regex("/api/v1/camera/session/([A-Za-z0-9-]+)/candidates")
        val CAMERA_SESSION_PATH = Regex("/api/v1/camera/session/([A-Za-z0-9-]+)")
        val MIME_TYPE = Regex("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+")
        val ROUTES = setOf(
            "/api/v1/camera/status",
            "/api/v1/camera/session",
            "/api/v1/storage/status",
            "/api/v1/files/list",
            "/api/v1/files/info",
            "/api/v1/files/search",
            "/api/v1/files/download",
            "/api/v1/files/preview",
            "/api/v1/files/thumbnail",
            "/api/v1/files/upload",
            "/api/v1/files/create-folder",
            "/api/v1/files/rename",
            "/api/v1/files/copy",
            "/api/v1/files/move",
            "/api/v1/files/delete",
        )
    }
}
