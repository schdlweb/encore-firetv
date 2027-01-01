@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.encore.tv.player

import android.view.KeyEvent as AKeyEvent
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.animation.animateContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.outlined.Info
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import app.encore.tv.addon.Http
import app.encore.tv.addon.MkvChapters
import app.encore.tv.addon.SegmentService
import app.encore.tv.addon.SkipSegment
import app.encore.tv.addon.Video
import app.encore.tv.store.AppState
import app.encore.tv.store.CutoffRecovery
import app.encore.tv.store.PlaybackRequest
import app.encore.tv.store.TrackChoice
import app.encore.tv.ui.ListRow
import app.encore.tv.ui.Pill
import app.encore.tv.ui.PillKind
import app.encore.tv.ui.RemoteImage
import app.encore.tv.ui.Theme
import app.encore.tv.ui.glass
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.AssHandlerConfig
import io.github.peerless2012.ass.media.kt.withAssMkvSupport
import io.github.peerless2012.ass.media.kt.withAssSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import app.encore.tv.addon.Languages
import java.util.Locale

/** The panels the option bar opens (Netflix/Prime: one thing per panel, not one big menu). */
private enum class Panel(val title: String) {
    AUDIO("Audio"), SUBTITLES("Subtitles"), STREAMS("Streams"), EPISODES("Episodes"), SPEED("Playback Speed"), INFO("Stream Info")
}

private const val CONTROLS_TIMEOUT_MS = 5_000L
private const val PROMPT_MS = 8_000L
/** How long a file that's ready waits for its original language. */
private const val LANGUAGE_PATIENCE_MS = 2_000L

private fun audioFormats(tracks: Tracks) = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
internal fun audioLanguagesIn(tracks: Tracks): Set<String> =
    audioFormats(tracks).flatMap { g -> (0 until g.length).mapNotNull { Languages.main(g.getTrackFormat(it).language) } }.toSet()
internal fun playingLanguage(tracks: Tracks): String? =
    audioFormats(tracks).firstNotNullOfOrNull { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { Languages.main(g.getTrackFormat(it).language) } }
/** Nothing to decide: one language at most, or an anime already playing in Japanese. */
internal fun languageIsClear(tracks: Tracks, anime: Boolean) =
    audioLanguagesIn(tracks).size <= 1 || (anime && playingLanguage(tracks) == "ja")

/** What the Info panel shows, gathered from the player as it plays. */
private class Diagnostics {
    var videoDecoder by mutableStateOf<String?>(null)
    var audioDecoder by mutableStateOf<String?>(null)
    var droppedFrames by mutableIntStateOf(0)
    var bandwidthBps by mutableLongStateOf(0L)
}

