package com.example.droidfileserver

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal object ThumbnailCache {
    const val DEFAULT_SIZE = 256
    const val MIN_SIZE = 64
    const val MAX_SIZE = 512

    private const val MEMORY_LIMIT_BYTES = 4 * 1024 * 1024
    private const val DISK_LIMIT_BYTES = 24 * 1024 * 1024
    private const val MAX_CACHE_ENTRY_BYTES = 2 * 1024 * 1024
    private const val CACHE_DIRECTORY = "image-thumbnails-v1"
    private val cacheLock = Any()
    private val memoryCache = object : LruCache<String, ByteArray>(MEMORY_LIMIT_BYTES) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }

    fun isCacheable(record: FileRecord): Boolean =
        record.size != null && record.lastModified != null

    fun etag(record: FileRecord, size: Int): String =
        "\"${cacheKey(record, size)}\""

    @Throws(IOException::class, StorageAccessException::class)
    fun get(context: Context, record: FileRecord, size: Int): ByteArray {
        if (record.isDirectory) {
            throw StorageAccessException(400, "Folders do not have image previews.")
        }
        if (!record.mimeType.startsWith("image/", ignoreCase = true)) {
            throw StorageAccessException(415, "This file type cannot be previewed.")
        }

        val cacheable = isCacheable(record)
        val key = cacheKey(record, size)
        synchronized(cacheLock) {
            if (cacheable) {
                memoryCache.get(key)?.let { return it }
                readDiskCache(context, key)?.let {
                    memoryCache.put(key, it)
                    return it
                }
            }

            val image = try {
                decodeAndEncode(context, record.uri, size)
            } catch (error: SecurityException) {
                throw error
            } catch (error: IOException) {
                throw StorageAccessException(415, "This image cannot be previewed on this Android version.")
            }
            if (cacheable && image.size <= MAX_CACHE_ENTRY_BYTES) {
                memoryCache.put(key, image)
                writeDiskCache(context, key, image)
            }
            return image
        }
    }

    private fun cacheKey(record: FileRecord, size: Int): String {
        val source = listOf(
            record.uri.toString(),
            record.documentId,
            record.size?.toString() ?: "unknown-size",
            record.lastModified?.toString() ?: "unknown-modified",
            size.toString(),
        ).joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(source.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun readDiskCache(context: Context, key: String): ByteArray? {
        val file = cacheFile(context, key)
        if (!file.isFile || file.length() !in 1..MAX_CACHE_ENTRY_BYTES.toLong()) return null
        return try {
            file.readBytes().also { file.setLastModified(System.currentTimeMillis()) }
        } catch (_: IOException) {
            null
        }
    }

    private fun writeDiskCache(context: Context, key: String, bytes: ByteArray) {
        val directory = File(context.cacheDir, CACHE_DIRECTORY)
        if (!directory.exists() && !directory.mkdirs()) return
        val destination = File(directory, "$key.jpg")
        val temporary = File(directory, "$key.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            if (!temporary.renameTo(destination)) temporary.delete()
            evictDiskCache(directory)
        } catch (_: IOException) {
            temporary.delete()
        }
    }

    private fun evictDiskCache(directory: File) {
        val files = directory.listFiles()
            ?.filter { it.isFile && it.extension == "jpg" }
            ?.sortedBy { it.lastModified() }
            ?: return
        var totalBytes = files.sumOf { it.length() }
        for (file in files) {
            if (totalBytes <= DISK_LIMIT_BYTES) break
            val fileSize = file.length()
            if (file.delete()) totalBytes -= fileSize
        }
    }

    private fun cacheFile(context: Context, key: String): File =
        File(File(context.cacheDir, CACHE_DIRECTORY), "$key.jpg")

    @Throws(IOException::class)
    private fun decodeAndEncode(context: Context, uri: Uri, targetSize: Int): ByteArray {
        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            decodeWithImageDecoder(context, uri, targetSize)
        } else {
            decodeWithBitmapFactory(context, uri, targetSize)
        }

        try {
            val output = ByteArrayOutputStream()
            val background = Bitmap.createBitmap(
                bitmap.width,
                bitmap.height,
                Bitmap.Config.ARGB_8888,
            )
            try {
                Canvas(background).apply {
                    drawColor(Color.WHITE)
                    drawBitmap(bitmap, 0f, 0f, null)
                }
                if (!background.compress(Bitmap.CompressFormat.JPEG, 82, output)) {
                    throw IOException("The thumbnail could not be encoded.")
                }
            } finally {
                background.recycle()
            }
            return output.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    @Throws(IOException::class)
    private fun decodeWithImageDecoder(context: Context, uri: Uri, targetSize: Int): Bitmap {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val sourceWidth = info.size.width
            val sourceHeight = info.size.height
            if (sourceWidth <= 0 || sourceHeight <= 0) {
                throw IOException("The image has invalid dimensions.")
            }
            val scale = min(1.0, targetSize.toDouble() / max(sourceWidth, sourceHeight))
            decoder.setTargetSize(
                max(1, (sourceWidth * scale).roundToInt()),
                max(1, (sourceHeight * scale).roundToInt()),
            )
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    @Throws(IOException::class)
    @Suppress("DEPRECATION")
    private fun decodeWithBitmapFactory(context: Context, uri: Uri, targetSize: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri).use { input ->
            if (input == null) throw IOException("The image is no longer available.")
            BitmapFactory.decodeStream(input, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("The image format is not supported.")
        }

        var sampleSize = 1
        val largestDimension = max(bounds.outWidth, bounds.outHeight)
        while (largestDimension / sampleSize > targetSize * 2) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = context.contentResolver.openInputStream(uri).use { input ->
            if (input == null) throw IOException("The image is no longer available.")
            BitmapFactory.decodeStream(input, null, options)
        } ?: throw IOException("The image format is not supported.")

        val scale = min(1.0, targetSize.toDouble() / max(decoded.width, decoded.height))
        if (scale >= 1.0) return decoded
        val resized = Bitmap.createScaledBitmap(
            decoded,
            max(1, (decoded.width * scale).roundToInt()),
            max(1, (decoded.height * scale).roundToInt()),
            true,
        )
        if (resized !== decoded) decoded.recycle()
        return resized
    }
}
