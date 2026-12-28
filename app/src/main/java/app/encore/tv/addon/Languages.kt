package app.encore.tv.addon

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import app.encore.tv.addon.Http.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The language a title was made in, and language-code spellings (port of OriginalLanguage.swift). */
object Languages {
    private val client = Http.quick.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()

    // MARK: Guessing

    /** Without asking anyone: Japanese for anime, otherwise the (first) country's main language. */
    fun guess(meta: Meta): String? = if (meta.isAnimeLike) "jpn" else meta.country?.let(::forCountry)

    /** For a country as addons write it: "South Korea", "US", or several ("France, Germany"). */
    fun forCountry(raw: String): String? {
        val first = raw.lowercase().split(',', '/', '|', ';').map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        // Some addons put a language code there ("jpn").
        return countries[first] ?: first.takeIf { it in iso3 }
    }

    private val countries: Map<String, String> = mapOf(
        "jpn" to listOf("japan", "jp"),
        "kor" to listOf("south korea", "korea", "republic of korea", "korea, south", "kr"),
        "chi" to listOf("china", "cn", "taiwan", "tw", "hong kong", "hk"),
        "tha" to listOf("thailand", "th"), "fil" to listOf("philippines", "ph"), "hin" to listOf("india", "in"),
        "ind" to listOf("indonesia", "id"), "vie" to listOf("vietnam", "vn"),
        "fre" to listOf("france", "fr"), "ger" to listOf("germany", "de", "west germany", "austria", "at"), "ita" to listOf("italy", "it"),
        "spa" to listOf("spain", "es", "mexico", "mx", "argentina", "ar", "colombia", "co", "chile", "cl"),
        "por" to listOf("brazil", "br", "portugal", "pt"),
        "dan" to listOf("denmark", "dk"), "swe" to listOf("sweden", "se"), "nor" to listOf("norway", "no"), "fin" to listOf("finland", "fi"),
        "ice" to listOf("iceland", "is"), "dut" to listOf("netherlands", "the netherlands", "nl"), "pol" to listOf("poland", "pl"),
        "rus" to listOf("russia", "ru", "soviet union"), "tur" to listOf("turkey", "türkiye", "tr"),
        "per" to listOf("iran", "ir"), "heb" to listOf("israel", "il"),
        "eng" to listOf("united states", "united states of america", "usa", "us", "united kingdom", "uk", "gb",
            "canada", "ca", "australia", "au", "new zealand", "nz", "ireland", "ie"),
    ).flatMap { (code, names) -> names.map { it to code } }.toMap()

    private val iso3: Set<String> by lazy {
        Locale.getISOLanguages().mapNotNull { runCatching { Locale(it).isO3Language }.getOrNull() }.toSet()
    }

    // MARK: Asking Wikidata

    /**
     * Two small requests: the title's item, then its original language. (The query service, which answers
     * in one, is often too busy to answer at all.) null: not known, or no answer.
     */
    suspend fun lookUp(imdb: String, guess: String?): String? {
        val found = get("action" to "query", "list" to "search", "srlimit" to "1", "srprop" to "", "srsearch" to "haswbstatement:P345=$imdb")
        val item = ((found?.obj("query")?.get("search") as? JsonArray)?.firstOrNull() as? JsonObject)?.str("title") ?: return null
        val id = choose(claims("P364", item).mapNotNull { (it as? JsonObject)?.str("id") }, guess) ?: return null
        return known[id] ?: claims("P219", id).mapNotNull { (it as? JsonPrimitive)?.content }
            .firstOrNull { it !in setOf("mul", "und", "zxx", "mis") }
    }

    /** Several original languages (a film partly in English): the one the guess agrees with, else the first listed. */
    fun choose(ids: List<String>, guess: String?): String? =
        ids.firstOrNull { ids.size > 1 && guess != null && known[it]?.let(::main) == main(guess) } ?: ids.firstOrNull()

    /**
     * Wikidata's ids for the usual languages, which saves a request. Varieties that have no code of their
     * own there (American English, Mandarin) are only known from here.
     */
    private val known = mapOf(
        "Q1860" to "eng", "Q7976" to "eng", "Q7979" to "eng", "Q44676" to "eng", "Q5287" to "jpn", "Q9176" to "kor",
        "Q7850" to "chi", "Q9192" to "chi", "Q727694" to "chi", "Q9186" to "chi",
        "Q1321" to "spa", "Q150" to "fre", "Q188" to "ger", "Q652" to "ita", "Q5146" to "por", "Q750553" to "por", "Q7737" to "rus",
        "Q1568" to "hin", "Q5885" to "tam", "Q8097" to "tel", "Q36236" to "mal", "Q33673" to "kan", "Q9610" to "ben",
        "Q1571" to "mar", "Q58635" to "pan", "Q1617" to "urd", "Q9217" to "tha", "Q9240" to "ind", "Q9199" to "vie",
        "Q33298" to "fil", "Q34057" to "fil", "Q13955" to "ara", "Q9288" to "heb", "Q9168" to "per", "Q256" to "tur",
        "Q809" to "pol", "Q8798" to "ukr", "Q9056" to "cze", "Q9067" to "hun", "Q7913" to "rum", "Q9129" to "gre",
        "Q7411" to "dut", "Q9035" to "dan", "Q9027" to "swe", "Q9043" to "nor", "Q1412" to "fin", "Q294" to "ice", "Q7026" to "cat",
    )

