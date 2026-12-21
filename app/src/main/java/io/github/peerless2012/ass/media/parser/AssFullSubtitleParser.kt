package io.github.peerless2012.ass.media.parser

import androidx.media3.common.util.UnstableApi
import io.github.peerless2012.ass.AssTrack
import io.github.peerless2012.ass.media.AssHandler

/**
 * Ass full subtitle parser.
 */
@UnstableApi
class AssFullSubtitleParser(
    assHandler: AssHandler,
    track: AssTrack,
    private val trackId: String? = null,
) : AssSubtitleParser(assHandler, track, false) {

    override fun onParse(data: ByteArray, offset: Int, length: Int) {
        val styled = assHandler.restyled(data, offset, length)
        track.readBuffer(styled, 0, styled.size)
        assHandler.pool.readBuffer(trackId, styled, 0, styled.size) // (Encore) the pre-rendering copies too
    }

}