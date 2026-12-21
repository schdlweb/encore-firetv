package app.encore.tv.store

import app.encore.tv.addon.Meta
import app.encore.tv.addon.SavedTitle
import app.encore.tv.addon.Video
import java.time.Instant

/** Which episode comes next for a show, and its Continue Watching card (port of AppState+Discovery). */
object NextEpisodes {
    /** A show you stopped between episodes keeps its card this long. */
    private const val RECENT_MS = 60L * 24 * 3600 * 1000

    private val order = compareBy<Video>({ it.season ?: 1 }, { it.episode ?: 0 })

    /** The latest regular episode that's watched (or is the title's finished entry). */
    fun furthestWatched(videos: List<Video>, entry: String, isWatched: (String) -> Boolean): Video? =
        videos.filter { (it.season ?: 1) > 0 && (it.id == entry || isWatched(it.id)) }.maxWithOrNull(order)

    /** The regular episode after the furthest one finished; the first when none is; null after the last one. */
    fun nextToWatch(videos: List<Video>, finishedEntry: String, isWatched: (String) -> Boolean): Video? {
        val ordered = videos.filter { (it.season ?: 1) > 0 }.sortedWith(order)
        val last = furthestWatched(ordered, finishedEntry, isWatched) ?: return ordered.firstOrNull()
        return ordered.getOrNull(ordered.indexOfFirst { it.id == last.id } + 1)
    }

    /**
     * The card for the next episode: it has come out since you watched the last one, or you watched
     * some of the show in the last 60 days. [e] is the title's own entry.
     */
    fun card(meta: Meta, e: WatchEntry, isWatched: (String) -> Boolean, now: Instant = Instant.now()): WatchEntry? {
        val finished = if (e.isFinished) e.videoId else ""
        if (e.title.type == "movie" || furthestWatched(meta.videos, finished, isWatched) == null) return null
        val next = nextToWatch(meta.videos, finished, isWatched) ?: return null
        if (!meta.isOut(next, now) || isWatched(next.id)) return null
        val aired = next.released?.toEpochMilli()
        val isNew = aired != null && aired > e.updatedAt
        if (!isNew && now.toEpochMilli() - e.updatedAt > RECENT_MS) return null
        return WatchEntry(
            SavedTitle(meta).copy(id = e.title.id, type = e.title.type), next.id, next.season, next.episode,
            next.title.ifEmpty { null }, next.thumbnail, 0.0, 0.0, if (isNew) aired!! else e.updatedAt, isNew = isNew,
        )
    }

    /** What the Play button offers for [next]: that episode if it's out, else the last one that is, to watch again. */
    fun offer(meta: Meta, next: Video, now: Instant = Instant.now()): Pair<Video, String> {
        val last = if (meta.isOut(next, now)) null
            else meta.orderedEpisodes.takeWhile { it.id != next.id }.lastOrNull { meta.isOut(it, now) }
        return if (last != null) last to "Watch Again ${last.label ?: ""}".trim() else next to "Play ${next.label ?: ""}".trim()
    }

    /**
     * A show can be saved under two ids (an anime one and an IMDb one) for the same episode: it shows
     * once, the most recent. Matched by episode id, or by name, season and episode.
     */
    fun oneCardPerEpisode(entries: List<WatchEntry>): List<WatchEntry> {
        val seen = HashSet<String>()
        return entries.filter { e ->
            val keys = listOf(e.videoId, named(e))
            val fresh = keys.none { it in seen }
            seen += keys
            fresh
        }
    }

    fun sameEpisode(a: WatchEntry, b: WatchEntry) = a.videoId == b.videoId || named(a) == named(b)

    private fun named(e: WatchEntry) =
        // Two films can share a name: the year tells them apart.
        "${normalizedName(e.title.name)}|${e.season ?: -1}|${e.episode ?: e.title.releaseInfo?.take(4) ?: -1}"

    fun normalizedName(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** "tt1:2:5" → "tt1:2:4"; null for a first episode or a movie. */
    fun previousEpisodeId(videoId: String): String? {
        val parts = videoId.split(":")
        val episode = parts.last().toIntOrNull()
        if (parts.size < 3 || episode == null || episode <= 1) return null
        return (parts.dropLast(1) + (episode - 1).toString()).joinToString(":")
    }
}
