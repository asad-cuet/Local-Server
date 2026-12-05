package com.example.droidfileserver

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.text.Collator
import java.util.ArrayDeque
import java.util.Locale

internal class StorageAccessException(
    val statusCode: Int,
    override val message: String,
) : Exception(message)

internal data class FileRecord(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long?,
    val mimeType: String,
    val lastModified: Long?,
    val uri: Uri,
    val documentId: String,
    val flags: Int,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("path", path)
        .put("type", if (isDirectory) "directory" else "file")
        .put("isDirectory", isDirectory)
        .put("size", size ?: JSONObject.NULL)
        .put("mimeType", mimeType)
        .put("lastModified", lastModified ?: JSONObject.NULL)
}

internal data class FilePage(
    val items: List<FileRecord>,
    val total: Int,
    val offset: Int,
    val limit: Int,
)

internal data class SearchPage(
    val items: List<FileRecord>,
    val total: Int,
    val offset: Int,
    val limit: Int,
    val truncated: Boolean,
)

internal enum class FileSortOrder {
    NEWEST,
    OLDEST,
    NAME_ASC,
    NAME_DESC,
    LARGEST,
    SMALLEST;

    fun comparator(): Comparator<FileRecord> {
        val collator = Collator.getInstance(Locale.ROOT).apply {
            strength = Collator.PRIMARY
        }
        return Comparator { first, second ->
            if (first.isDirectory != second.isDirectory) {
                return@Comparator if (first.isDirectory) -1 else 1
            }

            val comparison = when (this) {
                NEWEST -> compareNullable(first.lastModified, second.lastModified, descending = true)
                OLDEST -> compareNullable(first.lastModified, second.lastModified, descending = false)
                NAME_ASC -> compareNames(first.name, second.name, collator)
                NAME_DESC -> compareNames(second.name, first.name, collator)
                LARGEST -> compareNullable(first.size, second.size, descending = true)
                SMALLEST -> compareNullable(first.size, second.size, descending = false)
            }
            if (comparison != 0) comparison else compareNames(first.name, second.name, collator)
        }
    }

    companion object {
        fun fromQuery(value: String?): FileSortOrder = when (value) {
            null, "newest" -> NEWEST
            "oldest" -> OLDEST
            "name-asc" -> NAME_ASC
            "name-desc" -> NAME_DESC
            "largest" -> LARGEST
            "smallest" -> SMALLEST
            else -> throw StorageAccessException(400, "The sort order is invalid.")
        }

        private fun compareNullable(first: Long?, second: Long?, descending: Boolean): Int {
            if (first == null) return if (second == null) 0 else 1
            if (second == null) return -1
            return if (descending) second.compareTo(first) else first.compareTo(second)
        }

        private fun compareNames(first: String, second: String, collator: Collator): Int {
            val comparison = collator.compare(first, second)
            return if (comparison != 0) comparison else first.compareTo(second)
        }
    }
}

internal object StorageTreeGrant {
    private const val PREFERENCES = "droidfile_storage"
    private const val TREE_URI = "tree_uri"

    fun get(context: Context): Uri? = context.getSharedPreferences(
        PREFERENCES,
        Context.MODE_PRIVATE,
    ).getString(TREE_URI, null)?.let(Uri::parse)

    fun save(context: Context, treeUri: Uri, resultFlags: Int) {
        val accessFlags = resultFlags and
            (IntentFlags.READ or IntentFlags.WRITE)
        if (accessFlags and IntentFlags.READ == 0) {
            throw StorageAccessException(403, "The selected folder did not grant read access.")
        }
        context.contentResolver.takePersistableUriPermission(treeUri, accessFlags)
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putString(TREE_URI, treeUri.toString())
            .apply()
    }

    private object IntentFlags {
        const val READ = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
        const val WRITE = android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}

internal class StorageDocuments(context: Context) {
    private val appContext = context.applicationContext
    private val resolver: ContentResolver = appContext.contentResolver

