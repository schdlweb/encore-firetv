package app.encore.tv.addon

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs

data class SkipSegment(val kind: Kind, val start: Double, val end: Double, val source: String) {
    enum class Kind { INTRO, RECAP, OUTRO }

    val id get() = "$kind@${start.toInt()}"

    val buttonTitle
        get() = when (kind) { Kind.INTRO -> "Skip Intro"; Kind.RECAP -> "Skip Recap"; Kind.OUTRO -> "Skip Credits" }

    fun contains(t: Double) = t >= start - 0.5 && t < end - 1.5
}

/**
 * Intro/recap/credits times for an episode or movie (port of SegmentService.swift):
 * IntroDB (keyed by IMDb id + season/episode), then AniSkip for anime (keyed by MAL id).
 * The file's own chapters ("Opening", "Ending"…) win for any kind they cover.
 */
object SegmentService {
    fun fromChapters(chapters: List<MkvChapters.Chapter>, duration: Double): List<SkipSegment> {
        val out = mutableListOf<SkipSegment>()
        for ((i, ch) in chapters.withIndex()) {
            val end = chapters.getOrNull(i + 1)?.time ?: duration
            val length = end - ch.time
            if (length <= 5) continue
            val t = ch.title.lowercase().trim()
            val kind = when {
                matches(t, listOf("op", "opening", "intro", "introduction", "opening credits", "opening song", "title sequence", "theme song")) -> SkipSegment.Kind.INTRO
                matches(t, listOf("ed", "ending", "end credits", "credits", "outro", "closing credits", "ending song", "closing")) -> SkipSegment.Kind.OUTRO
                matches(t, listOf("recap", "previously", "previously on")) -> SkipSegment.Kind.RECAP
                else -> null
            } ?: continue
            // A 20-minute "Intro" chapter is a mislabel, not something to skip.
            if (length >= (if (kind == SkipSegment.Kind.OUTRO) 600 else 240)) continue
            out += SkipSegment(kind, ch.time, end, "chapters")
        }
        return out
    }

    private fun matches(title: String, words: List<String>) = words.any { w ->
        title == w || title.startsWith("$w ") || title.startsWith("$w:") || title.startsWith("$w-") ||
            Regex("^${Regex.escape(w)}\\s*\\d+$").matches(title)
    }

    /** Chapters first, then the web for any kind the file doesn't mark. */
    suspend fun all(meta: Meta, video: Video?, duration: Double, chapters: List<MkvChapters.Chapter>): List<SkipSegment> {
        val fromFile = fromChapters(chapters, duration)
        val kinds = fromFile.map { it.kind }.toSet()
        val fromWeb = fetch(meta, video, duration).filter { it.kind !in kinds }
        return (fromFile + fromWeb).sortedBy { it.start }
    }

    suspend fun fetch(meta: Meta, video: Video?, duration: Double): List<SkipSegment> {
        val (imdb, season, episode) = episodeIds(meta, video)
        if (imdb != null) {
            val found = introDB(imdb, season, episode)
            if (found.isNotEmpty()) return found
        }
        if (!(meta.isAnimeLike || meta.genres.any { it.equals("animation", true) })) return emptyList()
        val ep = episode ?: video?.episode ?: return emptyList()
        val mal = malId(meta, imdb, season) ?: return emptyList()
        return aniSkip(mal, ep, duration)
    }

    private fun episodeIds(meta: Meta, video: Video?): Triple<String?, Int?, Int?> {
        val metaImdb = meta.id.takeIf { it.startsWith("tt") }
        if (video != null) {
            val parts = video.id.split(":")
            if (parts.size == 3 && parts[0].startsWith("tt")) return Triple(parts[0], parts[1].toIntOrNull(), parts[2].toIntOrNull())
            return Triple(metaImdb ?: meta.imdbId, video.season, video.episode)
        }
        return Triple(metaImdb, null, null)
    }

