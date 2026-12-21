package app.encore.tv.store

import android.content.Context
import app.encore.tv.addon.Http
import app.encore.tv.addon.Http.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File

@Serializable
data class AvatarPick(val name: String, val url: String, val from: String)

@Serializable
data class AvatarGroup(val title: String, val picks: List<AvatarPick>)

@Serializable
private data class AvatarCache(val savedAt: Long, val groups: List<AvatarGroup>)

/**
 * Profile pictures from popular titles, fetched (not bundled): anime characters from AniList,
 * TV characters from TVMaze, and movie posters from Cinemeta. None needs an API key. The list is
 * kept for a week so the picker opens instantly.
 */
object AvatarCatalog {
    private val json = Json { ignoreUnknownKeys = true }
    private var memory: List<AvatarGroup>? = null

    // AniList ids.
    private val anime = listOf(
        113415 to "Jujutsu Kaisen", 20 to "Naruto", 21 to "One Piece", 16498 to "Attack on Titan",
        101922 to "Demon Slayer", 21459 to "My Hero Academia", 1535 to "Death Note", 5114 to "Fullmetal Alchemist",
        140960 to "Spy x Family", 813 to "Dragon Ball Z", 127230 to "Chainsaw Man", 154587 to "Frieren",
        151807 to "Solo Leveling", 21087 to "One Punch Man", 199 to "Spirited Away", 21519 to "Your Name",
    )

    private val tv = listOf(
        "Stranger Things", "Breaking Bad", "Game of Thrones", "The Office", "Friends", "Wednesday",
        "The Boys", "Squid Game", "The Last of Us", "House of the Dragon", "Peaky Blinders", "The Mandalorian",
        "Better Call Saul", "Succession", "The Bear", "Severance",
    )

    suspend fun load(context: Context): List<AvatarGroup> = withContext(Dispatchers.IO) {
        memory?.let { return@withContext it }
        val file = File(context.cacheDir, "avatars.json")
        val cached = runCatching { json.decodeFromString(AvatarCache.serializer(), file.readText()) }.getOrNull()
        if (cached != null && System.currentTimeMillis() - cached.savedAt < 7 * 86_400_000L && cached.groups.isNotEmpty()) {
            memory = cached.groups; return@withContext cached.groups
        }
        val groups = coroutineScope {
            val a = async { runCatching { animeGroup() }.getOrNull() }
            val t = async { runCatching { tvGroup() }.getOrNull() }
            val m = async { runCatching { movieGroup() }.getOrNull() }
            listOfNotNull(a.await(), t.await(), m.await()).filter { it.picks.isNotEmpty() }
        }
        if (groups.isNotEmpty()) {
            memory = groups
            runCatching { file.writeText(json.encodeToString(AvatarCache.serializer(), AvatarCache(System.currentTimeMillis(), groups))) }
        }
        groups.ifEmpty { cached?.groups ?: emptyList() }
    }

    /** One AniList query for every show's main characters (aliases m0, m1, …). */
    private suspend fun animeGroup(): AvatarGroup {
        val fields = anime.mapIndexed { i, (id, _) ->
            "m$i: Media(id: $id) { characters(role: MAIN, sort: FAVOURITES_DESC, perPage: 3) { nodes { name { full } image { large } } } }"
        }.joinToString(" ")
        val body = buildJsonObject { put("query", "{ $fields }") }.toString()
        val req = Request.Builder().url("https://graphql.anilist.co")
            .post(body.toRequestBody("application/json".toMediaType())).header("Accept", "application/json").build()
        val text = Http.quick.newCall(req).await().use { it.body?.string() } ?: return AvatarGroup("Anime", emptyList())
        val data = json.parseToJsonElement(text).jsonObject["data"]?.jsonObject ?: return AvatarGroup("Anime", emptyList())
        val picks = anime.indices.flatMap { i ->
            val nodes = (data["m$i"] as? JsonObject)?.get("characters")?.jsonObject?.get("nodes") as? JsonArray ?: return@flatMap emptyList()
            nodes.mapNotNull { n ->
                val o = n.jsonObject
                val url = (o["image"] as? JsonObject)?.get("large")?.let { (it as? JsonPrimitive)?.content } ?: return@mapNotNull null
                if ("default.jpg" in url) return@mapNotNull null
                AvatarPick((o["name"] as? JsonObject)?.get("full")?.jsonPrimitive?.content ?: "", url, anime[i].second)
            }
        }
        return AvatarGroup("Anime", picks)
    }

    /** TVMaze: each show's top-billed characters that have their own picture. */
    private suspend fun tvGroup(): AvatarGroup = coroutineScope {
        val picks = tv.map { show ->
            async {
                runCatching {
                    val url = "https://api.tvmaze.com/singlesearch/shows?q=${java.net.URLEncoder.encode(show, "UTF-8")}&embed=cast"
                    val text = Http.quick.newCall(Request.Builder().url(url).build()).await().use { if (it.isSuccessful) it.body?.string() else null }
                        ?: return@runCatching emptyList()
                    val cast = json.parseToJsonElement(text).jsonObject["_embedded"]?.jsonObject?.get("cast")?.jsonArray ?: return@runCatching emptyList()
                    cast.mapNotNull { c ->
                        val ch = c.jsonObject["character"]?.jsonObject ?: return@mapNotNull null
                        val img = (ch["image"] as? JsonObject)?.get("medium")?.let { (it as? JsonPrimitive)?.content } ?: return@mapNotNull null
                        AvatarPick(ch["name"]?.jsonPrimitive?.content ?: "", img, show)
                    }.take(3)
                }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten()
        AvatarGroup("TV Shows", picks)
    }

    /** Cinemeta's popular movies: their posters, cropped to a circle. */
    private suspend fun movieGroup(): AvatarGroup {
        val text = Http.quick.newCall(Request.Builder().url("https://cinemeta-catalogs.strem.io/top/catalog/movie/top.json").build())
            .await().use { if (it.isSuccessful) it.body?.string() else null } ?: return AvatarGroup("Movies", emptyList())
        val metas = json.parseToJsonElement(text).jsonObject["metas"]?.jsonArray ?: return AvatarGroup("Movies", emptyList())
        val picks = metas.mapNotNull { m ->
            val o = m.jsonObject
            val poster = o["poster"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val name = o["name"]?.jsonPrimitive?.content ?: ""
            AvatarPick(name, poster, name)
        }.take(24)
        return AvatarGroup("Movies", picks)
    }
}