    fun rootStatus(): JSONObject {
        val treeUri = StorageTreeGrant.get(appContext)
            ?: return JSONObject()
                .put("selected", false)
                .put("accessible", false)
                .put("writable", false)

        val permission = resolver.persistedUriPermissions.firstOrNull {
            it.uri == treeUri && it.isReadPermission
        }
        if (permission == null) {
            return JSONObject()
                .put("selected", true)
                .put("accessible", false)
                .put("writable", false)
        }

        val rootName = try {
            resolve("").name
        } catch (_: StorageAccessException) {
            "Selected folder"
        } catch (_: SecurityException) {
            "Selected folder"
        } catch (_: IOException) {
            "Selected folder"
        }
        return JSONObject()
            .put("selected", true)
            .put("accessible", true)
            .put("writable", permission.isWritePermission)
            .put("name", rootName)
    }

    fun list(
        path: String?,
        offset: Int,
        limit: Int,
        sortOrder: FileSortOrder,
    ): FilePage {
        validatePage(offset, limit)
        val parent = resolve(path)
        requireDirectory(parent)

        val entries = ArrayList<FileRecord>()
        forEachChild(parent) { entries.add(it) }
        entries.sortWith(sortOrder.comparator())
        return FilePage(entries.drop(offset).take(limit), entries.size, offset, limit)
    }

    fun info(path: String?): FileRecord = resolve(path)

    fun search(
        query: String,
        path: String?,
        offset: Int,
        limit: Int,
        sortOrder: FileSortOrder,
    ): SearchPage {
        validatePage(offset, limit)
        if (query.isBlank() || query.length > MAX_SEARCH_LENGTH) {
            throw StorageAccessException(400, "Search text must be between 1 and $MAX_SEARCH_LENGTH characters.")
        }
        val start = resolve(path)
        requireDirectory(start)

        val pending = ArrayDeque<FileRecord>()
        pending.add(start)
        val matches = ArrayList<FileRecord>()
        var visited = 0
        while (pending.isNotEmpty() && visited < MAX_SEARCH_NODES) {
            val directory = pending.removeFirst()
            forEachChild(directory) { child ->
                visited++
                if (child.name.contains(query, ignoreCase = true)) matches.add(child)
                if (child.isDirectory && visited < MAX_SEARCH_NODES) pending.addLast(child)
            }
        }
        matches.sortWith(sortOrder.comparator())
        return SearchPage(
            items = matches.drop(offset).take(limit),
            total = matches.size,
            offset = offset,
            limit = limit,
            truncated = pending.isNotEmpty() || visited >= MAX_SEARCH_NODES,
        )
    }

    fun createFolder(parentPath: String?, name: String): FileRecord {
        validateName(name)
        ensureWritable()
        val parent = resolve(parentPath)
        requireDirectory(parent)
        ensureNameAvailable(parent, name)
        val uri = DocumentsContract.createDocument(
            resolver,
            parent.uri,
            Document.MIME_TYPE_DIR,
            name,
        ) ?: throw StorageAccessException(500, "The storage provider could not create the folder.")
        return readRecord(uri, joinPath(parent.path, name))
    }

    fun createFile(parentPath: String?, name: String, mimeType: String): FileRecord {
        validateName(name)
        ensureWritable()
        val parent = resolve(parentPath)
        requireDirectory(parent)
        ensureNameAvailable(parent, name)
        val safeMimeType = mimeType.takeIf { it.isNotBlank() && it.length <= 128 }
            ?: "application/octet-stream"
        val uri = DocumentsContract.createDocument(
            resolver,
            parent.uri,
            safeMimeType,
            name,
        ) ?: throw StorageAccessException(500, "The storage provider could not create the file.")
        return readRecord(uri, joinPath(parent.path, name))
    }

    fun rename(path: String, newName: String): FileRecord {
        validateName(newName)
        ensureWritable()
        val source = resolve(path)
        if (source.path.isEmpty()) throw StorageAccessException(400, "The selected storage root cannot be renamed.")
        val parent = resolve(parentPath(source.path))
        ensureNameAvailable(parent, newName, excludingDocumentId = source.documentId)
        val renamedUri = DocumentsContract.renameDocument(resolver, source.uri, newName)
            ?: throw StorageAccessException(500, "The storage provider could not rename this item.")
        return readRecord(renamedUri, joinPath(parent.path, newName))
    }

    fun delete(path: String) {
        ensureWritable()
        val item = resolve(path)
        if (item.path.isEmpty()) throw StorageAccessException(400, "The selected storage root cannot be deleted.")
        if (!DocumentsContract.deleteDocument(resolver, item.uri)) {
            throw StorageAccessException(500, "The storage provider could not delete this item.")
        }
    }

