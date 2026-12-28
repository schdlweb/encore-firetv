package app.encore.tv.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import app.encore.tv.addon.Meta
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.launch

val LocalGutter = androidx.compose.runtime.staticCompositionLocalOf { 40.dp }

/** Encore's look, from the Mac app's Theme.swift, sized for a 960×540 dp TV screen. */
object Theme {
    val base = Color(0xFF090D13)
    val textPrimary = Color.White
    val textSecondary = Color.White.copy(alpha = 0.62f)
    val textTertiary = Color.White.copy(alpha = 0.42f)
    val accent = Color(0xFF9ED6FA)
    val rating = Color(0xFF59D973)
    /** The space beside a page's content; narrower next to the sidebar, which has its own width. */
    val gutter: Dp @Composable get() = LocalGutter.current
    val posterWidth = 118.dp
    val posterHeight = 177.dp
    val landscapeWidth = 228.dp
    val landscapeHeight = 128.dp
    val episodeWidth = 216.dp
    val episodeHeight = 122.dp
}

/**
 * TV Material's type scale sets fixed line heights (bodyLarge: 24 sp) that every Text inherits,
 * so small text came out double-spaced. Line height here is relative to each text's own size.
 */
private fun relaxedTypography(): androidx.tv.material3.Typography {
    val t = androidx.tv.material3.Typography()
    fun androidx.compose.ui.text.TextStyle.fix() = copy(
        lineHeight = 1.25.em,
        lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
            androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center, androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
        ),
    )
    return t.copy(
        displayLarge = t.displayLarge.fix(), displayMedium = t.displayMedium.fix(), displaySmall = t.displaySmall.fix(),
        headlineLarge = t.headlineLarge.fix(), headlineMedium = t.headlineMedium.fix(), headlineSmall = t.headlineSmall.fix(),
        titleLarge = t.titleLarge.fix(), titleMedium = t.titleMedium.fix(), titleSmall = t.titleSmall.fix(),
        bodyLarge = t.bodyLarge.fix(), bodyMedium = t.bodyMedium.fix(), bodySmall = t.bodySmall.fix(),
        labelLarge = t.labelLarge.fix(), labelMedium = t.labelMedium.fix(), labelSmall = t.labelSmall.fix(),
    )
}

@Composable
fun EncoreTheme(content: @Composable () -> Unit) {
    val typography = remember { relaxedTypography() }
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Theme.accent, onPrimary = Color.Black,
            background = Theme.base, surface = Color(0xFF151B24), onSurface = Color.White,
        ),
        typography = typography,
    ) {
        androidx.tv.material3.ProvideTextStyle(typography.bodyLarge, content)
    }
}

/** A remote image, decoded at the size it's shown (memory is tight on a stick). */
@Composable
fun RemoteImage(
    url: String?,
    modifier: Modifier = Modifier,
    widthPx: Int = 400,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    fallback: String? = null,
    onFailed: (() -> Unit)? = null,
) {
    // If the image fails (episode stills often 404), the fallback (the show's art) is tried instead.
    var current by remember(url, fallback) { mutableStateOf(url ?: fallback) }
    val shown = current ?: run { onFailed?.invoke(); return }
    val ctx = LocalContext.current
    AsyncImage(
        onError = { if (shown != fallback && fallback != null) current = fallback else onFailed?.invoke() },
        model = remember(ctx, shown, widthPx) { imageRequest(ctx, shown, widthPx) },
        contentDescription = null,
        contentScale = contentScale,
        alignment = alignment,
        modifier = modifier,
    )
}

/** The request [RemoteImage] makes; [prefetchImages] makes the same one, so prefetched art is a memory-cache hit. */
fun imageRequest(ctx: android.content.Context, url: String, widthPx: Int): ImageRequest =
    ImageRequest.Builder(ctx).data(sizedImageUrl(url, widthPx)).size(widthPx, (widthPx * 1.5).toInt())
        // Posters appear at once: a screenful of fades kept the stick redrawing after every scroll.
        .apply { if (widthPx == POSTER_PX) crossfade(false) }
        .build()

/** A small copy of a poster, kept under its own name: cheap enough to hold for rows far ahead. */
private fun thumbKey(url: String) = coil.memory.MemoryCache.Key("thumb|$url")
private fun thumbRequest(ctx: android.content.Context, url: String): ImageRequest =
    ImageRequest.Builder(ctx).data(sizedImageUrl(url, POSTER_PX)).size(120, 180).memoryCacheKey(thumbKey(url)).build()

