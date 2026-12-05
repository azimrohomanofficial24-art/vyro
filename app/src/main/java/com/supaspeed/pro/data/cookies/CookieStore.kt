package com.supaspeed.pro.data.cookies

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * STAGE F (audit §2.5 P0, item 11): per-host cookie persistence.
 *
 * WebView session cookies used to live only in the Room task row
 * ([com.supaspeed.pro.data.download.DownloadTaskEntity.cookies]) — raw,
 * unscoped, with no expiry — and were re-sent on every probe/download.
 * This store keys cookies by the host they were captured for, in the
 * app's private filesDir (`files/cookies/`, one small JSON file per
 * host), so a signed-in session survives an app restart without ever
 * leaking one host's session to another host.
 *
 * - Host scoping: [save] stores under the exact (lower-cased) host of
 *   the page the cookies came from; [load] returns cookies ONLY for the
 *   host asked for. A host's cookies are never stored under, or returned
 *   for, another host's key — `www.youtube.com` and `youtube.com` are
 *   deliberately treated as DIFFERENT keys (a host-only cookie for one
 *   must never be sent to the other); callers save/load with the same
 *   URL host, so the common path still hits.
 * - TTL: entries live [TTL_MS] (7 days) from capture. [load] deletes an
 *   expired (or corrupt, or host-mismatched) entry and returns null —
 *   expired cookies are never sent.
 * - Expiry is capture-based: a `CookieManager` cookie string carries no
 *   per-cookie expiry, so the store cannot know when an individual
 *   cookie inside the string actually expires. Re-saving (any fresh
 *   `cookiesFor` call) refreshes the capture time.
 * - The files are excluded from auto-backup (see `backup_rules.xml`) —
 *   session cookies must not leave the device in a backup.
 *
 * All file I/O runs on [Dispatchers.IO]; every function is suspend.
 */
class CookieStore(context: Context) {

    private val dir: File =
        File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    /** Stores [cookies] under [host]. No-ops on a blank host or blank cookies. */
    suspend fun save(host: String?, cookies: String?) {
        val h = normalizeHost(host) ?: return
        if (cookies.isNullOrBlank()) return
        withContext(Dispatchers.IO) {
            val entry = JSONObject().apply {
                put(KEY_HOST, h)
                put(KEY_COOKIES, cookies)
                put(KEY_CAPTURED_AT, System.currentTimeMillis())
            }
            val file = fileFor(h)
            // Write-then-rename so a crash mid-write never leaves a
            // half-written entry behind.
            val tmp = File(dir, file.name + TMP_SUFFIX)
            runCatching {
                tmp.writeText(entry.toString())
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            }
        }
    }

    /**
     * Returns the stored cookies for [host], or null when nothing was
     * stored for that host, the entry expired, or the file is corrupt /
     * names a different host. Expired/corrupt/mismatched entries are
     * deleted on sight so they can never be sent later.
     */
    suspend fun load(host: String?): String? {
        val h = normalizeHost(host) ?: return null
        return withContext(Dispatchers.IO) {
            val file = fileFor(h)
            if (!file.isFile) return@withContext null
            val text = try {
                file.readText()
            } catch (e: Exception) {
                file.delete()
                return@withContext null
            }
            val entry = try {
                JSONObject(text)
            } catch (e: Exception) {
                file.delete()
                return@withContext null
            }
            // The payload must name the host it was filed under — a file
            // whose content claims another host is never trusted.
            if (entry.optString(KEY_HOST) != h) {
                file.delete()
                return@withContext null
            }
            val capturedAt = entry.optLong(KEY_CAPTURED_AT, 0L)
            if (capturedAt <= 0L ||
                System.currentTimeMillis() - capturedAt > TTL_MS
            ) {
                file.delete()
                return@withContext null
            }
            entry.optString(KEY_COOKIES).takeIf { it.isNotBlank() }
        }
    }

    /** Deletes the stored cookies for [host], if any. */
    suspend fun clear(host: String?) {
        val h = normalizeHost(host) ?: return
        withContext(Dispatchers.IO) { fileFor(h).delete() }
    }

    /** Deletes every stored cookie entry. */
    suspend fun clearAll() {
        withContext(Dispatchers.IO) {
            dir.listFiles()?.forEach { it.delete() }
        }
    }

    /**
     * One file per host. The host is sanitised for the filesystem and a
     * short hash of the real host is appended, so two different hosts can
     * never collide on one file even if sanitising makes them look alike.
     */
    private fun fileFor(host: String): File {
        val safe = host.replace(Regex("[^a-z0-9.-]"), "_")
        val hash = sha256Hex(host).take(HASH_SUFFIX_LEN)
        return File(dir, "$safe-$hash.json")
    }

    private fun sha256Hex(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        /** Subdirectory of filesDir holding one JSON file per host. */
        const val DIR_NAME = "cookies"

        /** Entries older than this (from capture) are dropped, never sent. */
        const val TTL_MS = 7L * 24 * 60 * 60 * 1000

        private const val KEY_HOST = "host"
        private const val KEY_COOKIES = "cookies"
        private const val KEY_CAPTURED_AT = "capturedAt"
        private const val TMP_SUFFIX = ".tmp"
        private const val HASH_SUFFIX_LEN = 8

        /**
         * The host of [url] (lower-cased), or null when the URL has no
         * parseable host. Subdomains are kept as-is: `m.youtube.com` is
         * not `youtube.com`.
         */
        fun hostOf(url: String): String? =
            runCatching { java.net.URI(url).host?.lowercase(Locale.ROOT) }
                .getOrNull()?.takeIf { it.isNotBlank() }

        /** Lower-cased host, or null when blank. No `www.` stripping:
         *  `www.youtube.com` and `youtube.com` are different keys. */
        fun normalizeHost(host: String?): String? =
            host?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
    }
}
