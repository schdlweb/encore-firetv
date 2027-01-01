package app.encore.tv.ui

import android.view.KeyEvent as AKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.encore.tv.addon.AirCountdown
import app.encore.tv.addon.Meta
import app.encore.tv.addon.Video
import app.encore.tv.store.AppState
import app.encore.tv.store.PlayStatus
import kotlinx.coroutines.delay

private val failureOrange = Color(0xFFFF9E40)

/** Artwork dimmed from the left and bottom, for text in the lower left. */
@Composable
private fun DimmedArt(url: String?, strength: Float) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        RemoteImage(url, Modifier.fillMaxSize().graphicsLayer { alpha = strength }, widthPx = 960)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(0.9f))))
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Black.copy(0.6f), 0.7f to Color.Transparent)))
    }
}

@Composable
private fun Eyebrow(text: String, color: Color = Theme.accent) =
    Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)

@Composable
private fun ShowTitle(meta: Meta, width: Dp) {
    var failed by remember(meta.logo) { mutableStateOf(false) }
    if (meta.logo != null && !failed) RemoteImage(meta.logo, Modifier.size(width, width * 0.36f).semantics { contentDescription = meta.name }, widthPx = 700,
        contentScale = ContentScale.Fit, alignment = Alignment.BottomStart, fallback = null, onFailed = { failed = true })
    else Text(meta.name, color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Black, maxLines = 2, modifier = Modifier.widthIn(max = 440.dp))
}

/** What [StartingScreen] shows. */
data class Starting(val meta: Meta, val video: Video?, val eyebrow: String, val line: String?)

/**
 * While something starts: its title over its artwork, what's loading, and the swinging light
 * (Mac: LoadingBackdrop). [eyebrow] is STARTING, RESUMING or COMING UP. The player keeps showing it
 * until the first frame, so the two look like one screen.
 */
@Composable
fun StartingScreen(meta: Meta, video: Video?, eyebrow: String, line: String?) {
    Box(Modifier.fillMaxSize()) {
        DimmedArt(meta.background ?: video?.thumbnail ?: meta.poster, 0.6f)
        Column(Modifier.align(Alignment.BottomStart).padding(start = 56.dp, bottom = 48.dp)) {
            Eyebrow(eyebrow)
            Box(Modifier.padding(top = 10.dp).breathing()) { ShowTitle(meta, 280.dp) }
            val about = if (video != null) video.overview else meta.description
            if (video != null) Text(AirCountdown.episodeLine(video), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                modifier = Modifier.padding(top = 16.dp))
            about?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = Color.White.copy(0.7f), fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = if (video != null) 6.dp else 16.dp).widthIn(max = 520.dp))
            }
            Row(Modifier.padding(top = 26.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SwingLine()
                Text(line ?: "Starting playback…", color = Color.White.copy(0.9f), fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
    }
}

/** After the latest episode: when the next one airs (Mac: CaughtUpScreen). The player closes it. */
@Composable
fun CaughtUpScreen(meta: Meta, next: Video, secondsLeft: Int) {
    val airs = next.released ?: return
    val countdown = remember(next) { AirCountdown.until(airs) }
    Box(Modifier.fillMaxSize()) {
        DimmedArt(meta.background ?: next.thumbnail ?: meta.poster, 0.45f)
        Column(Modifier.align(Alignment.CenterStart).padding(start = 56.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Eyebrow("YOU'RE ALL CAUGHT UP")
            ShowTitle(meta, 260.dp)
            Column {
                Text(countdown.lead, color = Color.White.copy(0.7f), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    countdown.number?.let { Text(it, Modifier.alignByBaseline(), color = Color.White, fontSize = 68.sp, fontWeight = FontWeight.Bold) }
                    Text(countdown.unit, Modifier.alignByBaseline(), color = Color.White,
                        fontSize = if (countdown.number == null) 52.sp else 30.sp, fontWeight = FontWeight.Bold)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(AirCountdown.episodeLine(next), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(remember(next) { AirCountdown.at(airs) }, color = Color.White.copy(0.6f), fontSize = 13.sp)
            }
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                // OK anywhere presses it: it's the only choice on the screen.
                Text("Back to Show", Modifier.background(Color.White, RoundedCornerShape(50)).padding(horizontal = 20.dp, vertical = 10.dp),
                    color = Color.Black, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text("Closing in ${secondsLeft}s", color = Color.White.copy(0.45f), fontSize = 12.sp)
            }
        }
    }
}

/** Nothing started: what went wrong, and the other streams to pick from right here. */
@Composable
fun PlayFailedPicker(state: AppState, status: PlayStatus) {
    val streams = remember(status) { status.streams.filter { it.isPlayable } }
    // Start on the first one that hasn't failed, a row of context above it.
    val start = remember(status) { streams.indexOfFirst { state.streamFailure(it) == null }.coerceAtLeast(0) }
    val focus = remember(status) { FocusRequester() }
    LaunchedEffect(status) { repeat(10) { delay(50); if (runCatching { focus.requestFocus() }.isSuccess) return@LaunchedEffect } }
    Box(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
        // On the key itself: Compose would spend the first Back clearing focus.
        if (e.key.nativeKeyCode != AKeyEvent.KEYCODE_BACK) return@onPreviewKeyEvent false
        if (e.type == KeyEventType.KeyUp) state.cancelPlay()
        true
    }) {
        DimmedArt(status.meta.background ?: status.video?.thumbnail ?: status.meta.poster, 0.5f)
        Column(Modifier.align(Alignment.BottomStart).padding(start = 48.dp, bottom = 48.dp).width(360.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (status.choosing) Eyebrow("PLAY") else Eyebrow("COULDN'T START", failureOrange)
            ShowTitle(status.meta, 240.dp)
            status.video?.let { Text(AirCountdown.episodeLine(it), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 2) }
            Text("Press Back to close", color = Color.White.copy(0.5f), fontSize = 12.sp)
        }
        Column(
            Modifier.align(Alignment.CenterEnd).focusProperties { onExit = { cancelFocusChange() } }.focusGroup()
                .padding(24.dp).width(460.dp).fillMaxHeight()
                .glass(RoundedCornerShape(20.dp), Color.Black.copy(0.65f)).padding(top = 18.dp),
        ) {
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!status.choosing) Icon(Icons.Filled.Warning, null, tint = failureOrange, modifier = Modifier.size(18.dp))
                Column {
                    Text(status.message, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    status.detail?.let { Text(it, color = Color.White.copy(0.65f), fontSize = 12.sp, maxLines = 2) }
                }
            }
            Text(if (status.choosing) "AVAILABLE STREAMS" else "CHOOSE ANOTHER", color = Color.White.copy(0.5f), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                modifier = Modifier.padding(start = 20.dp, top = 14.dp))
            LazyColumn(Modifier.clip(RoundedCornerShape(20.dp)), state = rememberLazyListState((start - 1).coerceAtLeast(0)),
                contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(streams) { i, s ->
                    StreamListRow(s, state.streamFailure(s), onClick = { state.requestPlay(status.meta, status.video, s, status.streams) },
                        modifier = if (i == start) Modifier.focusRequester(focus) else Modifier)
                }
            }
        }
    }
}
