package app.encore.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import app.encore.tv.addon.Meta
import app.encore.tv.player.Controls
import app.encore.tv.player.LogoInk
import app.encore.tv.player.Option
import app.encore.tv.player.TitleLogo
import app.encore.tv.player.TitleLogos
import app.encore.tv.ui.EncoreTheme
import coil.ImageLoader
import coil.decode.DataSource
import coil.request.ErrorResult
import coil.request.SuccessResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The title's logo over the player's controls, and when its name stands in. Pictures go to app/build.nosync/look-logo-*.png. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w960dp-h540dp-land-xhdpi", application = android.app.Application::class)
class TitleLogoChecks {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @After fun tearDown() = coil.Coil.reset()

    private val name = "The Apothecary Diaries"
    private val line = "S1, E12 · Passion Flower"

    /** Lettering on a transparent canvas, as logo sites hand it out. */
    private fun lettering(words: String, color: Int, size: Float = 90f, outline: Int? = null, w: Int = 800, h: Int = 310,
                          more: Canvas.() -> Unit = {}): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
        Canvas(b).apply {
            words.split("\n").let { rows -> rows.forEachIndexed { i, row ->
                val y = h / 2f + (i - (rows.size - 1) / 2f) * size + size * 0.35f
                if (outline != null) drawText(row, w / 2f, y, Paint(p).apply { style = Paint.Style.STROKE; strokeWidth = size / 9; this.color = outline })
                drawText(row, w / 2f, y, p.apply { this.color = color })
            } }
            more()
        }
    }

    private fun ink(b: Bitmap): LogoInk? = IntArray(b.width * b.height).let { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height); LogoInk.of(it, b.width, b.height) }
    private fun prepared(b: Bitmap) = TitleLogos.prepare(b, 560, 144, 12)

    // Which logos can be read

    @Test fun `light and red logos can be read, dark ones can't`() {
        for (c in listOf(AColor.WHITE, AColor.RED, 0xFFE50914.toInt(), 0xFFFFC107.toInt(), 0xFF4FC3F7.toInt())) assertTrue(Integer.toHexString(c), ink(lettering(name, c, 60f))!!.readable)
        for (c in listOf(AColor.BLACK, 0xFF101040.toInt(), 0xFF500000.toInt(), 0xFF333333.toInt())) assertFalse(Integer.toHexString(c), ink(lettering(name, c, 60f))!!.readable)
    }

    @Test fun `an outline of the other shade doesn't change that a logo can be read`() {
        assertTrue(ink(lettering(name, AColor.WHITE, 60f, outline = AColor.BLACK))!!.readable)
        assertTrue(ink(lettering(name, AColor.BLACK, 60f, outline = AColor.WHITE))!!.readable)
    }

    @Test fun `a small bright mark doesn't save a dark title`() {
        val b = lettering("DARK TITLE", AColor.BLACK, 110f) { drawText("NETFLIX", 60f, 50f, Paint().apply { color = AColor.RED; textSize = 40f }) }
        assertFalse(ink(b)!!.readable)
        assertSame(TitleLogo.Name, prepared(b))
    }

    @Test fun `an empty picture and a solid block give the name`() {
        assertSame(TitleLogo.Name, prepared(Bitmap.createBitmap(80, 31, Bitmap.Config.ARGB_8888)))
        assertSame(TitleLogo.Name, prepared(Bitmap.createBitmap(80, 31, Bitmap.Config.ARGB_8888).apply { eraseColor(AColor.WHITE) }))
    }

    // Size

    @Test fun `margins go, and every shape fits the box in proportion`() {
        fun sized(w: Int, h: Int): Pair<Int, Int> {
            val b = Bitmap.createBitmap(800, 310, Bitmap.Config.ARGB_8888)
            Canvas(b).drawRect(100f, 20f, 100f + w, 20f + h, Paint().apply { color = AColor.WHITE })
            val i = ink(b)!!
            assertEquals(listOf(100, 20, 100 + w, 20 + h), listOf(i.left, i.top, i.right, i.bottom))
            return (prepared(b) as TitleLogo.Picture).let { it.image.width - 2 * it.pad to it.image.height - 2 * it.pad }
        }
        assertEquals(560 to 56, sized(600, 60))
        assertEquals(144 to 144, sized(200, 200))
        assertEquals(72 to 144, sized(100, 200))
    }

    // Loading

    private class Site(val answer: suspend () -> Bitmap?) {
        var asked = 0
        fun install(ctx: android.content.Context) = coil.Coil.setImageLoader(ImageLoader.Builder(ctx).components {
            add(coil.intercept.Interceptor { chain ->
                asked++
                answer()?.let { SuccessResult(BitmapDrawable(ctx.resources, it), chain.request, DataSource.NETWORK) }
                    ?: ErrorResult(null, chain.request, java.io.IOException("gone"))
            })
        }.build())
    }

    @Test fun `a logo is readied once, a dark one is remembered, a failed one is asked for again`() = runBlocking {
        val ctx = compose.activity
        val white = Site { lettering("HI", AColor.WHITE) }.apply { install(ctx) }
        assertNull(TitleLogos.ready("test:white"))
        val first = TitleLogos.load(ctx, "test:white")
        assertTrue(first is TitleLogo.Picture)
        assertSame(first, TitleLogos.load(ctx, "test:white"))
        assertSame(first, TitleLogos.ready("test:white"))
        assertEquals(1, white.asked)

        val dark = Site { lettering("HI", AColor.BLACK) }.apply { install(ctx) }
        assertSame(TitleLogo.Name, TitleLogos.load(ctx, "test:dark"))
        assertSame(TitleLogo.Name, TitleLogos.load(ctx, "test:dark"))
        assertEquals(1, dark.asked)

        val gone = Site { null }.apply { install(ctx) }
        assertNull(TitleLogos.load(ctx, "test:gone"))
        assertNull(TitleLogos.ready("test:gone"))
        assertNull(TitleLogos.load(ctx, "test:gone"))
        assertEquals(2, gone.asked)
    }

    // On screen

    private val hasLogo = mutableStateOf(true)
    private val logo = mutableStateOf<TitleLogo?>(null)

    private fun show(title: String = name, behind: Color = Color(0xFF6B7F86)) {
        compose.setContent { EncoreTheme { Box(Modifier.fillMaxSize().background(behind)) {
            Controls(title, line, listOf("1080p"), androidx.compose.runtime.remember { mutableLongStateOf(400_000L) }, 1_440_000, true, emptyList(),
                androidx.compose.runtime.remember { FocusRequester() }, androidx.compose.runtime.remember { FocusRequester() }, { _, _ -> }, {},
                listOf(Option("Audio", Icons.Filled.VolumeUp) {}), false, hasLogo = hasLogo.value, logo = logo.value)
        } } }
        settle()
    }
    private fun settle() { compose.mainClock.advanceTimeBy(900); compose.waitForIdle() }
    private fun lineTop() = compose.onNodeWithText(line).getBoundsInRoot().top

    private fun picture(file: String): Bitmap {
        lateinit var b: Bitmap
        compose.runOnUiThread {
            val v = compose.activity.window.decorView
            b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b))
            java.io.File("build.nosync/look-logo-$file.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return b
    }

    @Test fun `nothing moves between the name, the logo and a logo too dark`() {
        show()
        compose.onNodeWithText(name).assertExists()
        val top = lineTop()
        compose.runOnIdle { logo.value = prepared(lettering("APOTHECARY", AColor.WHITE)) }
        settle()
        assertEquals(top, lineTop())
        compose.onNodeWithContentDescription(name).assertExists()
        compose.onAllNodesWithText(name).fetchSemanticsNodes().let { assertTrue("the name is still there", it.isEmpty()) }
        compose.runOnIdle { logo.value = TitleLogo.Name }
        settle()
        assertEquals(top, lineTop())
        compose.onNodeWithText(name).assertExists()
    }

    @Test fun `a logo that's ready is there in full on the first frame`() {
        compose.mainClock.autoAdvance = false
        logo.value = prepared(lettering("APOTHECARY", AColor.WHITE))
        compose.setContent { EncoreTheme { app.encore.tv.player.PlayerTitle(name, true, logo.value) } }
        compose.mainClock.advanceTimeByFrame()
        assertTrue(compose.onAllNodesWithText(name, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithContentDescription(name).assertExists()
    }

    @Test fun `the loading and caught up screens write the name when the logo fails`() {
        Site { kotlinx.coroutines.delay(100); null }.install(compose.activity)
        compose.setContent { EncoreTheme { app.encore.tv.ui.StartingScreen(Meta("tt1", "movie", name, logo = "test:broken"), null, "STARTING", null) } }
        repeat(8) { compose.mainClock.advanceTimeBy(100); compose.waitForIdle(); Thread.sleep(30) }
        compose.onNodeWithText(name).assertExists()
    }

    private fun look(file: String, b: Bitmap?, title: String = name, behind: Color = Color(0xFF6B7F86)) {
        hasLogo.value = b != null
        logo.value = b?.let(::prepared)
        show(title, behind)
        picture(file)
    }
    @Test fun `wide logo`() = look("wide", lettering("THE APOTHECARY DIARIES", AColor.WHITE, 58f))
    @Test fun `wide logo over a white picture`() = look("wide-on-white", lettering("THE APOTHECARY DIARIES", AColor.WHITE, 58f), behind = Color.White)
    @Test fun `tall logo`() = look("tall", lettering("THE\nAPOTHECARY\nDIARIES", 0xFFFFC107.toInt(), 80f))
    @Test fun `dark logo`() = look("dark", lettering("THE APOTHECARY DIARIES", AColor.BLACK, 58f))
    @Test fun `no logo`() = look("none", null)
    @Test fun `long name beside a dark logo`() = look("long", lettering("X", AColor.BLACK),
        "That Time I Got Reincarnated as a Slime and Then Everybody Wanted the Whole Name Written Out Over the Video, Twice Over")
}
