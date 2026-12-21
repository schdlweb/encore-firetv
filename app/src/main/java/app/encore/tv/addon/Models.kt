package app.encore.tv.addon

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

// Stremio addon protocol types, ported from Encore's Models.swift. Addons in the wild are
// loose with types (numbers as strings, strings as numbers, odd extras), so everything
// optional reads leniently: a malformed field becomes null instead of failing the response.

val LenientJson = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

// MARK: lenient readers

internal fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.unescapeHtml()

private val entity = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")
private val named = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0",
    "hellip" to "…", "mdash" to "—", "ndash" to "–", "rsquo" to "’", "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“")

/** Some metadata sources send HTML entities in names and summaries ("Jun&apos;ya"). */
fun String.unescapeHtml(): String = if ('&' !in this) this else entity.replace(this) { m ->
    val e = m.groupValues[1]
    when {
        e.startsWith("#x") -> e.drop(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }
        e.startsWith("#") -> e.drop(1).toIntOrNull()?.let { String(Character.toChars(it)) }
        else -> named[e]
    } ?: m.value
}

/** A field some addons send as a string and others as a number. */
internal fun JsonObject.flexString(key: String): String? {
    val p = this[key] as? JsonPrimitive ?: return null
    if (p.isString) return p.content.ifEmpty { null }
    val d = p.doubleOrNull ?: return null
    return if (d == Math.rint(d)) d.toLong().toString() else d.toString()
}

internal fun JsonObject.int(key: String): Int? {
    val p = this[key] as? JsonPrimitive ?: return null
    if (p.isString) return p.content.toIntOrNull()
    return p.doubleOrNull?.toInt()
}

internal fun JsonObject.long(key: String): Long? {
    val p = this[key] as? JsonPrimitive ?: return null
    if (p.isString) return p.content.toLongOrNull()
    return p.longOrNull ?: p.doubleOrNull?.toLong()
}

internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

/** An array, dropping elements that fail rather than failing the array. */
internal fun <T> JsonObject.lossy(key: String, parse: (JsonElement) -> T?): List<T> =
    (this[key] as? JsonArray)?.mapNotNull { runCatching { parse(it) }.getOrNull() } ?: emptyList()

internal fun JsonObject.strings(key: String): List<String>? =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.unescapeHtml() }

fun parseISODate(s: String): Instant? =
    runCatching { OffsetDateTime.parse(s).toInstant() }.getOrNull()
        ?: runCatching { Instant.parse(s) }.getOrNull()
        ?: runCatching { LocalDate.parse(s.take(10)).atStartOfDay().toInstant(ZoneOffset.UTC) }.getOrNull()

// MARK: Manifest

data class Manifest(
    val id: String,
    val name: String,
    val version: String?,
    val description: String?,
    val logo: String?,
    val types: List<String>,
    val catalogs: List<CatalogDef>,
    val resources: List<String>,
) {
    fun supports(resource: String) = resources.contains(resource)

    companion object {
        fun parse(o: JsonObject) = Manifest(
            id = o.str("id") ?: "unknown",
            name = o.str("name") ?: "Addon",
            version = o.flexString("version"),
            description = o.str("description"),
            logo = o.str("logo"),
            types = o.strings("types") ?: emptyList(),
            catalogs = o.lossy("catalogs") { CatalogDef.parse(it as JsonObject) },
            resources = o.lossy("resources") {
                if (it is JsonPrimitive) it.content else (it as JsonObject).str("name")
            },
        )
    }
}

data class CatalogExtra(val name: String, val isRequired: Boolean, val options: List<String>)

data class CatalogDef(val type: String, val id: String, val name: String, val extra: List<CatalogExtra>) {
    val key get() = "$type|$id"

    fun supports(extraName: String) = extra.any { it.name == extraName }
    val isSearchable get() = supports("search")

    /** Can be shown as a plain row: no required extra other than a genre we can default. */
    val isBrowsable: Boolean
        get() = extra.filter { it.isRequired }.all { it.name == "genre" && it.options.isNotEmpty() }

    val defaultGenre get() = extra.firstOrNull { it.name == "genre" && it.isRequired }?.options?.firstOrNull()

    val displayType
        get() = when (type) {
            "movie" -> "Movies"; "series" -> "Series"; "anime" -> "Anime"; "tv" -> "TV"
            else -> type.replaceFirstChar { it.uppercase() }
        }