/** The poster if it's in memory already, full size or small. Never loads anything. */
fun posterInMemory(ctx: android.content.Context, url: String): android.graphics.Bitmap? {
    val cache = coil.Coil.imageLoader(ctx).memoryCache ?: return null
    return (cache[coil.memory.MemoryCache.Key(sizedImageUrl(url, POSTER_PX))] ?: cache[thumbKey(url)])?.bitmap?.takeIf { !it.isRecycled }
}

/** Loads small copies of posters into memory, and returns once they're there. */
suspend fun prefetchThumbs(ctx: android.content.Context, urls: List<String>) = kotlinx.coroutines.coroutineScope {
    val loader = coil.Coil.imageLoader(ctx)
    urls.distinct().filter { posterInMemory(ctx, it) == null }.chunked(2).forEach { pair ->
        kotlinx.coroutines.coroutineScope { pair.forEach { launch { loader.execute(thumbRequest(ctx, it)) } } }
    }
}

private val tmdbSize = Regex("""(image\.tmdb\.org/t/p/)(original|w\d+)(/)""")

/**
 * Asks TMDB for a copy near the size it's drawn at: catalogs often hand out "original" artwork,
 * megabytes each, for a card a couple of hundred pixels wide.
 */
fun sizedImageUrl(url: String, widthPx: Int): String {
    val m = tmdbSize.find(url) ?: return url
    val want = when {
        widthPx <= 200 -> "w185"
        widthPx <= 342 -> "w342"
        widthPx <= 500 -> "w500"
        widthPx <= 780 -> "w780"
        else -> "w1280"
    }
    val have = m.groupValues[2]
    // Only ever shrink; and logos (PNG with alpha) are small already.
    if (have != "original" && (have.removePrefix("w").toIntOrNull() ?: 0) <= want.removePrefix("w").toInt()) return url
    return url.replaceRange(m.range, m.groupValues[1] + want + "/")
}

/** Loads art into memory before it's on screen, and returns once it's there. Cancelling stops the downloads. */
suspend fun prefetchImages(ctx: android.content.Context, urls: List<String>, widthPx: Int) = kotlinx.coroutines.coroutineScope {
    val loader = coil.Coil.imageLoader(ctx)
    urls.forEach { launch { loader.execute(imageRequest(ctx, it, widthPx)) } }
}

// MARK: Glass

/**
 * The Mac app's frosted glass. Android 11 (Fire OS 8) has no backdrop blur, so it's a dark
 * translucent fill with the same hairline edge, over the already-blurred ambient artwork.
 */
fun Modifier.glass(shape: Shape = CircleShape, tint: Color = Color.Black.copy(alpha = 0.32f)) =
    this.clip(shape).background(Color.White.copy(alpha = 0.06f)).background(tint)
        .border(0.75.dp, Color.White.copy(alpha = 0.14f), shape)

/**
 * Blurred, dimmed artwork behind everything (Mac: AmbientBackground): a small copy of the art,
 * blurred on the CPU (see BlurTransformation), then scaled up to fill the screen.
 */
@Composable
fun AmbientBackground(image: () -> String?) {
    val ctx = LocalContext.current
    // Follow focus only once it settles, so flicking along a row doesn't start a crossfade per card.
    var shown by remember { mutableStateOf(image()) }
    val target = image()
    LaunchedEffect(target) {
        if (target != shown) { kotlinx.coroutines.delay(350); shown = target }
    }
    Box(Modifier.fillMaxSize().background(Theme.base)) {
        Crossfade(shown, animationSpec = tween(450), label = "ambient") { url ->
            if (url != null) {
                // Dimming and the top-to-bottom shade are baked into the small blurred bitmap, so the
                // whole background is a single opaque draw (stacked translucent layers made every
                // frame miss its deadline on the stick's GPU).
                AsyncImage(
                    model = ImageRequest.Builder(ctx).data(url).size(192, 108).allowHardware(false)
                        .transformations(BlurTransformation(bake = true)).build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

// MARK: Focus lift (the TV stand-in for the Mac's hover lift)

private val cardFill = Color.White.copy(alpha = 0.06f)
private val cardShape = RoundedCornerShape(12.dp)
private val wideCardShape = RoundedCornerShape(14.dp)

/**
 * A card that lifts and gets an outline on focus. Stays on TV Material's Surface: a hand-made card
 * modelled on Nuvio's did less work in the app but needed 24 ms of GPU time a frame on a 4K stick, against 9.
 */
@Composable
fun LiftCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = cardShape,
    scale: Float = 1.07f,
    fill: Color = cardFill,
    onLongClick: (() -> Unit)? = null,
    onFocus: () -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.onFocusChanged { if (it.isFocused) onFocus() },
        shape = ClickableSurfaceDefaults.shape(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = scale),
        colors = ClickableSurfaceDefaults.colors(containerColor = fill, focusedContainerColor = fill),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Color.White.copy(alpha = 0.85f)), shape = shape)),
        content = content,
    )
}

