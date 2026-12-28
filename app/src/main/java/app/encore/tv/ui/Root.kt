package app.encore.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.animation.core.animateFloat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.focusable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.encore.tv.player.PlayerScreen
import app.encore.tv.store.AppState
import app.encore.tv.store.Screen

@Composable
fun Root(state: AppState, onExit: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Theme.base)) {
        val playback = state.playback
        val status = state.playStatus
        // Went past the splash: Settings works without the addon; Home and Search still need it.
        val noAddon = state.client == null && !(state.skippedConnecting && state.screen == Screen.Settings)
        // The image is read inside AmbientBackground, so a focus change redraws only the background.
        if (playback == null) AmbientBackground { if (state.profile == null) null else state.ambientImage }
        when {
            state.profile == null -> ProfileScreen(state, onExit)
            playback != null -> androidx.compose.runtime.key(playback.session) { PlayerScreen(state, playback) }
            // A saved addon is loading: the splash, not a flash of the welcome screen.
            noAddon && (state.connecting || (state.settings.manifestUrl.isNotEmpty() && state.manifestError == null)) ->
                Splash(state.profile?.name?.let { "Loading $it's Home…" }, offerSettings = state.skippedConnecting) { state.skipConnecting() }
            noAddon -> WelcomeScreen(state)
            else -> {
                // Back on Home goes to "Who's watching?" (Back there leaves the app), as on Netflix.
                BackHandler { if (!state.back()) state.signOut() }
                when (val s = state.screen) {
                    Screen.Home -> HomeScreen(state)
                    Screen.Search -> SearchScreen(state)
                    Screen.Library -> LibraryScreen(state)
                    Screen.Settings -> SettingsScreen(state)
                    is Screen.Detail -> DetailScreen(state, s.preview)
                    is Screen.Streams -> StreamsScreen(state, s.meta, s.video)
                    Screen.HomeRows -> HomeRowsScreen(state)
                    is Screen.LanguagePick -> LanguagePickScreen(state, s.audio)
                }
            }
        }
        if (playback == null && status?.failed == false) PlayLoading(state)
        // One loading screen, in one place, from "finding streams" until the player has a picture: moved or
        // built again as the player opens, its art would flash and its light would jump.
        val starting = when {
            playback != null -> if (state.playerShowing || playback.replacing) null else Starting(playback.meta, playback.video,
                when { playback.comingUp -> "COMING UP"; playback.startAt != null -> "RESUMING"; else -> "STARTING" }, playback.notice)
            status?.failed == false -> {
                val id = status.video?.id ?: status.meta.id
                val resuming = remember(status.meta.id, id) { (state.watch.resumePosition(status.meta.id, id) ?: 0.0) > 0 }
                Starting(status.meta, status.video, when { status.comingUp -> "COMING UP"; resuming -> "RESUMING"; else -> "STARTING" }, status.message)
            }
            else -> null
        }
        val last = remember { arrayOfNulls<Starting>(1) } // what fades out
        if (starting != null) last[0] = starting
        AnimatedVisibility(
            starting != null,
            // Between episodes nothing else shows first: the page behind would flash up.
            enter = if (playback != null || status?.comingUp == true) androidx.compose.animation.EnterTransition.None else fadeIn(),
            exit = fadeOut(androidx.compose.animation.core.tween(if (playback != null) 500 else 250)),
        ) { (starting ?: last[0])?.let { StartingScreen(it.meta, it.video, it.eyebrow, it.line) } }
        if (playback == null && status?.failed == false) {
            var slow by remember(status.meta.id, status.video?.id) { androidx.compose.runtime.mutableStateOf(false) }
            LaunchedEffect(status.meta.id, status.video?.id) { kotlinx.coroutines.delay(6000); slow = true }
            if (slow) Column(Modifier.align(Alignment.BottomEnd).padding(32.dp)
                .background(Color.Black.copy(0.8f), RoundedCornerShape(14.dp)).padding(16.dp).width(260.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                status.failures.lastOrNull()?.let { Text(it.substringAfterLast(": "), color = Color.White, maxLines = 2) }
                Text("Back to cancel", color = Color.White, fontSize = 14.sp)
                if (status.streams.any { it.isPlayable }) {
                    val pick = remember { FocusRequester() }
                    PillButton("Choose a stream", state::choosePendingStream, Modifier.focusRequester(pick))
                    LaunchedEffect(pick) { pick.requestFocus() }
                }
            }
        }
        val failed = state.playStatus?.takeIf { it.failed && playback == null && state.profile != null }
        val canPick = failed?.streams?.any { it.isPlayable } == true
        if (failed != null && canPick) PlayFailedPicker(state, failed)
        AnimatedVisibility(
            failed != null && !canPick,
            Modifier.align(Alignment.BottomCenter),
            enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 },
        ) { PlayStatusPanel(state) }
    }
}

