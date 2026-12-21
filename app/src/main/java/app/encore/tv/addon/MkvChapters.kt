package app.encore.tv.addon

import app.encore.tv.addon.Http.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Reads a Matroska file's chapter names and start times over HTTP with two small range
 * requests (ExoPlayer doesn't expose MKV chapters). Used to find "Opening"/"Ending" chapters,
 * which are exact for the release being played.
 */
object MkvChapters {
    private val client = Http.client.newBuilder().callTimeout(12, TimeUnit.SECONDS).build()

    private const val SEGMENT = 0x18538067L
    private const val SEEK_HEAD = 0x114D9B74L
    private const val SEEK = 0x4DBBL
    private const val SEEK_ID = 0x53ABL
    private const val SEEK_POSITION = 0x53ACL
    private const val CHAPTERS = 0x1043A770L
    private const val EDITION = 0x45B9L
    private const val ATOM = 0xB6L
    private const val TIME_START = 0x91L
    private const val DISPLAY = 0x80L
    private const val STRING = 0x85L
    private const val CLUSTER = 0x1F43B675L

    data class Chapter(val title: String, val time: Double)

    suspend fun read(url: String, headers: Map<String, String>, headBytes: Int = 128 * 1024): List<Chapter> =
        withContext(Dispatchers.IO) { readOnIO(url, headers, headBytes) }

    private suspend fun readOnIO(url: String, headers: Map<String, String>, headBytes: Int): List<Chapter> = runCatching {
        val head = fetch(url, headers, 0, headBytes) ?: return emptyList()
        // EBML header, then the Segment.
        var p = 0
        val (ebmlId, a) = readId(head, p) ?: return emptyList()
        if (ebmlId != 0x1A45DFA3L) return emptyList()
        val (ebmlSize, b) = readSize(head, a) ?: return emptyList()
        p = b + ebmlSize.toInt()
        val (segId, c) = readId(head, p) ?: return emptyList()
        if (segId != SEGMENT) return emptyList()
        val (_, segData) = readSize(head, c) ?: return emptyList()

        var chaptersAt: Long? = null
        var q = segData
        while (q < head.size) {
            val (id, d) = readId(head, q) ?: break
            val (size, e) = readSize(head, d) ?: break
            when (id) {
                SEEK_HEAD -> chaptersAt = chaptersAt ?: seekPosition(head, e, minOf(head.size, e + size.toInt()))
                CHAPTERS -> if (e + size <= head.size) return parseChapters(head, e, e + size.toInt())
                CLUSTER -> break
            }
            if (size < 0 || e + size > Int.MAX_VALUE) break
            q = e + size.toInt()
        }
        val at = chaptersAt ?: return emptyList()
        // Read the Chapters element where the SeekHead says it is.
        val probe = fetch(url, headers, segData + at, 16 * 1024) ?: return emptyList()
        val (id, d) = readId(probe, 0) ?: return emptyList()
        if (id != CHAPTERS) return emptyList()
        val (size, e) = readSize(probe, d) ?: return emptyList()
        if (size > 2_000_000) return emptyList()
        val body = if (e + size <= probe.size) probe else fetch(url, headers, segData + at, e + size.toInt()) ?: return emptyList()
        parseChapters(body, e, minOf(body.size, e + size.toInt()))
    }.getOrDefault(emptyList())

    private fun seekPosition(b: ByteArray, start: Int, end: Int): Long? {
        var p = start
        while (p < end) {
            val (id, d) = readId(b, p) ?: return null
            val (size, e) = readSize(b, d) ?: return null
            if (id == SEEK) {
                var seekId: Long? = null
                var pos: Long? = null
                var r = e
                while (r < e + size) {
                    val (cid, f) = readId(b, r) ?: break
                    val (csize, g) = readSize(b, f) ?: break
                    when (cid) {
                        SEEK_ID -> seekId = uint(b, g, csize.toInt())
                        SEEK_POSITION -> pos = uint(b, g, csize.toInt())
                    }
                    r = g + csize.toInt()
                }
                if (seekId == CHAPTERS && pos != null) return pos
            }
            p = e + size.toInt()
        }
        return null
    }

    private fun parseChapters(b: ByteArray, start: Int, end: Int): List<Chapter> {
        // The first edition only (the default cut).
        var p = start
        while (p < end) {
            val (id, d) = readId(b, p) ?: break
            val (size, e) = readSize(b, d) ?: break
            if (id == EDITION) {
                val out = mutableListOf<Chapter>()
                var q = e
                while (q < e + size) {
                    val (aid, f) = readId(b, q) ?: break
                    val (asize, g) = readSize(b, f) ?: break
                    if (aid == ATOM) atom(b, g, g + asize.toInt())?.let { out += it }
                    q = g + asize.toInt()
                }
                return out.sortedBy { it.time }
            }
            p = e + size.toInt()
        }
        return emptyList()
    }

    private fun atom(b: ByteArray, start: Int, end: Int): Chapter? {
        var time: Long? = null
        var title: String? = null
        var p = start
        while (p < end) {
            val (id, d) = readId(b, p) ?: break
            val (size, e) = readSize(b, d) ?: break
            when (id) {
                TIME_START -> time = uint(b, e, size.toInt())
                DISPLAY -> if (title == null) {
                    var q = e
                    while (q < e + size) {
                        val (sid, f) = readId(b, q) ?: break
                        val (ssize, g) = readSize(b, f) ?: break
                        if (sid == STRING) title = String(b, g, ssize.toInt(), Charsets.UTF_8).trimEnd('\u0000')
                        q = g + ssize.toInt()
                    }
                }
            }
            p = e + size.toInt()
        }
        return if (time != null) Chapter(title ?: "", time / 1e9) else null
    }

    // MARK: EBML

    private fun readId(b: ByteArray, p: Int): Pair<Long, Int>? {
        if (p >= b.size) return null
        val first = b[p].toInt() and 0xFF
        val len = Integer.numberOfLeadingZeros(first) - 23
        if (len !in 1..4 || p + len > b.size) return null
        var v = 0L
        for (i in 0 until len) v = (v shl 8) or (b[p + i].toLong() and 0xFF)
        return v to p + len
    }

    private fun readSize(b: ByteArray, p: Int): Pair<Long, Int>? {
        if (p >= b.size) return null
        val first = b[p].toInt() and 0xFF
        val len = Integer.numberOfLeadingZeros(first) - 23
        if (len !in 1..8 || p + len > b.size) return null
        var v = (first and (0xFF shr len)).toLong()
        for (i in 1 until len) v = (v shl 8) or (b[p + i].toLong() and 0xFF)
        // All ones = unknown size (live streams); treat as "to the end of what we have".
        if (v == (1L shl (7 * len)) - 1) v = (b.size - p - len).toLong()
        return v to p + len
    }

    private fun uint(b: ByteArray, p: Int, len: Int): Long {
        var v = 0L
        for (i in 0 until len) if (p + i < b.size) v = (v shl 8) or (b[p + i].toLong() and 0xFF)
        return v
    }

    private suspend fun fetch(url: String, headers: Map<String, String>, from: Long, length: Int): ByteArray? {
        val req = Request.Builder().url(url).header("Range", "bytes=$from-${from + length - 1}").header("User-Agent", "Encore/1.0")
            .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        return client.newCall(req).await().use { r ->
            if (r.code != 206 && !(r.code == 200 && from == 0L)) return@use null
            withContext(Dispatchers.IO) {
                val src = r.body?.source() ?: return@withContext null
                val buf = okio.Buffer()
                while (buf.size < length && src.read(buf, (length - buf.size).coerceAtMost(65536)) != -1L) Unit
                buf.readByteArray(minOf(buf.size, length.toLong()))
            }
        }
    }
}
