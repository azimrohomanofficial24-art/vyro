package com.supaspeed.pro.data.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * The strong download engine: parallel multi-chunk downloading over HTTP
 * Range requests, with true byte-range pause/resume and no speed cap by
 * default.
 *
 * How it works:
 * - A HEAD (falling back to a 0-byte Range GET) learns the file size and
 *   whether the server supports Range.
 * - Files >= 4 MB are split into up to 8 parallel chunks (4 for smaller
 *   files); each chunk is its own Range request writing to its own offset
 *   of the same file, so 8 connections pull at once.
 * - [initialChunkProgress] (per-chunk downloaded bytes from a previous
 *   attempt, persisted by the repository) is honoured — a paused or
 *   killed download resumes exactly where it stopped.
 * - Speed is measured from real bytes over a sliding 1-second window and
 *   reported with [onProgress]; ETA is remaining / speed.
 * - When [speedLimitBytesPerSec] is set (> 0) each chunk throttles itself
 *   to its share of the cap. Unlimited (0) means no cap at all.
 * - The partial file is always kept on disk (as [destFile]) so resume is
 *   possible; the caller renames it when the download completes.
 */
class ChunkedDownloader(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build(),
) {

    data class Progress(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long,
        val etaSeconds: Long,
        /** Per-chunk downloaded bytes — persist this for resume. */
        val chunkProgress: List<Long>,
    )

    data class ProbeResult(val totalBytes: Long, val supportsRange: Boolean)

    suspend fun probe(url: String, cookies: String?): ProbeResult {
        // HEAD first; many CDNs answer it. Fall back to a 0-byte Range GET.
        val headReq = Request.Builder().url(url).head().apply {
            cookies?.takeIf { it.isNotBlank() }?.let { addHeader("Cookie", it) }
            addHeader("User-Agent", USER_AGENT)
        }.build()
        runCatching {
            client.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val total = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    val ranges = resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
                    if (total > 0) return ProbeResult(total, ranges)
                }
            }
        }
        val rangeReq = Request.Builder().url(url)
            .addHeader("Range", "bytes=0-0")
            .apply {
                cookies?.takeIf { it.isNotBlank() }?.let { addHeader("Cookie", it) }
                addHeader("User-Agent", USER_AGENT)
            }.build()
        client.newCall(rangeReq).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Server returned HTTP ${resp.code}")
            val contentRange = resp.header("Content-Range") // "bytes 0-0/123456"
            val total = contentRange?.substringAfterLast('/')?.toLongOrNull()
                ?: resp.header("Content-Length")?.toLongOrNull() ?: -1L
            val ranges = resp.code == 206 || contentRange != null
            return ProbeResult(total, ranges)
        }
    }

    /**
     * Downloads [url] into [destFile] (created / grown in place).
     * Returns the final per-chunk progress list. Throws on failure or
     * cancellation — [destFile] is left in place for resume.
     */
    suspend fun download(
        url: String,
        cookies: String?,
        destFile: File,
        totalBytes: Long,
        supportsRange: Boolean,
        initialChunkProgress: List<Long> = emptyList(),
        speedLimitBytesPerSec: Long = 0L,
        onProgress: (Progress) -> Unit,
    ): List<Long> = coroutineScope {
        destFile.parentFile?.mkdirs()
        val total = totalBytes
        val chunkCount = when {
            !supportsRange || total <= 0 -> 1
            total >= 16L * 1024 * 1024 -> 8
            total >= 4L * 1024 * 1024 -> 4
            else -> 1
        }
        val chunkSize = if (chunkCount > 1) (total + chunkCount - 1) / chunkCount else total
        val chunkDone = LongArray(chunkCount) { i ->
            initialChunkProgress.getOrNull(i)?.coerceIn(0L, chunkSize) ?: 0L
        }
        val downloaded = AtomicLong(chunkDone.sum())
        val speedTracker = SpeedTracker()

        // Progress reporter: real MB/s + ETA, at most twice a second.
        val reporter = async {
            try {
                while (true) {
                    delay(500)
                    val done = downloaded.get()
                    val speed = speedTracker.sample()
                    val remaining = (total - done).coerceAtLeast(0L)
                    val eta = if (speed > 0 && total > 0) remaining / speed else -1L
                    onProgress(Progress(done, total, speed, eta, chunkDone.toList()))
                    ensureActive()
                }
            } catch (_: CancellationException) {
                // Final report before exiting.
                val done = downloaded.get()
                val speed = speedTracker.sample()
                val remaining = (total - done).coerceAtLeast(0L)
                val eta = if (speed > 0 && total > 0) remaining / speed else -1L
                onProgress(Progress(done, total, speed, eta, chunkDone.toList()))
            }
        }

        try {
            val jobs = (0 until chunkCount).map { index ->
                async {
                    val start = index * chunkSize + chunkDone[index]
                    val end = min((index + 1) * chunkSize - 1, total - 1)
                    if (total > 0 && start > end) return@async
                    downloadRange(
                        url = url,
                        cookies = cookies,
                        destFile = destFile,
                        startOffset = start,
                        endOffset = if (total > 0) end else -1L,
                        chunkIndex = index,
                        chunkDone = chunkDone,
                        downloaded = downloaded,
                        speedTracker = speedTracker,
                        speedLimitBytesPerSec = if (speedLimitBytesPerSec > 0) {
                            speedLimitBytesPerSec / chunkCount
                        } else 0L,
                    )
                }
            }
            jobs.awaitAll()
        } finally {
            reporter.cancel()
        }

        // Final progress report.
        val done = downloaded.get()
        val speed = speedTracker.sample()
        val remaining = (total - done).coerceAtLeast(0L)
        val eta = if (speed > 0 && total > 0) remaining / speed else -1L
        onProgress(Progress(done, total, speed, eta, chunkDone.toList()))
        chunkDone.toList()
    }

    private suspend fun downloadRange(
        url: String,
        cookies: String?,
        destFile: File,
        startOffset: Long,
        endOffset: Long,
        chunkIndex: Int,
        chunkDone: LongArray,
        downloaded: AtomicLong,
        speedTracker: SpeedTracker,
        speedLimitBytesPerSec: Long,
    ) {
        val reqBuilder = Request.Builder().url(url)
            .addHeader("User-Agent", USER_AGENT)
        cookies?.takeIf { it.isNotBlank() }?.let { reqBuilder.addHeader("Cookie", it) }
        if (endOffset >= 0) {
            reqBuilder.addHeader("Range", "bytes=$startOffset-$endOffset")
        }
        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Server returned HTTP ${resp.code}")
            }
            val body = resp.body ?: throw IllegalStateException("Empty response body")
            val source = body.source()
            val buffer = ByteArray(64 * 1024)
            var windowStartMs = System.currentTimeMillis()
            var windowBytes = 0L
            RandomAccessFile(destFile, "rw").use { raf ->
                raf.seek(startOffset)
                while (true) {
                    val read = source.read(buffer)
                    if (read == -1) break
                    raf.write(buffer, 0, read)
                    chunkDone[chunkIndex] += read
                    downloaded.addAndGet(read.toLong())
                    speedTracker.add(read.toLong())
                    // Speed cap (only when the user turned Unlimited off).
                    if (speedLimitBytesPerSec > 0) {
                        windowBytes += read
                        val now = System.currentTimeMillis()
                        val elapsed = now - windowStartMs
                        val expectedMs = windowBytes * 1000L / speedLimitBytesPerSec
                        if (expectedMs > elapsed) delay(expectedMs - elapsed)
                        if (elapsed >= 1000L) {
                            windowStartMs = now
                            windowBytes = 0L
                        }
                    }
                }
            }
        }
    }

    /** Sliding-window speed measurement (bytes in the last ~1 second). */
    private class SpeedTracker {
        private val lock = Any()
        private val samples = ArrayDeque<Pair<Long, Long>>() // (timestampMs, bytes)
        private var totalBytes = 0L

        fun add(bytes: Long) {
            synchronized(lock) {
                totalBytes += bytes
                samples.addLast(System.currentTimeMillis() to bytes)
                trimLocked()
            }
        }

        fun sample(): Long {
            synchronized(lock) {
                trimLocked()
                val windowBytes = samples.sumOf { it.second }
                val windowMs = if (samples.size >= 2) {
                    (samples.last().first - samples.first().first).coerceAtLeast(200L)
                } else 1000L
                return if (windowMs > 0) windowBytes * 1000L / windowMs else 0L
            }
        }

        private fun trimLocked() {
            val cutoff = System.currentTimeMillis() - 1500L
            while (samples.size > 1 && samples.first().first < cutoff) samples.removeFirst()
        }
    }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}