/** "Finding streams… / Checking stream 2 of 8…" and, when Play fails, why (Mac: PlayStatusPanel). */
@Composable
fun PlayStatusPanel(state: AppState) {
    val status = state.playStatus ?: return
    val focus = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)), contentAlignment = Alignment.BottomCenter) {
        Row(
            Modifier.focusProperties { onExit = { cancelFocusChange() } }.focusGroup()
                .padding(bottom = 32.dp).width(600.dp)
                .glass(RoundedCornerShape(20.dp), Color.Black.copy(alpha = 0.55f)).padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            RemoteImage(status.video?.thumbnail ?: status.meta.background ?: status.meta.poster,
                Modifier.size(width = 112.dp, height = 63.dp).clip(RoundedCornerShape(8.dp)), widthPx = 240)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(status.label, color = Theme.textSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (status.failed) Icon(Icons.Filled.Warning, null, tint = Color(0xFFFF9F0A), modifier = Modifier.size(15.dp))
                    else CircularProgressIndicator(Modifier.size(13.dp), color = Color.White, strokeWidth = 2.dp)
                    Text(status.message, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                status.detail?.let { Text(it, color = Theme.textSecondary, fontSize = 11.sp, maxLines = 2) }
                if (status.failed) status.failures.take(4).forEach {
                    Text("• $it", color = Theme.textTertiary, fontSize = 10.sp, maxLines = 1)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.End) {
                if (status.failed) {
                    Pill("Try Again", { state.requestPlay(status.meta, status.video) }, Modifier.focusRequester(focus), PillKind.PRIMARY, small = true)
                    Pill("Choose Stream…", { state.cancelPlay(); state.open(Screen.Streams(status.meta, status.video)) }, small = true)
                    Pill("Dismiss", { state.cancelPlay() }, small = true)
                } else {
                    Pill("Cancel", { state.cancelPlay() }, Modifier.focusRequester(focus), small = true)
                }
            }
        }
    }
    LaunchedEffect(status.failed) { runCatching { focus.requestFocus() } }
}

/** A large page title for the tab screens (Mac: 34 pt bold). */
@Composable
fun ScreenTitle(text: String) {
    Column {
        Spacer(Modifier.height(32.dp))
        Text(text, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth().padding(start = Theme.gutter, bottom = 14.dp))
    }
}

/** A slow fade-and-swell, for whatever stands in while something loads. */
@Composable
fun Modifier.breathing(): Modifier {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "breathe")
    val p by t.animateFloat(0f, 1f, androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.tween(1400, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        androidx.compose.animation.core.RepeatMode.Reverse), label = "p")
    return graphicsLayer { alpha = 0.6f + 0.4f * p }
}

/** A thin rotating arc: the small loader (buffering, loading more). */
@Composable
fun ThinSpinner(size: androidx.compose.ui.unit.Dp = 36.dp, color: Color = Color.White.copy(alpha = 0.9f)) {
    // The Mac app's loading indicator is macOS's own spinner (SwiftUI ProgressView): 12 rounded
    // spokes, the bright one stepping round once a second with a fading tail behind it.
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "spin")
    val step by t.animateFloat(0f, 12f, androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.tween(1000, easing = androidx.compose.animation.core.LinearEasing)), label = "s")
    androidx.compose.foundation.Canvas(Modifier.size(size)) {
        val head = step.toInt() % 12
        val r = this.size.minDimension / 2
        val w = r * 0.17f
        for (i in 0 until 12) {
            val age = (head - i + 12) % 12 // 0 = brightest
            val alpha = 1f - age / 12f * 0.85f
            val a = Math.toRadians(i * 30.0 - 90.0)
            val cx = center.x; val cy = center.y
            val ca = kotlin.math.cos(a).toFloat(); val sa = kotlin.math.sin(a).toFloat()
            drawLine(color.copy(alpha = color.alpha * alpha),
                androidx.compose.ui.geometry.Offset(cx + ca * r * 0.48f, cy + sa * r * 0.48f),
                androidx.compose.ui.geometry.Offset(cx + ca * (r - w / 2), cy + sa * (r - w / 2)),
                strokeWidth = w, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
}

/**
 * A light that swings along a thin line while something loads (Mac: SwingLine). Android's render thread
 * moves it, not the app, so it keeps swinging while the app is busy opening the player.
 */
@Composable
fun SwingLine() {
    androidx.compose.ui.viewinterop.AndroidView({ ctx ->
        android.widget.ImageView(ctx).apply {
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageResource(app.encore.tv.R.drawable.swing_line)
            (drawable as? android.graphics.drawable.Animatable)?.start()
        }
    }, Modifier.size(180.dp, 2.dp))
}

/** How long connecting takes before Settings is offered. */
private const val CONNECT_PATIENCE_MS = 15_000L

/**
 * Opening a profile (Mac: ConnectingView). Eased in after a beat, so a quick start doesn't flash it.
 * If it takes long, something may be wrong with the link, so it offers Settings ([offerSettings]: at once).
 */
@Composable
fun Splash(message: String?, offerSettings: Boolean = false, onSettings: () -> Unit = {}) {
    val shown = remember { androidx.compose.animation.core.Animatable(0f) }
    var slow by remember { androidx.compose.runtime.mutableStateOf(offerSettings) }
    LaunchedEffect(Unit) { shown.animateTo(1f, androidx.compose.animation.core.tween(600, delayMillis = 200)) }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(CONNECT_PATIENCE_MS); slow = true }
    Box(Modifier.fillMaxSize().background(Theme.base), contentAlignment = Alignment.Center) {
        Column(Modifier.graphicsLayer { alpha = shown.value }, horizontalAlignment = Alignment.CenterHorizontally) {
            SwingLine()
            if (message != null) Text(message, color = Theme.textSecondary, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 20.dp))
        }
        // Below, without moving the rest.
        AnimatedVisibility(slow, Modifier.padding(top = 220.dp), enter = fadeIn(), exit = fadeOut()) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.focusWhenReady() }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("This is taking longer than usual.", color = Theme.textTertiary, fontSize = 13.sp)
                Pill("Open Settings", onSettings, Modifier.focusRequester(focus))
            }
        }
    }
}

/** While a title starts: holds the remote (Back cancels). [StartingScreen] is what shows. */
@Composable
fun PlayLoading(state: AppState) {
    BackHandler { state.cancelPlay() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().focusRequester(focus).focusable())
}
