package app.encore.tv

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import app.encore.tv.addon.StreamItem
import app.encore.tv.player.EncoreSans
import app.encore.tv.player.qualityTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class PlayerChecks {
    private fun stream(file: String) = StreamItem("A", null, null, "u", null, null, null, null, file, null, emptyMap())
    private fun video(w: Int, h: Int, transfer: Int = C.COLOR_TRANSFER_SDR, mime: String = MimeTypes.VIDEO_H265) = Format.Builder().setSampleMimeType(mime)
        .setWidth(w).setHeight(h).setColorInfo(ColorInfo.Builder().setColorTransfer(transfer).build()).build()
    private fun audio(channels: Int, mime: String = MimeTypes.AUDIO_E_AC3, label: String? = null) =
        Format.Builder().setSampleMimeType(mime).setChannelCount(channels).setLabel(label).build()

    @Test fun `buffered clock only trips after ten continuous stationary seconds`() {
        val clock = app.encore.tv.player.PlaybackClock()
        /** Checks as often as the player does, up to and including [to]; true if it tripped. */
        fun until(from: Long, to: Long, position: Long, eligible: Boolean) = (from..to step 250).count { clock.stalled(it, position, eligible) } > 0
        assertEquals(false, until(0, 9500, 100, true))
        assertEquals(false, until(9750, 19500, 200, true)) // moved: counts afresh
        assertEquals(false, until(19750, 30000, 200, false))
        assertEquals(false, until(30250, 40000, 200, true))
        assertEquals(true, clock.stalled(40250, 200, true))
    }

    @Test fun tags() {
        assertEquals(listOf("4K", "HDR10", "7.1"), qualityTags(video(3840, 1600, C.COLOR_TRANSFER_ST2084), audio(8, MimeTypes.AUDIO_DTS_HD), stream("A.2160p.BluRay.REMUX.mkv")))
        assertEquals(listOf("4K", "Dolby Vision", "Atmos"), qualityTags(video(3840, 2160, mime = MimeTypes.VIDEO_DOLBY_VISION), audio(6), stream("A.2160p.WEB-DL.DDP5.1.Atmos.mkv")))
        assertEquals(listOf("1080p", "5.1"), qualityTags(video(1920, 800), audio(6), stream("A.mkv")))
        assertEquals(listOf("720p"), qualityTags(video(1280, 720), audio(2, MimeTypes.AUDIO_AAC), stream("Webster.mkv")))
        assertEquals(listOf("480p"), qualityTags(video(720, 480), null, stream("A.HDTV.mkv")))
        assertEquals(emptyList<String>(), qualityTags(null, null, stream("A.mkv")))
        // Where the release came from isn't shown, even when it's all that's known.
        for (source in listOf("REMUX", "BluRay", "BDRip", "WEB-DL", "WEBRip", "HDTV", "WEB"))
            assertEquals(source, emptyList<String>(), qualityTags(null, null, stream("A.$source.mkv")))
    }

    private val format = "Format: Name, Fontname, Fontsize, OutlineColour, BackColour, Bold, Italic, BorderStyle, Outline, Shadow"
    private fun styles(height: Int, vararg lines: String) =
        "[Script Info]\r\nScaledBorderAndShadow: yes\r\nPlayResY: $height\r\n[V4+ Styles]\r\n$format\r\n" + lines.joinToString("\r\n") + "\r\n[Events]\r\nFormat: Layer, Text\r\nDialogue: 0,Style: Default,Arial"
    private fun restyled(height: Int, fonts: Set<String>, vararg lines: String) =
        EncoreSans.restyle(styles(height, *lines), fonts).lines().map { it.trimEnd() }.filter { it.startsWith("Style:") }

    /** The style names Crunchyroll's files use: one scene switches between several, so none may look different. */
    @Test fun `styled subtitles keep the font they came with`() {
        fun s(name: String, size: String = "24", edge: String = "2,1", font: String = "Trebuchet MS") = "Style: $name,$font,$size,&H0,&H82,-1,0,1,$edge"
        val have = setOf("trebuchet ms")
        val spoken = arrayOf("Default", "italics", "italicstop", "Top Italics", "flashback", "overlap", "Opera Ghost")
        // Only the size changes, edge and shadow along with it.
        assertEquals(spoken.map { s(it, "21.55", "1.80,0.90") }, restyled(360, have, *spoken.map { s(it) }.toTypedArray()))
        val kept = listOf("Ep_Title", "Next_Time", "cr_sign_1", "Sign_Default", "OP", "ED1", "OP2-Romaji", "Song").map { s(it) }
        assertEquals(kept, restyled(360, have, s("Default"), *kept.toTypedArray()).drop(1))
        assertEquals("small enough already: not a character changes", styles(720, s("Default")), EncoreSans.restyle(styles(720, s("Default")), have))
    }

    @Test fun `a missing font becomes Encore Sans`() {
        val lines = arrayOf("Style: Default,Arial,24,&H0,&H0,-1,0,1,2,1", "Style: Sign,@Gandhi Sans,24,&H0,&H0,0,0,1,2,1", "Style: Note,Roboto Medium,24,&H0,&H0,0,0,1,2,1")
        assertEquals(listOf("Encore Sans", "@Gandhi Sans", "Roboto Medium"), restyled(720, setOf("gandhi sans"), *lines).map { it.split(",")[1] })
        assertEquals("Encore Sans", restyled(720, emptySet(), *lines)[1].split(",")[1])
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        assertEquals(4, EncoreSans.files(ctx).size); assertNotNull(EncoreSans.typeface(ctx))
        // Names are read from the font itself, not its file name.
        EncoreSans.files(ctx).forEach { (file, data) -> org.junit.Assert.assertTrue(file, "encore sans" in io.github.peerless2012.ass.media.FontNames.of(data)) }
        assertEquals(emptySet<String>(), io.github.peerless2012.ass.media.FontNames.of(ByteArray(40) { 7 }))
    }

    @Test fun `plain subtitles are the same size in every film`() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        fun size(aspect: Float): Pair<Int, Float> {
            val player = androidx.media3.ui.PlayerView(ctx)
            val subtitles = player.subtitleView!!
            EncoreSans.sizeByScreen(player, subtitles)
            player.findViewById<androidx.media3.ui.AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame).setAspectRatio(aspect)
            fun exactly(px: Int) = android.view.View.MeasureSpec.makeMeasureSpec(px, android.view.View.MeasureSpec.EXACTLY)
            player.measure(exactly(1920), exactly(1080)); player.layout(0, 0, 1920, 1080)
            fun field(name: String) = subtitles.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(subtitles)
            assertEquals("in pixels, not a share of the picture", 2, field("defaultTextSizeType")) // Cue.TEXT_SIZE_TYPE_ABSOLUTE
            return subtitles.height to field("defaultTextSize") as Float
        }
        val full = size(16 / 9f); val wide = size(2.39f)
        assertEquals(1080, full.first); assertEquals(803, wide.first) // the picture really is shorter
        assertEquals(48.6f, full.second, 0.1f); assertEquals(full.second, wide.second, 0.1f)
    }

    @Test fun `one press skips, pressing again or holding scrubs`() {
        val tap = app.encore.tv.player.SkipTap()
        fun press(t: Long, held: Boolean = false, scrubbing: Boolean = false) = tap.isSkip(t, held, scrubbing, at = t * 10)
        assertEquals(true, press(10_000)); assertEquals(false, press(10_400)) // a second press soon after
        assertEquals("Back undoes the skip too", 100_000L, tap.startedFrom(10_400))
        assertEquals(true, press(12_000)); assertEquals(true, press(14_000)) // unhurried presses each skip
        assertEquals(false, press(14_400, held = true)); assertEquals(false, press(20_000, scrubbing = true))
        assertEquals(null, tap.startedFrom(20_000))
    }

    /** However far apart keyframes are, a skip lands on one, and never on the one it's leaving. */
    @Test fun `skips land on a keyframe the right way`() {
        val forward = androidx.media3.exoplayer.SeekParameters(2_500_000, Long.MAX_VALUE)
        val back = androidx.media3.exoplayer.SeekParameters(Long.MAX_VALUE, 2_500_000)
        fun s(x: Int) = x * 1_000_000L
        // At 100 s with keyframes every 20 s (wide), then every 2 s.
        assertEquals(s(120), forward.resolveSeekPositionUs(s(105), s(100), s(120)))
        assertEquals(s(80), back.resolveSeekPositionUs(s(95), s(80), s(100)))
        assertEquals(s(104), forward.resolveSeekPositionUs(s(105), s(104), s(106)))
        assertEquals(s(94), back.resolveSeekPositionUs(s(95), s(94), s(96)))
    }

    @Test fun `sound counts as stuck after 10 s of standing still, never after sleep or a pause`() {
        val clock = app.encore.tv.player.PlaybackClock()
        var now = 0L
        fun run(ms: Long, moving: Boolean = false, eligible: Boolean = true, from: Long = 5000): Boolean {
            var hit = false
            repeat((ms / 250).toInt()) { now += 250; if (clock.stalled(now, if (moving) now else from, eligible)) hit = true }
            return hit
        }
        assertFalse(run(60_000, moving = true))
        assertFalse(run(9_000)); assertFalse(run(60_000, eligible = false)); assertFalse(run(9_000))
        now += 3_600_000 // the stick slept for an hour, with nothing checking the clock
        assertFalse("waking up", run(5_000))
        assertTrue(run(6_000))
    }

    @Test fun `the stereo retry can mix every layout`() {
        for (channels in 1..8) {
            val mix = app.encore.tv.player.stereoMix()
            val out = mix.configure(androidx.media3.common.audio.AudioProcessor.AudioFormat(48000, channels, C.ENCODING_PCM_16BIT))
            if (channels != 2) assertEquals("$channels channels", 2, out.channelCount)
            mix.flush()
            if (!mix.isActive) continue
            // By Android's order for each layout: which speaker each channel belongs to.
            val sides = mapOf(1 to "c", 3 to "lrc", 4 to "lrlr", 5 to "lrclr", 6 to "lrcclr", 7 to "lrcclrc", 8 to "lrcclrlr").getValue(channels)
            for (only in 0 until channels) {
                val input = java.nio.ByteBuffer.allocateDirect(channels * 2).order(java.nio.ByteOrder.nativeOrder())
                for (c in 0 until channels) input.putShort(if (c == only) 20_000 else 0)
                input.flip(); mix.queueInput(input)
                val o = mix.output
                val l = o.short.toInt(); val r = o.short.toInt()
                val heard = when { l > 1000 && l == r -> 'c'; l > 1000 && r == 0 -> 'l'; r > 1000 && l == 0 -> 'r'; else -> '?' }
                assertEquals("channel $only of $channels ($l, $r)", sides[only], heard)
            }
        }
    }
}
