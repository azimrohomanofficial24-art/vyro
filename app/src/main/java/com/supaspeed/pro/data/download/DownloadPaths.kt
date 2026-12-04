package com.supaspeed.pro.data.download

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * Where finished downloads live. With "All files access" granted the public
 * folder is used, so files show up in any file manager and in Downloads.
 * Without it, downloads go to the app-specific external folder (no special
 * permission needed there) so downloading still works.
 */
object DownloadPaths {
    const val FOLDER_NAME = "VYRO"
    const val TRASH_FOLDER_NAME = ".trash"

    fun downloadDir(context: Context): File =
        if (Environment.isExternalStorageManager()) {
            File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                FOLDER_NAME,
            )
        } else {
            File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), FOLDER_NAME)
        }

    fun trashDir(context: Context): File = File(downloadDir(context), TRASH_FOLDER_NAME)

    fun displayPath(context: Context): String =
        if (Environment.isExternalStorageManager()) "/Download/$FOLDER_NAME"
        else "Android/data/${context.packageName}/files/Download/$FOLDER_NAME"

    fun sanitizeFileName(name: String, ext: String): String {
        val base = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .replace(Regex("\\s+"), " ").trim().take(100).ifBlank { "video" }
        val cleanExt = ext.trimStart('.').ifBlank { "mp4" }
        return "$base.$cleanExt"
    }

    /** Returns a non-colliding file inside [dir] for [fileName]. */
    fun uniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var n = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($n)$ext")
            n++
        }
        return candidate
    }
}