// MARK: Card text and shading, set up once instead of per card

private val cardText = relaxedTypography().bodyLarge
private fun cardStyle(color: Color, size: Int, weight: FontWeight = FontWeight.Normal) =
    cardText.copy(color = color, fontSize = size.sp, fontWeight = weight)

val posterPlaceholder = Color(0xFF1A2230)
private val noPosterStyle = cardStyle(Theme.textSecondary, 12)
private val rankStyle = cardStyle(Color.White.copy(0.88f), 26, FontWeight.Black)
private val stripStyle = cardStyle(Color.White.copy(0.85f), 10, FontWeight.SemiBold)
private val badgeStyle = cardStyle(Color.White, 9, FontWeight.Bold)
private val posterTitleStyle = cardStyle(Theme.textPrimary, 12, FontWeight.Medium)
private val wideTitleStyle = cardStyle(Theme.textPrimary, 13, FontWeight.Medium)
private val watchedTitleStyle = cardStyle(Theme.textSecondary, 13, FontWeight.Medium)
private val captionStyle = cardStyle(Theme.textTertiary, 11)
private val kickerStyle = cardStyle(Theme.textTertiary, 10, FontWeight.SemiBold)
private val summaryStyle = cardStyle(Theme.textSecondary, 11)
private val labelStyle = cardStyle(Color.White, 10, FontWeight.Bold)

/** Plain text in a ready-made style: skips the style merging TV Material's Text does each time. */
@Composable
private fun CardText(text: String, style: androidx.compose.ui.text.TextStyle, modifier: Modifier = Modifier, maxLines: Int = 1,
                     overflow: TextOverflow = TextOverflow.Clip) =
    androidx.compose.foundation.text.BasicText(text, modifier, style, overflow = overflow, maxLines = maxLines)

private fun bottomShade(alpha: Float) = Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha))
private val posterShade = bottomShade(0.75f)
private val wideShade = bottomShade(0.7f)
private val episodeShade = bottomShade(0.6f)

/** Shading drawn over the image itself, instead of another full-size box on top of it. */
private fun Modifier.shaded(brush: Brush) = drawWithContent { drawContent(); drawRect(brush) }

// MARK: Pills

enum class PillKind { PRIMARY, GLASS, ACCENT }

