@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.encore.tv.player

import android.content.Context
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

internal fun isAudioFailure(e: PlaybackException): Boolean = when (e.errorCode) {
    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED -> true
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
        (e as? ExoPlaybackException)?.let {
            MimeTypes.isAudio(it.rendererFormat?.sampleMimeType) || it.rendererName?.contains("Audio") == true
        } == true
    else -> false
}

/**
 * Turns any layout up to 7.1 into stereo, with headroom for several channels peaking at once.
 * Not Media3's createForConstantPower: 1.8.0 lists its 3 to 6 channel mixes by output but reads them
 * by input, which puts dialogue in the left speaker only.
 */
internal fun stereoMix(): ChannelMixingAudioProcessor {
    val left = floatArrayOf(1f, 0f)
    val right = floatArrayOf(0f, 1f)
    val center = floatArrayOf(.707f, .707f)
    val bass = floatArrayOf(.5f, .5f)
    val backLeft = floatArrayOf(.707f, 0f)
    val backRight = floatArrayOf(0f, .707f)
    val mix = ChannelMixingAudioProcessor()
    fun put(scale: Float, vararg channels: FloatArray) = mix.putChannelMixingMatrix(
        ChannelMixingMatrix(channels.size, 2, channels.flatMap { it.toList() }.toFloatArray()).scaleBy(scale))
    // In Android's channel order for each layout.
    put(1f, center)
    put(1f, left, right)
    put(.5f, left, right, center)
    put(.5f, left, right, backLeft, backRight)
    put(.5f, left, right, center, backLeft, backRight)
    put(.5f, left, right, center, bass, backLeft, backRight)
    put(.4f, left, right, center, bass, backLeft, backRight, floatArrayOf(.5f, .5f))
    put(.4f, left, right, center, bass, backLeft, backRight, floatArrayOf(.5f, 0f), floatArrayOf(0f, .5f))
    return mix
}

/** Only used for the second attempt. Decode even if HDMI advertises passthrough. */
internal class StereoRenderers(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
        val output = DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(stereoMix())).build()
        return object : ForwardingAudioSink(output) {
            override fun supportsFormat(format: Format) =
                format.sampleMimeType == MimeTypes.AUDIO_RAW && super.supportsFormat(format)

            override fun getFormatSupport(format: Format) =
                if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
                else AudioSink.SINK_FORMAT_UNSUPPORTED
        }
    }
}

/** A full audio buffer can stall indefinitely even while Media3 says it is playing. */
internal class PlaybackClock {
    private var last = Long.MIN_VALUE
    private var since = 0L
    private var checked = 0L

    fun stalled(now: Long, position: Long, eligible: Boolean): Boolean {
        // Asleep, or the app was held up: that time says nothing about the sound.
        val missed = now - checked > 2_000L
        checked = now
        if (!eligible || missed || last != position) {
            last = if (eligible) position else Long.MIN_VALUE
            since = now
            return false
        }
        return now - since >= 10_000L
    }
}
