package com.supaspeed.pro.util

import android.util.Log

/**
 * STAGE F1 (audit 22): one structured logger for the whole download
 * engine, so a failure on the user's phone can be diagnosed from the
 * crash log instead of guessed at.
 *
 * - [event] writes ONE logcat line per event, tag `VYRO/<module>`,
 *   fields as `key=value` pairs. Never log a full URL (it can carry
 *   auth tokens) — log the host only, via [urlHost]. Values are
 *   sanitised (no newlines/control chars, capped length) so one event
 *   is always exactly one line.
 * - Every event is also kept in a bounded in-memory breadcrumb ring
 *   buffer (last 50, timestamped). [breadcrumbs] feeds the
 *   uncaught-exception crash handler in [com.supaspeed.pro.SupaspeedApp],
 *   so the crash log carries the trail of engine events that led to
 *   the crash.
 *
 * Log calls only — this object never changes behaviour, never throws
 * (a logging failure must never crash a download), and never blocks:
 * the buffer write is a short synchronized section.
 */
object VyroLog {
    private const val MAX_BREADCRUMBS = 50
    private const val MAX_VALUE_LENGTH = 200

    private val lock = Any()
    private val crumbs = ArrayDeque<String>()

    /** One structured event: a logcat line + a breadcrumb. */
    fun event(tag: String, event: String, vararg fields: Pair<String, Any?>) {
        val line = buildString {
            append(event)
            for ((key, value) in fields) {
                append(' ').append(key).append('=').append(sanitize(value))
            }
        }
        runCatching { Log.i("VYRO/$tag", line) }
        val crumb = "${timestamp()} [$tag] $line"
        synchronized(lock) {
            crumbs.addLast(crumb)
            while (crumbs.size > MAX_BREADCRUMBS) crumbs.removeFirst()
        }
    }

    /** The breadcrumb trail, oldest first — for the crash log. */
    fun breadcrumbs(): List<String> = synchronized(lock) { crumbs.toList() }

    /** Host of a URL for logging — never the full URL (tokens). */
    fun urlHost(url: String): String =
        runCatching { android.net.Uri.parse(url).host }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "unknown"

    private fun sanitize(value: Any?): String {
        val text = value?.toString() ?: "null"
        val singleLine = text.replace(Regex("[\\p{Cntrl}\\n\\r]"), "_")
        return if (singleLine.length > MAX_VALUE_LENGTH) {
            singleLine.take(MAX_VALUE_LENGTH) + "…"
        } else {
            singleLine
        }
    }

    private fun timestamp(): String =
        java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)
            .format(java.util.Date())
}
