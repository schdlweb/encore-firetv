package io.github.peerless2012.ass.media

import java.nio.ByteBuffer

/** (Encore) The names a font file can be asked for by, lowercase: what libass matches a style's font against. */
object FontNames {
    private const val COLLECTION = 0x74746366 // "ttcf"
    private const val NAME = 0x6E616D65 // "name"
    private val wanted = setOf(1, 4, 6, 16) // family, full name, PostScript name, typographic family

    fun of(font: ByteArray): Set<String> {
        val out = HashSet<String>()
        // A damaged font counts for whatever names were read before the damage.
        runCatching {
            val b = ByteBuffer.wrap(font)
            fun u16(at: Int) = b.getShort(at).toInt() and 0xFFFF
            val starts = if (b.getInt(0) == COLLECTION) (0 until b.getInt(8).coerceAtMost(64)).map { b.getInt(12 + 4 * it) } else listOf(0)
            for (start in starts) for (t in 0 until u16(start + 4)) {
                val entry = start + 12 + 16 * t
                if (b.getInt(entry) != NAME) continue
                val table = b.getInt(entry + 8)
                val strings = table + u16(table + 4)
                for (n in 0 until u16(table + 2)) {
                    val r = table + 6 + 12 * n
                    if (u16(r + 6) !in wanted) continue
                    // Platform 1 is old Mac text, the others UTF-16.
                    val text = String(font, strings + u16(r + 10), u16(r + 8), if (u16(r) == 1) Charsets.ISO_8859_1 else Charsets.UTF_16BE)
                    text.trim().lowercase().takeIf { it.isNotEmpty() }?.let { out += it }
                }
            }
        }
        return out
    }
}
