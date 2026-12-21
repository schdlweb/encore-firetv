package app.encore.tv

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import app.encore.tv.addon.Languages
import app.encore.tv.addon.LenientJson
import app.encore.tv.player.audioLanguagesIn
import app.encore.tv.player.languageIsClear
import app.encore.tv.player.playingLanguage
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Original languages: the guess, reading Wikidata's answer, and telling a file's languages apart (Mac: Tests/main.swift). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class LanguageChecks {
    @Test fun `guessing by country`() {
        for ((country, code) in listOf("South Korea" to "kor", "South Korea, United States" to "kor", "India" to "hin", "Indonesia" to "ind",
            "USA" to "eng", "US" to "eng", "Denmark" to "dan", "jpn" to "jpn", "Germany/France" to "ger", "Atlantis" to null, "" to null, "," to null))
            assertEquals(country, code, Languages.forCountry(country))
    }

    @Test fun `several original languages`() {
        assertEquals("Q9176", Languages.choose(listOf("Q1860", "Q9176"), "kor"))
        assertEquals("Q1860", Languages.choose(listOf("Q1860", "Q9176"), "fre"))
        assertEquals("Q1860", Languages.choose(listOf("Q1860", "Q9176"), null))
        assertEquals(null, Languages.choose(emptyList(), "fre"))
    }

    @Test fun `reading the answer`() {
        fun ids(json: String) = Languages.values(LenientJson.parseToJsonElement(json) as JsonObject, "P364").map { (it as JsonObject)["id"].toString().trim('"') }
        assertEquals(emptyList<String>(), ids("""{"claims":[]}"""))
        assertEquals(listOf("Q150"), ids("""{"claims":{"P364":[{"mainsnak":{"datavalue":{"value":{"id":"Q1860"}}},"rank":"normal"},{"mainsnak":{"datavalue":{"value":{"id":"Q150"}}},"rank":"preferred"},{"mainsnak":{},"rank":"normal"}]}}"""))
    }

    @Test fun `one code per language`() {
        assertEquals("en", Languages.main("en-US")); assertEquals("ja", Languages.main("jpn"))
        for ((a, b) in listOf("fre" to "fra", "ger" to "deu", "chi" to "zho", "cmn" to "zh", "dut" to "nld", "fil" to "tgl"))
            assertEquals(a, Languages.main(a), Languages.main(b))
        assertEquals(null, Languages.main("und")); assertEquals(null, Languages.main(null))
    }

    private fun audio(selected: Int, vararg langs: String?) = Tracks(langs.mapIndexed { i, l ->
        Tracks.Group(TrackGroup("$i", Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setLanguage(l).build()), false,
            intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(i == selected))
    })

    @Test fun `when a file has to wait for the answer`() {
        assertTrue(languageIsClear(audio(0, "eng"), false))
        assertTrue("two French tracks", languageIsClear(audio(0, "fre", "fr-CA", null), false))
        assertFalse(languageIsClear(audio(0, "eng", "kor"), false))
        assertTrue("anime in Japanese", languageIsClear(audio(1, "eng", "jpn"), true))
        assertFalse("anime on its dub", languageIsClear(audio(0, "eng", "jpn"), true))
        assertEquals(setOf("en", "ko"), audioLanguagesIn(audio(0, "eng", "kor", "en-US")))
        assertEquals("ko", playingLanguage(audio(1, "eng", "kor")))
    }
}