    companion object {
        fun parse(o: JsonObject): CatalogDef {
            val type = o.str("type")!!
            val id = o.str("id")!!
            val extra = o.lossy("extra") {
                val e = it as JsonObject
                CatalogExtra(e.str("name")!!, e.bool("isRequired") ?: false, e.lossy("options") { p -> (p as JsonPrimitive).content })
            }.toMutableList()
            // Legacy manifests list extras as bare names.
            val required = o.strings("extraRequired") ?: emptyList()
            for (n in o.strings("extraSupported") ?: emptyList()) {
                if (extra.none { it.name == n }) extra += CatalogExtra(n, required.contains(n), emptyList())
            }
            return CatalogDef(type, id, o.str("name") ?: id, extra)
        }
    }
}

// MARK: Meta

data class CastMember(val name: String, val character: String? = null, val photo: String? = null)

data class Video(
    val id: String,
    val title: String,
    val season: Int?,
    val episode: Int?,
    val released: Instant?,
    val thumbnail: String?,
    val overview: String?,
) {
    val label: String? get() = if (season != null && episode != null) "S%02dE%02d".format(season, episode) else null

    /** Out already. No air date counts as out. */
    fun hasAired(now: Instant = Instant.now()) = released == null || released <= now

    /**
     * For an entry whose metahub artwork names a different season than the entry itself,
     * the same video re-labelled with the artwork's season and episode.
     */
    fun refiledByArtwork(): Video {
        val t = thumbnail ?: return this
        if (!t.contains("episodes.metahub.space/")) return this
        val parts = runCatching { URI(t).path.split("/").filter { it.isNotEmpty() } }.getOrNull() ?: return this
        // ["tt7078180", "0", "2", "w780.jpg"]
        if (parts.size < 4) return this
        val s = parts[1].toIntOrNull() ?: return this
        val e = parts[2].toIntOrNull() ?: return this
        if (s == season) return this
        val base = id.split(":").firstOrNull() ?: return this
        return copy(season = s, episode = e, id = "$base:$s:$e")
    }

    companion object {
        fun parse(o: JsonObject) = Video(
            id = o.str("id")!!,
            title = o.str("title") ?: o.str("name") ?: "",
            season = o.int("season"),
            episode = o.int("episode") ?: o.int("number"),
            released = o.str("released")?.let(::parseISODate),
            thumbnail = o.str("thumbnail"),
            overview = o.str("overview") ?: o.str("description"),
        )
    }
}

