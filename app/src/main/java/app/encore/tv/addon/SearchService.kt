package app.encore.tv.addon

import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.URLEncoder

/**
 * Title search that doesn't go through the addon (port of SearchService.swift):
 * IMDb's suggestion endpoint for movies and shows, AniList for anime (opened by MAL id).
 */
object SearchService {
    data class Section(val title: String, val items: List<Meta>)

    suspend fun search(query: String, publish: (List<Section>, Boolean) -> Unit) = coroutineScope {
        val results = kotlinx.coroutines.channels.Channel<Pair<Boolean, List<Meta>?>>(2)
        for (anime in listOf(false, true)) launch {
            val items = try {
                if (anime) anilistSearch(query) else imdbSearch(query)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) { null }
            results.send(anime to items)
        }
        val sections = mutableListOf<Section>()
        var failed = false
        repeat(2) {
            val (anime, items) = results.receive()
            if (items == null) failed = true
            else if (anime) sections.add(Section("Anime", items))
            else {
                sections.add(Section("Movies", items.filter { it.type == "movie" }))
                sections.add(Section("Shows", items.filter { it.type == "series" }))
            }
            publish(sections.filter { it.items.isNotEmpty() }, failed)
        }
        val ids = sections.filter { it.title != "Anime" }.flatMap { it.items }.mapTo(HashSet()) { it.id }
        val anime = sections.find { it.title == "Anime" } ?: return@coroutineScope
        if (ids.isEmpty()) return@coroutineScope
        val duplicates = anime.items.take(10).map { a ->
            async { a.id.takeIf { a.malId?.let { imdbIdForMal(it) } in ids } }
        }.awaitAll().filterNotNull().toSet()
        if (duplicates.isNotEmpty()) publish(sections.map { section ->
            if (section === anime) section.copy(items = section.items.filterNot { it.id in duplicates }) else section
        }.filter { it.items.isNotEmpty() }, failed)
    }

    suspend fun imdbIdForMal(mal: Int): String? =
        (Http.getJson("https://arm.haglund.dev/api/v2/ids?source=myanimelist&id=$mal") as? JsonObject)?.str("imdb")

    suspend fun imdbSearch(query: String): List<Meta> {
        val q = query.lowercase().trim()
        if (q.isEmpty()) return emptyList()
        val enc = URLEncoder.encode(q, "UTF-8").replace("+", "%20")
        val shard = if (q.first().isLetter()) q.first().toString() else "x"
        val resp = Http.getJson("https://v3.sg.media-imdb.com/suggestion/$shard/$enc.json") as? JsonObject ?: throw java.io.IOException("Search unavailable")
        return (resp["d"] as? JsonArray)?.mapNotNull { el ->
            val item = el as? JsonObject ?: return@mapNotNull null
            val id = item.str("id")?.takeIf { it.startsWith("tt") } ?: return@mapNotNull null
            val name = item.str("l") ?: return@mapNotNull null
            val type = when (item.str("qid")) {
                "movie", "tvMovie" -> "movie"
                "tvSeries", "tvMiniSeries" -> "series"
                else -> return@mapNotNull null
            }
            Meta(
                id = id, type = type, name = name,
                poster = item.obj("i")?.str("imageUrl")?.replace("._V1_.jpg", "._V1_QL80_UX400_.jpg"),
                releaseInfo = item.str("yr") ?: item.int("y")?.toString(),
            )
        } ?: emptyList()
    }

    suspend fun anilistSearch(query: String): List<Meta> {
        val gql = """
            query(${'$'}s:String){Page(perPage:20){media(search:${'$'}s,type:ANIME,isAdult:false,sort:SEARCH_MATCH){
              idMal format seasonYear averageScore genres title{romaji english} coverImage{extraLarge large} bannerImage}}}
        """.trimIndent()
        val body = buildJsonObject { put("query", gql); putJsonObject("variables") { put("s", query) } }
        val resp = Http.postJson("https://graphql.anilist.co", body.toString()) as? JsonObject ?: throw java.io.IOException("Search unavailable")
        val media = resp.obj("data")?.obj("Page")?.get("media") as? JsonArray ?: throw java.io.IOException("Search unavailable")
        return media.mapNotNull { el ->
            val m = el as? JsonObject ?: return@mapNotNull null
            // Streams resolve by MAL id; entries without one (mostly unreleased) can't play.
            val mal = m.int("idMal") ?: return@mapNotNull null
            Meta(
                id = "mal:$mal",
                type = if (m.str("format") == "MOVIE") "movie" else "series",
                name = m.obj("title")?.str("english") ?: m.obj("title")?.str("romaji") ?: "Untitled",
                poster = m.obj("coverImage")?.str("extraLarge") ?: m.obj("coverImage")?.str("large"),
                releaseInfo = m.int("seasonYear")?.toString(),
                background = m.str("bannerImage"),
                genres = m.strings("genres") ?: emptyList(),
                imdbRating = m.int("averageScore")?.let { "%.1f".format(it / 10.0) },
            )
        }
    }
}