    private suspend fun introDB(imdb: String, season: Int?, episode: Int?): List<SkipSegment> {
        val q = if (season != null && episode != null) "&season=$season&episode=$episode" else "&is_movie=true"
        val body = Http.getJson("https://api.introdb.app/segments?imdb_id=$imdb$q") as? JsonObject ?: return emptyList()
        val fields = if (season == null) listOf("outro" to SkipSegment.Kind.OUTRO)
        else listOf("intro" to SkipSegment.Kind.INTRO, "recap" to SkipSegment.Kind.RECAP, "outro" to SkipSegment.Kind.OUTRO)
        return fields.mapNotNull { (key, kind) ->
            val seg = body.obj(key) ?: return@mapNotNull null
            val s = seg.flexString("start_sec")?.toDoubleOrNull() ?: return@mapNotNull null
            val e = seg.flexString("end_sec")?.toDoubleOrNull() ?: return@mapNotNull null
            if (e > s) SkipSegment(kind, s, e, "IntroDB") else null
        }
    }

    private suspend fun malId(meta: Meta, imdb: String?, season: Int?): Int? {
        val prefix = meta.id.substringBefore(":")
        val raw = meta.id.split(":").getOrNull(1) ?: ""
        // A MAL id names one season; trust it for single-season shows and season 1.
        meta.malId?.let { if ((season ?: 1) <= 1 || meta.seasons.count { s -> s > 0 } <= 1) return it }
        if (imdb != null) {
            val arr = Http.getJson("https://arm.haglund.dev/api/v2/imdb?id=$imdb") as? JsonArray
            val tv = arr?.mapNotNull { it as? JsonObject }?.filter { (it.str("media") ?: "TV") == "TV" }
            if (!tv.isNullOrEmpty()) {
                val s = season ?: 1
                val pick = tv.firstOrNull { it.int("thetvdb-season") == s } ?: tv.firstOrNull { it.int("themoviedb-season") == s }
                    ?: tv.singleOrNull()
                pick?.int("myanimelist")?.let { return it }
            }
        }
        if (prefix in listOf("kitsu", "anilist", "anidb") && raw.isNotEmpty()) {
            (Http.getJson("https://arm.haglund.dev/api/v2/ids?source=$prefix&id=$raw") as? JsonObject)?.int("myanimelist")?.let { return it }
        }
        return if (prefix == "mal") raw.toIntOrNull() else null
    }

    private suspend fun aniSkip(mal: Int, episode: Int, duration: Double): List<SkipSegment> {
        val types = listOf("op", "ed", "recap", "mixed-op", "mixed-ed").joinToString("&") { "types=$it" }
        val body = Http.getJson("https://api.aniskip.com/v2/skip-times/$mal/$episode?$types&episodeLength=0") as? JsonObject
            ?: return emptyList()
        if (body.bool("found") != true) return emptyList()
        val results = (body["results"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: return emptyList()
        fun len(r: JsonObject) = r.flexString("episodeLength")?.toDoubleOrNull()
        val sorted = results.sortedBy { abs((len(it) ?: duration) - duration) }
        val out = mutableListOf<SkipSegment>()
        for (r in sorted) {
            val kind = when (r.str("skipType")) {
                "op", "mixed-op" -> SkipSegment.Kind.INTRO
                "ed", "mixed-ed" -> SkipSegment.Kind.OUTRO
                "recap" -> SkipSegment.Kind.RECAP
                else -> continue
            }
            if (out.any { it.kind == kind }) continue
            // Off by more than ~20s means a different cut; its times would be wrong here.
            val l = len(r)
            if (l != null && l > 0 && duration > 0 && abs(l - duration) > 20) continue
            val iv = r.obj("interval") ?: continue
            out += SkipSegment(kind, iv["startTime"]!!.jsonPrimitive.double, iv["endTime"]!!.jsonPrimitive.double, "AniSkip")
        }
        return out
    }
}