/** Full-screen playback, driven by the remote the way TV streaming apps are. */
@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(state: AppState, req: PlaybackRequest) {
    val opening = remember(req) { StartTimer() }
    val ctx = LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val meta = req.meta
    val video = req.video
    val metaId = meta.id

    // libass renders ASS/SSA subtitles with their full styling (fonts embedded in the MKV, positions,
    // signs, karaoke) on an overlay above the video; other formats go through ExoPlayer's own renderer.
    // A small glyph cache: the stick has ~350 MB free, and the library's default is 128 MB.
    val assHandler = remember(req) {
        // Redraw every frame and pre-rendering on several cores are built into the vendored library
        // (io.github.peerless2012.ass.media: AssHandler, ParallelAssPool).
        AssHandler(AssRenderType.OVERLAY_OPEN_GL, AssHandlerConfig(glyphSize = 2000, cacheSize = 24, maxRenderPixels = 1920 * 1080)).apply {
            if (state.settings.encoreSans) { restyle = EncoreSans::restyle; ownFonts = { EncoreSans.files(ctx) } }
        }.also { opening.mark("subtitles") }
    }
    /** What's playing, in short: 4K, HDR10, 5.1… */
    var tags by remember(req) { mutableStateOf<List<String>>(emptyList()) }
    val diag = remember(req) { Diagnostics() }
    val sources = remember(req) {
        val dataSource = OkHttpDataSource.Factory(Http.client)
            .setUserAgent("Encore/1.0")
            .setDefaultRequestProperties(req.stream.requestHeaders)
        val assParsers = AssSubtitleParserFactory(assHandler)
        DefaultMediaSourceFactory(dataSource, DefaultExtractorsFactory().withAssMkvSupport(assParsers, assHandler))
            .setSubtitleParserFactory(assParsers)
    }
    val player = remember(req) {
        val renderers = (if (req.stereoRetry) StereoRenderers(ctx) else DefaultRenderersFactory(ctx))
            .setExtensionRendererMode(if (req.stereoRetry) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        // Start once 1 s is buffered (default 2.5 s):
        // a debrid link is usually fast enough that waiting longer only delays the picture. After a stall,
        // though, 5 s: starting again too soon runs dry again, over and over. The buffer is capped well
        // under the app's memory limit; it used to fill nearly all of it, which itself caused stalls.
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 50_000, 1_000, 5_000)
            .setTargetBufferBytes(120 * 1024 * 1024)
            .build()
        ExoPlayer.Builder(ctx)
            .setLoadControl(loadControl)
            .setRenderersFactory(renderers.withAssSupport(assHandler))
            .setMediaSourceFactory(sources)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            .build()
            .also {
                // Land on the nearest keyframe: decoding from a keyframe up to an exact time took the
                // stick seconds on 4K HEVC, and audio ran ahead over a frozen picture meanwhile.
                it.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
                assHandler.init(it)
                opening.mark("player")
            }
    }

    // Position lives in its own state, read only by the scrubber and derived values, so the 4×/s clock
    // doesn't recompose the whole screen.
    val position = remember(req) { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    /** Play or pause as asked for: a short stall doesn't change it, so the icon doesn't flicker. */
    var wantsPlay by remember { mutableStateOf(!req.paused) }
    var buffering by remember { mutableStateOf(true) }
    var controls by remember { mutableStateOf(false) }
    var lastInput by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var focusOptions by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<Panel?>(null) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var error by remember { mutableStateOf<String?>(null) }
    var audioStoppedAt by remember { mutableStateOf<Long?>(null) }
    var segments by remember { mutableStateOf<List<SkipSegment>>(emptyList()) }
    var skipped by remember { mutableStateOf(setOf<String>()) }
    var dismissed by remember { mutableStateOf(setOf<String>()) }
    var seekStreak by remember { mutableIntStateOf(0) }
    var lastSeekAt by remember { mutableLongStateOf(0L) }
    val taps = remember(req) { SkipTap() }
    var ended by remember { mutableStateOf(false) }
    var lastSaved by remember { mutableDoubleStateOf(0.0) }
    var reportedStart by remember { mutableStateOf(false) }
    var reportedPaused by remember { mutableStateOf<Boolean?>(null) }
    var lastReport by remember { mutableLongStateOf(0L) }
    var chapters by remember { mutableStateOf<List<MkvChapters.Chapter>?>(null) }
    var speed by remember { mutableStateOf(req.speed) }
    var pendingSeek by remember { mutableStateOf<Long?>(null) }
    // Prime Video-style scrubbing: ◀/▶ pause and preview; it plays from there a moment after the last
    // press (or right away on OK); Back goes back. Rewind/fast-forward scrub at 3 speeds.
    var trick by remember { mutableIntStateOf(0) } // -3..3: rewind / fast-forward speed, 0 = off
    var scrubOrigin by remember { mutableStateOf<Long?>(null) }
    var scrubWasPlaying by remember { mutableStateOf(false) }
    /** Where the paused picture already is while scrubbing: playing from there needs no second seek. */
    var previewed by remember { mutableStateOf<Long?>(null) }
    /** Where that picture really is: the keyframe nearest the spot asked for. What the bar shows. */
    var landed by remember { mutableStateOf<Long?>(null) }
    var firstFrame by remember { mutableStateOf(false) }
    /**
     * The file opens paused, under the loading screen, while its original language is still being looked
     * up (unless a language was picked for this title before): see where it's settled, below.
     */
    var holding by remember(req) {
        mutableStateOf(req.languageLookup != null && !req.replacing && req.recovery == null && state.watch.trackChoice(metaId)?.audio == null)
    }
    var noticeVisible by remember { mutableStateOf(req.notice != null) }

    // An episode that isn't out yet gets no Next Episode button and isn't played; it's what the
    // "all caught up" screen counts down to.
    val following = remember(req) { state.nextVideo(meta, video) }
    val next = following?.takeIf { meta.isOut(it) }
    // Only with a date to count down to; otherwise it goes back to the show.
    val upcoming = following?.takeIf { next == null && it.released != null }
    /** Seconds left on the "all caught up" screen; null when it isn't showing. */
    var caughtUp by remember(req) { mutableStateOf<Int?>(null) }
    val rootFocus = remember { FocusRequester() }
    val scrubFocus = remember { FocusRequester() }
    val optionsFocus = remember { FocusRequester() }
    val panelReturn = remember { HashMap<Panel, FocusRequester>() }
    fun returnFor(p: Panel) = panelReturn.getOrPut(p) { FocusRequester() }

    fun poke() { lastInput = System.currentTimeMillis() }
    fun showControls(options: Boolean = false) { focusOptions = options; controls = true; poke() }
    fun hideControls() { controls = false; panel = null }

    fun save() {
        val d = player.duration
        if (d > 0) state.watch.record(meta, video, (scrubOrigin ?: player.currentPosition) / 1000.0, d / 1000.0)
    }

    /** Where, and how, another player should carry on from this one. */
    fun handoff(): app.encore.tv.store.Handoff {
        val pos = audioStoppedAt ?: pendingSeek ?: scrubOrigin ?: player.currentPosition
        return app.encore.tv.store.Handoff(
            if (!firstFrame && pos <= 0) ((req.startAt ?: 0.0) * 1000).toLong() else pos,
            paused = when {
                audioStoppedAt != null || holding -> false
                scrubOrigin != null -> !scrubWasPlaying // scrubbing itself pauses
                else -> !player.playWhenReady
            }, speed)
    }

    fun recoverAudio(reason: String) {
        if (state.playback !== req) return
        val from = handoff()
        val at = from.positionMs
        android.util.Log.w("EncoreAudio", "$reason at ${at}ms, stereo=${req.stereoRetry}, mime=${player.audioFormat?.sampleMimeType}")
        if (!state.retryAudio(req, at, from.paused, speed)) {
            player.pause()
            audioStoppedAt = at
            panel = null
            val audio = ctx.getSystemService(android.media.AudioManager::class.java)
            val external = audio?.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).orEmpty().any {
                it.type != android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER &&
                    it.type != android.media.AudioDeviceInfo.TYPE_UNKNOWN
            }
            error = if (!external && android.os.Build.MODEL.startsWith("AFT"))
                "No external audio output detected. Turn on the TV or receiver, select the Fire TV input, then retry audio."
            else "Audio output stopped. Retry audio or restart your Fire TV if this happens on every stream."
        }
    }

    fun switchTo(stream: app.encore.tv.addon.StreamItem) = state.switchStream(req, stream) { handoff() }

    fun playEpisode(v: Video) {
        save()
        state.endPlayback()
        state.requestPlay(meta, v, preferBingeGroup = req.stream.bingeGroup, comingUp = v.id == next?.id)
    }

    fun playNext() { next?.let { playEpisode(it) } }

    fun exit() {
        save()
        state.endPlayback()
    }

    fun backToTitle() { exit(); state.returnToTitle(meta) }

    fun togglePlay() { if (player.playWhenReady) player.pause() else player.play() }

    fun skip(seg: SkipSegment) {
        // Credits running to the very end: skipping means finishing.
        val target = if (seg.kind == SkipSegment.Kind.OUTRO && duration / 1000.0 - seg.end < 5) maxOf(0L, duration - 1000)
        else (seg.end * 1000).toLong()
        player.seekTo(target)
        skipped = skipped + seg.id
    }

    /** The stream stopped short of the end: reconnect or move to another source (AppState decides). */
    fun cutOff() {
        val at = player.currentPosition / 1000.0
        save()
        state.recoverFromCutoff(req, at, speed)
    }

    fun startScrub() {
        if (scrubOrigin != null) return
        // Back returns to where you were before the 5-second skip that led here.
        scrubOrigin = taps.startedFrom(System.currentTimeMillis()) ?: player.currentPosition
        scrubWasPlaying = player.playWhenReady
        previewed = null
        player.pause()
    }

    fun moveScrub(delta: Long) {
        val from = pendingSeek ?: player.currentPosition
        val target = (from + delta).coerceIn(0, maxOf(0, player.duration - 1_000))
        pendingSeek = target
        landed = null
        position.longValue = target
        lastSeekAt = System.currentTimeMillis()
        poke()
    }

    /** One press of ◀/▶: 5 s back or forward, without pausing. */
    fun nudge(forward: Boolean) {
        val target = (player.currentPosition + if (forward) 5_000L else -5_000L).coerceIn(0, maxOf(0, player.duration - 1_000))
        // The nearest keyframe could be the one it's already at, so it must be at least 2.5 s the right way.
        // However far that one is, it beats the exact spot, which freezes the picture while it decodes up to it.
        player.setSeekParameters(if (forward) androidx.media3.exoplayer.SeekParameters(2_500_000, Long.MAX_VALUE)
            else androidx.media3.exoplayer.SeekParameters(Long.MAX_VALUE, 2_500_000))
        player.seekTo(target)
        player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
        position.longValue = target
        poke()
    }

    /**
     * ◀/▶: one press skips 5 s. Pressed again within a second, or held, it pauses and moves the marker
     * 10 s at a time, speeding up to 30 s, then 60 s steps.
     */
    fun seek(forward: Boolean, held: Boolean = false) {
        val t = System.currentTimeMillis()
        if (taps.isSkip(t, held, scrubbing = scrubOrigin != null, at = player.currentPosition)) { nudge(forward); return }
        seekStreak = if (t - lastSeekAt < 600) seekStreak + 1 else 0
        val step = when { seekStreak > 14 -> 60_000L; seekStreak > 5 -> 30_000L; else -> 10_000L }
        trick = 0
        startScrub()
        moveScrub(if (forward) step else -step)
    }

    /** Rewind / fast-forward keys: each press goes one speed faster (1 → 2 → 3 → 1); the other one slows or reverses. */
    fun trickPlay(forward: Boolean) {
        startScrub()
        trick = when {
            forward && trick > 0 -> if (trick >= 3) 1 else trick + 1
            !forward && trick < 0 -> if (trick <= -3) -1 else trick - 1
            else -> if (forward) 1 else -1
        }
        poke()
    }

    /** OK while scrubbing: play from the previewed spot. */
    fun commitScrub(play: Boolean = true) {
        pendingSeek?.let { if (it != previewed) player.seekTo(it) }
        pendingSeek = null
        scrubOrigin = null
        save()
        trick = 0
        if (play) player.play()
        poke()
    }

    /** Back while scrubbing: return to where you were. */
    fun cancelScrub() {
        scrubOrigin?.let { player.seekTo(it); position.longValue = it }
        if (scrubWasPlaying) player.play()
        pendingSeek = null
        scrubOrigin = null
        trick = 0
        poke()
    }

    // Set up the item, languages and resume point.
    DisposableEffect(player) {
        val choice = state.watch.trackChoice(metaId)
        val settings = state.settings
        val audio = (choice?.audio?.let(Languages::codes).orEmpty() + req.audioLanguages).distinct()
        val subLang = choice?.subtitles ?: settings.subtitleLanguage.ifBlank { null }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages(*audio.toTypedArray())
            .apply {
                if (subLang == null || subLang == TrackChoice.OFF) {
                    setPreferredTextLanguage(null)
                    setTrackTypeDisabled(C.TRACK_TYPE_TEXT, subLang == TrackChoice.OFF)
                } else {
                    setPreferredTextLanguage(subLang)
                    setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                }
            }
            .build()
        if (req.speed != 1f) player.setPlaybackSpeed(req.speed)
        player.playWhenReady = !holding && !req.paused

        // For `adb logcat -s EncorePlayer`: what the player did, and how much it had buffered.
        fun note(what: String) { android.util.Log.i("EncorePlayer", "$what at ${player.currentPosition / 1000}s, ${player.totalBufferedDuration} ms ahead") }
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(play: Boolean, reason: Int) { wantsPlay = play; note("play=$play reason=$reason") }
            override fun onPlaybackStateChanged(s: Int) {
                note(when (s) { Player.STATE_BUFFERING -> "buffering"; Player.STATE_READY -> "ready"; Player.STATE_ENDED -> "ended"; else -> "idle" })
                buffering = s == Player.STATE_BUFFERING
                if (s == Player.STATE_READY) duration = player.duration.coerceAtLeast(0)
                if (s == Player.STATE_ENDED) {
                    val d = player.duration / 1000.0
                    if (CutoffRecovery.isRealEnding(player.currentPosition / 1000.0, d)) ended = true else cutOff()
                }
            }
            override fun onTracksChanged(t: Tracks) { tracks = t }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason != Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) return
                // A seek already overtaken by another press isn't worth showing.
                if (pendingSeek == null || pendingSeek == previewed) position.longValue = new.positionMs
                if (pendingSeek != null && pendingSeek == previewed) landed = new.positionMs
            }
            override fun onRenderedFirstFrame() {
                firstFrame = true
                opening.done()
                state.noteStreamWorked(req.stream)
                player.videoFormat?.frameRate?.let { fps -> assHandler.pool.setFrameRate(fps) }
            }
            override fun onPlayerError(e: PlaybackException) {
                if (isAudioFailure(e)) { recoverAudio(e.errorCodeName); return }
                // A network error mid-playback is a cutoff, not a broken file: reconnect.
                if (e.errorCode in 2000..2999 && player.currentPosition > 5_000) { cutOff(); return }
                error = when (e.errorCode) {
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> "This Fire TV can't decode this file's video."
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "Unsupported file format."
                    else -> e.errorCodeName.removePrefix("ERROR_CODE_").replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
                }
                state.noteStreamFailed(req.stream, error ?: "Playback stopped")
            }
        }
        var videoIn: Format? = null
        var audioIn: Format? = null
        val analytics = object : AnalyticsListener {
            override fun onVideoInputFormatChanged(t: AnalyticsListener.EventTime, f: Format, reuse: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
                videoIn = f; tags = qualityTags(videoIn, audioIn, req.stream)
            }
            override fun onAudioInputFormatChanged(t: AnalyticsListener.EventTime, f: Format, reuse: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
                note("audio ${f.language}"); audioIn = f; tags = qualityTags(videoIn, audioIn, req.stream)
            }
            override fun onVideoDecoderInitialized(t: AnalyticsListener.EventTime, name: String, initMs: Long, durMs: Long) { diag.videoDecoder = name }
            override fun onAudioDecoderInitialized(t: AnalyticsListener.EventTime, name: String, initMs: Long, durMs: Long) { diag.audioDecoder = name }
            override fun onDroppedVideoFrames(t: AnalyticsListener.EventTime, count: Int, elapsedMs: Long) { diag.droppedFrames += count; assHandler.pool.statDropped += count }
            override fun onBandwidthEstimate(t: AnalyticsListener.EventTime, loadMs: Int, bytes: Long, bitrate: Long) { diag.bandwidthBps = bitrate }
        }
        player.addListener(listener)
        player.addAnalyticsListener(analytics)
        opening.mark("setup")
        onDispose {
            save()
            // Report the stop, unless this player is only being replaced to continue the same video.
            val following = state.playback
            val continuing = following != null && following.meta.id == meta.id && following.video?.id == video?.id
            if (reportedStart && !continuing) {
                val d = player.duration / 1000.0
                val pos = player.currentPosition / 1000.0
                val finished = ended || (d > 0 && CutoffRecovery.isRealEnding(pos, d))
                state.jellyfin.playbackStopped(meta, video, if (finished) d else pos, finished)
                state.simkl.scrobble("stop", meta, video, if (finished) d else pos, d)
            }
            player.removeListener(listener)
            player.removeAnalyticsListener(analytics)
            player.release()
            assHandler.release()
        }
    }

    // The file and its subtitle tracks (often a hundred of them) are put together in the background: on
    // the screen's thread it was a visible hitch. Runs after the setup above, which comes first in the code.
    LaunchedEffect(player) {
        val source = withContext(Dispatchers.Default) {
            val subs = req.subtitles.mapNotNull { s ->
                val mime = when {
                    s.url.contains(".vtt", true) -> MimeTypes.TEXT_VTT
                    s.url.contains(".ass", true) || s.url.contains(".ssa", true) -> MimeTypes.TEXT_SSA
                    else -> MimeTypes.APPLICATION_SUBRIP
                }
                runCatching {
                    MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(s.url))
                        .setMimeType(mime).setLanguage(s.lang).setLabel("${languageName(s.lang)} (addon)").build()
                }.getOrNull()
            }
            sources.createMediaSource(MediaItem.Builder().setUri(req.url).setSubtitleConfigurations(subs).build())
        }
        val at = req.startAt
        if (at != null) player.setMediaSource(source, (at * 1000).toLong()) else player.setMediaSource(source)
        player.prepare()
    }

    // The original language wasn't known when the player opened. A file with one language starts at once; with
    // several it waits up to 2 s for the answer, then starts on the guess and switches if that was wrong.
    LaunchedEffect(player) {
        val lookup = req.languageLookup ?: return@LaunchedEffect
        var used = false
        /** True if it changes which track plays. One picked by hand stays: an override beats these preferences. */
        fun use(found: String): Boolean {
            used = true
            val audio = (state.watch.trackChoice(metaId)?.audio?.let(Languages::codes).orEmpty() + state.audioLanguages(meta, found)).distinct()
            val before = player.trackSelectionParameters
            player.trackSelectionParameters = before.buildUpon().setPreferredAudioLanguages(*audio.toTypedArray()).build()
            val playing = playingLanguage(tracks)
            return Languages.main(found).let { it != playing && it in audioLanguagesIn(tracks) }
        }
        if (holding) {
            androidx.compose.runtime.snapshotFlow { tracks }.first { !it.isEmpty }
            var switched = false
            if (!languageIsClear(tracks, meta.isAnimeLike))
                withTimeoutOrNull(LANGUAGE_PATIENCE_MS) { lookup.await() }?.let { switched = use(it) }
            val from = player.currentPosition
            player.play()
            // Another track means loading again from here: the loading screen stays until that's done.
            if (switched) withTimeoutOrNull(5_000) { while (player.currentPosition < from + 150) delay(50) }
            holding = false
        }
        if (!used) lookup.await()?.let { use(it) }
    }

    // Clock: position, autosave, sync reports.
    LaunchedEffect(player) {
        val clock = PlaybackClock()
        // Asleep or behind another app, a still clock isn't a fault.
        fun inFront() = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        while (true) {
            val now = System.currentTimeMillis()
            if (clock.stalled(android.os.SystemClock.elapsedRealtime(), player.currentPosition,
                    inFront() && player.isPlaying && player.audioFormat != null && player.totalBufferedDuration >= 5000 &&
                        !holding && scrubOrigin == null && state.switching == null && error == null)) {
                recoverAudio("Buffered playback clock stalled")
            }
            if (pendingSeek == null) position.longValue = player.currentPosition
            if (player.duration > 0 && player.duration != duration) duration = player.duration
            val pos = position.longValue / 1000.0
            if (scrubOrigin == null && kotlin.math.abs(pos - lastSaved) > 10) { save(); lastSaved = pos }
            // Tell AIOStreams and Simkl: the start, every pause and resume, and the position every 30 s.
            val d = player.duration / 1000.0
            if (!reportedStart && player.isPlaying) {
                reportedStart = true
                reportedPaused = false
                lastReport = now
                state.jellyfin.playbackStarted(meta, video, pos)
                state.simkl.scrobble("start", meta, video, pos, d)
            } else if (reportedStart && player.playbackState == Player.STATE_READY && scrubOrigin == null) {
                val paused = !player.playWhenReady
                if (paused != reportedPaused) {
                    reportedPaused = paused
                    lastReport = now
                    state.jellyfin.playbackProgress(meta, video, pos, paused)
                    state.simkl.scrobble(if (paused) "pause" else "start", meta, video, pos, d)
                } else if (now - lastReport > 30_000) {
                    lastReport = now
                    state.jellyfin.playbackProgress(meta, video, pos, paused)
                }
            }
            delay(250)
        }
    }
    LaunchedEffect(player) {
        val isMkv = listOfNotNull(req.stream.filename, req.url.substringBefore('?')).any { it.endsWith(".mkv", true) }
        chapters = if (isMkv) MkvChapters.read(req.url, req.stream.requestHeaders) else emptyList()
    }
    LaunchedEffect(player, duration > 0, chapters) {
        val ch = chapters ?: return@LaunchedEffect
        if (duration > 0 && segments.isEmpty()) segments = SegmentService.all(meta, video, duration / 1000.0, ch)
    }
    LaunchedEffect(ended) {
        if (!ended) return@LaunchedEffect
        save()
        when {
            next != null && state.settings.autoplayNext -> playNext()
            upcoming != null -> {
                hideControls()
                for (s in 15 downTo 1) { caughtUp = s; delay(1000) }
                backToTitle()
            }
            else -> backToTitle()
        }
    }
    // The next episode gets ready during the last five minutes (or from the credits on).
    val prepareDue by remember(req) {
        derivedStateOf {
            next != null && duration > 120_000 && (duration - position.longValue < 300_000 ||
                segments.any { it.kind == SkipSegment.Kind.OUTRO && position.longValue / 1000.0 >= it.start })
        }
    }
    LaunchedEffect(prepareDue) { if (prepareDue && next != null) state.prepareNext(meta, next, req.stream.bingeGroup) }
    LaunchedEffect(Unit) { runCatching { rootFocus.requestFocus() } }
    // Fast-forward / rewind: the marker glides (about 12×, 40× or 120× real time).
    LaunchedEffect(trick) {
        if (trick == 0) return@LaunchedEffect
        val perTick = when (kotlin.math.abs(trick)) { 1 -> 5_000L; 2 -> 16_000L; else -> 48_000L }
        while (true) {
            delay(400)
            moveScrub(if (trick > 0) perTick else -perTick)
            val p = pendingSeek ?: break
            if (p <= 0 || p >= player.duration - 1_000) { trick = 0; break }
        }
    }
    // A moment after the last ◀/▶ press it carries on from the new spot, like Prime Video.
    LaunchedEffect(pendingSeek, lastSeekAt, trick) {
        if (scrubOrigin == null || pendingSeek == null || trick != 0) return@LaunchedEffect
        delay(1_800)
        commitScrub(play = scrubWasPlaying)
    }
    LaunchedEffect(pendingSeek, lastSeekAt) {
        val target = pendingSeek ?: return@LaunchedEffect
        if (scrubOrigin == null) return@LaunchedEffect
        // The paused picture itself is the preview: it goes there shortly after the last press.
        // (Small frames from a second decoder worked in tests but not on real streams.)
        delay(if (trick != 0) 350 else 250)
        previewed = target
        player.seekTo(target)
    }
    LaunchedEffect(req.notice) { if (req.notice != null) { delay(3500); noticeVisible = false } }

    // Controls hide a few seconds after the last button press, unless paused or a panel is open.
    LaunchedEffect(controls, lastInput, wantsPlay, panel) {
        if (controls && wantsPlay && panel == null) { delay(CONTROLS_TIMEOUT_MS); hideControls() }
    }
    // Focus follows the controls: into them when they appear, back to the root when they go.
    LaunchedEffect(controls) {
        if (controls) {
            delay(30)
            runCatching { if (focusOptions) optionsFocus.requestFocus() else scrubFocus.requestFocus() }
        } else runCatching { rootFocus.requestFocus() }
    }

    // The segment playing now, recomputed only when it changes (not every clock tick).
    val activeSegment by remember(segments, skipped) {
        derivedStateOf { segments.firstOrNull { it.contains(position.longValue / 1000.0) && it.id !in skipped } }
    }
    val creditsStart by remember(segments, duration) {
        derivedStateOf {
            segments.firstOrNull { it.kind == SkipSegment.Kind.OUTRO }?.let { (it.start * 1000).toLong() }
                ?: if (duration > 0) maxOf(duration - 30_000, (duration * 0.97).toLong()) else Long.MAX_VALUE
        }
    }
    val inCredits by remember(creditsStart) { derivedStateOf { next != null && position.longValue >= creditsStart } }
    // Auto-skip intros/recaps when asked to (never credits: those lead to Next Episode).
    LaunchedEffect(activeSegment?.id) {
        val seg = activeSegment ?: return@LaunchedEffect
        if (state.settings.autoSkipIntro && seg.kind != SkipSegment.Kind.OUTRO) skip(seg)
    }
    // Skip Intro shows for a few seconds when the segment starts, then gets out of the way.
    var skipPrompt by remember { mutableStateOf<SkipSegment?>(null) }
    LaunchedEffect(activeSegment?.id) {
        val seg = activeSegment
        if (seg == null || seg.kind == SkipSegment.Kind.OUTRO) { skipPrompt = null; return@LaunchedEffect }
        skipPrompt = seg
        delay(PROMPT_MS)
        skipPrompt = null
    }
    // Next Episode during the credits, Netflix-style: OK plays it, Back keeps watching the credits.
    // It never starts by itself; the next episode plays only when this one ends (or on OK).
    // Shown for 5 s when the credits start, and again for 5 s whenever a button is pressed (Netflix).
    var nextHidden by remember { mutableStateOf(false) }
    var nextToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(inCredits, nextToken) {
        if (!inCredits) return@LaunchedEffect
        nextHidden = false
        delay(5_000)
        nextHidden = true
    }
    val nextPrompt = inCredits && "next" !in dismissed && !nextHidden
    val skipVisible = skipPrompt != null && !controls && panel == null
    val nextVisible = nextPrompt && !controls && panel == null
    // The label stays while the button fades out (it used to blank first, which looked broken).
    var skipLabel by remember { mutableStateOf("") }
    LaunchedEffect(skipPrompt) { skipPrompt?.let { skipLabel = it.buttonTitle } }

    // The title's logo, for the controls. Readied once there's a picture (or the controls are up sooner), so
    // it takes nothing from starting; on the next episode it's there already. If it can't be had, it's asked
    // for again when the controls next open.
    val logoUrl = remember(req) { meta.logo ?: state.knownMeta(meta.type, meta.id)?.logo }
    var logo by remember(req) { mutableStateOf(logoUrl?.let(TitleLogos::ready)) }
    val logoDue = firstFrame || controls
    LaunchedEffect(logoUrl, logoDue) {
        if (logoUrl == null || !logoDue) return@LaunchedEffect
        while (logo == null) {
            logo = TitleLogos.load(ctx, logoUrl)
            if (logo == null) androidx.compose.runtime.snapshotFlow { controls }.run { first { !it }; first { it } }
        }
    }

    // "Buffering…" only for a real wait: not for a blip, nor for the previews while scrubbing.
    var showBuffering by remember { mutableStateOf(false) }
    val waiting = (firstFrame || req.replacing) && buffering && scrubOrigin == null
    LaunchedEffect(waiting) { delay(if (waiting) 500 else 250); showBuffering = waiting }

    fun handleBack() {
        when {
            state.switching != null -> state.cancelSwitch()
            caughtUp != null -> backToTitle()
            scrubOrigin != null -> cancelScrub()
            panel != null -> {
                val p = panel!!
                panel = null
                if (audioStoppedAt != null) error = "Audio output stopped. Check the TV or receiver and retry audio."
                else { poke(); runCatching { returnFor(p).requestFocus() } }
            }
            nextVisible -> nextHidden = true
            controls -> hideControls()
            else -> exit()
        }
    }
    // Back is handled here on the key itself: left to the system, Compose spends the first press
    // clearing focus (so panels needed two presses). The handler stays as a fallback.
    BackHandler { handleBack() }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { ev ->
                val code = ev.key.nativeKeyCode
                if (code == AKeyEvent.KEYCODE_BACK) {
                    if (ev.type == KeyEventType.KeyUp && !ev.nativeKeyEvent.isCanceled) handleBack()
                    return@onPreviewKeyEvent true
                }
                if (caughtUp != null) {
                    // On release, so the rest of the press doesn't land on the page that opens.
                    if (ev.type == KeyEventType.KeyUp && (code == AKeyEvent.KEYCODE_DPAD_CENTER || code == AKeyEvent.KEYCODE_ENTER ||
                            code == AKeyEvent.KEYCODE_NUMPAD_ENTER)) backToTitle()
                    return@onPreviewKeyEvent true
                }
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val held = ev.nativeKeyEvent.repeatCount > 0
                // Media keys work everywhere. Held down, they count once (a TV or soundbar can also send
                // Play or Pause by itself, so those two do just what they say).
                when (code) {
                    AKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, AKeyEvent.KEYCODE_MEDIA_PLAY, AKeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        if (held) return@onPreviewKeyEvent true
                        if (scrubOrigin != null && code != AKeyEvent.KEYCODE_MEDIA_PAUSE) commitScrub() else when (code) {
                            AKeyEvent.KEYCODE_MEDIA_PLAY -> player.play()
                            AKeyEvent.KEYCODE_MEDIA_PAUSE -> { if (scrubOrigin != null) commitScrub(play = false) else player.pause() }
                            else -> togglePlay()
                        }
                        if (!controls) showControls(); return@onPreviewKeyEvent true
                    }
                    AKeyEvent.KEYCODE_MEDIA_REWIND -> { trickPlay(false); if (!controls) showControls(); return@onPreviewKeyEvent true }
                    AKeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { trickPlay(true); if (!controls) showControls(); return@onPreviewKeyEvent true }
                    AKeyEvent.KEYCODE_MEDIA_NEXT -> { playNext(); return@onPreviewKeyEvent true }
                }
                if (error != null || state.playerProblem != null) return@onPreviewKeyEvent false
                if (controls || panel != null) {
                    poke() // any press keeps the controls up; the focused control handles it
                    if (code == AKeyEvent.KEYCODE_MENU && panel == null) { runCatching { optionsFocus.requestFocus() }; return@onPreviewKeyEvent true }
                    return@onPreviewKeyEvent false
                }
                // In the credits with the Next Episode buttons faded: a press brings them back (OK does only that).
                if (inCredits && next != null && nextHidden && !controls) {
                    nextToken++
                    if (code == AKeyEvent.KEYCODE_DPAD_CENTER || code == AKeyEvent.KEYCODE_ENTER || code == AKeyEvent.KEYCODE_NUMPAD_ENTER)
                        return@onPreviewKeyEvent true
                }
                // Controls hidden: the remote talks to the video.
                when (code) {
                    AKeyEvent.KEYCODE_DPAD_CENTER, AKeyEvent.KEYCODE_ENTER, AKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (!held) when {
                            nextVisible -> playNext()
                            skipVisible -> { skipPrompt?.let { skip(it) }; skipPrompt = null }
                            else -> { togglePlay(); showControls() }
                        }
                        true
                    }
                    AKeyEvent.KEYCODE_DPAD_LEFT -> { seek(false, ev.nativeKeyEvent.repeatCount > 0); showControls(); true }
                    AKeyEvent.KEYCODE_DPAD_RIGHT -> { seek(true, ev.nativeKeyEvent.repeatCount > 0); showControls(); true }
                    AKeyEvent.KEYCODE_DPAD_UP -> { showControls(); true }
                    AKeyEvent.KEYCODE_DPAD_DOWN, AKeyEvent.KEYCODE_MENU -> { showControls(options = true); true }
                    else -> false
                }
            },
    ) {
        // One view per player: recovering from a cutoff swaps in a new player without leaving this screen,
        // and a view still bound to the released one would freeze on its last frame.
        // It joins two frames in, so its work and the player's don't land in the same frame.
        var viewDue by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { repeat(2) { androidx.compose.runtime.withFrameNanos { } }; viewDue = true }
        if (viewDue) androidx.compose.runtime.key(player) {
            AndroidView(
                factory = { c ->
                    (android.view.LayoutInflater.from(c).inflate(app.encore.tv.R.layout.player_view, null) as PlayerView).apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        useController = false
                        isFocusable = false
                        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        keepScreenOn = true
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                        val playerView = this
                        subtitleView?.apply {
                            if (state.settings.encoreSans) {
                                // White with a soft shadow and no outline, as on the Mac. Italics are kept.
                                setStyle(CaptionStyleCompat(android.graphics.Color.WHITE, android.graphics.Color.TRANSPARENT,
                                    android.graphics.Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, 0x73000000, EncoreSans.typeface(c)))
                                setApplyEmbeddedStyles(true)
                                setApplyEmbeddedFontSizes(false)
                            } else {
                                setStyle(CaptionStyleCompat(android.graphics.Color.WHITE, android.graphics.Color.TRANSPARENT,
                                    android.graphics.Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE, android.graphics.Color.BLACK, null))
                                setApplyEmbeddedStyles(false)
                            }
                            EncoreSans.sizeByScreen(playerView, this)
                            withAssSupport(assHandler)
                        }
                        this.player = player
                        opening.mark("view")
                    }
                },
                modifier = Modifier.fillMaxSize(),
                // Plain subtitles sit up inside the picture, and above the controls while those show.
                update = { it.subtitleView?.setBottomPaddingFraction(if (controls) (if (pendingSeek != null) 0.45f else 0.3f) else 0.075f) },
            )
        }

        val problem = error ?: state.playerProblem
        val notice = state.playerNotice ?: req.notice?.takeIf { noticeVisible }
        if (notice != null) {
            Text(notice, Modifier.align(Alignment.TopCenter).padding(top = 30.dp)
                .glass(RoundedCornerShape(50), Color.Black.copy(0.55f)).padding(horizontal = 18.dp, vertical = 9.dp),
                color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }

        // Until there's a picture, Root's loading screen covers this, unless the controls are called up
        // (to pick another stream, say).
        val showing = (firstFrame && !holding) || problem != null || controls || panel != null
        LaunchedEffect(showing) { state.playerShowing = showing }
        AnimatedVisibility(showBuffering && problem == null, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                app.encore.tv.ui.SwingLine()
                Text("Buffering…", color = Color.White.copy(0.7f), fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp))
            }
        }

        // Skip Intro, shown on its own for a few seconds when the intro starts; OK presses it.
        AnimatedVisibility(skipVisible, Modifier.align(Alignment.BottomEnd),
            enter = fadeIn(androidx.compose.animation.core.tween(350)), exit = fadeOut(androidx.compose.animation.core.tween(600))) {
            Row(Modifier.padding(40.dp).height(40.dp).background(Color.White, CircleShape).padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.tv.material3.Icon(Icons.Filled.FastForward, null, tint = Color.Black, modifier = Modifier.size(18.dp))
                Text(skipLabel, color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        // Next Episode during the credits.
        AnimatedVisibility(nextVisible && next != null, Modifier.align(Alignment.BottomEnd),
            enter = fadeIn(androidx.compose.animation.core.tween(350)), exit = fadeOut(androidx.compose.animation.core.tween(500))) {
            NextEpisodeButtons()
        }

        AnimatedVisibility(controls && problem == null, enter = fadeIn(), exit = fadeOut()) {
            Controls(
                title = meta.name,
                subtitle = listOfNotNull(video?.label, video?.title?.ifEmpty { null }).joinToString(" · ").ifEmpty { null } ?: meta.releaseInfo?.take(4),
                tags = tags,
                position = position, duration = duration, playing = if (scrubOrigin != null) scrubWasPlaying else wantsPlay, segments = segments,
                scrubFocus = scrubFocus, optionsFocus = optionsFocus,
                onSeek = { fwd, held -> seek(fwd, held) },
                // While scrubbing, OK jumps to the previewed spot right away.
                onToggle = { if (scrubOrigin != null) commitScrub() else { togglePlay(); poke() } },
                scrubTarget = (landed ?: pendingSeek).takeIf { scrubOrigin != null && pendingSeek != null }, scrubOrigin = scrubOrigin, trick = trick,
                options = buildList {
                    // Skip Intro stays a word (it's the one you need to read); the rest are the usual icons.
                    activeSegment?.takeIf { it.kind != SkipSegment.Kind.OUTRO }?.let { seg -> add(Option(seg.buttonTitle, Icons.Filled.FastForward, named = true) { skip(seg) }) }
                    add(Option("Audio", Icons.Filled.VolumeUp, returnFor(Panel.AUDIO)) { panel = Panel.AUDIO })
                    add(Option("Subtitles", Icons.Filled.ClosedCaption, returnFor(Panel.SUBTITLES)) { panel = Panel.SUBTITLES })
                    if (req.alternatives.size > 1) add(Option("Streams", Icons.Filled.Layers, returnFor(Panel.STREAMS)) { panel = Panel.STREAMS })
                    if (video != null && meta.videos.size > 1) add(Option("Episodes", Icons.Filled.VideoLibrary, returnFor(Panel.EPISODES)) { panel = Panel.EPISODES })
                    add(Option(if (speed != 1f) "Speed · ${speedLabel(speed)}" else "Speed", Icons.Filled.Speed, returnFor(Panel.SPEED),
                        badge = if (speed != 1f) speedLabel(speed) else null) { panel = Panel.SPEED })
                    add(Option("Info", Icons.Outlined.Info, returnFor(Panel.INFO)) { panel = Panel.INFO })
                },
                dimmed = panel != null,
                hasLogo = logoUrl != null, logo = logo,
            )
        }

        AnimatedVisibility(panel != null, Modifier.align(Alignment.CenterEnd),
            enter = fadeIn() + slideInHorizontally { it / 3 }, exit = fadeOut() + slideOutHorizontally { it / 3 }) {
            val p = panel ?: return@AnimatedVisibility
            fun close() { panel = null; poke(); runCatching { returnFor(p).requestFocus() } }
            // Opens scrolled to what's playing (focus can't go to a row that isn't laid out yet).
            // The season, plus the next episode when it starts another season. Opens with the next one
            // highlighted, so Episodes then OK plays it; with none, on what's playing.
            val episodes = remember(req, next) {
                val season = meta.videos.filter { it.season == video?.season }.sortedBy { it.episode ?: 0 }
                if (next != null && season.none { it.id == next.id }) season + next else season
            }
            val current = when (p) {
                Panel.STREAMS -> req.alternatives.indexOfFirst { it.id == req.stream.id }
                Panel.EPISODES -> episodes.indexOfFirst { it.id == (next ?: video)?.id }
                else -> 0
            }.coerceAtLeast(0)
            SidePanel(p.title, current) {
                when (p) {
                    Panel.AUDIO -> audioItems(tracks) { group, i, lang ->
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(group, i)).build()
                        Languages.main(lang)?.let { state.watch.setAudioChoice(it, metaId) } // an untagged track has nothing to remember
                        close()
                    }
                    Panel.SUBTITLES -> subtitleItems(tracks) { group, i, lang ->
                        val b = player.trackSelectionParameters.buildUpon()
                        if (group == null) {
                            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            state.watch.setSubtitleChoice(TrackChoice.OFF, metaId)
                        } else {
                            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setOverrideForType(TrackSelectionOverride(group, i))
                            state.watch.setSubtitleChoice(lang, metaId)
                        }
                        player.trackSelectionParameters = b.build()
                        close()
                    }
                    Panel.STREAMS -> itemsIndexed(req.alternatives) { i, s ->
                        val f = remember { FocusRequester() }
                        if (i == current) LaunchedEffect(Unit) { f.requestFocus() }
                        app.encore.tv.ui.StreamListRow(s, state.streamFailure(s), playing = i == current && s.id == req.stream.id,
                            modifier = if (i == current) Modifier.focusRequester(f) else Modifier, onClick = {
                                if (s == req.stream && audioStoppedAt == null && player.playbackState == Player.STATE_READY) {
                                    state.cancelReplacement()
                                    close()
                                } else switchTo(s)
                            })
                    }
                    Panel.EPISODES -> {
                        itemsIndexed(episodes, key = { _, v -> v.id }) { i, v ->
                            PanelRow(
                                title = listOfNotNull(v.episode?.let { "$it." }, v.title.ifEmpty { "Episode ${v.episode ?: ""}" }).joinToString(" "),
                                subtitle = when {
                                    v.id == next?.id -> if (v.season != video?.season) "Next episode · Season ${v.season}" else "Next episode"
                                    v.id == video?.id -> "Playing now"
                                    state.watch.isWatched(v.id) -> "Watched"
                                    else -> null
                                },
                                selected = v.id == video?.id, first = i == current,
                            ) { if (v.id == video?.id) close() else playEpisode(v) }
                        }
                    }
                    Panel.SPEED -> itemsIndexed(listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)) { i, sp ->
                        PanelRow(speedLabel(sp) + if (sp == 1f) " (Normal)" else "", selected = sp == speed, first = sp == speed) {
                            speed = sp
                            player.setPlaybackSpeed(sp)
                            close()
                        }
                    }
                    Panel.INFO -> item { InfoContent(player, req, tracks, diag) }
                }
            }
        }

        val secondsLeft = caughtUp
        if (secondsLeft != null && upcoming != null) app.encore.tv.ui.CaughtUpScreen(meta, upcoming, secondsLeft)

        problem?.let { msg ->
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            Box(Modifier.fillMaxSize().background(Color.Black.copy(0.7f)), contentAlignment = Alignment.Center) {
                Column(Modifier.width(600.dp).glass(RoundedCornerShape(20.dp), Color.Black.copy(0.6f)).padding(26.dp)) {
                    Text("Playback stopped", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                    Text(msg, color = Theme.textSecondary, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                    Text(req.stream.oneLine, color = Theme.textTertiary, fontSize = 11.sp, maxLines = 2, modifier = Modifier.padding(top = 6.dp))
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val idx = req.alternatives.indexOfFirst { it.id == req.stream.id }
                        val nextStream = req.alternatives.drop(idx + 1).firstOrNull { it.isPlayable && state.streamFailure(it) == null }
                        val stopped = audioStoppedAt
                        if (stopped != null) Pill("Retry Audio", {
                            state.reopenAudio(req, stopped, speed)
                        }, Modifier.focusRequester(focus), PillKind.PRIMARY)
                        if (nextStream != null && stopped == null) Pill(if (state.switching != null) "Checking…" else "Try Next Stream", {
                            switchTo(nextStream)
                        }, Modifier.focusRequester(focus), PillKind.PRIMARY)
                        Pill("Choose Stream", { state.cancelReplacement(); error = null; state.playerProblem = null; showControls(); panel = Panel.STREAMS },
                            if (nextStream == null && stopped == null) Modifier.focusRequester(focus) else Modifier)
                        Pill("Exit", { exit() })
                    }
                }
            }
        }
    }
}

