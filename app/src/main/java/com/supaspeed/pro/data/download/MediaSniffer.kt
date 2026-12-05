package com.supaspeed.pro.data.download

import java.io.File

/**
 * FAILURE 1 (2026-12-05): part-file content validation.
 *
 * The retry loop could never heal a corrupt download. A server that
 * answers a media URL with an HTML error page (HTTP 200 + a
 * Content-Length) produced a byte-exact part file that passed every
 * size check — the probe, the chunk accounting and
 * [DownloadRepository.validatedResumeProgress] all trust length only —
 * and then ffprobe failed at merge time. On retry the same corrupt part
 * file was again "valid resume state": zero bytes re-downloaded, same
 * merge failure, forever.
 *
 * This sniffer reads the first bytes of a file and classifies it by
 * content, not by length or extension, so an error page can never
 * masquerade as media. It is pure Kotlin with no Android dependencies
 * (java.io only) so the byte-signature table can be verified by the
 * Python test `tests/python/test_part_validation.py`, which mirrors
 * this classifier exactly against real files.
 *
 * Hook points:
 * - [DownloadRepository.validatedResumeProgress]: a part file that
 *   sniffs as definitely-not-media is DELETED and resume restarts
 *   from zero instead of trusting corrupt bytes.
 * - [MediaMerger.mergeVideoAudioInner]: a part file that sniffs as
 *   definitely-not-media fails fast with a distinct, honest message
 *   instead of the generic "probe failed".
 * - [ChunkedDownloader.ProbeResult.contentType] (header level): the
 *   repository fails fast when the probe itself reports text/html or
 *   application/json.
 *
 * UNKNOWN is deliberately NOT "definitely not media": a container this
 * table does not know (e.g. AVI, FLV, TS) must still reach ffprobe,
 * which is the authority on real media. Only kinds that are certainly
 * not media trigger deletion / fast failure.
 */
object MediaSniffer {

    /** How many leading bytes are read for classification. */
    const val SNIFF_BYTES = 512

    /** What the first bytes of a file say it is. */
    enum class Kind {
        /** MP4 / M4A / MOV — "ftyp" box at offset 4. */
        MP4,
        /** WebM / MKV — EBML header 1A 45 DF A3. */
        WEBM,
        /** MP3 — "ID3" tag or MPEG frame sync (0xFF + 0xE0 mask). */
        MP3,
        /** HTML document / error page — starts with a "<" tag. */
        HTML,
        /** JSON document / error payload — starts with "{". */
        JSON,
        /** XML document — starts with "<?xml". */
        XML,
        /** Other printable text. */
        TEXT,
        /** Zero bytes. */
        EMPTY,
        /** Binary, but none of the signatures above. */
        UNKNOWN,
    }

    /** Real media this table recognises. */
    fun isMedia(kind: Kind): Boolean =
        kind == Kind.MP4 || kind == Kind.WEBM || kind == Kind.MP3

    /**
     * Certainly NOT media. UNKNOWN is excluded on purpose (see the
     * class doc): an unrecognised container still gets its chance
     * with ffprobe instead of being deleted as corrupt.
     */
    fun isDefinitelyNotMedia(kind: Kind): Boolean =
        kind == Kind.HTML || kind == Kind.JSON || kind == Kind.XML ||
            kind == Kind.TEXT || kind == Kind.EMPTY

    /**
     * The honest failure message for a part file that is definitely
     * not media, or null when the kind is media or unknown. [role] is
     * "video" or "audio" so the message names the stream that is bad.
     */
    fun notMediaReason(kind: Kind, role: String): String? = when (kind) {
        Kind.HTML ->
            "downloaded $role file is a web page, not a video (sign-in required or link expired)"
        Kind.JSON ->
            "downloaded $role file is a server error message, not a video (sign-in required or link expired)"
        Kind.XML ->
            "downloaded $role file is an XML document, not a video (sign-in required or link expired)"
        Kind.TEXT ->
            "downloaded $role file is plain text, not a video (sign-in required or link expired)"
        Kind.EMPTY ->
            "downloaded $role file is empty (sign-in required or link expired)"
        else -> null
    }

    /** Classifies [file] by its first bytes. Missing / unreadable files
     *  sniff as [Kind.EMPTY] when they have no bytes, [Kind.UNKNOWN]
     *  when they cannot be read at all. */
    fun sniff(file: File): Kind {
        if (!file.isFile) return Kind.EMPTY
        if (file.length() == 0L) return Kind.EMPTY
        val buf = ByteArray(SNIFF_BYTES)
        val read = runCatching {
            file.inputStream().use { it.read(buf) }
        }.getOrNull() ?: return Kind.UNKNOWN
        if (read <= 0) return Kind.EMPTY
        return sniff(buf, read)
    }

    /**
     * The core classifier, over the first [length] bytes of [bytes].
     * Order matters: binary signatures first, then "<?xml" before the
     * generic "<" HTML rule (an XML document starts with "<" too).
     */
    fun sniff(bytes: ByteArray, length: Int = bytes.size): Kind {
        if (length <= 0) return Kind.EMPTY
        val n = minOf(length, SNIFF_BYTES)
        // MP4 / M4A / MOV: "ftyp" box at offset 4.
        if (n >= 8 && bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        ) {
            return Kind.MP4
        }
        // WebM / MKV: EBML header 1A 45 DF A3.
        if (n >= 4 && bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte()
        ) {
            return Kind.WEBM
        }
        // MP3: "ID3" tag, or an MPEG frame sync (0xFF followed by a
        // byte whose top three bits are set).
        if (n >= 3 && bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() &&
            bytes[2] == '3'.code.toByte()
        ) {
            return Kind.MP3
        }
        if (n >= 2 && bytes[0] == 0xFF.toByte() &&
            (bytes[1].toInt() and 0xE0) == 0xE0
        ) {
            return Kind.MP3
        }
        // Text-based kinds: strip a UTF-8 BOM and leading whitespace,
        // then look at the first characters (ASCII-decoded; non-ASCII
        // bytes become U+FFFD, which cannot match any prefix below).
        var start = 0
        if (n >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            start = 3
        }
        while (start < n && isWhitespaceByte(bytes[start])) start++
        if (start >= n) return Kind.TEXT // only whitespace / BOM
        val head = String(bytes, start, minOf(n - start, 64), Charsets.US_ASCII)
        val lower = head.lowercase()
        if (lower.startsWith("<?xml")) return Kind.XML
        if (lower.startsWith("<!doctype") || lower.startsWith("<html") ||
            lower.startsWith("<head") || lower.startsWith("<body") ||
            lower.startsWith("<")
        ) {
            return Kind.HTML
        }
        if (lower.startsWith("{")) return Kind.JSON
        // Printable ASCII (plus tab / LF / CR) across the whole sniffed
        // window: plain text, not a binary container.
        var allPrintable = true
        for (i in 0 until n) {
            val b = bytes[i].toInt() and 0xFF
            if (!(b == 0x09 || b == 0x0A || b == 0x0D || (b in 0x20..0x7E))) {
                allPrintable = false
                break
            }
        }
        if (allPrintable) return Kind.TEXT
        return Kind.UNKNOWN
    }

    private fun isWhitespaceByte(b: Byte): Boolean {
        val v = b.toInt() and 0xFF
        return v == 0x20 || v == 0x09 || v == 0x0A || v == 0x0D
    }
}
