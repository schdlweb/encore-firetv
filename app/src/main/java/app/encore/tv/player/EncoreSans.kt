package app.encore.tv.player

import android.content.Context
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import app.encore.tv.R

/**
 * The app's own subtitle font. Plain subtitles use it; styled (ASS) ones keep the fonts and look their
 * release gave them, and get it only where a font they ask for didn't come with the file.
 */
object EncoreSans {
    /** Text height as a share of the screen's: about what Netflix uses on a TV. */
    const val SIZE = 0.045f
    /** Encore Sans's line is 1.33 times its text size, and that's what styled files count in. */
    private const val LINE = 1.33f
    private const val NAME = "Encore Sans"
    /** What styled subtitles usually call their dialogue style. */
    private val dialogue = setOf("default", "main", "dialogue", "dialog")

    @Volatile private var face: Typeface? = null
    fun typeface(context: Context): Typeface? =
        face ?: runCatching { ResourcesCompat.getFont(context, R.font.encore_sans) }.getOrNull()?.also { face = it }

    /**
     * Plain subtitles the same size whatever the film's shape. The subtitle view covers only the picture, so
     * a share of its height made text in a 2.39:1 film a quarter smaller than in one that fills the screen.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun sizeByScreen(player: android.view.View, subtitles: androidx.media3.ui.SubtitleView) {
        player.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            if (bottom > top) subtitles.setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, (bottom - top) * SIZE)
        }
    }

    /** The font files, for libass. */
    fun files(context: Context): List<Pair<String, ByteArray>> =
        listOf("EncoreSans-Regular.ttf" to R.font.encoresans_regular, "EncoreSans-Italic.ttf" to R.font.encoresans_italic,
            "EncoreSans-Bold.ttf" to R.font.encoresans_bold, "EncoreSans-BoldItalic.ttf" to R.font.encoresans_bolditalic)
            .mapNotNull { (name, id) -> runCatching { name to context.resources.openRawResource(id).use { it.readBytes() } }.getOrNull() }

    /** Styles for anything but speech keep their size, even in the dialogue's font. */
    private val notDialogue = Regex("sign|title|song|kara|lyric|romaji|kanji|credit|logo|disclaimer|eyecatch|caption|insert|next|(^|[^a-z])(op|ed)[0-9]*([^a-z]|$)")

    /** Families every Fire TV has. */
    private val onTheTV = listOf("verdana", "roboto", "noto sans", "noto serif", "droid sans", "dancing script", "source code pro", "amazon ember")

    /**
     * Styled subtitles as their release made them, but for two things: a style whose font isn't among
     * [fonts] (lowercase names) gets Encore Sans, and dialogue is no larger than [SIZE], its edge and
     * shadow shrunk along. Releases split dialogue over several styles (Default, Italics, Top, Flashback…),
     * so every style in the main one's font counts.
     */
    fun restyle(ass: String, fonts: Set<String>): String {
        // Sizes are in the script's own units; 288 is the format's default height.
        val height = Regex("(?im)^\\s*PlayResY\\s*:\\s*(\\d+)").find(ass)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it > 0 } ?: 288f
        val largest = height * SIZE * LINE
        val lines = ass.split("\n")

        var columns = emptyList<String>()
        /** A Style line's values by column, or null for any other line. */
        fun style(raw: String): MutableList<String>? {
            val line = raw.trimEnd('\r')
            if (line.startsWith("Format:", true)) {
                val c = line.substringAfter(":").split(",").map { it.trim().lowercase() }
                if ("fontname" in c) columns = c
            }
            if (!line.startsWith("Style:", true) || columns.isEmpty()) return null
            return line.substringAfter(":").split(",").toMutableList().takeIf { it.size >= columns.size }
        }
        fun MutableList<String>.value(column: String) = getOrNull(columns.indexOf(column))?.trim()
        fun MutableList<String>.put(column: String, v: String) { columns.indexOf(column).takeIf { it >= 0 }?.let { this[it] = v } }
        fun MutableList<String>.styleName() = value("name").orEmpty().trimStart('*').lowercase()
        // A leading @ asks for the font turned for vertical text.
        fun MutableList<String>.font() = value("fontname").orEmpty().trimStart('@').lowercase()

        val spoken = lines.mapNotNull { raw -> style(raw)?.takeIf { it.styleName() in dialogue }?.font() }.toSet()
        columns = emptyList()
        return lines.joinToString("\n") { raw ->
            val v = style(raw) ?: return@joinToString raw
            val name = v.styleName(); val font = v.font()
            var changed = false
            if (font !in fonts && onTheTV.none { font == it || font.startsWith("$it ") }) { v.put("fontname", NAME); changed = true }
            val scale = (v.value("scaley")?.toFloatOrNull() ?: 100f) / 100
            val size = v.value("fontsize")?.toFloatOrNull()
            if ((name in dialogue || (font in spoken && !notDialogue.containsMatchIn(name))) && size != null && scale > 0 && size * scale > largest) {
                val fitted = largest / scale
                v.put("fontsize", number(fitted))
                for (c in listOf("outline", "shadow")) v.value(c)?.toFloatOrNull()?.let { v.put(c, number(it * fitted / size)) }
                changed = true
            }
            if (changed) "Style:" + v.joinToString(",") else raw
        }
    }

    private fun number(f: Float) = "%.2f".format(java.util.Locale.ROOT, f)
}
