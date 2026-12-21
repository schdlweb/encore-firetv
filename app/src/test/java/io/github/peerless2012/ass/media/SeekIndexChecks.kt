package io.github.peerless2012.ass.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser
import io.github.peerless2012.ass.media.extractor.VideoCuesExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

/** seek-index.mkv: 20 s, a keyframe every 5 s, subtitle lines at 6.5, 7.2 and 13 s. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@androidx.annotation.OptIn(UnstableApi::class)
class SeekIndexChecks {
    private val file = javaClass.getResourceAsStream("/seek-index.mkv")!!.readBytes()

    private fun seekMap(extractor: Extractor): SeekMap {
        var map: SeekMap? = null
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int) = DiscardingTrackOutput()
            override fun endTracks() {}
            override fun seekMap(m: SeekMap) { map = m }
        })
        var at = 0
        val source = DataReader { b, off, len ->
            if (at >= file.size) C.RESULT_END_OF_INPUT else minOf(len, file.size - at).also { file.copyInto(b, off, at, at + it); at += it }
        }
        var input = DefaultExtractorInput(source, 0, file.size.toLong())
        val holder = PositionHolder()
        while (map == null) when (extractor.read(input, holder)) {
            Extractor.RESULT_SEEK -> { at = holder.position.toInt(); input = DefaultExtractorInput(source, holder.position, file.size.toLong()) }
            Extractor.RESULT_END_OF_INPUT -> break
        }
        return map!!
    }

    /** The places either side of [seconds] it would start from, in tenths of a second. */
    private fun SeekMap.around(seconds: Double) = getSeekPoints((seconds * 1e6).toLong()).let { listOf(it.first, it.second) }.map { (it.timeUs / 1e5).roundToInt() }

    @Test fun `seeks land where the picture can start`() {
        val ours = seekMap(VideoCuesExtractor(SubtitleParser.Factory.UNSUPPORTED))
        assertTrue(ours.isSeekable)
        for (s in listOf(5.5, 6.8, 7.5, 9.0)) assertEquals(listOf(50, 100), ours.around(s))
        assertEquals(listOf(100, 150), ours.around(13.2))
    }

    /** Why it's needed: if this fails, ExoPlayer does it itself now and VideoCuesExtractor can go. */
    @Test fun `ExoPlayer alone would land on subtitle lines`() {
        assertEquals(listOf(65, 72), seekMap(MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED)).around(6.8))
    }
}