internal class Option(
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    val focus: FocusRequester? = null,
    /** Always shows its name, not only when highlighted. */
    val named: Boolean = false,
    val badge: String? = null,
    val onClick: () -> Unit,
)

private fun speedLabel(s: Float) = if (s == s.toInt().toFloat()) "${s.toInt()}×" else "${s}×"

/** Title up top; scrubber and the option bar at the bottom (Netflix/Prime Video layout). */
@Composable
internal fun Controls(
    title: String,
    subtitle: String?,
    tags: List<String>,
    position: MutableLongState,
    duration: Long,
    playing: Boolean,
    segments: List<SkipSegment>,
    scrubFocus: FocusRequester,
    optionsFocus: FocusRequester,
    onSeek: (Boolean, Boolean) -> Unit,
    onToggle: () -> Unit,
    options: List<Option>,
    dimmed: Boolean,
    scrubTarget: Long? = null,
    scrubOrigin: Long? = null,
    trick: Int = 0,
    /** The title has a logo, whether or not it's loaded yet. */
    hasLogo: Boolean = false,
    logo: TitleLogo? = null,
) {
    Box(Modifier.fillMaxSize()) {
        Column(
            // With a logo the episode line sits lower, so the shade holds on for longer.
            Modifier.fillMaxWidth().background(if (hasLogo) Brush.verticalGradient(0f to Color.Black.copy(0.7f), 0.7f to Color.Black.copy(0.45f), 1f to Color.Transparent)
                else Brush.verticalGradient(listOf(Color.Black.copy(0.7f), Color.Transparent)))
                .padding(horizontal = 40.dp, vertical = 26.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    PlayerTitle(title, hasLogo, logo)
                    Row(Modifier.padding(top = if (hasLogo) 8.dp else 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        subtitle?.let {
                            Text(it, Modifier.weight(1f, fill = false), color = Color.White.copy(0.75f), fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        // Soft filled chips beside the year or episode (Mac: subtitleLine).
                        tags.forEach { t ->
                            Text(t, Modifier.background(Color.White.copy(0.18f), RoundedCornerShape(5.dp)).padding(horizontal = 7.dp, vertical = 2.dp),
                                color = Color.White.copy(0.92f), fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                    }
                }
                ClockAndEnd(position, duration)
            }
        }
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(0.8f))))
                .padding(start = 40.dp, end = 40.dp, top = 40.dp, bottom = 24.dp),
        ) {
            if (scrubTarget != null && duration > 0) ScrubBubble(scrubTarget, scrubOrigin ?: scrubTarget, duration, trick)
            var focusedOption by remember { mutableStateOf<String?>(null) }
            Scrubber(position, duration, playing, segments, scrubFocus, onSeek, onToggle) { focusedOption = null }
            Spacer(Modifier.height(12.dp))
            // A removed lazy item may never receive a blur callback. Track the last
            // actual focus destination and restore after the replacement is laid out.
            val keys = options.map { it.label.substringBefore(" ·") }
            LaunchedEffect(keys, focusedOption, dimmed) {
                val previous = focusedOption ?: return@LaunchedEffect
                if (!dimmed && previous !in keys) {
                    androidx.compose.runtime.withFrameNanos { }
                    if (keys.isEmpty()) scrubFocus.requestFocus() else optionsFocus.requestFocus()
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)) {
                itemsIndexed(options, key = { _, o -> o.label.substringBefore(" ·") }) { i, o ->
                    val key = o.label.substringBefore(" ·")
                    val own = remember { FocusRequester() }
                    val own2 = remember { FocusRequester() }
                    val m: Modifier = Modifier
                        .onFocusChanged { if (it.hasFocus) focusedOption = key }
                        .focusRequester(if (i == 0) optionsFocus else own)
                        .focusRequester(o.focus ?: own2)
                    IconOption(o, m)
                }
            }
        }
        if (dimmed) Box(Modifier.fillMaxSize().background(Color.Black.copy(0.35f)))
    }
}

