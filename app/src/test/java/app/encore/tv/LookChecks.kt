package app.encore.tv

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.encore.tv.addon.SkipSegment
import app.encore.tv.player.Controls
import app.encore.tv.player.NextEpisodeButtons
import app.encore.tv.player.Option
import app.encore.tv.store.AppState
import app.encore.tv.ui.EncoreTheme
import app.encore.tv.ui.ProfileScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draws the player's controls and "Who's watching?" to app/build.nosync/look-*.png, at the TV's 1080p. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w960dp-h540dp-land-xhdpi", application = android.app.Application::class)
class LookChecks {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun picture(name: String): android.graphics.Bitmap {
        lateinit var b: android.graphics.Bitmap
        compose.mainClock.advanceTimeBy(900); compose.waitForIdle()
        compose.runOnUiThread {
            val v = compose.activity.window.decorView
            b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(b))
            java.io.File("build.nosync/look-$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        return b
    }

    private fun controls(name: String, at: Long, target: Long? = null): android.graphics.Bitmap {
        val bar = FocusRequester()
        compose.setContent { EncoreTheme { Box(Modifier.fillMaxSize().background(Color(0xFF6B7F86))) {
            Controls("The Apothecary Diaries", "S3E1 · A Title", listOf("1080p"), androidx.compose.runtime.remember(at) { mutableLongStateOf(at) }, 1_440_000, true,
                listOf(SkipSegment(SkipSegment.Kind.INTRO, 60.0, 150.0, "t"), SkipSegment(SkipSegment.Kind.OUTRO, 1300.0, 1390.0, "t")),
                bar, FocusRequester(), { _, _ -> }, {}, listOf(Option("Skip Intro", androidx.compose.material.icons.Icons.Filled.FastForward, named = true) {}, Option("Audio", Icons.Filled.VolumeUp) {}), false,
                scrubTarget = target, scrubOrigin = target?.let { 83_000 })
        } } }
        compose.runOnIdle { bar.requestFocus() }
        return picture(name)
    }

    @Test fun `the knob is centred on the end of the white part`() {
        val b = controls("bar", 720_000)
        // Halfway through: the middle of the bar, which runs from 40+96 dp to 960-40-78 dp.
        val middle = (136 + (842 - 136) / 2) * 2
        // The knob's row is the one with the widest white run around the middle that isn't the bar itself.
        fun white(x: Int, y: Int) = b.getPixel(x, y) == android.graphics.Color.WHITE
        val rows = (700 until b.height).filter { white(middle, it) }
        assertTrue("no knob", rows.size in 28..36)
        val top = rows.first() + 4 // above the bar: only the knob is here
        var l = middle; while (white(l - 1, top)) l--
        var r = middle; while (white(r + 1, top)) r++
        assertEquals(middle.toFloat(), (l + r) / 2f, 1.5f)
    }

    @Test fun `seeking puts the time over the knob`() { controls("seeking", 83_000, 83_000) }

    @Test fun `removing the focused track action restores focus to an available option`() {
        val audio = FocusRequester()
        val showAudio = androidx.compose.runtime.mutableStateOf(true)
        val position = mutableLongStateOf(2000)
        val bar = FocusRequester()
        val options = FocusRequester()
        compose.setContent { EncoreTheme {
            Controls("Title", null, emptyList(), position, 60_000, true, emptyList(), bar, options,
                { _, _ -> }, {}, buildList {
                    add(Option("Skip", Icons.Filled.FastForward) {})
                    if (showAudio.value) add(Option("Audio", Icons.Filled.VolumeUp, audio) {})
                }, false)
        } }
        compose.runOnIdle { audio.requestFocus() }
        compose.runOnIdle { showAudio.value = false }
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Skip") and androidx.compose.ui.test.isFocused()).assertExists()
    }

    @Test fun `the next episode buttons draw`() {
        compose.setContent { EncoreTheme { Box(Modifier.fillMaxSize().background(Color(0xFF6B7F86)), contentAlignment = Alignment.BottomEnd) { NextEpisodeButtons() } } }
        picture("next")
    }

    private fun profiles(name: String, pictures: List<String?>) {
        val state = AppState(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        listOf("Robin", "Guest", "A Very Long Profile Name").forEachIndexed { i, n ->
            val p = state.createProfile(n, null)
            pictures.getOrNull(i)?.let { state.profiles.setAvatar(p.id, it) }
        }
        compose.setContent { EncoreTheme { Box(Modifier.fillMaxSize().background(app.encore.tv.ui.Theme.base)) { ProfileScreen(state) {} } } }
        repeat(8) { compose.mainClock.advanceTimeBy(300); compose.waitForIdle(); Thread.sleep(60) }
        picture(name)
        compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Focused, true))
            .fetchSemanticsNodes().let { assertEquals("one profile is highlighted", 1, it.size) }
    }
    @Test fun `who's watching with initials`() = profiles("profiles", emptyList())
    @Test fun `who's watching with pictures`() {
        val dir = java.io.File("build.nosync/avatars")
        val f = dir.listFiles()?.sorted().orEmpty().map { "file://" + it.absolutePath }
        org.junit.Assume.assumeTrue(f.isNotEmpty())
        profiles("profiles-pictures", f)
    }
}
