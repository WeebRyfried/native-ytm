package com.nativeytm.ui.player

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.PlayerState
import com.nativeytm.core.SideTab
import com.nativeytm.core.Track
import com.nativeytm.core.bool
import com.nativeytm.ui.FULL_VIEW_LEVELS
import com.nativeytm.ui.IconButton
import com.nativeytm.ui.bold
import com.nativeytm.ui.drawWash
import com.nativeytm.ui.easeOut
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.regular
import com.nativeytm.ui.rememberWash
import com.nativeytm.ui.semibold
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

private val settle = Easing(::easeOut)

/**
 * The full player, filling the screen (src/ui/now_playing.rs): the artwork
 * large over a wash of its own colours, the title and artists under it, and
 * what plays next or the lyrics. On a phone those open in the artwork's
 * place; on a wide screen beside it, over the desktop's bar.
 */
@Composable
fun NowPlaying(wide: Boolean) {
    val player by Core.player.collectAsStateWithLifecycle()
    val settings by Core.settings.collectAsStateWithLifecycle()
    val deck = rememberDeck(player)
    val seek = rememberSeek(player)
    val scope = rememberCoroutineScope()
    val drop = remember { Animatable(0f) }
    // Opened again while it was still going down.
    LaunchedEffect(player.fullView) { if (player.fullView) drop.animateTo(0f, tween(200)) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // A phone on its side is wide too, but has no room for the desktop's
        // shape.
        val desktop = wide && maxHeight >= 560.dp
        val upright = !desktop && maxHeight >= maxWidth
        // Another device's music has no tabs here: what plays next and the words are its own.
        val open by rememberUpdatedState(panelOpen(settings.bool("full_art_only"), desktop) && player.device == null)
        val line by rememberUpdatedState(open && upright)
        KeepAwake(open && player.fullTab == SideTab.Lyrics && player.playing)
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) {
                fun art() = deck.at?.takeIf { it.isAttached }?.boundsInRoot() ?: Rect.Zero
                swipes(
                    // The artwork goes any way; the line it shrinks to, only
                    // down.
                    takes = { down, across -> if (line) !across && down.y < art().bottom + 8.dp.toPx() else art().contains(down) },
                    onMove = { across, by -> if (across) deck.pull(by) else scope.launch { drop.snapTo((drop.value + by).coerceAtLeast(0f)) } },
                ) { across, moved, speed ->
                    val quick = abs(speed) > 700.dp.toPx() && sign(speed) == sign(moved)
                    if (across) {
                        val skips = quick || abs(moved) > 80.dp.toPx()
                        deck.letGo(skips)
                        if (skips) Core.send(if (moved < 0) "Next" else "Previous")
                    } else scope.launch {
                        if (moved > 120.dp.toPx() || quick && moved > 0) {
                            drop.animateTo(size.height.toFloat(), tween(200))
                            Core.send("FullView", false)
                        } else {
                            // Up: what plays next, or the words.
                            if (moved < -60.dp.toPx() && !open) showTab(Core.player.value.fullTab)
                            drop.animateTo(0f, tween(200))
                        }
                    }
                }
            },
        ) {
            Box(Modifier.fillMaxSize().graphicsLayer { translationY = drop.value }) {
                TurningBackdrop(deck)
                val track = player.track
                val inside = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                when {
                    track == null -> Box(inside) {
                        CloseButton(Modifier.padding(4.dp))
                        Text(player.device?.let { "Nothing is playing on $it" } ?: "Nothing is playing", Modifier.align(Alignment.Center), style = semibold(20.0), color = look.textDim)
                    }
                    desktop -> DesktopWithBar(deck, player, track, open)
                    upright -> Upright(deck, player, track, seek, open, inside)
                    else -> OnItsSide(deck, player, track, seek, open, inside)
                }
            }
        }
    }
}

/**
 * Whether a panel shows, beside the artwork or in its place. The engine
 * starts with the tabs out, as the desktop does; a phone has room for one,
 * and the artwork comes first until a tab is picked.
 */