data class Meta(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val posterShape: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val released: Instant? = null,
    val imdbRating: String? = null,
    val runtime: String? = null,
    val genres: List<String> = emptyList(),
    val cast: List<CastMember> = emptyList(),
    val directors: List<String> = emptyList(),
    val videos: List<Video> = emptyList(),
    val trailerYouTubeId: String? = null,
    val writers: List<String> = emptyList(),
    val country: String? = null,
    val status: String? = null,
    val certification: String? = null,
    private val rawMalId: String? = null,
    private val rawImdbId: String? = null,
) {
    val malId: Int?
        get() = if (id.startsWith("mal:")) id.drop(4).toIntOrNull() else rawMalId?.toIntOrNull()

    /** The title's IMDb id, even when the addon keys it by MAL/Kitsu id. */
    val imdbId: String?
        get() {
            if (id.startsWith("tt")) return id
            if (id.startsWith("imdb:tt")) return id.drop(5)
            if (rawImdbId?.startsWith("tt") == true) return rawImdbId
            val fromVideo = videos.firstOrNull()?.id?.split(":")?.firstOrNull()
            return fromVideo?.takeIf { it.startsWith("tt") }
        }

    val isAnimeLike: Boolean
        get() = listOf("mal:", "kitsu:", "anilist:", "anidb:").any { id.startsWith(it) } || rawMalId != null ||
            type.startsWith("anime") || genres.any { it.equals("anime", ignoreCase = true) }

    val year: String? get() = releaseInfo?.take(4)

    val isSeriesLike: Boolean get() = type == "series" || type == "anime" || videos.size > 1

    /** AIOStreams answers for an addon that failed with a stand-in item named "[❌] <addon>". */
    val upstreamError: AddonException.Upstream?
        get() {
            if (!name.startsWith("[❌]")) return null
            val addon = name.removePrefix("[❌]").trim()
            val message = description?.trim()?.ifEmpty { null }
            return AddonException.Upstream(addon.ifEmpty { "The addon" }, message)
        }

    /** Fills gaps in a catalog preview from the full meta, keeping what the preview had. */
    fun mergedWith(full: Meta) = full.copy(
        poster = full.poster ?: poster,
        background = full.background ?: background,
        logo = full.logo ?: logo,
        description = full.description ?: description,
        imdbRating = full.imdbRating ?: imdbRating,
        releaseInfo = full.releaseInfo ?: releaseInfo,
        released = full.released ?: released,
        genres = full.genres.ifEmpty { genres },
        trailerYouTubeId = full.trailerYouTubeId ?: trailerYouTubeId,
    )

    /** Seasons in order, specials (season 0) last. */
    val seasons: List<Int>
        get() = videos.mapNotNull { it.season }.distinct().sortedWith(compareBy({ it == 0 }, { it }))

    /**
     * Whether an episode can be watched yet. Listings often carry the rest of a season with no dates
     * (The Apothecary Diaries: Season 3's second half, months early), so an undated episode right after
     * one from the last year isn't out, unless a later one is or the show has ended.
     */
    fun isOut(v: Video, now: Instant = Instant.now()): Boolean {
        if (v.released != null) return v.hasAired(now)
        if (status.equals("ended", ignoreCase = true)) return true
        val ordered = orderedEpisodes
        val i = ordered.indexOfFirst { it.id == v.id }
        if (i < 0 || ordered.drop(i + 1).any { it.released != null && it.hasAired(now) }) return true
        val before = ordered.take(i).lastOrNull { it.released != null }?.released ?: return true
        return before < now.minus(java.time.Duration.ofDays(365))
    }

    /** Regular episodes in viewing order. */
    val orderedEpisodes: List<Video>
        get() = videos.filter { (it.season ?: 1) > 0 }.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))

    companion object {
        fun parse(o: JsonObject): Meta {
            val links = o.lossy("links") {
                val l = it as JsonObject
                Triple(l.str("name")!!, l.str("category")!!, l.str("url"))
            }
            fun linkNames(cat: String) = links.filter { it.second == cat }.map { it.first }

            val appExtras = o.obj("app_extras")
            val extrasCast = appExtras?.lossy("cast") {
                val c = it as JsonObject
                CastMember(c.str("name")!!, c.str("character"), c.str("photo"))
            } ?: emptyList()
            val cast = extrasCast.ifEmpty {
                val castLinks = linkNames("Cast").map { CastMember(it) }
                castLinks.ifEmpty { (o.strings("cast") ?: emptyList()).map { CastMember(it) } }
            }
            // Some metadata files specials under season 1 with clashing ids; their artwork link
            // still says where they belong, so move them back; any remaining clash keeps the first.
            val seen = HashSet<String>()
            val videos = o.lossy("videos") { Video.parse(it as JsonObject) }.map { it.refiledByArtwork() }.filter { seen.add(it.id) }
            val trailers = o.lossy("trailers") { val t = it as JsonObject; t.str("source") to t.str("type") }
            val trailerStreams = o.lossy("trailerStreams") { (it as JsonObject).str("ytId") }
            val country = o.flexString("country") ?: o.strings("country")?.firstOrNull()

            return Meta(
                id = o.str("id")!!,
                type = o.str("type") ?: "movie",
                name = o.str("name") ?: "Untitled",
                poster = o.str("poster"),
                posterShape = o.str("posterShape"),
                background = o.str("background"),
                logo = englishLogo(o.str("logo")),
                description = o.str("description"),
                releaseInfo = o.flexString("releaseInfo") ?: o.flexString("year"),
                released = o.str("released")?.let(::parseISODate),
                imdbRating = o.flexString("imdbRating"),
                runtime = o.flexString("runtime"),
                genres = o.strings("genres") ?: o.strings("genre") ?: linkNames("Genres"),
                cast = cast,
                directors = o.strings("director") ?: linkNames("Directors"),
                videos = videos,
                trailerYouTubeId = trailers.firstOrNull { it.second == null || it.second == "Trailer" }?.first
                    ?: trailers.firstOrNull()?.first ?: trailerStreams.firstOrNull(),
                writers = o.strings("writer") ?: linkNames("Writers"),
                country = country,
                status = o.str("status"),
                certification = appExtras?.str("certification"),
                rawMalId = o.flexString("_malId"),
                rawImdbId = o.str("_imdbId") ?: o.str("imdb_id"),
            )
        }
    }
}

// MARK: Streams

private val dvRegex = Regex("""(?i)(\bDV\b|\bDoVi\b|Dolby[ ._-]?Vision)""")
private val hdrRegex = Regex("""(?i)\bHDR(10)?(\+|Plus)?\b""")
private val extraRegex = Regex("""(?i)(\b(OVA|OAD|ONA|NCOP|NCED|SP\d{0,2}|Specials?|Extras?|Bonus|Recap|Menu|PV)\b|Picture[ ._-]?Drama|Creditless)""")