    fun copy(sourcePath: String, destinationPath: String): FileRecord {
        ensureWritable()
        val source = resolve(sourcePath)
        if (source.path.isEmpty()) throw StorageAccessException(400, "The selected storage root cannot be copied.")
        val destination = resolve(destinationPath)
        requireDirectory(destination)
        if (source.isDirectory && destination.path.startsWith("${source.path}/")) {
            throw StorageAccessException(400, "A folder cannot be copied into itself or one of its children.")
        }
        ensureNameAvailable(destination, source.name)
        val budget = CopyBudget()
        return copyRecursively(source, destination, budget, 0)
    }

    fun move(sourcePath: String, destinationPath: String): FileRecord {
        ensureWritable()
        val source = resolve(sourcePath)
        if (source.path.isEmpty()) throw StorageAccessException(400, "The selected storage root cannot be moved.")
        val destination = resolve(destinationPath)
        requireDirectory(destination)
        if (source.isDirectory && destination.path.startsWith("${source.path}/")) {
            throw StorageAccessException(400, "A folder cannot be moved into itself or one of its children.")
        }
        if (parentPath(source.path) == destination.path) return source
        ensureNameAvailable(destination, source.name)

        val sourceParent = resolve(parentPath(source.path))
        val movedUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                DocumentsContract.moveDocument(
                    resolver,
                    source.uri,
                    sourceParent.uri,
                    destination.uri,
                )
            } catch (_: UnsupportedOperationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        } else {
            null
        }
        if (movedUri != null) return readRecord(movedUri, joinPath(destination.path, source.name))

        val copied = copy(sourcePath, destinationPath)
        try {
            if (!DocumentsContract.deleteDocument(resolver, source.uri)) {
                DocumentsContract.deleteDocument(resolver, copied.uri)
                throw StorageAccessException(
                    500,
                    "The storage provider could not remove the original after copying.",
                )
            }
        } catch (error: StorageAccessException) {
            throw error
        } catch (_: Exception) {
            DocumentsContract.deleteDocument(resolver, copied.uri)
            throw StorageAccessException(
                500,
                "The storage provider could not complete the move.",
            )
        }
        return copied
    }

    fun openRead(path: String?): Pair<FileRecord, java.io.InputStream> {
        val item = resolve(path)
        if (item.isDirectory) throw StorageAccessException(400, "Directories cannot be downloaded.")
        val stream = resolver.openInputStream(item.uri)
            ?: throw StorageAccessException(404, "The selected file is no longer available.")
        return item to stream
    }

    fun openWrite(parentPath: String?, name: String, mimeType: String): Pair<FileRecord, java.io.OutputStream> {
        val item = createFile(parentPath, name, mimeType)
        return try {
            val stream = resolver.openOutputStream(item.uri, "w")
                ?: throw StorageAccessException(500, "The storage provider could not open the new file.")
            item to stream
        } catch (error: Exception) {
            try {
                DocumentsContract.deleteDocument(resolver, item.uri)
            } catch (cleanupError: Exception) {
                Log.w(TAG, "Could not remove an incomplete upload", cleanupError)
            }
            throw error
        }
    }

    fun deleteIncomplete(uri: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (error: Exception) {
            Log.w(TAG, "Could not remove an incomplete file", error)
        }
    }

    private fun copyRecursively(
        source: FileRecord,
        destination: FileRecord,
        budget: CopyBudget,
        depth: Int,
    ): FileRecord {
        if (++budget.count > MAX_COPY_NODES || depth > MAX_DIRECTORY_DEPTH) {
            throw StorageAccessException(413, "The folder is too large to copy in one operation.")
        }
        val createdUri = DocumentsContract.createDocument(
            resolver,
            destination.uri,
            if (source.isDirectory) Document.MIME_TYPE_DIR else source.mimeType,
            source.name,
        ) ?: throw StorageAccessException(500, "The storage provider could not create the copy.")

        try {
            if (source.isDirectory) {
                val created = readRecord(createdUri, joinPath(destination.path, source.name))
                forEachChild(source) { child ->
                    copyRecursively(child, created, budget, depth + 1)
                }
            } else {
                resolver.openInputStream(source.uri).use { input ->
                    if (input == null) throw StorageAccessException(404, "The source file is no longer available.")
                    resolver.openOutputStream(createdUri, "w").use { output ->
                        if (output == null) {
                            throw StorageAccessException(500, "The storage provider could not write the copy.")
                        }
                        input.copyTo(output, BUFFER_SIZE)
                    }
                }
            }
        } catch (error: Exception) {
            try {
                DocumentsContract.deleteDocument(resolver, createdUri)
            } catch (cleanupError: Exception) {
                Log.w(TAG, "Could not remove an incomplete copy", cleanupError)
            }
            throw error
        }
        return readRecord(createdUri, joinPath(destination.path, source.name))
    }