@Composable
private fun panelOpen(artOnly: Boolean, desktop: Boolean): Boolean {
    val context = LocalContext.current
    val kept = remember { context.getSharedPreferences("player", Context.MODE_PRIVATE) }
    var begun by remember { mutableStateOf(kept.getBoolean("begun", false)) }
    LaunchedEffect(desktop) {
        if (desktop || begun) return@LaunchedEffect
        if (!artOnly) Core.send("ToggleFullArtOnly")
        kept.edit { putBoolean("begun", true) }
    }
    LaunchedEffect(artOnly) { if (artOnly) begun = true }
    return !artOnly && (begun || desktop)
}

/** The words are there to be read: the screen stays on for them. */
@Composable
private fun KeepAwake(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

/** The artwork's colours, turning to the next song's with the deck, in time with the crossfade. */
@Composable
private fun TurningBackdrop(deck: Deck) {
    val wash = rememberWash()
    val base = look.bg
    var now by remember { mutableStateOf(wash) }
    var old by remember { mutableStateOf<ImageBitmap?>(null) }
    val shown = remember { Animatable(1f) }
    LaunchedEffect(wash) {
        if (wash === now) return@LaunchedEffect
        shown.snapTo(0f)
        old = now
        now = wash
        shown.animateTo(1f, tween(800, easing = settle))
        // The deck may still be turning; with the last one gone, its next
        // turn waits for new colours.
        snapshotFlow { deck.turning == null }.first { it }
        old = null
    }
    Canvas(Modifier.fillMaxSize()) {
        val last = old
        drawRect(base)
        if (last != null) drawWash(last)
        now?.let { drawWash(it, if (last == null) shown.value else minOf(shown.value, deck.turning ?: 1f)) }
        drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 1f - FULL_VIEW_LEVELS.first), Color.Black.copy(alpha = 1f - FULL_VIEW_LEVELS.second))))
    }
}

@Composable
private fun CloseButton(modifier: Modifier = Modifier) =
    IconButton(R.drawable.ic_chevron_down, "Close the player", modifier, 26.dp) { Core.send("FullView", false) }

/** The title with its year, the artists and the album, and how it plays. They fade in with a new song, and keep to the artwork as that makes room. */
@Composable
private fun Titles(deck: Deck, player: PlayerState, track: Track, modifier: Modifier = Modifier, big: Boolean = false, plays: Boolean = true) {
    val fade = remember(track.videoId) { Animatable(0f) }
    LaunchedEffect(fade) { fade.animateTo(1f, tween(300, easing = settle)) }
    // One shown in Latin letters: a tap shows it as it was written.
    var asWritten by remember(track.videoId) { mutableStateOf(false) }
    val title = if (asWritten) track.title else player.title ?: track.title
    Column(
        modifier.graphicsLayer {
            alpha = fade.value
            translationX = deck.moved()
        },
        Arrangement.spacedBy(4.dp),
    ) {
        Row {
            Text(
                title,
                Modifier.weight(1f, fill = false).alignByBaseline()
                    .clickable(remember { MutableInteractionSource() }, null, enabled = asWritten || title != track.title) { asWritten = !asWritten }
                    .basicMarquee(iterations = 2),
                style = bold(if (big) 28.0 else 22.0), color = look.text, maxLines = 1,
            )
            player.year?.let {
                Text("$it", Modifier.padding(start = 12.dp).alignByBaseline(), style = medium(if (big) 16.0 else 14.0), color = look.textDim.copy(alpha = 0.9f), maxLines = 1)
            }
        }
        SongLinks(track, medium(17.0))
        if (player.device != null) PlayingOn(player)
        QualityRow(player, plays)
    }
}

/** As much of its height as [part] says: for what folds away. */
private fun Modifier.folded(part: () -> Float) = clipToBounds().layout { measurable, constraints ->
    val whole = measurable.measure(constraints)
    val high = (whole.height * part()).roundToInt()
    layout(whole.width, high) { whole.placeWithLayer(0, (high - whole.height) / 2) { alpha = part() } }
}

// ---- On a phone -----------------------------------------------------------------------

private val MARGIN = 28.dp

/** The line the artwork and the titles shrink to over a panel. */
private val LINE = 56.dp
private val LINE_ART = 44.dp
private val MORE_ROW = 50.dp

/** The widest the upright player's artwork, titles and buttons get: on a tablet held upright they stay together in the middle. */
private val UPRIGHT_MAX = 560.dp