private val sourceKinds = listOf(
    Regex("""(?i)\bremux\b""") to "Remux",
    Regex("""(?i)\b(blu-?ray|bdrip|brrip|bd)\b""") to "BluRay",
    Regex("""(?i)\bweb-?dl\b""") to "WEB-DL",
    Regex("""(?i)\bweb-?rip\b""") to "WEBRip",
    Regex("""(?i)\bhdtv\b""") to "HDTV",
    Regex("""(?i)\bweb\b""") to "WEB",
)

data class StreamItem(
    val name: String?,
    val title: String?,
    val description: String?,
    val url: String?,
    val infoHash: String?,
    val fileIdx: Int?,
    val externalUrl: String?,
    val bingeGroup: String?,
    val filename: String?,
    val videoSize: Long?,
    val requestHeaders: Map<String, String>,
) {
    val id: String get() = url ?: infoHash?.let { "$it:${fileIdx ?: -1}" } ?: externalUrl ?: hashCode().toString()
    val isPlayable get() = url != null

    /** AIOStreams puts the formatted summary in `name` and details in `description`. */
    val headline get() = name ?: "Stream"
    val details get() = description ?: title ?: filename ?: ""

    /** Dolby Vision without an HDR10 base layer (profile 5). */
    val isDolbyVisionOnly: Boolean
        get() {
            val text = listOfNotNull(name, description, title, filename).joinToString(" ")
            return dvRegex.containsMatchIn(text) && !hdrRegex.containsMatchIn(text)
        }

    /**
     * What a stream is known by when it's marked as not working: its link, and what it is (source, file
     * and size), since an addon asked again may hand out the same file under a fresh link.
     */
    val failureKeys: List<String>
        get() = listOfNotNull(url, if (filename != null || videoSize != null) "file|${name ?: ""}|${filename ?: ""}|${videoSize ?: 0}" else null)

    /** Whether this looks like an OVA/special/extra rather than a regular episode. */
    val looksLikeExtra get() = isExtraName(listOfNotNull(filename, description, title).joinToString(" "))

    /** Where the release came from, e.g. "BluRay". */
    val sourceTag: String?
        get() {
            val text = listOfNotNull(filename, description, title).joinToString(" ")
            return sourceKinds.firstOrNull { it.first.containsMatchIn(text) }?.second
        }

    /** Name and first detail line on one line, for status text. */
    val oneLine: String
        get() {
            val head = headline.lines().joinToString(" ")
            val first = details.lines().firstOrNull()?.ifBlank { null }
            return listOfNotNull(head, first).joinToString(" · ")
        }

    companion object {
        fun isExtraName(text: String) = extraRegex.containsMatchIn(text)

        fun parse(o: JsonObject): StreamItem {
            val hints = o.obj("behaviorHints")
            val headers = hints?.obj("proxyHeaders")?.obj("request")
                ?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.content?.let { k to it } }?.toMap() ?: emptyMap()
            return StreamItem(
                name = o.str("name"),
                title = o.str("title"),
                description = o.str("description"),
                url = o.str("url"),
                infoHash = o.str("infoHash"),
                fileIdx = o.int("fileIdx"),
                externalUrl = o.str("externalUrl"),
                bingeGroup = hints?.str("bingeGroup"),
                filename = hints?.str("filename"),
                videoSize = hints?.long("videoSize"),
                requestHeaders = headers,
            )
        }
    }
}

data class SubtitleItem(val id: String?, val url: String, val lang: String) {
    companion object {
        fun parse(o: JsonObject) = SubtitleItem(o.str("id"), o.str("url")!!, o.str("lang") ?: "und")
    }
}

/**
 * Shows whose only logo spells the Japanese title. Nothing in the listing says so, so they're named here;
 * without a logo, the English name is written out instead.
 */
private val japaneseLogos = setOf("tt39394153") // Firefly Wedding ("Hotaru no Yomeiri")

fun englishLogo(url: String?) = url?.takeUnless { u -> japaneseLogos.any { it in u } }

/** What's kept of a title in the library (Continue Watching, My List). */
@Serializable
data class SavedTitle(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val releaseInfo: String? = null,
) {
    constructor(m: Meta) : this(m.id, m.type, m.name, m.poster, m.background, m.logo, m.releaseInfo)

    fun toMeta() = Meta(id = id, type = type, name = name, poster = poster, background = background, logo = englishLogo(logo), releaseInfo = releaseInfo)
}