/**
 * A round icon button; focused, it widens to show its name beside the icon (Netflix/Prime TV style),
 * so the bar stays compact without leaving you guessing.
 */
@Composable
private fun IconOption(o: Option, modifier: Modifier) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    androidx.tv.material3.Surface(
        onClick = o.onClick,
        modifier = modifier.onFocusChanged { focused = it.isFocused },
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(shape),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = Color.Black.copy(alpha = 0.65f), contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
    ) {
        Row(
            Modifier.height(38.dp).padding(horizontal = 9.dp).animateContentSize(),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            androidx.tv.material3.Icon(o.icon!!, contentDescription = o.label, modifier = Modifier.size(20.dp))
            if (focused || o.named) Text(o.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(end = 4.dp))
            else o.badge?.let { Text(it, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

/** The time now, and when this ends if you keep watching (Prime/Apple TV). */
@Composable
private fun ClockAndEnd(position: MutableLongState, duration: Long) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(5_000) } }
    val fmt = remember { java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT) }
    Column(horizontalAlignment = Alignment.End) {
        Text(fmt.format(java.util.Date(now)), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        if (duration > 0) {
            val end = now + (duration - position.longValue).coerceAtLeast(0)
            Text("Ends at ${fmt.format(java.util.Date(end))}", color = Color.White.copy(0.93f), fontSize = 14.sp)
        }
    }
}

/** While scrubbing: the target time over its spot on the bar, how far it is from where you were, and the keys. */
@Composable
private fun ScrubBubble(target: Long, origin: Long, duration: Long, trick: Int) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().padding(start = barStart, end = barEnd, bottom = 8.dp)) {
        val w = 150.dp
        val f = (target.toFloat() / duration).coerceIn(0f, 1f)
        Column(Modifier.offset(x = maxWidth * f - w / 2).width(w), horizontalAlignment = Alignment.CenterHorizontally) {
            if (trick != 0) Text((if (trick > 0) "»" else "«").repeat(kotlin.math.abs(trick)) + "  ${listOf(12, 40, 120)[kotlin.math.abs(trick) - 1]}×",
                color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 6.dp))
            Text(formatTime(target), Modifier.background(Color.White, RoundedCornerShape(8.dp)).padding(horizontal = 14.dp, vertical = 6.dp),
                color = Color.Black, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            val d = (target - origin) / 1000
            if (d != 0L) Text((if (d >= 0) "+" else "−") + formatTime(kotlin.math.abs(d) * 1000), color = Color.White, fontSize = 14.sp,
                modifier = Modifier.padding(top = 4.dp).background(Color.Black.copy(0.72f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp))
        }
    }
}