    private fun ensureNameAvailable(
        parent: FileRecord,
        name: String,
        excludingDocumentId: String? = null,
    ) {
        if (findChild(parent, name)?.documentId?.let { it != excludingDocumentId } == true) {
            throw StorageAccessException(409, "An item with that name already exists.")
        }
    }

    private fun findChild(parent: FileRecord, name: String): FileRecord? {
        var result: FileRecord? = null
        forEachChild(parent) { child ->
            if (result == null && child.name == name) result = child
        }
        return result
    }

    private fun resolve(path: String?): FileRecord {
        val segments = parsePath(path)
        val (treeUri, rootId) = accessibleTree()
        var current = readRecord(
            DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId),
            "",
        )
        for (segment in segments) {
            requireDirectory(current)
            current = findChild(current, segment)
                ?: throw StorageAccessException(404, "The requested item was not found.")
        }
        return current
    }

    private fun forEachChild(parent: FileRecord, action: (FileRecord) -> Unit): Int {
        val (treeUri, _) = accessibleTree()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            parent.documentId,
        )
        val cursor = try {
            resolver.query(childrenUri, PROJECTION, null, null, null)
        } catch (_: SecurityException) {
            throw StorageAccessException(403, "Storage access permission is unavailable.")
        } ?: throw StorageAccessException(500, "The storage provider could not list this folder.")

        var total = 0
        cursor.use {
            val idColumn = it.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val nameColumn = it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            val mimeColumn = it.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
            val sizeColumn = it.getColumnIndex(Document.COLUMN_SIZE)
            val modifiedColumn = it.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
            val flagsColumn = it.getColumnIndex(Document.COLUMN_FLAGS)
            while (it.moveToNext()) {
                val name = it.getString(nameColumn) ?: continue
                val id = it.getString(idColumn) ?: continue
                val mime = it.getString(mimeColumn)
                val isDirectory = mime == Document.MIME_TYPE_DIR
                val childPath = joinPath(parent.path, name)
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                action(
                    FileRecord(
                        name = name,
                        path = childPath,
                        isDirectory = isDirectory,
                        size = if (isDirectory || sizeColumn < 0 || it.isNull(sizeColumn)) {
                            null
                        } else {
                            it.getLong(sizeColumn)
                        },
                        mimeType = resolvedMimeType(name, mime, isDirectory),
                        lastModified = if (modifiedColumn < 0 || it.isNull(modifiedColumn)) {
                            null
                        } else {
                            it.getLong(modifiedColumn)
                        },
                        uri = uri,
                        documentId = id,
                        flags = if (flagsColumn < 0 || it.isNull(flagsColumn)) 0 else it.getInt(flagsColumn),
                    ),
                )
                total++
            }
        }
        return total
    }

    private fun readRecord(uri: Uri, path: String): FileRecord {
        val cursor = try {
            resolver.query(uri, PROJECTION, null, null, null)
        } catch (_: SecurityException) {
            throw StorageAccessException(403, "Storage access permission is unavailable.")
        } ?: throw StorageAccessException(500, "The storage provider could not read item details.")

        cursor.use {
            if (!it.moveToFirst()) throw StorageAccessException(404, "The requested item was not found.")
            val id = it.getString(it.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID))
            val name = it.getString(it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME))
                ?: if (path.isEmpty()) "Shared storage" else path.substringAfterLast('/')
            val mimeColumn = it.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
            val mime = if (it.isNull(mimeColumn)) null else it.getString(mimeColumn)
            val isDirectory = mime == Document.MIME_TYPE_DIR
            val sizeColumn = it.getColumnIndex(Document.COLUMN_SIZE)
            val modifiedColumn = it.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
            val flagsColumn = it.getColumnIndex(Document.COLUMN_FLAGS)
            return FileRecord(
                name = name,
                path = path,
                isDirectory = isDirectory,
                size = if (isDirectory || sizeColumn < 0 || it.isNull(sizeColumn)) {
                    null
                } else {
                    it.getLong(sizeColumn)
                },
                mimeType = resolvedMimeType(name, mime, isDirectory),
                lastModified = if (modifiedColumn < 0 || it.isNull(modifiedColumn)) {
                    null
                } else {
                    it.getLong(modifiedColumn)
                },
                uri = uri,
                documentId = id,
                flags = if (flagsColumn < 0 || it.isNull(flagsColumn)) 0 else it.getInt(flagsColumn),
            )
        }
    }

    private fun accessibleTree(): Pair<Uri, String> {
        val treeUri = StorageTreeGrant.get(appContext)
            ?: throw StorageAccessException(409, "Choose a shared-storage folder in the Android app first.")
        val permission = resolver.persistedUriPermissions.firstOrNull {
            it.uri == treeUri && it.isReadPermission
        } ?: throw StorageAccessException(403, "Storage access permission was revoked. Choose the folder again.")
        if (!permission.isReadPermission) {
            throw StorageAccessException(403, "Storage access permission is unavailable.")
        }
        return treeUri to DocumentsContract.getTreeDocumentId(treeUri)
    }

    private fun ensureWritable() {
        val treeUri = StorageTreeGrant.get(appContext)
            ?: throw StorageAccessException(409, "Choose a shared-storage folder in the Android app first.")
        val permission = resolver.persistedUriPermissions.firstOrNull {
            it.uri == treeUri && it.isReadPermission
        } ?: throw StorageAccessException(403, "Storage access permission was revoked. Choose the folder again.")
        if (!permission.isWritePermission) {
            throw StorageAccessException(403, "The selected folder is read-only.")
        }
    }

    private fun validatePage(offset: Int, limit: Int) {
        if (offset < 0 || limit !in 1..MAX_PAGE_SIZE) {
            throw StorageAccessException(400, "Pagination must use a non-negative offset and a limit from 1 to $MAX_PAGE_SIZE.")
        }
    }

    private fun requireDirectory(record: FileRecord) {
        if (!record.isDirectory) throw StorageAccessException(400, "The requested item is not a folder.")
    }

    private fun parsePath(path: String?): List<String> {
        if (path.isNullOrEmpty()) return emptyList()
        if (path.startsWith('/') || path.contains('\\') || path.contains('\u0000')) {
            throw StorageAccessException(400, "The path must be relative to the selected storage folder.")
        }
        val segments = path.split('/')
        if (segments.size > MAX_PATH_DEPTH ||
            segments.any { it.isEmpty() || it == "." || it == ".." || it.length > MAX_NAME_LENGTH }
        ) {
            throw StorageAccessException(400, "The requested path is invalid.")
        }
        return segments
    }

    private fun validateName(name: String) {
        if (name.isBlank() || name.length > MAX_NAME_LENGTH || name == "." || name == ".." ||
            name.contains('/') || name.contains('\\') || name.any { it.isISOControl() }
        ) {
            throw StorageAccessException(400, "The filename is invalid.")
        }
    }

    private fun mimeTypeFor(name: String, isDirectory: Boolean): String {
        if (isDirectory) return Document.MIME_TYPE_DIR
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
    }

    private fun resolvedMimeType(
        name: String,
        providerMimeType: String?,
        isDirectory: Boolean,
    ): String {
        if (isDirectory) return Document.MIME_TYPE_DIR
        val inferred = mimeTypeFor(name, false)
        if (inferred.startsWith("image/")) return inferred
        return providerMimeType
            ?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: inferred
    }

    private fun joinPath(parent: String, name: String): String =
        if (parent.isEmpty()) name else "$parent/$name"

    private fun parentPath(path: String): String = path.substringBeforeLast('/', "")

    private data class CopyBudget(var count: Int = 0)

    private companion object {
        const val TAG = "DroidFileStorage"
        const val MAX_PAGE_SIZE = 200
        const val MAX_PATH_DEPTH = 64
        const val MAX_NAME_LENGTH = 255
        const val MAX_SEARCH_LENGTH = 256
        const val MAX_SEARCH_NODES = 20_000
        const val MAX_COPY_NODES = 10_000
        const val MAX_DIRECTORY_DEPTH = 64
        const val BUFFER_SIZE = 64 * 1024
        val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
        )
    }
}