/** Capsule button in the Apple TV style (Mac: PillButtonStyle). */
@Composable
fun Pill(
    text: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: PillKind = PillKind.GLASS,
    icon: ImageVector? = null,
    onFocus: () -> Unit = {},
    small: Boolean = false,
) {
    val shape = RoundedCornerShape(50)
    val (bg, fg) = when (kind) {
        PillKind.PRIMARY -> Color.White to Color.Black
        PillKind.ACCENT -> Theme.accent.copy(alpha = 0.85f) to Color.Black
        PillKind.GLASS -> Color.White.copy(alpha = 0.10f) to Color.White
    }
    Surface(
        onClick = onClick,
        modifier = modifier.onFocusChanged { if (it.isFocused) onFocus() },
        shape = ClickableSurfaceDefaults.shape(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = bg, contentColor = fg,
            focusedContainerColor = if (kind == PillKind.GLASS) Color.White.copy(alpha = 0.28f) else bg,
            focusedContentColor = fg,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(0.75.dp, Color.White.copy(alpha = if (kind == PillKind.GLASS) 0.16f else 0f)), shape = shape),
            focusedBorder = Border(BorderStroke(2.dp, if (kind == PillKind.GLASS) Color.White else Color.White.copy(alpha = 0.6f)), shape = shape),
        ),
    ) {
        Row(
            Modifier.padding(horizontal = if (text == null) 13.dp else if (small) 14.dp else 18.dp, vertical = if (small) 6.dp else 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (icon != null) Icon(icon, contentDescription = text, modifier = Modifier.size(if (small) 14.dp else 16.dp))
            if (text != null) Text(text, fontSize = if (small) 12.sp else 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** Kept for the screens that only need a plain button. */
@Composable
fun PillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false, onFocus: () -> Unit = {}) =
    Pill(text, onClick, modifier, if (primary) PillKind.PRIMARY else PillKind.GLASS, onFocus = onFocus)

// MARK: Headers and lines

/** A row title (Mac: SectionHeader, 22 pt bold, secondary). */
@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.padding(horizontal = Theme.gutter), color = Theme.textSecondary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
}

/** "Continue Watching" sits in its own small glass label on the Mac. */
@Composable
fun GlassLabel(title: String) {
    Text(title, Modifier.padding(start = Theme.gutter).glass(RoundedCornerShape(9.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
        color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
fun Dot() = Text("·", color = Theme.textTertiary, fontSize = 14.sp)

@Composable
fun ProgressCapsule(progress: Double, modifier: Modifier = Modifier) {
    Box(modifier.height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.3f))) {
        Box(Modifier.fillMaxWidth(progress.toFloat().coerceIn(0f, 1f)).height(4.dp).clip(CircleShape).background(Color.White))
    }
}

/** Kept for older call sites. */
@Composable
fun ProgressBar(progress: Double, modifier: Modifier = Modifier) = ProgressCapsule(progress, modifier.fillMaxWidth())

// MARK: Cards

private fun shortGenreStrip(meta: Meta): String? =
    listOfNotNull(meta.genres.firstOrNull(), meta.imdbRating?.let { "★ $it" }).joinToString(" · ").ifEmpty { null }

/** A poster with its gradient strip, badge and caption (Mac: PosterCard). */
const val POSTER_PX = 300

@Composable
fun PosterCard(
    meta: Meta,
    onClick: () -> Unit,
    onFocus: () -> Unit = {},
    badge: String? = null,
    rank: Int? = null,
    width: Dp = Theme.posterWidth,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    val height = width * 1.5f
    var noPoster by remember(meta.poster) { mutableStateOf(meta.poster == null) }
    Column(Modifier.width(width)) {
        LiftCard(onClick, modifier.width(width).height(height), fill = posterPlaceholder, onLongClick = onLongClick, onFocus = onFocus) {
            // While the poster loads: a plain card (no flash of the title first); the title only if there's no poster.
            if (noPoster) Box(Modifier.fillMaxSize().shaded(posterShade), contentAlignment = Alignment.Center) {
                CardText(meta.name, noPosterStyle, Modifier.padding(horizontal = 8.dp, vertical = 28.dp), maxLines = 2)
            } else RemoteImage(meta.poster, Modifier.fillMaxSize().shaded(posterShade), widthPx = POSTER_PX, onFailed = { noPoster = true })
            if (rank != null) CardText("$rank", rankStyle, Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 2.dp))
            val strip = remember(meta) { shortGenreStrip(meta) }
            if (!noPoster && strip != null) CardText(strip, stripStyle, Modifier.align(Alignment.BottomStart).padding(horizontal = 6.dp, vertical = 7.dp))
            if (badge != null) CardText(badge, badgeStyle, Modifier.align(Alignment.TopCenter).padding(top = 6.dp)
                .background(Color.Black.copy(0.55f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
        }
        Spacer(Modifier.height(7.dp))
        PosterCaption(if (noPoster) shortGenreStrip(meta) ?: meta.type.replaceFirstChar { it.uppercase() } else meta.name, meta.year ?: " ")
    }
}

@Composable
fun PosterCaption(title: String, year: String) {
    CardText(title, posterTitleStyle, overflow = TextOverflow.Ellipsis)
    CardText(year, captionStyle)
}

/** A wide card with a progress line and label on the art (Mac: ContinueCard). */
@Composable
fun ContinueCard(
    image: String?,
    title: String,
    subtitle: String?,
    label: String,
    progress: Double,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onFocus: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(Modifier.width(Theme.landscapeWidth)) {
        LiftCard(onClick, modifier.width(Theme.landscapeWidth).height(Theme.landscapeHeight), shape = wideCardShape,
            scale = 1.05f, onLongClick = onLongClick, onFocus = onFocus) {
            if (image != null) RemoteImage(image, Modifier.fillMaxSize().shaded(wideShade), widthPx = 480)
            else Box(Modifier.fillMaxSize().shaded(wideShade))
            Row(Modifier.align(Alignment.BottomStart).padding(10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // A next episode that hasn't been started has no bar.
                if (progress > 0) ProgressCapsule(progress, Modifier.weight(1f))
                CardText(label, labelStyle)
            }
        }
        Spacer(Modifier.height(7.dp))
        CardText(title, wideTitleStyle, overflow = TextOverflow.Ellipsis)
        CardText(subtitle ?: " ", captionStyle, overflow = TextOverflow.Ellipsis)
    }
}

/** An episode still with its kicker, title, facts and summary (Mac: EpisodeCard). */
@Composable
fun EpisodeCard(
    image: String?,
    kicker: String,
    title: String,
    facts: String?,
    summary: String?,
    progress: Double,
    watched: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onFocus: () -> Unit = {},
    modifier: Modifier = Modifier,
    fallbackImage: String? = null,
) {
    Column(Modifier.width(Theme.episodeWidth)) {
        LiftCard(onClick, modifier.width(Theme.episodeWidth).height(Theme.episodeHeight), scale = 1.05f, fill = posterPlaceholder, onLongClick = onLongClick, onFocus = onFocus) {
            RemoteImage(image, Modifier.fillMaxSize(), widthPx = 440, fallback = fallbackImage)
            if (progress > 0 && !watched) {
                Box(Modifier.fillMaxSize().background(episodeShade))
                ProgressCapsule(progress, Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(10.dp))
            }
            if (watched) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(0.2f)))
                Row(Modifier.align(Alignment.TopEnd).padding(8.dp).background(Color.White, CircleShape).padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(Icons.Filled.Check, null, tint = Color.Black, modifier = Modifier.size(11.dp))
                    Text("Watched", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        CardText(kicker, kickerStyle)
        CardText(title, if (watched) watchedTitleStyle else wideTitleStyle, overflow = TextOverflow.Ellipsis)
        facts?.let { CardText(it, captionStyle) }
        summary?.takeIf { it.isNotBlank() }?.let {
            CardText(it, summaryStyle, Modifier.padding(top = 2.dp), maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A titled horizontal row of cards. Items that share a [key] show once: a list with the same key twice crashes. */
@Composable
fun <T> ShelfRow(
    title: String?,
    items: List<T>,
    key: (T) -> String,
    header: (@Composable () -> Unit)? = null,
    spacing: Dp = 16.dp,
    state: androidx.compose.foundation.lazy.LazyListState? = null,
    item: @Composable (index: Int, T) -> Unit,
) {
    val unique = remember(items) { items.distinctBy(key) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when {
            header != null -> header()
            title != null -> SectionHeader(title)
        }
        LazyRow(
            Modifier.pacedLeftRight(),
            state = state ?: androidx.compose.foundation.lazy.rememberLazyListState(),
            contentPadding = PaddingValues(horizontal = Theme.gutter, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(spacing),
        ) {
            itemsIndexed(unique, key = { _, it -> key(it) }, contentType = { _, _ -> "card" }) { i, it -> item(i, it) }
        }
    }
}

/** A full-width list row (settings, streams, menus). */
@Composable
fun ListRow(
    title: String,
    subtitle: String? = null,
    trailing: String? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Something about it didn't work: outlined in red, with the reason. */
    failure: String? = null,
    compact: Boolean = false,
) {
    val shape = RoundedCornerShape(12.dp)
    val red = Color(0xFFE5484D)
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.015f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.05f), contentColor = Color.White,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
        border = if (failure == null) ClickableSurfaceDefaults.border() else ClickableSurfaceDefaults.border(
            border = androidx.tv.material3.Border(androidx.compose.foundation.BorderStroke(1.dp, red), shape = shape),
            focusedBorder = androidx.tv.material3.Border(androidx.compose.foundation.BorderStroke(2.5.dp, red), shape = shape)),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                    maxLines = if (compact) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) Text(subtitle, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp).alpha(0.7f),
                    maxLines = if (compact) 3 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
                if (failure != null) Text("Didn't work: $failure", color = red, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
                    modifier = Modifier.padding(top = 3.dp))
            }
            if (trailing != null) Text(trailing, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp))
        }
    }
}

/** One stream in a list to pick from: the same in Streams, the player's panel and after a failure. */
@Composable
fun StreamListRow(s: app.encore.tv.addon.StreamItem, failure: String?, onClick: () -> Unit, modifier: Modifier = Modifier, playing: Boolean = false) =
    ListRow(
        title = (if (playing) "✓  " else "") + remember(s) { s.headline.lines().joinToString("  ") },
        subtitle = remember(s) { s.details.lineSequence().take(3).joinToString("  ·  ") },
        trailing = remember(s.videoSize) { s.videoSize?.let { "%.1f GB".format(it / 1e9) } },
        compact = true,
        onClick = onClick, modifier = modifier, failure = failure,
    )

/** A glass card with a heading (Mac Settings' card()). */
@Composable
fun GlassCard(title: String?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp), Color.Black.copy(alpha = 0.25f)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (title != null) Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        content()
    }
}

@Composable
fun Centered(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = Theme.textSecondary, fontSize = 15.sp)
    }
}

/** A circle with initials when there's no photo (Mac: CastBubble). */
@Composable
fun CastBubble(name: String, character: String?, photo: String?) {
    Column(Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        LiftCard({}, Modifier.size(80.dp), shape = CircleShape) {
            Box(Modifier.fillMaxSize().background(Color.White.copy(0.08f)), contentAlignment = Alignment.Center) {
                Text(name.split(" ").mapNotNull { it.firstOrNull()?.uppercase() }.take(2).joinToString(""),
                    color = Theme.textSecondary, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            }
            RemoteImage(photo, Modifier.fillMaxSize(), widthPx = 200)
        }
        Text(name, color = Theme.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 7.dp))
        character?.let { Text(it, color = Theme.textTertiary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

/**
 * Scroll only as far as needed to show the focused item, with a little room around it, instead
 * of Android TV's default of centring it. Keeps a hero at the top fully on screen.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MinimalScrolling(margin: Dp = 60.dp, content: @Composable () -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val m = with(density) { margin.toPx() }
    val spec = remember(m) {
        object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = when {
                offset >= 0f && offset + size <= containerSize -> 0f
                size > containerSize || offset < 0f -> offset - m.coerceAtMost(maxOf(0f, containerSize - size))
                else -> offset + size - containerSize + m
            }.let { if (offset >= 0f && offset + size <= containerSize) 0f else it }
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides spec, content = content)
}

/**
 * For lists that pin the focused row themselves: turns off Compose's own vertical focus scrolling
 * (which would fight the pinning) while each row keeps the normal horizontal behaviour through
 * [Row]. Use: `PinnedList { row -> LazyColumn { item { row { ShelfRow(...) } } } }`.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PinnedList(content: @Composable (row: @Composable (@Composable () -> Unit) -> Unit) -> Unit) {
    val inherited = androidx.compose.foundation.gestures.LocalBringIntoViewSpec.current
    val none = remember {
        object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
        }
    }
    val row: @Composable (@Composable () -> Unit) -> Unit = { inner ->
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides inherited, content = inner)
    }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides none) { content(row) }
}


data class MenuEntry(val title: String, val subtitle: String? = null, val action: () -> Unit)
data class Menu(val title: String, val entries: List<MenuEntry>)

/** A small glass menu (hold OK on a card), the TV stand-in for the Mac's right-click menus. */
@Composable
fun ActionMenu(menu: Menu, onDismiss: () -> Unit) {
    val first = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(menu) { runCatching { first.requestFocus() } }
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    // The menu opens while OK is still held down (it's a long press). Until that press ends, its
    // repeats and its release are swallowed, so letting go doesn't pick the first option.
    var armed by remember(menu) { mutableStateOf(false) }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).onPreviewKeyEvent { e ->
            val ok = e.key == androidx.compose.ui.input.key.Key.DirectionCenter || e.key == androidx.compose.ui.input.key.Key.Enter ||
                e.key == androidx.compose.ui.input.key.Key.NumPadEnter
            when {
                armed || !ok -> false
                e.type == androidx.compose.ui.input.key.KeyEventType.KeyUp -> { armed = true; true }
                e.nativeKeyEvent.repeatCount > 0 -> true
                else -> { armed = true; false } // a fresh press
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.width(440.dp).glass(RoundedCornerShape(20.dp), Color.Black.copy(alpha = 0.6f)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(menu.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
            menu.entries.forEachIndexed { i, e ->
                ListRow(e.title, e.subtitle, onClick = { onDismiss(); e.action() },
                    modifier = if (i == 0) Modifier.focusRequester(first) else Modifier)
            }
        }
    }
}