/** Puts the panel away. */
private fun hidePanel() {
    // The engine counts chat as read while its tab is the one picked.
    if (Core.player.value.fullTab == SideTab.Together) Core.send("FullTab", SideTab.UpNext)
    Core.send("ToggleFullArtOnly")
}

/** The seek bar, the transport, and under it, as far as it is not [away], the rest. The visualiser fades as far as a panel is [under] it. */
@Composable
private fun Controls(player: PlayerState, track: Track, seek: Seek, shade: Boolean, modifier: Modifier = Modifier, away: State<Float>? = null, under: State<Float>? = null) = Box(modifier.fillMaxWidth()) {
    val live = player.fullView
    Visualiser(
        // Gone while a panel is up: the queue and the lyrics are read through there.
        Modifier.fillMaxWidth().graphicsLayer { alpha = 1f - (under?.value ?: 0f) }.layout { measurable, constraints ->
            // Rising from the seek bar's line, behind whatever is there.
            val high = VISUALISER_HEIGHT.roundToPx()
            val whole = measurable.measure(constraints.copy(minHeight = high, maxHeight = high))
            layout(whole.width, 0) { whole.place(0, 13.dp.roundToPx() - high) }
        },
        live, if (shade) Color.Black else Color.Transparent,
    )
    Column(Modifier.align(Alignment.TopCenter).widthIn(max = UPRIGHT_MAX + MARGIN * 2)) {
        SeekBar(player, seek, live, Modifier.padding(horizontal = MARGIN))
        val row = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        Row(row.height(72.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            ShuffleButton(player, size = 22.dp)
            IconButton(R.drawable.ic_skip_back, "Previous", size = 28.dp) { Core.send("Previous") }
            PlayButton(player, size = 60.dp, icon = 28.dp)
            IconButton(R.drawable.ic_skip_forward, "Next", size = 28.dp) { Core.send("Next") }
            RepeatButton(player, size = 22.dp)
        }
        val gone by remember(away) { derivedStateOf { away != null && away.value >= 1f } }
        if (!gone) Row(row.folded { 1f - (away?.value ?: 0f) }.height(MORE_ROW), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            if (!track.isLocal && player.device == null) {
                DislikeButton(track, player.like)
                LikeButton(track, player.like)
            }
            // The visualiser's styles are in the menu.
            TogetherButton(false) { showTab(SideTab.Together) }
            DevicesButton()
            MoreButton(track, player.uid)
        }
    }
}

/** The song in a line, over a panel: a tap brings the artwork back. */
@Composable
private fun SongLine(player: PlayerState, track: Track, modifier: Modifier = Modifier, before: Dp = 0.dp) = Row(modifier.height(LINE), verticalAlignment = Alignment.CenterVertically) {
    Column(
        Modifier.weight(1f).fillMaxHeight().clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Hide the tabs", role = Role.Button, onClick = ::hidePanel).padding(start = before),
        Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Text(player.title ?: track.title, Modifier.basicMarquee(iterations = 2), style = medium(15.0), color = look.text, maxLines = 1)
        Text(player.artist ?: track.artistLine, style = regular(13.0), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (!track.isLocal && player.device == null) LikeButton(track, player.like)
    MoreButton(track, player.uid)
}

/** What the upright layout last measured, for the artwork to keep its size while a panel is over it. */
private class Kept(var side: Int = 0, var width: Int = 0, var titles: Int = 0)

/** The artwork, the titles, the controls, and the tabs at the foot. With a panel [open], the artwork and the titles shrink to a line above it. */
@Composable
private fun Upright(deck: Deck, player: PlayerState, track: Track, seek: Seek, open: Boolean, modifier: Modifier) {
    val away = animateFloatAsState(if (open) 1f else 0f, tween(280, easing = settle), label = "panel")
    val shut by remember { derivedStateOf { away.value <= 0f } }
    val opened by remember { derivedStateOf { away.value >= 1f } }
    val kept = remember { Kept() }
    Layout(
        {
            if (open || !shut) Box(Modifier.layoutId("panel"), contentAlignment = Alignment.TopCenter) {
                Panel(player.fullTab, big = true, Modifier.widthIn(max = UPRIGHT_MAX + MARGIN * 2).fillMaxSize().padding(horizontal = if (player.fullTab == SideTab.UpNext) 8.dp else 20.dp))
            }
            Column(Modifier.layoutId("foot")) {
                Controls(player, track, seek, shade = open, away = away, under = away)
                SideTabs(player.fullTab.takeIf { open }, foot = true) { if (open && it == player.fullTab) hidePanel() else showTab(it) }
            }
            // Over the visualiser, which rises behind them.
            if (!opened) Titles(deck, player, track, Modifier.layoutId("titles").fillMaxWidth())
            DeckView(deck, Modifier.layoutId("deck"))
            if (open || !shut) SongLine(player, track, Modifier.layoutId("line").fillMaxWidth(), before = LINE_ART + 12.dp)
            CloseButton(Modifier.layoutId("close"))
        },
        modifier,
    ) { parts, constraints ->
        val p = away.value
        val (w, h) = constraints.maxWidth to constraints.maxHeight
        fun part(id: String): Measurable? = parts.firstOrNull { it.layoutId == id }
        val margin = MARGIN.roundToPx()
        val top = LINE.roundToPx()
        val gap = 18.dp.roundToPx()
        val foot = part("foot")!!.measure(Constraints(minWidth = w, maxWidth = w))
        val close = part("close")!!.measure(Constraints())
        // As wide as the screen allows, up to a tablet's middle.
        val inner = minOf(w - margin * 2, UPRIGHT_MAX.roundToPx())
        val left = (w - inner) / 2
        val titles = part("titles")?.measure(Constraints.fixedWidth(inner))
        if (titles != null) kept.titles = titles.height
        // The artwork as large as fits above its titles, with the foot as it
        // is with no panel: so it stays one size as it shrinks.
        val whole = foot.height + (MORE_ROW.toPx() * p).roundToInt()
        val room = h - top - whole - kept.titles - gap * 2
        if (p < 1f || kept.width != w) {
            kept.side = minOf(inner, room).coerceAtLeast(96.dp.roundToPx())
            kept.width = w
        }
        val side = kept.side
        // Room on either side for the card that peeks out.
        val beside = ((w - side) / 2f - 12.dp.toPx()).coerceAtLeast(0f)
        deck.left = beside
        deck.right = beside
        val art = part("deck")!!.measure(Constraints.fixed(side, side))
        val lineX = close.width + 4.dp.roundToPx()
        val line = part("line")?.measure(Constraints.fixedWidth(w - lineX))
        val panel = part("panel")?.measure(Constraints.fixed(w, (h - top - foot.height).coerceAtLeast(0)))
        layout(w, h) {
            val artY = top + ((room - side) / 2).coerceAtLeast(0)
            panel?.placeWithLayer(0, top) {
                alpha = p
                translationY = 40.dp.toPx() * (1f - p)
            }
            foot.place(0, h - foot.height)
            titles?.placeWithLayer(left, artY + side + gap) { alpha = (1f - p * 2).coerceAtLeast(0f) }
            art.placeWithLayer(0, 0) {
                val small = LINE_ART.toPx()
                val scale = 1f + (small / side - 1f) * p
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = scale
                scaleY = scale
                val x = (w - side) / 2f
                translationX = x + (lineX - x) * p
                translationY = artY + ((top - small) / 2 - artY) * p
            }
            line?.placeWithLayer(lineX, 0) { alpha = (p * 2 - 1f).coerceAtLeast(0f) }
            close.place(4.dp.roundToPx(), (top - close.height) / 2)
        }
    }
}

/** A phone on its side: the artwork on the left, the rest on the right. With a panel [open], that has the right, and the controls go under the artwork. */
@Composable
private fun OnItsSide(deck: Deck, player: PlayerState, track: Track, seek: Seek, open: Boolean, modifier: Modifier) = Box(modifier) {
    val folded = remember { mutableFloatStateOf(1f) }
    Row(Modifier.fillMaxSize().padding(start = 52.dp, end = 16.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(0.44f).fillMaxHeight().padding(vertical = 12.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { DeckView(deck, Modifier.aspectRatio(1f).roomy(deck)) }
            if (open) {
                SongLine(player, track)
                Controls(player, track, seek, shade = false, away = folded)
            }
        }
        Column(Modifier.weight(0.56f).fillMaxHeight()) {
            if (open) {
                SideTabs(player.fullTab, onClose = ::hidePanel) { if (it != player.fullTab) showTab(it) }
                Panel(player.fullTab, big = true, Modifier.weight(1f).padding(top = 8.dp))
            } else {
                Box(Modifier.weight(1f).padding(horizontal = MARGIN), Alignment.CenterStart) { Titles(deck, player, track) }
                Controls(player, track, seek, shade = false)
                SideTabs(null, foot = true) { showTab(it) }
            }
        }
    }
    CloseButton(Modifier.padding(4.dp))
}

/** A little room on either side for the card that peeks out. */
private fun Modifier.roomy(deck: Deck) = layout { measurable, constraints ->
    deck.left = 14.dp.toPx()
    deck.right = 18.dp.toPx()
    val whole = measurable.measure(constraints)
    layout(whole.width, whole.height) { whole.place(0, 0) }
}

// ---- The desktop's ------------------------------------------------------------------------

/** How tall the strip at the foot is that brings the bar back, over the system's own. */
private val PULL_UP = 48.dp

/** The bar's height as last laid out, for the gestures. */
private class BarHeight(var px: Int = 0)

/**
 * The desktop's full view, with its bar at the foot. Pulled down, the bar
 * goes away (and stays away, the next time too); pulled up from the foot, it
 * comes back.
 */
@Composable
private fun DesktopWithBar(deck: Deck, player: PlayerState, track: Track, open: Boolean) {
    val context = LocalContext.current
    val kept = remember { context.getSharedPreferences("player", Context.MODE_PRIVATE) }
    val shown = remember { Animatable(if (kept.getBoolean("bar_hidden", false)) 0f else 1f) }
    val bar = remember { BarHeight() }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val system by rememberUpdatedState(WindowInsets.systemGestures.getBottom(density))
    fun land(show: Boolean) {
        kept.edit { putBoolean("bar_hidden", !show) }
        scope.launch { shown.animateTo(if (show) 1f else 0f, tween(240, easing = settle)) }
    }
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            swipes(
                // Up and down only, from the bar, or with it away from the strip at the foot.
                takes = { down, across ->
                    val reach = maxOf(bar.px * shown.value, PULL_UP.toPx() + system)
                    !across && bar.px > 0 && down.y >= size.height - reach
                },
                onMove = { _, by -> scope.launch { shown.snapTo((shown.value - by / bar.px).coerceIn(0f, 1f)) } },
            ) { _, moved, speed ->
                val quick = abs(speed) > 700.dp.toPx() && sign(speed) == sign(moved)
                land(if (quick || abs(moved) > 32.dp.toPx()) moved < 0 else shown.value > 0.5f)
            }
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            Desktop(deck, player, track, open, Modifier.weight(1f).statusBarsPadding())
            Column(
                Modifier
                    .layout { measurable, constraints ->
                        // Down out of sight, the artwork taking the room.
                        val whole = measurable.measure(constraints)
                        bar.px = whole.height
                        layout(whole.width, (whole.height * shown.value).roundToInt()) { whole.placeWithLayer(0, 0) { alpha = shown.value } }
                    }
                    .background(if (look.washed) look.player.copy(alpha = 0.55f) else look.player)
                    .semantics { customActions = listOf(CustomAccessibilityAction("Hide the player bar") { land(false); true }) },
            ) {
                PlayerBar(wide = true, full = true)
                Spacer(Modifier.navigationBarsPadding())
            }
        }
        val away by remember { derivedStateOf { shown.value == 0f } }
        if (away) Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(PULL_UP + with(density) { system.toDp() })
                .semantics { onClick("Show the player bar") { land(true); true } },
        )
    }
}

/** The artwork with its titles, the tabs beside it, and the arrow between them that puts those away: one piece, centred. */
@Composable
private fun Desktop(deck: Deck, player: PlayerState, track: Track, open: Boolean, modifier: Modifier) = BoxWithConstraints(modifier) {
    val away = animateFloatAsState(if (open) 0f else 1f, tween(280, easing = settle), label = "away")
    val gone by remember { derivedStateOf { away.value > 0.98f } }
    // The larger title goes with artwork over 420.
    val big = maxHeight > 632.dp && maxWidth > 1000.dp
    Layout(
        {
            if (!gone) Column(Modifier.layoutId("side")) {
                SideTabs(player.fullTab) { if (it != player.fullTab) showTab(it) }
                Panel(player.fullTab, big = true, Modifier.weight(1f).padding(top = 12.dp))
            }
            Titles(deck, player, track, Modifier.layoutId("titles"), big, plays = false)
            DeckView(deck, Modifier.layoutId("deck"))
            // Another device's music has no tabs here: no arrow either.
            val arrow = Modifier.layoutId("arrow").graphicsLayer { alpha = if (player.device != null) 0f else 1f }
            IconButton(if (open) R.drawable.ic_chevron_right else R.drawable.ic_chevron_left, if (open) "Hide the tabs" else "Show the tabs", arrow, 18.dp, look.textDim, enabled = player.device == null) {
                Core.send("ToggleFullArtOnly")
            }
            CloseButton(Modifier.layoutId("close"))
        },
        Modifier.fillMaxSize(),
    ) { parts, constraints ->
        val p = away.value
        val (w, h) = constraints.maxWidth.toFloat() to constraints.maxHeight.toFloat()
        fun part(id: String): Measurable? = parts.firstOrNull { it.layoutId == id }
        // Above the visualiser that rises from the bar, so it hides no words.
        val content = Rect(56.dp.toPx(), 72.dp.toPx(), w - 48.dp.toPx(), h - VISUALISER_HEIGHT.toPx() - 8.dp.toPx())
        val narrow = content.width < 820.dp.toPx()
        // The tabs slide away, and the artwork grows into the middle.
        val sideW = (if (narrow) content.width * 0.48f else (content.width * 0.4f).coerceIn(360.dp.toPx(), 560.dp.toPx())) * (1f - p)
        val gap = (if (narrow) 32.dp.toPx() else (content.width * 0.07f).coerceIn(56.dp.toPx(), 112.dp.toPx())) * (1f - p)
        // The artwork, as large as fits above its titles.
        val titlesH = 112.dp.toPx()
        val art = minOf(content.width - sideW - gap, content.height - titlesH).coerceIn(140.dp.toPx(), 660.dp.toPx())
        // The artwork and the list as one piece, centred: the same margin on
        // either side, and the list close to the artwork it belongs to.
        val x = content.left + ((content.width - art - gap - sideW) / 2).coerceAtLeast(0f)
        val y = content.top + ((content.height - art - titlesH) / 2).coerceAtLeast(0f)
        val sideX = x + art + gap
        // Room beside the artwork for the card that peeks out from behind it.
        deck.left = (x - 24.dp.toPx()).coerceAtLeast(0f)
        deck.right = (gap - 16.dp.toPx()).coerceAtLeast(0f)
        val side = art.roundToInt()
        val cards = part("deck")!!.measure(Constraints.fixed(side, side))
        val titles = part("titles")!!.measure(Constraints.fixedWidth(side))
        val arrow = part("arrow")!!.measure(Constraints())
        val close = part("close")!!.measure(Constraints())
        val panel = part("side")?.measure(Constraints.fixed(sideW.roundToInt(), content.height.roundToInt().coerceAtLeast(0)))
        layout(constraints.maxWidth, constraints.maxHeight) {
            panel?.placeWithLayer(sideX.roundToInt(), content.top.roundToInt()) {
                alpha = 1f - p
                clip = true
            }
            titles.place(x.roundToInt(), (y + art + 24.dp.toPx()).roundToInt())
            cards.place(x.roundToInt(), y.roundToInt())
            // In the gap beside the artwork; with the tabs away, at the
            // right edge, to bring them back.
            val between = (x + art + sideX) / 2
            val arrowX = between + (content.right - 4.dp.toPx() - between) * p
            arrow.place((arrowX - arrow.width / 2).roundToInt(), (y + art / 2 - arrow.height / 2).roundToInt())
            close.place(20.dp.roundToPx(), 16.dp.roundToPx())
        }
    }
}
