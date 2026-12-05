package com.supaspeed.pro.data.download

import com.supaspeed.pro.util.VyroLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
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
 *
 * STAGE C (audit 3.1/3.2/3.8/3.17) hardening:
 * - A Range request MUST be honoured with HTTP 206 and a matching
 *   Content-Range header. A 200 full body is never written at a chunk
 *   offset (that corrupts the file); instead the download restarts once
 *   as a single plain stream from byte 0.
 * - Every chunk must deliver exactly its assigned byte range; a short or
 *   truncated body is a failure, never success — no sparse holes pass.
 * - Transient IO failures retry per chunk (max 2 retries) from the
 *   chunk's current offset, so one slow chunk no longer kills the whole
 *   download.
 * - All blocking network/file IO runs on Dispatchers.IO inside this
 *   class (withContext), never on the caller's thread.
 */
class ChunkedDownloader(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        // STAGE C (audit 3.17): the default dispatcher caps at 5 requests
        // per host, which would serialise 8 parallel chunks to one host
        // behind the queue. Worst case is 4 tasks x 2 streams x 8 chunks
        // = 64 concurrent requests to a single host, so the per-host cap
        // is raised to match the global cap instead of lowering the chunk
        // count (the parallelism is the point of this class).
        .dispatcher(Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 64
        })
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

    /**
     * FAILURE 1 (2026-12-05): [contentType] is the response's
     * Content-Type (e.g. "video/mp4", "text/html; charset=utf-8", or
     * null when the server sends none). The repository fails fast when
     * it is text/html or application/json — an HTML error page served
     * with HTTP 200 + Content-Length used to download byte-exactly and
     * only fail later at merge time, and then poison every retry.
     */
    data class ProbeResult(
        val totalBytes: Long,
        val supportsRange: Boolean,
        val contentType: String? = null,
    )

    /**
     * STAGE C (audit 3.1): the server answered a Range request with 200
     * (or a wrong range) instead of honouring it with 206. Never retried:
     * the server will answer the same way; the caller restarts once as a
     * single stream instead.
     */
    class RangeNotHonoredException(message: String) : IllegalStateException(message)

    /**
     * STAGE C (audit 3.8): a transient failure worth retrying (5xx/429,
     * truncated body). An [IOException] so both the per-chunk retry and
     * the repository-level retry recognise it.
     */
    class RetryableDownloadException(message: String) : IOException(message)

    suspend fun probe(url: String, cookies: String?): ProbeResult = withContext(Dispatchers.IO) {
        try {
            probeInner(url, cookies).also { result ->
                VyroLog.event(
                    "download", "probe_ok", "host" to VyroLog.urlHost(url),
                    "total" to result.totalBytes, "range" to result.supportsRange,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VyroLog.event(
                "download", "probe_fail", "host" to VyroLog.urlHost(url),
                "error" to e.javaClass.simpleName,
            )
            throw e
        }
    }

    private fun probeInner(url: String, cookies: String?): ProbeResult {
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
                    if (total > 0) return ProbeResult(total, ranges, resp.header("Content-Type"))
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
            if (resp.code == 206 && contentRange != null) {
                // STAGE C (audit 3.1): only a real 206 + Content-Range
                // proves Range support — the HEAD branch above only trusts
                // the Accept-Ranges advertisement.
                val total = contentRange.substringAfterLast('/').toLongOrNull()
                    ?: resp.header("Content-Length")?.toLongOrNull() ?: -1L
                return ProbeResult(total, true, resp.header("Content-Type"))
            }
            // 200 to a Range GET: the server ignores Range — single-stream
            // only (no resume possible without Range; see download()).
            val total = resp.header("Content-Length")?.toLongOrNull() ?: -1L
            return ProbeResult(total, false, resp.header("Content-Type"))
        }
    }

    /**
     * Downloads [url] into [destFile] (created / grown in place).
     * Returns the final per-chunk progress list. Throws on failure or
     * cancellation — [destFile] is left in place for resume.
     *
     * STAGE C (audit 3.1): if any chunk's Range request is answered with
     * 200 instead of 206, the part file is deleted (full bodies may have
     * been written at chunk offsets) and the download restarts once as a
     * single plain stream from byte 0.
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
    ): List<Long> = withContext(Dispatchers.IO) {
        destFile.parentFile?.mkdirs()
        val total = totalBytes
        val useRange = supportsRange
        val chunkCount = when {
            !useRange || total <= 0 -> 1
            total >= 16L * 1024 * 1024 -> 8
            total >= 4L * 1024 * 1024 -> 4
            else -> 1
        }
        val chunkSize = if (chunkCount > 1) (total + chunkCount - 1) / chunkCount else total
        // STAGE C (audit 3.1): without Range, resume is impossible — a
        // plain GET returns the body from byte 0, so any non-zero start
        // offset would write the whole body at the wrong place. Restart
        // from zero and drop the stale partial file.
        val chunkDone = LongArray(chunkCount) { i ->
            if (!useRange) 0L
            else initialChunkProgress.getOrNull(i)?.coerceIn(0L, chunkSize) ?: 0L
        }
        if (!useRange) destFile.delete()
        VyroLog.event(
            "download", "download_start", "host" to VyroLog.urlHost(url),
            "chunks" to chunkCount, "total" to total, "range" to useRange,
        )
        try {
            val result = try {
                downloadAttempt(
                    url, cookies, destFile, total, chunkCount, chunkSize, chunkDone,
                    useRange, speedLimitBytesPerSec, onProgress,
                )
            } catch (e: RangeNotHonoredException) {
                // The server advertised Range but answered a chunk with 200:
                // the part file may hold full bodies written at chunk offsets,
                // so it is corrupt by construction. Delete it and restart once
                // as a single plain stream from byte 0.
                VyroLog.event("download", "range_fallback", "host" to VyroLog.urlHost(url))
                destFile.delete()
                val singleDone = LongArray(1)
                downloadAttempt(
                    url, cookies, destFile, total, 1, total, singleDone,
                    false, speedLimitBytesPerSec, onProgress,
                )
            }
            VyroLog.event(
                "download", "download_ok", "host" to VyroLog.urlHost(url),
                "bytes" to result.sum(),
            )
            result
        } catch (e: CancellationException) {
            // Pause — not a failure, so no failure event.
            throw e
        } catch (e: Exception) {
            VyroLog.event(
                "download", "download_fail", "host" to VyroLog.urlHost(url),
                "error" to e.javaClass.simpleName,
            )
            throw e
        }
    }

    /** One download attempt (chunked or single-stream). The progress
     *  reporter and chunk jobs live here so a Range fallback restarts
     *  them cleanly. Returns the final per-chunk progress list. */
    private suspend fun downloadAttempt(
        url: String,
        cookies: String?,
        destFile: File,
        total: Long,
        chunkCount: Int,
        chunkSize: Long,
        chunkDone: LongArray,
        useRange: Boolean,
        speedLimitBytesPerSec: Long,
        onProgress: (Progress) -> Unit,
    ): List<Long> = coroutineScope {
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
                    downloadRange(
                        url = url,
                        cookies = cookies,
                        destFile = destFile,
                        chunkIndex = index,
                        chunkSize = chunkSize,
                        totalBytes = total,
                        useRange = useRange,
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

    /**
     * STAGE C (audit 3.8): per-chunk retry for transient IO failures
     * (max 2 retries per chunk, 1s/2s back-off). The retry restarts the
     * Range request from the chunk's CURRENT offset, so bytes already
     * written for this chunk are kept. Cancellation and
     * [RangeNotHonoredException] are never retried.
     */
    private suspend fun downloadRange(
        url: String,
        cookies: String?,
        destFile: File,
        chunkIndex: Int,
        chunkSize: Long,
        totalBytes: Long,
        useRange: Boolean,
        chunkDone: LongArray,
        downloaded: AtomicLong,
        speedTracker: SpeedTracker,
        speedLimitBytesPerSec: Long,
    ) {
        var attempt = 0
        while (true) {
            try {
                downloadRangeOnce(
                    url, cookies, destFile, chunkIndex, chunkSize, totalBytes,
                    useRange, chunkDone, downloaded, speedTracker, speedLimitBytesPerSec,
                )
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: RangeNotHonoredException) {
                throw e
            } catch (e: IOException) {
                if (attempt >= MAX_CHUNK_RETRIES) throw e
                attempt++
                VyroLog.event(
                    "download", "chunk_retry", "chunk" to chunkIndex,
                    "attempt" to attempt, "error" to e.javaClass.simpleName,
                )
                delay(CHUNK_RETRY_BACKOFF_MS * attempt)
            }
        }
    }

    /** One Range (or plain) GET for a single chunk, with byte-count
     *  assertions. Throws on any short/truncated body. */
    private suspend fun downloadRangeOnce(
        url: String,
        cookies: String?,
        destFile: File,
        chunkIndex: Int,
        chunkSize: Long,
        totalBytes: Long,
        useRange: Boolean,
        chunkDone: LongArray,
        downloaded: AtomicLong,
        speedTracker: SpeedTracker,
        speedLimitBytesPerSec: Long,
    ) {
        val chunkStart = chunkIndex * chunkSize
        val startOffset = chunkStart + chunkDone[chunkIndex]
        val endOffset = if (totalBytes > 0) {
            min((chunkIndex + 1) * chunkSize - 1, totalBytes - 1)
        } else -1L
        if (totalBytes > 0 && startOffset > endOffset) return // chunk already complete
        // STAGE C (audit 3.2): the exact byte count this chunk must deliver.
        val expectedBytes = if (endOffset >= 0) endOffset - startOffset + 1 else -1L
        val sendRange = useRange && endOffset >= 0

        val reqBuilder = Request.Builder().url(url)
            .addHeader("User-Agent", USER_AGENT)
        cookies?.takeIf { it.isNotBlank() }?.let { reqBuilder.addHeader("Cookie", it) }
        if (sendRange) {
            reqBuilder.addHeader("Range", "bytes=$startOffset-$endOffset")
        }
        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                // 429 / 5xx are transient — retryable; anything else (404,
                // 403, …) is a hard failure for this chunk.
                if (resp.code == 429 || resp.code in 500..599) {
                    throw RetryableDownloadException("Server returned HTTP ${resp.code}")
                }
                throw IllegalStateException("Server returned HTTP ${resp.code}")
            }
            if (sendRange) {
                // STAGE C (audit 3.1): a Range request must be honoured
                // with 206 and a Content-Range matching the range asked
                // for. A 200 full body written at a chunk offset would
                // corrupt the file — fail instead.
                if (resp.code != 206) {
                    throw RangeNotHonoredException(
                        "Server ignored Range request (HTTP ${resp.code} instead of 206)",
                    )
                }
                val contentRange = resp.header("Content-Range")
                    ?: throw RangeNotHonoredException(
                        "Server ignored Range request (no Content-Range header)",
                    )
                // "bytes start-end/total"
                val rangePart = contentRange.substringAfter(' ', "").substringBefore('/')
                val rangeStart = rangePart.substringBefore('-').toLongOrNull()
                val rangeEnd = rangePart.substringAfter('-', "").toLongOrNull()
                if (rangeStart != startOffset || rangeEnd != endOffset) {
                    throw RangeNotHonoredException(
                        "Server returned wrong range ($contentRange, expected bytes $startOffset-$endOffset)",
                    )
                }
                val rangeTotal = contentRange.substringAfterLast('/').toLongOrNull()
                if (totalBytes > 0 && rangeTotal != null && rangeTotal != totalBytes) {
                    throw IllegalStateException(
                        "Server reports a different file size ($rangeTotal, expected $totalBytes)",
                    )
                }
            }
            val body = resp.body ?: throw IllegalStateException("Empty response body")
            // STAGE C (audit 3.2): cross-check Content-Length against the
            // range length when the server sends one.
            val bodyLength = resp.header("Content-Length")?.toLongOrNull()
            if (expectedBytes > 0 && bodyLength != null && bodyLength != expectedBytes) {
                throw IllegalStateException(
                    "Server returned $bodyLength bytes for a $expectedBytes-byte range",
                )
            }
            val source = body.source()
            val buffer = ByteArray(64 * 1024)
            var bytesRead = 0L
            var windowStartMs = System.currentTimeMillis()
            var windowBytes = 0L
            RandomAccessFile(destFile, "rw").use { raf ->
                raf.seek(startOffset)
                while (true) {
                    val read = source.read(buffer)
                    if (read == -1) break
                    raf.write(buffer, 0, read)
                    bytesRead += read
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
            // STAGE C (audit 3.2): a short/truncated body is a failure,
            // not success. Without this, a connection closed early leaves
            // a zero-filled hole that the length check cannot detect.
            if (expectedBytes > 0 && bytesRead != expectedBytes) {
                throw RetryableDownloadException(
                    "Chunk $chunkIndex incomplete: got $bytesRead of $expectedBytes bytes",
                )
            }
        }
    }

    /** Sliding-window speed measurement (bytes in the last ~1 second). */
    private class SpeedTracker {
        private val lock = Any()
        private val samples = ArrayDeque<Pair<Long, Long>>() // (timestampMs, bytes)

        fun add(bytes: Long) {
            synchronized(lock) {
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

        /** STAGE C (audit 3.8): max retries per chunk for transient IO errors. */
        const val MAX_CHUNK_RETRIES = 2
        /** STAGE C (audit 3.8): per-chunk retry back-off step (attempt n waits n * this). */
        const val CHUNK_RETRY_BACKOFF_MS = 1_000L
    }
}
