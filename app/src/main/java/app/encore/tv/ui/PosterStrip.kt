package app.encore.tv.ui

import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Shader
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.encore.tv.addon.Meta

/**
 * A row of posters as one picture, for rows that fly past during a glide. Building seven real cards
 * takes a stick longer than the few frames each row gets. Uses only posters already in memory.
 * Same size and places as the real row, whose cards cover it as they're built ([onFocus] asks for them now).
 * [waiting]: none of them are there yet. [holdsFocus]: its focusable spot stays until a real card has taken
 * focus over; removed any sooner, Android would pass focus to a neighbouring row.
 */
@Composable
fun PosterStrip(title: String, metas: List<Meta>, waiting: Boolean = true, holdsFocus: Boolean = waiting, onFocus: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val posters = remember(metas) { metas.map { m -> m.poster?.let { posterInMemory(ctx, it) } } }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionHeader(if (waiting) title else " ") // the real row has its own title by then
        Column(Modifier.padding(start = Theme.gutter, top = 10.dp, bottom = 10.dp)) {
            Box(Modifier.fillMaxWidth().height(Theme.posterHeight).drawWithCache {
                val card = Size(Theme.posterWidth.toPx(), Theme.posterHeight.toPx())
                val step = card.width + 16.dp.toPx()
                val corner = CornerRadius(12.dp.toPx())
                val brushes = posters.mapIndexed { i, bitmap ->
                    if (bitmap == null) SolidColor(posterPlaceholder) else {
                        // A shader, not a clip: rounded corners cost the GPU nothing extra.
                        val scale = maxOf(card.width / bitmap.width, card.height / bitmap.height)
                        ShaderBrush(BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                            setLocalMatrix(Matrix().apply {
                                setScale(scale, scale)
                                postTranslate(i * step + (card.width - bitmap.width * scale) / 2, (card.height - bitmap.height * scale) / 2)
                            })
                        })
                    }
                }
                onDrawBehind { brushes.forEachIndexed { i, b -> drawRoundRect(b, Offset(i * step, 0f), card, corner) } }
            }) {
                if (holdsFocus) {
                    val had = remember { booleanArrayOf(false) }
                    Box(Modifier.size(Theme.posterWidth, Theme.posterHeight)
                        .onFocusChanged { if (it.isFocused != had[0]) { had[0] = it.isFocused; onFocus(it.isFocused) } }.focusable())
                }
            }
            Spacer(Modifier.height(7.dp))
            PosterCaption(" ", " ")
        }
    }
}
