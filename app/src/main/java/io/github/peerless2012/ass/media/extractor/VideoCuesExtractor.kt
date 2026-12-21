package io.github.peerless2012.ass.media.extractor

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.mkv.EbmlProcessor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser

/**
 * (Encore) Seeks only to the video's own entries in an MKV's index.
 *
 * The index also lists nearly every subtitle line, and ExoPlayer takes each entry for a place the video can
 * start. It can't start at those: the sound played from there while the picture stood still until the next
 * keyframe, up to 10 seconds on.
 */
@OptIn(UnstableApi::class)
open class VideoCuesExtractor(subtitleParserFactory: SubtitleParser.Factory, flags: Int = 0) : MatroskaExtractor(subtitleParserFactory, flags) {
    private class Cue(val time: Long, val cluster: Long, val track: Long)

    private var number = -1L
    private var type = -1L
    private val videoTracks = HashSet<Long>()

    private val cues = ArrayList<Cue>()
    private var time = -1L
    private var track = -1L
    private var cluster = -1L

    override fun getElementType(id: Int): Int =
        if (id == ID_CUE_TRACK) EbmlProcessor.ELEMENT_TYPE_UNSIGNED_INT else super.getElementType(id)

    override fun startMasterElement(id: Int, contentPosition: Long, contentSize: Long) {
        when (id) {
            ID_TRACK_ENTRY -> { number = -1; type = -1 }
            ID_CUES -> cues.clear()
            ID_CUE_TRACK_POSITIONS -> { track = -1; cluster = -1 }
        }
        super.startMasterElement(id, contentPosition, contentSize)
    }

    override fun integerElement(id: Int, value: Long) {
        when (id) {
            ID_TRACK_NUMBER -> number = value
            ID_TRACK_TYPE -> type = value
            // Held back until the whole index is read.
            ID_CUE_TIME -> { time = value; return }
            ID_CUE_TRACK -> { track = value; return }
            ID_CUE_CLUSTER_POSITION -> { cluster = value; return }
        }
        super.integerElement(id, value)
    }

    override fun endMasterElement(id: Int) {
        when (id) {
            ID_TRACK_ENTRY -> if (type == TYPE_VIDEO) videoTracks += number
            ID_CUE_TRACK_POSITIONS -> if (time >= 0 && cluster >= 0) cues += Cue(time, cluster, track)
            ID_CUES -> {
                // No video entries at all: better some places to seek to than none.
                val usable = cues.filter { it.track in videoTracks }.ifEmpty { cues }.distinctBy { it.time }
                for (c in usable) {
                    super.startMasterElement(ID_CUE_POINT, 0, 0)
                    super.integerElement(ID_CUE_TIME, c.time)
                    super.integerElement(ID_CUE_CLUSTER_POSITION, c.cluster)
                }
                cues.clear()
            }
        }
        super.endMasterElement(id)
    }

    private companion object {
        const val ID_TRACK_ENTRY = 0xAE
        const val ID_TRACK_NUMBER = 0xD7
        const val ID_TRACK_TYPE = 0x83
        const val TYPE_VIDEO = 1L
        const val ID_CUES = 0x1C53BB6B
        const val ID_CUE_POINT = 0xBB
        const val ID_CUE_TIME = 0xB3
        const val ID_CUE_TRACK_POSITIONS = 0xB7
        const val ID_CUE_TRACK = 0xF7
        const val ID_CUE_CLUSTER_POSITION = 0xF1
    }
}
