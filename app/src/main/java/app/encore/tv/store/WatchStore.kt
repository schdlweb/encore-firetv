package app.encore.tv.store

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.encore.tv.addon.Meta
import app.encore.tv.addon.SavedTitle
import app.encore.tv.addon.StreamItem
import app.encore.tv.addon.Video
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class WatchEntry(
    val title: SavedTitle,
    val videoId: String,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val episodeThumbnail: String? = null,
    val position: Double,
    val duration: Double,
    val updatedAt: Long,
    /** An unstarted next episode that came out after you watched the one before it. */
    val isNew: Boolean = false,
) {
    /** The next episode of a show, not started yet. */
    val isUpNext get() = duration <= 0.0
    val progress get() = if (duration > 0) minOf(1.0, position / duration) else 0.0
    val isFinished get() = duration > 0 && progress > 0.92
    val remaining get() = maxOf(0.0, duration - position)
    val episodeLabel get() = if (season != null && episode != null) "S%02dE%02d".format(season, episode) else null
}

@Serializable
data class StreamChoice(val videoId: String, val url: String? = null, val filename: String? = null, val bingeGroup: String? = null,
                        /** Known to be the right episode's file, so it may play before the addon has listed it. */
                        val trusted: Boolean = false) {
    /** The stream itself, as far as it's known. */
    val stream: StreamItem? get() = url?.let { StreamItem(null, null, null, it, null, null, null, bingeGroup, filename, null, emptyMap()) }

    fun matches(s: StreamItem) = (url != null && s.url == url) || (filename != null && s.filename == filename)
}

/** Audio and subtitle languages picked for a title, so every episode starts with them. */
@Serializable
data class TrackChoice(val audio: String? = null, val subtitles: String? = null) {
    companion object { const val OFF = "off" }
}

@Serializable
private data class Disk(
    val entries: Map<String, WatchEntry> = emptyMap(),
    val progress: Map<String, Double> = emptyMap(), // videoId -> fraction watched
    val favorites: List<SavedTitle> = emptyList(),
    val streams: Map<String, StreamChoice> = emptyMap(), // metaId -> last stream played
    val tracks: Map<String, TrackChoice> = emptyMap(),
    val removed: Map<String, Long> = emptyMap(), // metaId -> when it was removed from Continue Watching
    val nextUp: List<WatchEntry> = emptyList(), // next episodes, kept so the row is complete at launch
)

@androidx.compose.runtime.Stable
/** Watch progress, finished episodes and My List, saved as JSON in the app's files. */
class WatchStore(context: Context, private val scope: CoroutineScope, profileId: String) {
    private val file = File(context.filesDir, "library-$profileId.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    companion object {
        // Open and write in FIFO order, even across a rapid sign-out and re-entry.
        internal val storage = java.util.concurrent.Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        private val writer = CoroutineScope(kotlinx.coroutines.SupervisorJob() + storage)
    }
    private val atomic = android.util.AtomicFile(file)
    private var disk by mutableStateOf(load())
    private var flushJob: Job? = null

    /** An unreadable library is set aside (not overwritten by the next save) and Encore starts empty. */
    private fun load(): Disk {
        if (!file.exists() && !File(file.path + ".bak").exists()) return Disk()
        return runCatching { json.decodeFromString<Disk>(atomic.openRead().bufferedReader().use { it.readText() }) }.getOrElse {
            runCatching { file.copyTo(File(file.parentFile, file.nameWithoutExtension + ".unreadable-${System.currentTimeMillis()}.json")) }
            Disk()
        }
    }

    private fun update(change: (Disk) -> Disk) {
        disk = change(disk)
        flushJob?.cancel()
        flushJob = scope.launch {
            delay(1500)
            flushNow()
        }
    }

    fun flushNow() {
        flushJob?.cancel()
        flushJob = null
        val snapshot = disk
        writer.launch {
            try {
                val bytes = json.encodeToString(Disk.serializer(), snapshot).toByteArray()
                val output = atomic.startWrite()
                try {
                    output.write(bytes)
                    atomic.finishWrite(output)
                } catch (error: Exception) {
                    atomic.failWrite(output)
                    throw error
                }
            } catch (error: Exception) {
                android.util.Log.e("WatchStore", "Could not save library", error)
            }
        }
    }

    val continueWatching: List<WatchEntry>
        get() = disk.entries.values.filter(::isContinuing).sortedByDescending { it.updatedAt }

    /**
     * Past the first 30 s and not finished. Or an episode opened right after finishing the one before
     * it: closing it a few seconds in shouldn't drop the show from Continue Watching.
     */
    private fun isContinuing(e: WatchEntry): Boolean {
        if (e.isFinished) return false
        if (e.position > 30) return true
        return isWatched(NextEpisodes.previousEpisodeId(e.videoId) ?: return false)
    }

    /** Titles in progress plus next episodes, before the same episode under two ids is merged. */
    private val allContinuing: List<WatchEntry>
        get() {
            val inProgress = continueWatching
            val ids = inProgress.map { it.title.id }.toSet()
            return (inProgress + disk.nextUp.filter { it.title.id !in ids && !isWatched(it.videoId) })
                .distinctBy { it.title.id }.sortedByDescending { it.updatedAt }
        }

    /** The Continue Watching row: titles in progress, and the next episode of shows you're between episodes of. */
    val continueRow: List<WatchEntry> by androidx.compose.runtime.derivedStateOf { NextEpisodes.oneCardPerEpisode(allContinuing) }

