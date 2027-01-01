package app.encore.tv.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.encore.tv.store.Quiet
import app.encore.tv.ui.imageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Every logo fits in this, at the bottom left. Its height is kept free whatever ends up in it. */
internal val LOGO_WIDTH = 280.dp
internal val LOGO_HEIGHT = 72.dp

/** What the player's controls show for a title that has a logo. */
internal sealed interface TitleLogo {
    /** Ready to draw: margins trimmed, at its final size, with a soft shadow reaching [pad] px beyond it on every side. */
    class Picture(val image: ImageBitmap, val pad: Int) : TitleLogo
    /** The logo wouldn't be readable over the video: the name is written out instead. */
    data object Name : TitleLogo
}

/** Loads logos and readies them for the controls, away from the main thread, once per logo. */
internal object TitleLogos {
    private val done = LruCache<String, TitleLogo>(6)

    private fun boxOf(ctx: Context) = ctx.resources.displayMetrics.density.let {
        Triple((LOGO_WIDTH.value * it).roundToInt(), (LOGO_HEIGHT.value * it).roundToInt(), (6 * it).roundToInt())
    }

    /** If it's been readied already. */
    fun ready(url: String): TitleLogo? = done[url]

    /** Null if the logo couldn't be loaded; that isn't kept, so it can be tried again. */
    suspend fun load(ctx: Context, url: String): TitleLogo? {
        done[url]?.let { return it }
        // The request the loading screen made for the same logo, so it's normally in memory.
        val result = coil.Coil.imageLoader(ctx).execute(imageRequest(ctx, url, 700)) as? SuccessResult ?: return null
        val loaded = (result.drawable as? BitmapDrawable)?.bitmap ?: return null
        val (w, h, pad) = boxOf(ctx)
        return withContext(Quiet.posters) { runCatching { prepare(loaded, w, h, pad) }.getOrNull() }?.also { done.put(url, it) }
    }

    internal fun prepare(loaded: Bitmap, boxWidth: Int, boxHeight: Int, pad: Int): TitleLogo {
        // The loaded one may live in graphics memory, where its pixels can't be read.
        val logo = if (loaded.config == Bitmap.Config.ARGB_8888) loaded else loaded.copy(Bitmap.Config.ARGB_8888, false)
        val px = IntArray(logo.width * logo.height)
        logo.getPixels(px, 0, logo.width, 0, 0, logo.width, logo.height)
        val ink = LogoInk.of(px, logo.width, logo.height) ?: return TitleLogo.Name
        if (!ink.readable) return TitleLogo.Name

        val scale = minOf(boxWidth / ink.width.toFloat(), boxHeight / ink.height.toFloat())
        val w = (ink.width * scale).roundToInt().coerceAtLeast(1)
        val h = (ink.height * scale).roundToInt().coerceAtLeast(1)
        val fitted = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(fitted).drawBitmap(logo, Rect(ink.left, ink.top, ink.right, ink.bottom), Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        // The shadow is part of the picture: blurring it as the controls draw would cost every frame.
        val at = IntArray(2)
        val shadow = fitted.extractAlpha(Paint().apply { maskFilter = BlurMaskFilter(pad * 0.6f, BlurMaskFilter.Blur.NORMAL) }, at)
        val out = Bitmap.createBitmap(w + 2 * pad, h + 2 * pad, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawBitmap(shadow, (pad + at[0]).toFloat(), (pad + at[1]).toFloat(), Paint().apply { color = android.graphics.Color.argb(170, 0, 0, 0) })
            drawBitmap(fitted, pad.toFloat(), pad.toFloat(), null)
        }
        return TitleLogo.Picture(out.asImageBitmap(), pad)
    }
}

/** Where a logo's visible part is (right and bottom are just past it), and whether it can be read over the controls' dark shade. */
internal class LogoInk(val left: Int, val top: Int, val right: Int, val bottom: Int, val readableShare: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val readable get() = readableShare >= 0.6f

    companion object {
        private const val VISIBLE = 24 // of 255: fainter than this is a stray edge or glow
        /** Three times the contrast of black: what WCAG asks of large text. Netflix's red has it, navy and maroon don't. */
        private const val BRIGHT = 0.10f
        private val linear = FloatArray(256) { val c = it / 255f; if (c <= 0.04045f) c / 12.92f else Math.pow((c + 0.055) / 1.055, 2.4).toFloat() }

        /**
         * Null if nothing is visible, or it's a solid rectangle rather than a cut-out logo. Judged in small squares, each by whether
         * something in it is bright enough: a dark word with a light outline can be read, but a dark
         * title can't, even beside a bright little "NETFLIX".
         */
        fun of(px: IntArray, w: Int, h: Int): LogoInk? {
            var left = w; var top = h; var right = 0; var bottom = 0; var clear = false
            for (y in 0 until h) for (x in 0 until w) {
                if (px[y * w + x] ushr 24 <= VISIBLE) { clear = true; continue }
                if (x < left) left = x
                if (x >= right) right = x + 1
                if (y < top) top = y
                bottom = y + 1
            }
            if (right <= left || !clear) return null
            val side = ((bottom - top) / 6).coerceAtLeast(4)
            var all = 0f; var readable = 0f
            for (cy in top until bottom step side) for (cx in left until right step side) {
                var ink = 0f; var bright = 0f
                for (y in cy until minOf(cy + side, bottom)) for (x in cx until minOf(cx + side, right)) {
                    val p = px[y * w + x]
                    val a = (p ushr 24) / 255f
                    ink += a
                    val light = 0.2126f * linear[(p shr 16) and 0xFF] + 0.7152f * linear[(p shr 8) and 0xFF] + 0.0722f * linear[p and 0xFF]
                    if (light * a >= BRIGHT) bright += a
                }
                all += ink
                if (bright >= ink * 0.2f) readable += ink
            }
            return LogoInk(left, top, right, bottom, readable / all)
        }
    }
}

/**
 * The title over the controls: its logo, or its name while there's none to show. A title with a logo
 * address keeps the logo's height either way, so nothing below it moves when the logo comes in.
 */
@Composable
internal fun PlayerTitle(title: String, hasLogo: Boolean, logo: TitleLogo?) {
    if (!hasLogo) {
        Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        return
    }
    val picture = logo as? TitleLogo.Picture
    // A logo that's ready when the controls open is simply there; one that comes later fades in over the name.
    val shown by animateFloatAsState(if (picture != null) 1f else 0f, tween(200), label = "logo")
    val spoken = if (picture != null) Modifier.clearAndSetSemantics { contentDescription = title } else Modifier
    Box(
        Modifier.fillMaxWidth().height(LOGO_HEIGHT).then(spoken).drawBehind {
            if (picture != null && shown > 0f) drawImage(picture.image,
                Offset(-picture.pad.toFloat(), size.height + picture.pad - picture.image.height), alpha = shown)
        },
        contentAlignment = Alignment.BottomStart,
    ) {
        if (shown < 1f) Text(title, Modifier.graphicsLayer { alpha = 1f - shown }, color = Color.White, fontSize = 22.sp,
            fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
