package io.github.peerless2012.ass.media

import android.os.Handler
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.MimeTypes.TEXT_SSA
import androidx.media3.common.Player.Listener
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.github.peerless2012.ass.AssRender
import io.github.peerless2012.ass.AssTrack
import io.github.peerless2012.ass.Ass
import io.github.peerless2012.ass.media.parser.AssHeaderParser
import io.github.peerless2012.ass.media.render.AssOverlayManager
import io.github.peerless2012.ass.media.type.AssRenderType

/**
 * Handles ASS subtitle rendering and integration with ExoPlayer.
 *
 * This class listens to ExoPlayer events and manages the creation, selection, and rendering of ASS
 * subtitle tracks.
 * @param renderType The subtitle render type.
 */
@OptIn(UnstableApi::class)
class AssHandler(
    val renderType: AssRenderType,
    val config: AssHandlerConfig = AssHandlerConfig()
    ) : Listener {

    /** The ASS instance used for creating tracks and renderers. This is lazy to avoid loading
     * libass if the played media does not have ASS tracks. */
    private val assDelegate = lazy { Ass() }
    val ass by assDelegate

    /** The current ASS renderer. It's created as soon as a ASS track is detected. */
    var render: AssRender? = null
        private set

    /**
     * AssRender changed callback
     */
    var renderCallback: ((AssRender?) -> Unit)? = null

    /** The currently selected ASS track. */
    var track: AssTrack? = null
        private set

    /** The available ASS tracks in the current media. */
    private val availableTracks = mutableMapOf<String, AssTrack>()

    /** Fonts encountered before any ASS track was created. Flushed in [createTrack]. */
    private val pendingFonts = mutableListOf<Pair<String, ByteArray>>()

    /** The size of the video track. */
    var videoSize = Size.ZERO
        private set

    /** The size of the surface on which subtitles are rendered. */
    var surfaceSize = Size.ZERO
        private set

    /**  The video frame time. (Encore: every frame; was 3, which stepped karaoke.)  */
    val videoFramePeriod = 1

    /** (Encore) Changes a file's styles before libass reads them, given the names of the fonts there are. */
    var restyle: ((String, Set<String>) -> String)? = null
    /** Read on the loading thread, and only for a file that has styled subtitles. */
    var ownFonts: () -> List<Pair<String, ByteArray>> = { emptyList() }

    /** The fonts that came with this media, by name. */
    private val fontNames = java.util.Collections.synchronizedSet(HashSet<String>())
    /**
     * Headers waiting for the file's fonts. In an MKV those come after the tracks but before the first
     * line, so that's when the styles are read again, now knowing which fonts are missing.
     */
    private val headers = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

    private fun settleFonts(trackId: String, track: AssTrack) {
        val header = headers.remove(trackId) ?: return
        // libass goes by the latest style of a name.
        val styles = restyled(header)
        track.readBuffer(styles)
        pool.readBuffer(trackId, styles, 0, styles.size)
    }

    fun restyled(data: ByteArray, offset: Int = 0, length: Int = data.size): ByteArray {
        val change = restyle
        val bytes = data.copyOfRange(offset, offset + length)
        // Not UTF-8 (UTF-16 files, say): left alone, as reading and writing it back would break it.
        val text = runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull()
        return if (change == null || text == null) bytes else change(text, synchronized(fontNames) { fontNames.toSet() }).toByteArray()
    }

    /** (Encore) Renders upcoming frames on several cores; the GL overlay draws from it. */
    val pool = ParallelAssPool()

    private var videoFrameIndex = 0

    var videoTime = -1L
        set(value) {
            if (field == value) {
                return
            }
            field = value
            if (videoFrameIndex == 0) {
                videoTimeCallback?.invoke(value)
            }
            videoFrameIndex++
            if (videoFrameIndex >= videoFramePeriod) {
                videoFrameIndex %= videoFramePeriod
            }
        }

    var videoTimeCallback: ((Long) -> Unit)? = null

    /** The overlay manager for toggling the effects renderer. */
    private var overlayManager: AssOverlayManager? = null

    /** The current selected ass format. */
    private var format: Format? = null

    /** The playback control thread handler. */
    private lateinit var handler: Handler

    /**
     * Initializes the handler with the provided ExoPlayer instance.
     * @param player The ExoPlayer instance to attach to.
     */
    fun init(player: ExoPlayer) {
        player.addListener(this)
        handler = Handler(player.applicationLooper)
        if (renderType == AssRenderType.EFFECTS_CANVAS || renderType == AssRenderType.EFFECTS_OPEN_GL) {
            overlayManager = AssOverlayManager(this, player, renderType == AssRenderType.EFFECTS_OPEN_GL)
        }
    }

    /**
     * Handles transitions between media items in the player and resets everything to the initial
     * state.
     */
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        super.onMediaItemTransition(mediaItem, reason)
        Log.i("AssHandler", "onMediaItemTransition: item = ${mediaItem}, reason = $reason")
        render = null
        track = null
        availableTracks.clear()
        pool.reset()
        pendingFonts.clear()
        fontNames.clear()
        headers.clear()
        videoSize = Size.ZERO
        videoTime = -1
        videoFrameIndex = 0
        overlayManager?.disable()
        renderCallback?.invoke(null)
    }

    /**
     * Handles changes to the tracks available in the current media.
     * Configures the selected ASS track if available.
     * @param tracks The selected tracks.
     */
    override fun onTracksChanged(tracks: Tracks) {
        Log.i("AssHandler", "onTracksChanged $tracks")

        val selectedVideoTrack = getSelectedVideoTrack(tracks)
        if (selectedVideoTrack != null) {
            setVideoSize(selectedVideoTrack.width, selectedVideoTrack.height)
        }

        format = getSelectedAssTrack(tracks)
        if (format == null) {
            Log.i("AssHandler", "subtitle track disabled")
            pool.select(null)
            track = null
            render?.setTrack(null)
            overlayManager?.disable()
            return
        }

        updateTrack()
    }

    private fun updateTrack() {
        val track = availableTracks.firstNotNullOfOrNull {
            // When media without external subtitles, format id will not change.
            // When media with external subtitles, format will become like 1:1 .
            // So to compat both situation, we extract the actual id after the colon.
            if (format?.id?.substringAfter(":") == it.key) {
                it.value
            } else {
                null
            }
        }
        if (track == null || this.track == track) return

        Log.i("AssHandler", "subtitle track changed to $format")
        pool.setStorageSize(videoSize.width, videoSize.height)
        if (surfaceSize.isValid) pool.setSurfaceSize(surfaceSize.width, surfaceSize.height)
        pool.select(format?.id?.substringAfter(":"))
        this.track = track
        val render = requireNotNull(render)
        render.setStorageSize(videoSize.width, videoSize.height)
        if (renderType == AssRenderType.OVERLAY_CANVAS || renderType == AssRenderType.OVERLAY_OPEN_GL) {
            val renderSize = computeRenderSize(surfaceSize.width, surfaceSize.height)
            render.setFrameSize(renderSize.width, renderSize.height)
        } else {
            val renderSize = computeRenderSize(videoSize.width, videoSize.height)
            render.setFrameSize(renderSize.width, renderSize.height)
        }
        render.setTrack(track)

        // Player func call need in create thread.
        overlayManager?.let {
            handler.post { it.enable(render) }
        }
    }

    /**
     * Handles changes to the surface size for video playback.
     * Notifies the callback if the size has changed.
     * @param width The new width of the surface.
     * @param height The new height of the surface.
     */
    override fun onSurfaceSizeChanged(width: Int, height: Int) {
        super.onSurfaceSizeChanged(width, height)
        Log.i("AssHandler", "onSurfaceSizeChanged: width = $width, height = $height")
        if (surfaceSize.width == width && surfaceSize.height == height) return
        surfaceSize = Size(width, height)
        pool.setSurfaceSize(width, height)
        if ((renderType == AssRenderType.OVERLAY_CANVAS || renderType == AssRenderType.OVERLAY_OPEN_GL) && surfaceSize.isValid) {
            val renderSize = computeRenderSize(width, height)
            if (renderSize.width != width || renderSize.height != height) {
                Log.i("AssHandler", "Downscaling render: ${width}x${height} -> ${renderSize.width}x${renderSize.height} (maxPixels=${config.maxRenderPixels})")
            }
            render?.setFrameSize(renderSize.width, renderSize.height)
        }
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        super.onVideoSizeChanged(videoSize)
        this.videoSize = Size(videoSize.width, videoSize.height)
        pool.setStorageSize(videoSize.width, videoSize.height)
        Log.i("AssHandler", "onVideoSizeChanged: width = ${videoSize.width}, height = ${videoSize.height}")
    }

    /**
     * Updates the video size for the ASS renderer. Called as soon as the video size is known in
     * order to properly render subtitles.
     * @param width The width of the video.
     * @param height The height of the video.
     */
    fun setVideoSize(width: Int, height: Int) {
        Log.i("AssHandler", "setVideoSize: width = $width, height = $height")
        videoSize = Size(width, height)
        pool.setStorageSize(width, height)
    }

    /**
     * Returns true if the current media has ASS tracks, false otherwise.
     */
    fun hasTracks(): Boolean {
        return availableTracks.isNotEmpty()
    }

    /**
     * Adds a font to the ASS library. If no tracks have been created yet, the font is buffered
     * and will be added when the first track is created via [createTrack].
     */
    @Synchronized
    fun addFont(name: String, data: ByteArray) {
        pool.addFont(name, data)
        if (restyle != null) fontNames += FontNames.of(data)
        if (hasTracks()) {
            ass.addFont(name, data)
        } else {
            pendingFonts.add(name to data)
        }
    }

    /**
     * Creates a new ASS track from the given format and saves it in the [availableTracks].
     * The renderer and libass are also created if needed.
     * @param format The format of the ASS track.
     * @return The created ASS track.
     */
    @Synchronized
    fun createTrack(format: Format): AssTrack {
        Log.i("AssHandler", "createTrack: format = $format")
        // Ensure the renderer is created before creating tracks.
        createRenderIfNeeded()
        if (!hasTracks()) ownFonts().forEach { (name, data) -> ass.addFont(name, data); pool.addFont(name, data) }

        // Flush any fonts that were buffered before the first track was created.
        if (pendingFonts.isNotEmpty()) {
            for ((name, data) in pendingFonts) {
                ass.addFont(name, data)
            }
            pendingFonts.clear()
        }

        val track = ass.createTrack()
        var header: ByteArray? = null
        if (format.initializationData.size > 0) {
            val original = AssHeaderParser.parse(format, renderType != AssRenderType.CUES)
            header = restyled(original)
            if (restyle != null) headers[format.id!!] = original
            track.readBuffer(header)
        }
        availableTracks[format.id!!] = track
        pool.createTrack(format.id!!, header)

        updateTrack()

        return track
    }

    /**
     * Ensures the ASS renderer is created if it does not already exist.
     */
    private fun createRenderIfNeeded() {
        if (render != null) return
        Log.i("AssHandler", "createRender")
        render = ass.createRender().also { render ->
            if (videoSize.isValid) {
                render.setStorageSize(videoSize.width, videoSize.height)
            }
            if (videoSize.isValid) {
                val renderSize = computeRenderSize(videoSize.width, videoSize.height)
                render.setFrameSize(renderSize.width, renderSize.height)
            }
            if (renderType == AssRenderType.OVERLAY_CANVAS || renderType == AssRenderType.OVERLAY_OPEN_GL) {
                if (surfaceSize.isValid) {
                    val renderSize = computeRenderSize(surfaceSize.width, surfaceSize.height)
                    render.setFrameSize(renderSize.width, renderSize.height)
                }
            } else {
                if (videoSize.isValid) {
                    val renderSize = computeRenderSize(videoSize.width, videoSize.height)
                    render.setFrameSize(renderSize.width, renderSize.height)
                }
            }
            Log.i("AssHandler", "Ass cacheSize: ${config.cacheSize}MB")
            Log.i("AssHandler", "Ass glyphSize: ${config.glyphSize}")
            render.setCacheLimit(config.glyphSize, config.cacheSize)
        }
        renderCallback?.invoke(render)
    }

    /**
     * Reads a dialogue into the track of the given [trackId].
     * Thread-safe: AssTrack.readChunk internally acquires the shared libass lock.
     */
    fun readTrackDialogue(
        trackId: String?,
        start: Long,
        duration: Long,
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size
    ) {
        val t = availableTracks[trackId] ?: return
        settleFonts(trackId!!, t)
        t.readChunk(start, duration, data, offset, length)
        pool.readChunk(trackId, start, duration, data, offset, length)
    }

    /**
     * Retrieves the selected video track, if any.
     */
    private fun getSelectedVideoTrack(tracks: Tracks): Format? {
        return tracks.groups.find { group ->
            if (group.isSelected) {
                (0 until group.length).any { index ->
                    val track = group.getTrackFormat(index)
                    MimeTypes.isVideo(track.sampleMimeType)
                }
            } else {
                false
            }
        }?.getTrackFormat(0)
    }

    /**
     * Retrieves the ID of the selected ASS track, if any.
     * @param tracks The selected tracks.
     * @return The ID of the selected ASS track, or null if none.
     */
    private fun getSelectedAssTrack(tracks: Tracks): Format? {
        return tracks.groups.find { group ->
            if (group.isSelected) {
                (0 until group.length).any { index ->
                    val track = group.getTrackFormat(index)
                    track.sampleMimeType == TEXT_SSA || track.codecs == TEXT_SSA
                }
            } else {
                false
            }
        }?.getTrackFormat(0)
    }

    /**
     * Releases all native resources held by this handler.
     */
    fun release() {
        pool.release()
        videoTimeCallback = null
        overlayManager?.disable()
        render?.release()
        render = null
        availableTracks.values.forEach { it.release() }
        availableTracks.clear()
        track = null
        pendingFonts.clear()
        if (assDelegate.isInitialized()) {
            ass.release()
        }
    }

    /**
     * Checks if the size is valid (both width and height are greater than 0).
     */
    private val Size.isValid
        get() = width > 0 && height > 0

    /**
     * Computes the actual render size, downscaling proportionally if the frame
     * exceeds [AssHandlerConfig.maxRenderPixels].
     *
     * The result is aligned to even numbers for consistent libass internal layout.
     *
     * @param width  Target frame width (surface or video size)
     * @param height Target frame height
     * @return The (possibly downscaled) render size
     */
    fun computeRenderSize(width: Int, height: Int): Size {
        val max = config.maxRenderPixels
        if (max <= 0) return Size(width, height)
        val pixels = width.toLong() * height
        if (pixels <= max) return Size(width, height)
        val scale = Math.sqrt(max.toDouble() / pixels).toFloat()
        // Align to even numbers for libass internal layout
        val w = ((width * scale).toInt() and 0x7FFFFFFE).coerceAtLeast(2)
        val h = ((height * scale).toInt() and 0x7FFFFFFE).coerceAtLeast(2)
        return Size(w, h)
    }
}