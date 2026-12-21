package app.encore.tv.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.encore.tv.store.AppState
import app.encore.tv.store.ProfileStore
import app.encore.tv.store.Screen
import kotlinx.coroutines.delay

/** The strip down the left that the closed sidebar takes up, with the space around it. */
val SIDE_NAV = 66.dp
private val PILL = 46.dp
private val OPEN_WIDTH = 196.dp
private val itemShape = CircleShape

private data class Tab(val screen: Screen, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab(Screen.Search, "Search", Icons.Filled.Search),
    Tab(Screen.Home, "Home", Icons.Filled.Home),
    Tab(Screen.Settings, "Settings", Icons.Filled.Settings),
)

/**
 * A page with the sidebar beside it: a glass pill of icons on the left that opens into names when ◀
 * lands on it. [onRight] puts focus back on the page; [onHome] is for choosing Home while on Home.
 * [active] is false while something over the page (a menu) has the remote.
 */
@Composable
fun WithSideNav(state: AppState, onRight: () -> Unit, onHome: () -> Unit = onRight, active: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    // A held ◀ stops at the first card; opening the sidebar takes a press of its own.
    val heldLeft = remember { booleanArrayOf(false) }
    var focused by remember { mutableStateOf(false) }
    val hadFocus = remember { booleanArrayOf(false) }
    Box(Modifier.fillMaxSize().onFocusChanged { focused = it.hasFocus; if (it.hasFocus) hadFocus[0] = true }.onPreviewKeyEvent { e ->
        heldLeft[0] = e.type == KeyEventType.KeyDown && e.key == Key.DirectionLeft && e.nativeKeyEvent.repeatCount > 0
        false
    }) {
        CompositionLocalProvider(LocalGutter provides 16.dp) { content() }
        SideNav(state, { heldLeft[0] }, onRight, onHome)
    }
    // Focus can vanish with the card that had it (a row reordered, a title removed). Without focus
    // every press went nowhere, so the page takes it back by itself.
    val mayTake = active && state.playStatus == null && state.playback == null
    LaunchedEffect(focused, mayTake) {
        if (focused || !mayTake) return@LaunchedEffect
        delay(if (hadFocus[0]) 250 else 4_000)
        while (true) { onRight(); delay(300) }
    }
}

@Composable
private fun SideNav(state: AppState, heldLeft: () -> Boolean, onRight: () -> Unit, onHome: () -> Unit) {
    val current = remember { FocusRequester() }
    var open by remember { mutableStateOf(false) }
    val shown = animateFloatAsState(if (open) 1f else 0f, tween(200), label = "sidebar")
    Box(Modifier.fillMaxSize().drawBehind {
        // The page dims a little beside the open pill. Drawn only, so opening lays nothing out again.
        if (shown.value > 0f) drawRect(Brush.horizontalGradient(0f to Color.Black.copy(0.75f), 1f to Color.Transparent, endX = 420.dp.toPx()),
            size = Size(420.dp.toPx(), size.height), alpha = shown.value)
    }, contentAlignment = Alignment.CenterStart) {
        Column(
            Modifier.padding(start = 12.dp).width(if (open) OPEN_WIDTH else PILL)
                .drawBehind {
                    // The glass: the Mac nav bar's, upright. Darker while open, as names sit over the page.
                    val size = Size(PILL.toPx() + (OPEN_WIDTH - PILL).toPx() * shown.value, size.height)
                    val round = CornerRadius(PILL.toPx() / 2)
                    drawRoundRect(Color(0xFF14171C).copy(0.42f + 0.54f * shown.value), size = size, cornerRadius = round)
                    drawRoundRect(Color.White.copy(0.06f), size = size, cornerRadius = round)
                    drawRoundRect(Color.White.copy(0.16f), size = size, cornerRadius = round, style = Stroke(0.75.dp.toPx()))
                }
                .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionRight) { onRight(); true } else false }
                .onFocusChanged { open = it.hasFocus }
                .focusProperties {
                    onEnter = {
                        when (requestedFocusDirection) {
                            FocusDirection.Left -> if (heldLeft()) cancelFocusChange() else current.requestFocus()
                            FocusDirection.Up, FocusDirection.Down, FocusDirection.Right -> cancelFocusChange()
                            else -> {}
                        }
                    }
                }
                .focusGroup()
                .padding(5.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tabs.forEach { t ->
                val selected = state.screen == t.screen
                Item(t.label, t.label, selected, open, shown::value, if (selected) Modifier.focusRequester(current) else Modifier,
                    { if (!selected) state.open(t.screen) else if (t.screen == Screen.Home) onHome() else onRight() }) {
                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { Icon(t.icon, null, Modifier.size(19.dp)) }
                }
            }
            state.profile?.let { p0 ->
                val p = state.profiles.profiles.find { it.id == p0.id } ?: p0
                Item("Switch profile", p.name, false, open, shown::value, Modifier, { state.signOut() }) {
                    val color = Color(ProfileStore.AVATAR_COLORS[p.color % ProfileStore.AVATAR_COLORS.size])
                    Box(Modifier.size(28.dp).clip(CircleShape).drawBehind { drawRect(color) }, contentAlignment = Alignment.Center) {
                        Text(p.name.take(1).uppercase(), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        p.avatar?.let { RemoteImage(it, Modifier.fillMaxSize(), widthPx = 96, alignment = Alignment.TopCenter) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Item(what: String, label: String, selected: Boolean, open: Boolean, shown: () -> Float, modifier: Modifier, onClick: () -> Unit, icon: @Composable () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(36.dp).width(if (open) OPEN_WIDTH - 10.dp else 36.dp),
        shape = ClickableSurfaceDefaults.shape(itemShape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Color.White.copy(alpha = 0.18f) else Color.Transparent,
            contentColor = if (selected) Color.White else Color.White.copy(alpha = 0.62f),
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(0.dp, Color.Transparent), shape = itemShape)),
    ) {
        Row(Modifier.fillMaxHeight().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            icon()
            if (open) Column(Modifier.graphicsLayer { alpha = shown() }) {
                Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (what != label) Text(what, fontSize = 10.sp, maxLines = 1)
            }
        }
    }
}
