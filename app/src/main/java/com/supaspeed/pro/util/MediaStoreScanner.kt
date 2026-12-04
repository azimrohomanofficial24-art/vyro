package com.supaspeed.pro.util

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File

/**
 * Notifies the system media scanner about a finished download so it shows
 * up in Gallery / Downloads immediately, instead of only after a reboot or
 * a manual rescan (bug 3 in docs/BUGS-2026-12-04.md).
 *
 * Primary mechanism: [MediaScannerConnection.scanFile] — the documented way
 * to register an already-existing file on disk, on every API level.
 *
 * Fallback: if the scan reports failure (null Uri in the callback), insert
 * the file into MediaStore directly. On API < 29 the insert can point at
 * the existing file via the DATA column, so no copy is made. On API 29+
 * MediaStore inserts can no longer reference an existing file that way,
 * so the fallback there is a single retry of [MediaScannerConnection.scanFile].
 *
 * Files in the app-private folder (no "All files access") are scanned too,
 * but other apps still cannot see them — only the public Downloads/VYRO
 * folder is visible to Gallery. That part is the permission prompt's job,
 * not the scanner's.
 */
object MediaStoreScanner {

    /** Extra MIME types [MimeTypeMap] does not know (or gets wrong). */
    private val mimeByExtension = mapOf(
        "mp4" to "video/mp4",
        "m4v" to "video/mp4",
        "mov" to "video/quicktime",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "avi" to "video/x-msvideo",
        "3gp" to "video/3gpp",
        "m4a" to "audio/mp4",
        "mp3" to "audio/mpeg",
        "opus" to "audio/opus",
        "ogg" to "audio/ogg",
        "oga" to "audio/ogg",
        "wav" to "audio/x-wav",
        "flac" to "audio/flac",
        "aac" to "audio/aac",
    )

    /** Derives a MIME type from the file extension; falls back to video/mp4. */
    fun mimeTypeFor(file: File): String {
        val ext = file.extension.lowercase()
        mimeByExtension[ext]?.let { return it }
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        return "video/mp4"
    }

    /** Scans [file] with a MIME type derived from its extension. */
    fun scanFile(context: Context, file: File) {
        scanFile(context, file, mimeTypeFor(file))
    }

    /**
     * Registers [file] with the media scanner under [mimeType]
     * ("video/mp4", "audio/mpeg", …). No-op if the file does not exist.
     * Safe to call from any thread; the scan itself is asynchronous and
     * never blocks the caller. All failures are swallowed — a missed scan
     * must never break or crash a completed download.
     */
    fun scanFile(context: Context, file: File, mimeType: String) {
        if (!file.isFile) return
        val appContext = context.applicationContext
        val path = file.absolutePath
        runCatching {
            MediaScannerConnection.scanFile(
                appContext,
                arrayOf(path),
                arrayOf(mimeType),
            ) { _, uri ->
                // scanFile reports null when it could not register the file.
                if (uri == null) {
                    runCatching { fallbackInsert(appContext, file, mimeType) }
                }
            }
        }
    }

    /**
     * MediaStore-insert fallback for a file the scanner could not register.
     * API < 29: inserts a row pointing at the existing file (DATA column),
     * so the file itself is not copied or moved. API 29+: a direct insert
     * cannot reference an existing file, so this retries the scan once.
     */
    private fun fallbackInsert(context: Context, file: File, mimeType: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val isAudio = mimeType.startsWith("audio/")
            val collection = if (isAudio) {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DATA, file.absolutePath)
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.SIZE, file.length())
                put(MediaStore.MediaColumns.DATE_ADDED, file.lastModified() / 1000)
            }
            runCatching { context.contentResolver.insert(collection, values) }
        } else {
            // API 29+: MediaStore cannot adopt an existing file by path;
            // one more scan attempt is the only safe fallback.
            runCatching {
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(file.absolutePath),
                    arrayOf(mimeType),
                    null,
                )
            }
        }
    }
}