/** The space the time labels take on either side of the bar; at least half a [ScrubBubble], so it never needs clamping. */
private val barStart = 96.dp
private val barEnd = 78.dp

/**
 * Play state, time, bar and time left on one line, as on the Mac. Focused, ◀ ▶ seek and OK plays/pauses.
 * The bar is one drawing, so the knob is always centred on the end of the white part. Intro and credits
 * are marked in accent blue.
 */
@Composable
private fun Scrubber(
    position: MutableLongState,
    duration: Long,
    playing: Boolean,
    segments: List<SkipSegment>,
    focus: FocusRequester,
    onSeek: (Boolean, Boolean) -> Unit,
    onToggle: () -> Unit,
    onFocused: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val pos = position.longValue
    Row(
        Modifier.focusRequester(focus).onFocusChanged { focused = it.isFocused; if (focused) onFocused() }.focusable()
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (e.key.nativeKeyCode) {
                    AKeyEvent.KEYCODE_DPAD_LEFT -> { onSeek(false, e.nativeKeyEvent.repeatCount > 0); true }
                    AKeyEvent.KEYCODE_DPAD_RIGHT -> { onSeek(true, e.nativeKeyEvent.repeatCount > 0); true }
                    AKeyEvent.KEYCODE_DPAD_CENTER, AKeyEvent.KEYCODE_ENTER, AKeyEvent.KEYCODE_NUMPAD_ENTER -> { if (e.nativeKeyEvent.repeatCount == 0) onToggle(); true }
                    else -> false
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val f = if (duration > 0) (pos.toFloat() / duration).coerceIn(0f, 1f) else 0f
        // 0 = resting, 1 = focused: a thicker bar with its knob out.
        val lift by androidx.compose.animation.core.animateFloatAsState(if (focused) 1f else 0f, androidx.compose.animation.core.tween(150), label = "knob")
        // Intro and credits, as fractions of the bar.
        val marks = remember(segments, duration) {
            if (duration <= 0) emptyList() else segments.map {
                (it.start * 1000 / duration).toFloat().coerceIn(0f, 1f) to (it.end * 1000 / duration).toFloat().coerceIn(0f, 1f)
            }.filter { it.second > it.first }
        }
        Row(Modifier.width(barStart), verticalAlignment = Alignment.CenterVertically) {
            androidx.tv.material3.Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(22.dp))
            Text(formatTime(pos), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
        }
        androidx.compose.foundation.Canvas(Modifier.weight(1f).height(24.dp)) {
            val h = (4.dp + 2.dp * lift).toPx()
            val top = (size.height - h) / 2
            val end = size.width * f
            val bar = androidx.compose.ui.graphics.Path().apply {
                addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, top, size.width, top + h, androidx.compose.ui.geometry.CornerRadius(h / 2)))
            }
            drawPath(bar, Color.White.copy(0.28f))
            marks.forEach { (a, b) -> clipRect(left = size.width * a, right = size.width * b) { drawPath(bar, Theme.accent.copy(0.55f)) } }
            clipRect(right = end) { drawPath(bar, Color.White) }
            if (lift > 0f && duration > 0) {
                val c = androidx.compose.ui.geometry.Offset(end, size.height / 2)
                drawCircle(Color.Black.copy(0.22f * lift), 9.5.dp.toPx() * lift, c) // sets it off from the white part
                drawCircle(Color.White, 8.dp.toPx() * lift, c)
            }
        }
        Text("-" + formatTime(maxOf(0, duration - pos)), Modifier.width(barEnd), color = Color.White.copy(0.75f), fontSize = 14.sp,
            fontWeight = FontWeight.Medium, maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}

/** Watch credits (Back) and Next episode (OK), as capsules like the Mac's. */
@Composable
internal fun NextEpisodeButtons() {
    Row(Modifier.padding(40.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.height(40.dp).background(Color.Black.copy(0.45f), CircleShape).border(1.dp, Color.White.copy(0.18f), CircleShape)
            .padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
            Text("Watch credits", color = Color.White.copy(0.9f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
        Row(Modifier.height(40.dp).background(Color.White, CircleShape).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.tv.material3.Icon(Icons.Filled.PlayArrow, null, tint = Color.Black, modifier = Modifier.size(18.dp))
            Text("Next episode", color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun SidePanel(title: String, current: Int, content: LazyListScope.() -> Unit) {
    Box(Modifier.fillMaxHeight().padding(16.dp)) {
        Column(Modifier.width(440.dp).fillMaxHeight().glass(RoundedCornerShape(22.dp), Color.Black.copy(0.7f)).padding(top = 22.dp)) {
            Text(title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 22.dp))
            LazyColumn(
                state = androidx.compose.foundation.lazy.rememberLazyListState((current - 1).coerceAtLeast(0)),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = content,
            )
        }
    }
}

/** A panel row that takes focus when the panel opens if it's the [first] (usually the current choice). */
@Composable
private fun PanelRow(title: String, subtitle: String? = null, selected: Boolean = false, first: Boolean = false, onClick: () -> Unit) {
    val f = remember { FocusRequester() }
    if (first) LaunchedEffect(Unit) { delay(60); runCatching { f.requestFocus() } }
    ListRow((if (selected) "✓  " else "") + title, subtitle, onClick = onClick, modifier = if (first) Modifier.focusRequester(f) else Modifier)
}

private data class T(val group: TrackGroup, val index: Int, val label: String, val selected: Boolean, val lang: String?)

@OptIn(UnstableApi::class)
private fun trackList(tracks: Tracks, type: Int): List<T> = tracks.groups.filter { it.type == type }.flatMap { g ->
    (0 until g.length).filter { g.isTrackSupported(it, true) }.map { i ->
        val f = g.getTrackFormat(i)
        val parts = listOfNotNull(
            f.label ?: f.language?.let(::languageName),
            if (type == C.TRACK_TYPE_AUDIO) codecName(f) else subtitleFormat(f),
            f.channelCount.takeIf { it > 0 && type == C.TRACK_TYPE_AUDIO }?.let { channelsLabel(it) },
            if (f.selectionFlags and C.SELECTION_FLAG_FORCED != 0) "Forced" else null,
        )
        T(g.mediaTrackGroup, i, parts.joinToString(" · ").ifEmpty { "Track ${i + 1}" }, g.isTrackSelected(i), f.language)
    }
}

private fun LazyListScope.audioItems(tracks: Tracks, onPick: (TrackGroup, Int, String?) -> Unit) {
    val audio = trackList(tracks, C.TRACK_TYPE_AUDIO)
    if (audio.isEmpty()) item { Text("No audio tracks", color = Theme.textTertiary, fontSize = 13.sp) }
    itemsIndexed(audio) { i, t -> PanelRow(t.label, selected = t.selected, first = t.selected || (i == 0 && audio.none { it.selected })) { onPick(t.group, t.index, t.lang) } }
}

private fun LazyListScope.subtitleItems(tracks: Tracks, onPick: (TrackGroup?, Int, String?) -> Unit) {
    val text = trackList(tracks, C.TRACK_TYPE_TEXT)
    val off = text.none { it.selected }
    item { PanelRow("Off", selected = off, first = off) { onPick(null, 0, null) } }
    items(text) { t -> PanelRow(t.label, selected = t.selected, first = t.selected) { onPick(t.group, t.index, t.lang) } }
}

/** Stream Info: what's actually playing, and how well (Prime Video's "Stats for nerds"). */
@OptIn(UnstableApi::class)
@Composable
private fun InfoContent(player: ExoPlayer, req: PlaybackRequest, tracks: Tracks, diag: Diagnostics) {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    tick.let { } // refresh once a second
    val v = player.videoFormat
    val a = player.audioFormat
    val sub = trackList(tracks, C.TRACK_TYPE_TEXT).firstOrNull { it.selected }
    val rows = listOfNotNull(
        "Source" to req.stream.headline.lines().joinToString(" "),
        req.stream.filename?.let { "File" to it },
        req.stream.videoSize?.let { "Size" to "%.2f GB".format(it / 1e9) },
        v?.let { "Video" to listOfNotNull("${it.width}×${it.height}", codecName(it), it.frameRate.takeIf { r -> r > 0 }?.let { r -> "%.3g fps".format(r) }).joinToString(" · ") },
        v?.let { "HDR" to hdrName(it) },
        (v?.bitrate?.takeIf { it > 0 } ?: v?.peakBitrate?.takeIf { it > 0 })?.let { "Video bitrate" to "%.1f Mb/s".format(it / 1e6) },
        diag.videoDecoder?.let { "Video decoder" to "$it (${if (isSoftware(it)) "software" else "hardware"})" },
        a?.let { "Audio" to listOfNotNull(it.language?.let(::languageName), codecName(it), channelsLabel(it.channelCount).takeIf { _ -> it.channelCount > 0 },
            it.sampleRate.takeIf { r -> r > 0 }?.let { r -> "${r / 1000} kHz" }).joinToString(" · ") },
        diag.audioDecoder?.let { "Audio decoder" to it },
        "Subtitles" to (sub?.let { it.label + if (it.label.contains("ASS")) " (libass)" else "" } ?: "Off"),
        "Dropped frames" to diag.droppedFrames.toString(),
        diag.bandwidthBps.takeIf { it > 0 }?.let { "Connection" to "%.1f Mb/s".format(it / 1e6) },
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 6.dp)) {
        rows.forEach { (k, value) ->
            Column {
                Text(k, color = Theme.textTertiary, fontSize = 11.sp)
                Text(value, color = Color.White, fontSize = 13.sp)
            }
        }
    }
}

private fun isSoftware(decoder: String) =
    decoder.startsWith("OMX.google.") || decoder.startsWith("c2.android.") || decoder.contains("ffmpeg", true)

private fun codecName(f: Format): String? {
    val m = (f.sampleMimeType ?: f.codecs ?: return null).lowercase()
    return when {
        "dolby-vision" in m -> "Dolby Vision"
        "hevc" in m || "h265" in m -> "HEVC"
        "avc" in m || "h264" in m -> "H.264"
        "av01" in m || "av1" in m -> "AV1"
        "vp9" in m -> "VP9"
        "eac3-joc" in m -> "Dolby Atmos (E-AC-3)"
        "eac3" in m -> "E-AC-3"
        "ac3" in m -> "AC-3"
        "true-hd" in m || "truehd" in m -> "TrueHD"
        "dts" in m -> "DTS"
        "mp4a" in m || "aac" in m -> "AAC"
        "opus" in m -> "Opus"
        "flac" in m -> "FLAC"
        "vorbis" in m -> "Vorbis"
        "mpeg" in m -> "MP3"
        else -> m.substringAfter('/').uppercase()
    }
}

private fun subtitleFormat(f: Format): String? {
    val m = (f.codecs ?: f.sampleMimeType ?: return null).lowercase()
    return when {
        "ssa" in m || "ass" in m -> "ASS"
        "subrip" in m -> "SRT"
        "vtt" in m -> "WebVTT"
        "pgs" in m -> "PGS"
        "dvbsub" in m || "vobsub" in m -> "Bitmap"
        else -> null
    }
}

private fun hdrName(f: Format): String {
    if (f.sampleMimeType?.contains("dolby-vision") == true) return "Dolby Vision"
    return when (f.colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> "HDR10 (PQ)"
        C.COLOR_TRANSFER_HLG -> "HLG"
        else -> "SDR"
    }
}

private fun channelsLabel(n: Int) = when (n) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "$n ch" }

private val languageNames = java.util.concurrent.ConcurrentHashMap<String, String>()
fun languageName(code: String): String =
    languageNames.getOrPut(code) { Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).ifEmpty { code } }

/**
 * For `adb logcat -s EncoreStart`: how long each part of opening the player held the screen up, and the
 * longest gaps between drawn frames until the picture appeared.
 */
private class StartTimer {
    private val start = android.os.SystemClock.elapsedRealtime()
    private var last = start
    private val parts = StringBuilder()
    private val gaps = ArrayList<String>()
    private var running = true
    // Counted from here, so the work that opening the player does is the first gap.
    private var frame = System.nanoTime()
    private val watch = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            val at = android.os.SystemClock.elapsedRealtime() - start
            // Time from the last frame to this one actually running (a late frame carries its planned time).
            val real = System.nanoTime()
            ((real - frame) / 1_000_000).let { if (it > 34) gaps += "$it ms at $at" }
            frame = real
            if (running && android.os.SystemClock.elapsedRealtime() - start < 30_000) android.view.Choreographer.getInstance().postFrameCallback(this)
        }
    }
    init { runCatching { android.view.Choreographer.getInstance().postFrameCallback(watch) } }
    fun mark(part: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        parts.append(part).append(' ').append(now - last).append(" ms, "); last = now
    }
    fun done() {
        if (!running) return
        running = false
        android.util.Log.i("EncoreStart", "$parts" + "picture after ${android.os.SystemClock.elapsedRealtime() - start} ms; frame gaps over 2 frames: ${gaps.take(12)}")
    }
}

fun formatTime(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Tells a single press of ◀/▶ (skip 5 seconds) from the start of scrubbing (pressed again soon, or held). */
internal class SkipTap {
    private var last = 0L
    private var from = 0L

    fun isSkip(now: Long, held: Boolean, scrubbing: Boolean, at: Long): Boolean {
        if (scrubbing || held || now - last < AGAIN_MS) return false
        last = now; from = at
        return true
    }

    /** Where the skip just before this started, if there was one. */
    fun startedFrom(now: Long): Long? = from.takeIf { now - last < AGAIN_MS }

    private companion object { const val AGAIN_MS = 1_000L }
}
