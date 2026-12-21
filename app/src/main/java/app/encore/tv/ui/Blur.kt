package app.encore.tv.ui

import android.graphics.Bitmap
import coil.size.Size
import coil.transform.Transformation

/**
 * A soft Gaussian-like blur done on the CPU (three box-blur passes each way), for the ambient
 * backdrop. Android 11 has no blur effect, and simply stretching a tiny image gave blocky
 * pixels; blurring a small copy first and then scaling it up is smooth and costs ~1 ms.
 */
class BlurTransformation(private val radius: Int = 7, private val passes: Int = 3, private val bake: Boolean = false) : Transformation {
    override val cacheKey = "blur-$radius-$passes-$bake"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val src = if (input.config == Bitmap.Config.ARGB_8888 && input.isMutable) input else input.copy(Bitmap.Config.ARGB_8888, true)
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        repeat(passes) {
            boxH(px, tmp, w, h, radius)
            boxV(tmp, px, w, h, radius)
        }
        if (bake) bakeShade(px, w, h)
        src.setPixels(px, 0, w, 0, 0, w, h)
        return src
    }

    /**
     * The Mac's ambient look, made opaque: 60% art over the base color, then a shade from 15% black
     * at the top to 55% at the bottom.
     */
    private fun bakeShade(px: IntArray, w: Int, h: Int) {
        val br = 0x09; val bg = 0x0D; val bb = 0x13
        for (y in 0 until h) {
            val shade = 1f - (0.15f + 0.40f * y / (h - 1).coerceAtLeast(1))
            for (x in 0 until w) {
                val i = y * w + x
                val p = px[i]
                val r = (((p shr 16) and 0xFF) * 0.6f + br * 0.4f) * shade
                val g = (((p shr 8) and 0xFF) * 0.6f + bg * 0.4f) * shade
                val b = ((p and 0xFF) * 0.6f + bb * 0.4f) * shade
                px[i] = (0xFF shl 24) or (r.toInt() shl 16) or (g.toInt() shl 8) or b.toInt()
            }
        }
    }

    private fun boxH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = 2 * r + 1
        for (y in 0 until h) {
            val row = y * w
            var a = 0; var rr = 0; var g = 0; var b = 0
            for (i in -r..r) {
                val p = src[row + i.coerceIn(0, w - 1)]
                a += p ushr 24; rr += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = ((a / div) shl 24) or ((rr / div) shl 16) or ((g / div) shl 8) or (b / div)
                val pOut = src[row + (x - r).coerceIn(0, w - 1)]
                val pIn = src[row + (x + r + 1).coerceIn(0, w - 1)]
                a += (pIn ushr 24) - (pOut ushr 24)
                rr += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                g += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                b += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
    }

    private fun boxV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = 2 * r + 1
        for (x in 0 until w) {
            var a = 0; var rr = 0; var g = 0; var b = 0
            for (i in -r..r) {
                val p = src[i.coerceIn(0, h - 1) * w + x]
                a += p ushr 24; rr += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = ((a / div) shl 24) or ((rr / div) shl 16) or ((g / div) shl 8) or (b / div)
                val pOut = src[(y - r).coerceIn(0, h - 1) * w + x]
                val pIn = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                a += (pIn ushr 24) - (pOut ushr 24)
                rr += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                g += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                b += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
    }
}
