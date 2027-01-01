package com.gptvaulthub.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream

object PrivateSessionVault {

    private const val SNAPSHOT_FILE_NAME = "private_session_snapshot.json"
    private const val SNAPSHOT_TMP_NAME = "private_session_snapshot.json.tmp"
    private val ioLock = Any()

    fun write(context: Context, jsonContent: String) {
        if (jsonContent.isBlank()) return
        synchronized(ioLock) {
            runCatching {
                val baseDir = context.filesDir
                if (!baseDir.exists()) baseDir.mkdirs()

                val tmpFile = File(baseDir, SNAPSHOT_TMP_NAME)
                val targetFile = File(baseDir, SNAPSHOT_FILE_NAME)

                FileOutputStream(tmpFile, false).use { output ->
                    output.write(jsonContent.toByteArray(Charsets.UTF_8))
                    output.flush()
                    runCatching { output.fd.sync() }
                }

                if (!tmpFile.renameTo(targetFile)) {
                    targetFile.delete()
                    if (!tmpFile.renameTo(targetFile)) {
                        tmpFile.copyTo(targetFile, overwrite = true)
                        tmpFile.delete()
                    }
                }
            }
        }
    }

    fun read(context: Context): String? {
        synchronized(ioLock) {
            return runCatching {
                val targetFile = File(context.filesDir, SNAPSHOT_FILE_NAME)
                if (!targetFile.exists() || targetFile.length() <= 2L) return@runCatching null
                val content = targetFile.readText(Charsets.UTF_8)
                content.takeIf { it.isNotBlank() }
            }.getOrNull()
        }
    }

    fun clear(context: Context) {
        synchronized(ioLock) {
            runCatching {
                File(context.filesDir, SNAPSHOT_TMP_NAME).takeIf { it.exists() }?.delete()
                File(context.filesDir, SNAPSHOT_FILE_NAME).takeIf { it.exists() }?.delete()
            }
        }
    }
}
