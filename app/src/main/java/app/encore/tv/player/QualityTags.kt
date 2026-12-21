package app.encore.tv.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import app.encore.tv.addon.StreamItem

/** Short labels for what's actually playing, e.g. 4K · Dolby Vision · BluRay · 5.1 (Mac: qualityTags). */
@OptIn(UnstableApi::class)
fun qualityTags(video: Format?, audio: Format?, stream: StreamItem): List<String> = buildList {
    if (video != null && video.width > 0) {
        val w = video.width; val h = video.height
        // By width too, so scope films (3840×1600) still count as 4K.
        add(when {
            w >= 3200 || h >= 1800 -> "4K"
            w >= 1800 || h >= 1000 -> "1080p"
            w >= 1200 || h >= 700 -> "720p"
            else -> "${h}p"
        })
    }
    val codecs = video?.codecs.orEmpty()
    when {
        video == null -> {}
        video.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION || codecs.startsWith("dvh") || codecs.startsWith("dva") -> add("Dolby Vision")
        video.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> add("HDR10")
        video.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> add("HLG")
    }
    stream.sourceTag?.let { add(it) }
    if (audio != null) {
        val mime = audio.sampleMimeType.orEmpty()
        val file = listOfNotNull(stream.filename, stream.description, stream.title).joinToString(" ")
        // Matroska doesn't say Atmos for E-AC-3 and TrueHD, so the file's name counts for those.
        val atmos = mime == MimeTypes.AUDIO_E_AC3_JOC || audio.label.orEmpty().contains("atmos", true) ||
            (mime in listOf(MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_TRUEHD) && audio.channelCount >= 6 && file.contains("atmos", true))
        if (atmos) add("Atmos") else when (audio.channelCount) { 6 -> add("5.1"); 7 -> add("6.1"); 8 -> add("7.1") }
    }
}