    /** A property's values: the preferred ones if any are marked so, else all that aren't withdrawn. */
    fun values(answer: JsonObject?, property: String): List<JsonElement> {
        // An empty list, not an empty object, when there are none.
        val all = ((answer?.get("claims") as? JsonObject)?.get(property) as? JsonArray)?.mapNotNull { it as? JsonObject } ?: return emptyList()
        return all.filter { it.str("rank") == "preferred" }.ifEmpty { all.filter { it.str("rank") != "deprecated" } }
            .mapNotNull { it.obj("mainsnak")?.obj("datavalue")?.get("value") }
    }

    private suspend fun claims(property: String, item: String) =
        values(get("action" to "wbgetclaims", "entity" to item, "property" to property), property)

    /** Asked to slow down: Wikidata is left alone until then. */
    @Volatile private var pausedUntil = 0L

    private suspend fun get(vararg query: Pair<String, String>): JsonObject? {
        if (SystemClock.elapsedRealtime() < pausedUntil) return null
        val url = "https://www.wikidata.org/w/api.php".toHttpUrl().newBuilder()
            .apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.addQueryParameter("format", "json").build()
        val req = Request.Builder().url(url)
            .header("User-Agent", "Encore/0.1 (personal media player)").build() // Wikimedia asks clients to identify themselves
        return withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(req).await().use { r ->
                    if (r.code == 429 || r.code == 503)
                        pausedUntil = SystemClock.elapsedRealtime() + (r.header("Retry-After")?.toLongOrNull() ?: 60L).coerceIn(30, 3600) * 1000
                    if (!r.isSuccessful) null else r.body?.string()?.let { LenientJson.parseToJsonElement(it) as? JsonObject }
                }
            }.getOrNull()
        }
    }

    // MARK: Preferred languages, picked by name

    val common = listOf("eng", "jpn", "kor", "chi", "spa", "fre", "ger", "ita", "por", "hin", "tel", "tam", "ara", "rus",
        "tur", "pol", "dut", "swe", "nor", "dan", "fin", "tha", "vie", "ind")

    /** The codes in a saved list, one per language ("en,eng" is one). A code nobody knows is kept as it is. */
    fun chosen(list: String): List<String> =
        list.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { main(it) ?: it }

    fun same(a: String, b: String) = (main(a) ?: a) == (main(b) ?: b)

    /** Takes the language out if it's in the list, else adds it last. */
    fun toggled(code: String, list: String): String = chosen(list).let { l ->
        if (l.any { same(it, code) }) l.filterNot { same(it, code) } else l + code
    }.joinToString(",")

    // MARK: Codes

    /** One code per language, whatever the file calls it: "fre", "fra" and "fr-FR" are all "fr". null if untagged. */
    @OptIn(UnstableApi::class)
    fun main(code: String?): String? =
        code?.trim()?.replace('_', '-')?.let { Util.normalizeLanguageCode(it) }?.substringBefore('-')
            ?.let { if (it == "tl") "fil" else it }?.takeIf { it.isNotEmpty() && it != "und" }

    /** Every spelling a file might use for a language: "jpn" → jpn, ja; "chi" → chi, zho, zh, cmn. */
    fun codes(code: String): List<String> {
        val c = code.lowercase().trim()
        val out = mutableListOf(c)
        val alt = mapOf("chi" to listOf("zho", "zh", "cmn"), "zho" to listOf("chi", "zh", "cmn"), "fil" to listOf("tgl", "tl"),
            "tgl" to listOf("fil", "tl"), "fre" to listOf("fra", "fr"), "fra" to listOf("fre", "fr"), "ger" to listOf("deu", "de"),
            "deu" to listOf("ger", "de"), "dut" to listOf("nld", "nl"), "nld" to listOf("dut", "nl"), "per" to listOf("fas", "fa"),
            "fas" to listOf("per", "fa"), "rum" to listOf("ron", "ro"), "ron" to listOf("rum", "ro"), "gre" to listOf("ell", "el"),
            "ell" to listOf("gre", "el"), "cze" to listOf("ces", "cs"), "ces" to listOf("cze", "cs"))
        alt[c]?.let { out += it }
        if (c.length == 3) Locale.getISOLanguages().firstOrNull { runCatching { Locale(it).isO3Language }.getOrNull() == c }?.let { out += it }
        return out.distinct()
    }
}
