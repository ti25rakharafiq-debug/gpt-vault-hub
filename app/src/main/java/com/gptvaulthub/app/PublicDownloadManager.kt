package com.gptvaulthub.app

import android.Manifest
import android.app.DownloadManager
import android.content.ClipData
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object PublicDownloadManager {

    private const val DEDUP_WINDOW_MS = 15_000L
    private const val MAX_HTTP_BYTES = 100L * 1024L * 1024L
    private const val MAX_REDIRECTS = 5

    private val recentHashes = ConcurrentHashMap<String, Long>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private val knownTextExtensions = setOf(
        "txt", "md", "csv", "json", "html", "htm", "xml", "yml", "yaml", "sql", "sh",
        "py", "kt", "kts", "js", "ts", "jsx", "tsx", "java", "c", "cpp", "h", "cs", "go",
        "rs", "php", "rb", "swift", "css", "gradle", "toml", "ini", "log", "svg"
    )

    private val zipBasedExtensions = setOf("apk", "aab", "jar", "aar", "epub", "odt", "ods", "odp")

    private data class Stored(val name: String, val path: String, val contentUri: String, val size: Long)

    private class CountingOutputStream(target: OutputStream) : FilterOutputStream(target) {
        var count = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }
    }

    // ---------------------------------------------------------------- Simpan

    fun saveVerifiedBytes(
        context: Context,
        db: AccountDbHelper,
        bytes: ByteArray,
        rawFileName: String,
        rawMimeType: String,
        accountLabel: String,
        forceNoDedup: Boolean = false,
        onSaved: ((VaultDownload) -> Unit)? = null
    ): VaultDownload? {
        val app = context.applicationContext
        if (bytes.isEmpty()) {
            toast(app, "File kosong, tidak disimpan.")
            return null
        }
        if (!hasWritePermission(app)) {
            toast(app, "Izin penyimpanan diperlukan untuk menyimpan ke Download.")
            return null
        }
        val hash = sha256Hex(bytes)
        if (!forceNoDedup) {
            val now = System.currentTimeMillis()
            val previous = recentHashes.put(hash, now)
            if (previous != null && now - previous < DEDUP_WINDOW_MS) return null
        }
        val meta = resolveRealFileMeta(bytes, rawFileName, rawMimeType)
        val stored = try {
            writeToDownloads(app, meta.fileName, meta.mimeType) { it.write(bytes) }
        } catch (_: Exception) {
            recentHashes.remove(hash)
            toast(app, "Gagal menyimpan file ke Download.")
            return null
        }
        val saved = record(db, stored, meta.mimeType, accountLabel)
        toast(app, "Tersimpan (${meta.extension.uppercase(Locale.ROOT)}): ${stored.name}")
        if (onSaved != null) mainHandler.post { onSaved(saved) }
        return saved
    }

    fun saveTextFile(
        context: Context,
        db: AccountDbHelper,
        fileName: String,
        mimeType: String,
        content: String,
        accountLabel: String
    ): VaultDownload? =
        saveVerifiedBytes(context, db, content.toByteArray(Charsets.UTF_8), fileName, mimeType, accountLabel)

    fun saveBase64(
        context: Context,
        db: AccountDbHelper,
        rawFileName: String,
        rawMimeType: String,
        base64Data: String,
        accountLabel: String,
        onDone: ((VaultDownload?) -> Unit)? = null
    ) {
        val app = context.applicationContext
        executor.execute {
            var result: VaultDownload? = null
            try {
                var clean = base64Data.trim()
                if (clean.startsWith("data:")) clean = clean.substringAfter(',', "")
                if (clean.isNotEmpty()) {
                    val bytes = Base64.decode(clean, Base64.DEFAULT)
                    result = saveVerifiedBytes(app, db, bytes, rawFileName, rawMimeType, accountLabel)
                }
            } catch (_: Throwable) {
                toast(app, "Gagal menyimpan file.")
            }
            val finalResult = result
            if (onDone != null) mainHandler.post { onDone(finalResult) }
        }
    }

    fun downloadHttp(
        context: Context,
        db: AccountDbHelper,
        url: String,
        initialDisposition: String?,
        initialMimeType: String?,
        userAgent: String?,
        accountLabel: String,
        onDone: ((VaultDownload?) -> Unit)? = null
    ) {
        val app = context.applicationContext
        executor.execute {
            var result: VaultDownload? = null
            var connection: HttpURLConnection? = null
            try {
                var current = URL(url)
                var redirects = 0
                while (true) {
                    val conn = current.openConnection() as HttpURLConnection
                    connection = conn
                    conn.requestMethod = "GET"
                    // Redirect diikuti manual agar cookie tidak terkirim ke host lain.
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    val cookie = CookieManager.getInstance().getCookie(current.toString())
                    if (!cookie.isNullOrBlank()) conn.setRequestProperty("Cookie", cookie)
                    if (!userAgent.isNullOrBlank()) conn.setRequestProperty("User-Agent", userAgent)
                    val code = conn.responseCode
                    if (code in 300..399) {
                        val location = conn.getHeaderField("Location")
                            ?: throw IllegalStateException("Redirect tanpa tujuan")
                        redirects++
                        if (redirects > MAX_REDIRECTS) throw IllegalStateException("Terlalu banyak redirect")
                        current = URL(current, location)
                        conn.disconnect()
                        continue
                    }
                    if (code !in 200..299) throw IllegalStateException("HTTP $code")
                    break
                }
                val conn = connection ?: throw IllegalStateException("Koneksi gagal")
                val disposition = conn.getHeaderField("Content-Disposition") ?: initialDisposition
                val mime = conn.contentType?.substringBefore(';')?.trim().orEmpty()
                    .ifBlank { initialMimeType.orEmpty() }
                val name = fileNameFromDisposition(disposition)
                    ?: URLUtil.guessFileName(current.toString(), disposition, mime)
                val bytes = conn.inputStream.use { readLimited(it, MAX_HTTP_BYTES) }
                result = saveVerifiedBytes(app, db, bytes, name, mime, accountLabel)
            } catch (_: Throwable) {
                toast(app, "Unduhan gagal.")
            } finally {
                connection?.disconnect()
            }
            val finalResult = result
            if (onDone != null) mainHandler.post { onDone(finalResult) }
        }
    }

    fun bundleToZipInDownloads(
        context: Context,
        db: AccountDbHelper,
        items: List<VaultDownload>,
        zipName: String = "gpt_vault_bundle_${System.currentTimeMillis()}.zip"
    ): VaultDownload? {
        val app = context.applicationContext
        if (items.isEmpty()) {
            toast(app, "Tidak ada file terpilih.")
            return null
        }
        if (!hasWritePermission(app)) {
            toast(app, "Izin penyimpanan diperlukan untuk menyimpan ke Download.")
            return null
        }
        val safeName = sanitizeFileName(zipName).let {
            if (it.lowercase(Locale.ROOT).endsWith(".zip")) it else "$it.zip"
        }
        var added = 0
        val stored = try {
            writeToDownloads(app, safeName, "application/zip") { out ->
                val zip = ZipOutputStream(out)
                val usedNames = HashSet<String>()
                for (item in items) {
                    val input = openItemStream(app, item) ?: continue
                    input.use { source ->
                        zip.putNextEntry(ZipEntry(uniqueEntryName(item.fileName, usedNames)))
                        source.copyTo(zip)
                        zip.closeEntry()
                    }
                    added++
                }
                if (added == 0) throw IllegalStateException("Tidak ada file yang bisa dibaca")
                zip.finish()
            }
        } catch (_: Exception) {
            toast(app, "Gagal membuat ZIP.")
            return null
        }
        val saved = record(db, stored, "application/zip", "Bundle")
        val skipped = items.size - added
        val note = if (skipped > 0) " ($skipped file dilewati)" else ""
        toast(app, "ZIP tersimpan: ${stored.name}$note")
        return saved
    }

    private fun record(db: AccountDbHelper, stored: Stored, mime: String, accountLabel: String): VaultDownload {
        val id = runCatching {
            db.addDownload(stored.name, stored.path, mime, accountLabel, stored.size, stored.contentUri)
        }.getOrDefault(-1L)
        return VaultDownload(
            id, stored.name, stored.path, mime, accountLabel, stored.size,
            System.currentTimeMillis(), stored.contentUri
        )
    }

    private fun downloadsDir(): File =
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    @Synchronized
    private fun writeToDownloads(
        context: Context,
        desiredName: String,
        mimeType: String,
        writer: (OutputStream) -> Unit
    ): Stored {
        val name = uniqueName(context, desiredName)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            writeViaMediaStore(context, name, mimeType, writer)
        } else {
            writeLegacy(context, name, mimeType, writer)
        }
    }

    private fun writeViaMediaStore(
        context: Context,
        name: String,
        mimeType: String,
        writer: (OutputStream) -> Unit
    ): Stored {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw IllegalStateException("Butuh API 29")
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, storageMime(name, mimeType))
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore menolak file")
        try {
            val stream = resolver.openOutputStream(uri, "w")
                ?: throw IllegalStateException("Stream tidak tersedia")
            var size = 0L
            stream.use {
                val counting = CountingOutputStream(it)
                writer(counting)
                counting.flush()
                size = counting.count
            }
            val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(uri, publish, null, null) <= 0) {
                throw IllegalStateException("Gagal menerbitkan file")
            }
            // MediaStore boleh mengganti nama bila bentrok, jadi baca nama sebenarnya.
            val actual = queryDisplayName(context, uri) ?: name
            return Stored(actual, File(downloadsDir(), actual).absolutePath, uri.toString(), size)
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    private fun writeLegacy(
        context: Context,
        name: String,
        mimeType: String,
        writer: (OutputStream) -> Unit
    ): Stored {
        val dir = downloadsDir()
        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("Folder Download tidak tersedia")
        val target = File(dir, name)
        try {
            FileOutputStream(target).use { writer(it) }
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mimeType), null)
        return Stored(name, target.absolutePath, "", target.length())
    }

    private fun uniqueName(context: Context, desiredName: String): String {
        val dot = desiredName.lastIndexOf('.')
        val base = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val ext = if (dot > 0) desiredName.substring(dot) else ""
        var candidate = desiredName
        var counter = 1
        while (nameExists(context, candidate)) {
            candidate = "${base}_$counter$ext"
            counter++
        }
        return candidate
    }

    private fun nameExists(context: Context, name: String): Boolean {
        if (File(downloadsDir(), name).exists()) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return runCatching {
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                arrayOf(name, Environment.DIRECTORY_DOWNLOADS + "/"),
                null
            )?.use { it.moveToFirst() } ?: false
        }.getOrDefault(false)
    }

    private fun storageMime(name: String, mimeType: String): String {
        // Cegah MediaStore menambahkan ".txt" pada file kode seperti .kt atau .py.
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val known = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        return if (known == null && mimeType.startsWith("text/")) "application/octet-stream" else mimeType
    }

    // ---------------------------------------------------------------- Buka / bagikan / hapus

    fun deleteSavedFile(context: Context, db: AccountDbHelper, download: VaultDownload) {
        val removed = runCatching {
            if (download.contentUri.startsWith("content://")) {
                context.contentResolver.delete(Uri.parse(download.contentUri), null, null)
                true
            } else {
                val file = File(download.filePath)
                if (!file.exists()) {
                    true
                } else {
                    val deleted = file.delete()
                    if (deleted) {
                        MediaScannerConnection.scanFile(
                            context.applicationContext, arrayOf(file.absolutePath), null, null
                        )
                    }
                    deleted
                }
            }
        }.getOrDefault(false)
        if (removed) {
            db.deleteDownload(download.id)
        } else {
            toast(context, "File tidak bisa dihapus. Hapus lewat File Manager.")
        }
    }

    fun openDownload(context: Context, download: VaultDownload) {
        val uri = shareableUri(context, download)
        if (uri == null) {
            toast(context, "File tidak ditemukan.")
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, download.mimeType.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            toast(context, "Tidak ada aplikasi untuk membuka file ini.")
        }
    }

    fun shareDownload(context: Context, download: VaultDownload) {
        val uri = shareableUri(context, download)
        if (uri == null) {
            toast(context, "File tidak ditemukan.")
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = download.mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(download.fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "Bagikan file").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(chooser)
        } catch (_: Exception) {
            toast(context, "Gagal membagikan file.")
        }
    }

    private fun shareableUri(context: Context, download: VaultDownload): Uri? {
        if (download.contentUri.startsWith("content://")) {
            val uri = Uri.parse(download.contentUri)
            val readable = runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
            }.getOrDefault(false)
            if (readable) return uri
        }
        val file = File(download.filePath)
        if (!file.exists()) return null
        return runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
    }

    private fun openItemStream(context: Context, item: VaultDownload): InputStream? {
        if (item.contentUri.startsWith("content://")) {
            val fromUri = runCatching {
                context.contentResolver.openInputStream(Uri.parse(item.contentUri))
            }.getOrNull()
            if (fromUri != null) return fromUri
        }
        return runCatching { FileInputStream(File(item.filePath)) }.getOrNull()
    }

    fun openSystemDownloadsFolder(context: Context) {
        val primary = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(primary) }.isSuccess) return
        val fallback = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                DocumentsContract.buildRootUri("com.android.providers.downloads.documents", "downloads"),
                DocumentsContract.Root.MIME_TYPE_ITEM
            )
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(fallback) }.isFailure) {
            toast(context, "Buka File Manager lalu pilih folder Download.")
        }
    }

    // ---------------------------------------------------------------- Metadata

    fun resolveRealFileMeta(bytes: ByteArray, rawName: String, rawMime: String): ResolvedFileMeta {
        val leaf = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
        val nameExt = leaf.substringAfterLast('.', "").lowercase(Locale.ROOT)
            .filter { it in 'a'..'z' || it in '0'..'9' }
            .take(10)
        val cleanMime = rawMime.substringBefore(';').trim().lowercase(Locale.ROOT)
        val magic = detectMagicType(bytes, nameExt)
        val usefulNameExt = nameExt.isNotEmpty() && nameExt != "bin"
        val genericMime = cleanMime.isEmpty() || cleanMime == "application/octet-stream" ||
            cleanMime == "binary/octet-stream" || cleanMime == "text/plain"

        val (finalMime, finalExt) = when {
            magic != null -> magic
            nameExt in knownTextExtensions -> mimeForExtension(nameExt) to nameExt
            !genericMime -> {
                val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(cleanMime)
                    ?: extensionForMime(cleanMime)
                    ?: if (usefulNameExt) nameExt else "bin"
                cleanMime to ext
            }
            usefulNameExt -> mimeForExtension(nameExt) to nameExt
            looksBinary(bytes) -> "application/octet-stream" to "bin"
            else -> "text/plain" to "txt"
        }

        val rawBase = if (leaf.contains('.')) leaf.substringBeforeLast('.') else leaf
        val safeBase = rawBase.replace(Regex("[^a-zA-Z0-9._-]"), "_").trim('_', '.').take(80)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val base = if (safeBase.isBlank() || safeBase == "downloadfile" || safeBase == "download") {
            "gpt_${finalExt}_$stamp"
        } else {
            safeBase
        }
        return ResolvedFileMeta("$base.$finalExt", finalMime, finalExt)
    }

    private fun hasPrefix(bytes: ByteArray, offset: Int, vararg values: Int): Boolean {
        if (bytes.size < offset + values.size) return false
        return values.indices.all { bytes[offset + it] == values[it].toByte() }
    }

    private fun hasText(bytes: ByteArray, offset: Int, text: String): Boolean {
        if (bytes.size < offset + text.length) return false
        return text.indices.all { bytes[offset + it] == text[it].code.toByte() }
    }

    private fun detectMagicType(bytes: ByteArray, nameExt: String): Pair<String, String>? = when {
        hasText(bytes, 0, "%PDF-") -> "application/pdf" to "pdf"
        hasPrefix(bytes, 0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "image/png" to "png"
        hasPrefix(bytes, 0, 0xFF, 0xD8, 0xFF) -> "image/jpeg" to "jpg"
        hasText(bytes, 0, "RIFF") && hasText(bytes, 8, "WEBP") -> "image/webp" to "webp"
        hasText(bytes, 0, "RIFF") && hasText(bytes, 8, "WAVE") -> "audio/wav" to "wav"
        hasText(bytes, 0, "GIF87a") || hasText(bytes, 0, "GIF89a") -> "image/gif" to "gif"
        hasText(bytes, 0, "OggS") -> "audio/ogg" to "ogg"
        hasText(bytes, 0, "ID3") && bytes.size > 3 && bytes[3].toInt() in 2..4 -> "audio/mpeg" to "mp3"
        hasPrefix(bytes, 0, 0xFF, 0xFB) || hasPrefix(bytes, 0, 0xFF, 0xF3) ||
            hasPrefix(bytes, 0, 0xFF, 0xF2) -> "audio/mpeg" to "mp3"
        hasText(bytes, 4, "ftyp") -> detectIsoMedia(bytes, nameExt)
        hasPrefix(bytes, 0, 0x50, 0x4B, 0x03, 0x04) ->
            if (nameExt in zipBasedExtensions) {
                mimeForExtension(nameExt) to nameExt
            } else {
                inspectZipContainer(bytes) ?: ("application/zip" to "zip")
            }
        else -> null
    }

    private fun detectIsoMedia(bytes: ByteArray, nameExt: String): Pair<String, String> = when {
        hasText(bytes, 8, "M4A ") || hasText(bytes, 8, "M4B ") || nameExt == "m4a" -> "audio/mp4" to "m4a"
        hasText(bytes, 8, "heic") || hasText(bytes, 8, "heix") || hasText(bytes, 8, "mif1") -> "image/heic" to "heic"
        hasText(bytes, 8, "avif") -> "image/avif" to "avif"
        hasText(bytes, 8, "qt  ") -> "video/quicktime" to "mov"
        else -> "video/mp4" to "mp4"
    }

    private fun inspectZipContainer(bytes: ByteArray): Pair<String, String>? = runCatching {
        var result: Pair<String, String>? = null
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            var scanned = 0
            while (entry != null && result == null && scanned < 200) {
                val name = entry.name
                val ext = when {
                    name.startsWith("word/") -> "docx"
                    name.startsWith("xl/") -> "xlsx"
                    name.startsWith("ppt/") -> "pptx"
                    else -> null
                }
                if (ext != null) {
                    result = mimeForExtensionFallback(ext) to ext
                } else {
                    scanned++
                    entry = zis.nextEntry
                }
            }
        }
        result
    }.getOrNull()

    private fun looksBinary(bytes: ByteArray): Boolean =
        (0 until minOf(bytes.size, 512)).any { bytes[it] == 0.toByte() }

    private fun mimeForExtension(ext: String): String {
        val fallback = mimeForExtensionFallback(ext)
        if (fallback != "application/octet-stream") return fallback
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: fallback
    }

    private fun extensionForMime(mime: String): String? = when (mime) {
        "application/pdf" -> "pdf"
        "application/json" -> "json"
        "text/csv" -> "csv"
        "text/markdown" -> "md"
        "text/html" -> "html"
        "application/zip", "application/x-zip-compressed" -> "zip"
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
        else -> null
    }

    fun mimeForExtensionFallback(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "pdf" -> "application/pdf"
        "json" -> "application/json"
        "csv" -> "text/csv"
        "md" -> "text/markdown"
        "html", "htm" -> "text/html"
        "zip" -> "application/zip"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "svg" -> "image/svg+xml"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "ogg" -> "audio/ogg"
        "m4a" -> "audio/mp4"
        "mp4" -> "video/mp4"
        "apk" -> "application/vnd.android.package-archive"
        "py", "kt", "kts", "js", "ts", "jsx", "tsx", "java", "c", "cpp", "h", "cs", "go", "rs",
        "php", "rb", "swift", "css", "gradle", "toml", "ini", "log", "xml", "yml", "yaml",
        "sql", "sh", "txt" -> "text/plain"
        else -> "application/octet-stream"
    }

    fun resolveDisplayName(context: Context, uri: Uri): String =
        queryDisplayName(context, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "file"

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme != "content") return null
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
                }
        }.getOrNull()
    }

    fun needsLegacyStoragePermission(): Boolean = Build.VERSION.SDK_INT <= Build.VERSION_CODES.P

    private fun hasWritePermission(context: Context): Boolean =
        !needsLegacyStoragePermission() ||
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED

    fun listBackupJsonFilesInDownloads(context: Context): List<Pair<String, Uri>> {
        val found = LinkedHashMap<String, Pair<Uri, Long>>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(
                        MediaStore.MediaColumns._ID,
                        MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.DATE_MODIFIED
                    ),
                    "${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                    arrayOf(Environment.DIRECTORY_DOWNLOADS + "/"),
                    null
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(1) ?: continue
                        if (!isBackupName(name)) continue
                        val uri = ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursor.getLong(0)
                        )
                        found[name] = uri to cursor.getLong(2) * 1000L
                    }
                }
            }
        }
        runCatching {
            downloadsDir().listFiles()?.forEach { file ->
                if (file.isFile && file.canRead() && isBackupName(file.name) && !found.containsKey(file.name)) {
                    found[file.name] = Uri.fromFile(file) to file.lastModified()
                }
            }
        }
        return found.entries.sortedByDescending { it.value.second }.map { it.key to it.value.first }
    }

    private fun isBackupName(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower.endsWith(".json") && (lower.startsWith("gpt-vault") || lower.startsWith("gpt_vault"))
    }

    // ---------------------------------------------------------------- Util

    private fun sanitizeFileName(name: String): String =
        name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .trim('_', '.')
            .ifBlank { "file" }
            .takeLast(100)

    private fun uniqueEntryName(name: String, used: MutableSet<String>): String {
        val clean = sanitizeFileName(name)
        val dot = clean.lastIndexOf('.')
        val base = if (dot > 0) clean.substring(0, dot) else clean
        val ext = if (dot > 0) clean.substring(dot) else ""
        var candidate = clean
        var counter = 1
        while (!used.add(candidate)) {
            candidate = "${base}_$counter$ext"
            counter++
        }
        return candidate
    }

    private fun fileNameFromDisposition(disposition: String?): String? {
        if (disposition.isNullOrBlank()) return null
        val utf8 = Regex("filename\\*=UTF-8''([^;\\s]+)", RegexOption.IGNORE_CASE).find(disposition)
        if (utf8 != null) {
            return runCatching { Uri.decode(utf8.groupValues[1].trim('"')) }.getOrNull()
        }
        val plain = Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(disposition)
        return plain?.groupValues?.get(1)?.trim()
    }

    private fun readLimited(input: InputStream, limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) throw IllegalStateException("File terlalu besar")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun toast(context: Context, message: String) {
        val app = context.applicationContext
        mainHandler.post { Toast.makeText(app, message, Toast.LENGTH_SHORT).show() }
    }
}