    /** Every title showing this episode: the same one can be saved under two ids. */
    fun twins(e: WatchEntry) = (allContinuing.filter { NextEpisodes.sameEpisode(it, e) } + e).distinctBy { it.title.id }

    /** Shows to look for a next episode of, most recent first. */
    val followed: List<WatchEntry>
        get() = disk.entries.values.filter { it.title.type != "movie" && !isContinuing(it) }.sortedByDescending { it.updatedAt }.take(25)

    val nextUp: List<WatchEntry> get() = disk.nextUp
    fun setNextUp(list: List<WatchEntry>) { if (list != disk.nextUp) update { it.copy(nextUp = list) } }

    val favorites: List<SavedTitle> get() = disk.favorites
    fun entry(metaId: String) = disk.entries[metaId]
    fun progress(videoId: String) = disk.progress[videoId] ?: 0.0
    fun isWatched(videoId: String) = (disk.progress[videoId] ?: 0.0) > 0.92

    /** Seconds to resume one specific video from, if it's the one last played. */
    fun resumePosition(metaId: String, videoId: String): Double? {
        val e = disk.entries[metaId] ?: return null
        return if (e.videoId == videoId && e.position > 30 && !e.isFinished) e.position else null
    }

    fun record(meta: Meta, video: Video?, position: Double, duration: Double) {
        if (duration <= 0) return
        val videoId = video?.id ?: meta.id
        val entry = WatchEntry(
            SavedTitle(meta), videoId, video?.season, video?.episode, video?.title?.ifEmpty { null }, video?.thumbnail,
            position, duration, System.currentTimeMillis(),
        )
        // Another episode opened and closed within 30 s doesn't take the place of the one in progress.
        val current = disk.entries[meta.id]
        if (current != null && current.videoId != videoId && current.position > 30 && !current.isFinished && position <= 30) return
        update { it.copy(entries = it.entries + (meta.id to entry), progress = it.progress + (videoId to entry.progress)) }
    }

    fun streamChoice(metaId: String) = disk.streams[metaId]

    fun rememberStream(s: StreamItem, metaId: String, videoId: String, trusted: Boolean = false) {
        update { it.copy(streams = it.streams + (metaId to StreamChoice(videoId, s.url, s.filename, s.bingeGroup, trusted))) }
    }

    fun setWatched(meta: Meta, videos: List<Video>, watched: Boolean) {
        val ids = if (videos.isEmpty()) listOf(meta.id) else videos.map { it.id }
        update { d ->
            val progress = d.progress.toMutableMap()
            ids.forEach { if (watched) progress[it] = 1.0 else progress.remove(it) }
            var entries = d.entries
            val e = d.entries[meta.id]
            if (e != null && e.videoId in ids) {
                entries = if (watched) entries + (meta.id to e.copy(position = e.duration, updatedAt = System.currentTimeMillis()))
                else entries - meta.id
            }
            d.copy(progress = progress, entries = entries)
        }
    }

    fun removeFromContinue(metaId: String) =
        update { it.copy(entries = it.entries - metaId, removed = it.removed + (metaId to System.currentTimeMillis()),
            nextUp = it.nextUp.filter { n -> n.title.id != metaId }) }

    fun wasRemoved(metaId: String, since: Long) = (disk.removed[metaId] ?: 0L) >= since

    /** A resume point from another app (Simkl, AIOStreams' Jellyfin) that's newer than what's here. */
    fun applyRemoteProgress(title: SavedTitle, videoId: String, season: Int?, episode: Int?, episodeTitle: String?,
                            thumbnail: String?, position: Double, duration: Double, at: Long) {
        if (wasRemoved(title.id, at)) return
        val entry = WatchEntry(title, videoId, season, episode, episodeTitle, thumbnail, position,
            if (duration > 0) duration else maxOf(position * 1.5, 1.0), at)
        update { d ->
            d.copy(entries = d.entries + (title.id to entry),
                progress = if (duration > 0) d.progress + (videoId to entry.progress) else d.progress)
        }
    }

    /** A video finished in another app: checked off here, and the title moves past it if it's the newest. */
    fun applyRemoteWatched(title: SavedTitle, videoId: String, season: Int?, episode: Int?, episodeTitle: String?,
                           thumbnail: String?, at: Long) = update { d ->
        // One removed from Continue Watching since then stays removed (or its next episode would bring it back).
        val newer = (d.entries[title.id]?.updatedAt ?: 0L) < at && !wasRemoved(title.id, at)
        d.copy(
            progress = d.progress + (videoId to 1.0),
            entries = if (newer) d.entries + (title.id to WatchEntry(title, videoId, season, episode, episodeTitle, thumbnail, 1.0, 1.0, at))
            else d.entries,
        )
    }

    fun trackChoice(metaId: String) = disk.tracks[metaId]
    fun setAudioChoice(lang: String?, metaId: String) =
        update { it.copy(tracks = it.tracks + (metaId to (it.tracks[metaId] ?: TrackChoice()).copy(audio = lang))) }
    fun setSubtitleChoice(value: String?, metaId: String) =
        update { it.copy(tracks = it.tracks + (metaId to (it.tracks[metaId] ?: TrackChoice()).copy(subtitles = value))) }

    fun isFavorite(id: String) = disk.favorites.any { it.id == id }
    fun toggleFavorite(meta: Meta) = update { d ->
        if (d.favorites.any { it.id == meta.id }) d.copy(favorites = d.favorites.filter { it.id != meta.id })
        else d.copy(favorites = listOf(SavedTitle(meta)) + d.favorites)
    }
}
