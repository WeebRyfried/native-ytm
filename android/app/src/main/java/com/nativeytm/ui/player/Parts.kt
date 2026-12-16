package com.nativeytm.ui.player

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.Like
import com.nativeytm.core.PlayerState
import com.nativeytm.core.Repeat
import com.nativeytm.core.SideTab
import com.nativeytm.core.Track
import com.nativeytm.core.bool
import com.nativeytm.ui.IconButton
import com.nativeytm.ui.Place
import com.nativeytm.ui.Spinner
import com.nativeytm.ui.TrackMenu
import com.nativeytm.ui.duration
import com.nativeytm.ui.look
import com.nativeytm.ui.semibold
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

// What the bar, the full player and the panels share.

// ---- The song's time ----------------------------------------------------------------

/**
 * What [of] makes of where the song is, kept up while it moves and [live]:
 * looked at every [every] milliseconds, and only a new value draws again.
 */
@Composable
internal fun <T> rememberHeard(live: Boolean, every: Long, vararg keys: Any?, of: (Double) -> T): State<T> {
    val player by Core.player.collectAsStateWithLifecycle()
    val make by rememberUpdatedState(of)
    val state = remember(*keys) { mutableStateOf(of(Core.position())) }
    LaunchedEffect(state, live, player.moving, player.token, player.position) {
        state.value = make(Core.position())
        while (live && player.moving) {
            delay(every)
            // Waits for the app to be on screen too.
            withFrameNanos { state.value = make(Core.position()) }
        }
    }
    return state
}

/** The song being sought through by a finger. */
@Stable
internal class Seek(private val scope: CoroutineScope) {
    /** Where it would go, in seconds: while held, and for a moment after, until the sound is there. */
    var to by mutableStateOf<Double?>(null)
        private set
    var held by mutableStateOf(false)
        private set
    var duration = 0.0
    private var settling: Job? = null

    fun hold(part: Float) {
        settling?.cancel()
        held = true
        to = part.coerceIn(0f, 1f) * duration
    }

    fun release() {
        held = false
        Core.send("Seek", to ?: return)
        settling = scope.launch {
            delay(300)
            to = null
        }
    }

    fun cancel() {
        held = false
        to = null
    }
}

@Composable
internal fun rememberSeek(player: PlayerState): Seek {
    val scope = rememberCoroutineScope()
    val seek = remember { Seek(scope) }
    SideEffect { seek.duration = player.duration ?: 0.0 }
    LaunchedEffect(player.uid) { seek.cancel() }
    return seek
}

/** A drag across moves through the song, and goes there as it lets go; with [taps], so does a tap. Only from the top [zone] of it. */
internal fun Modifier.seeking(seek: Seek, taps: Boolean, zone: Dp = Dp.Infinity) = pointerInput(seek, taps, zone) {
    awaitEachGesture {
        // A tap on a button is the button's; a drag from it is not.
        val down = awaitFirstDown(requireUnconsumed = taps)
        if (seek.duration <= 0 || down.position.y > zone.toPx()) return@awaitEachGesture
        val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
        if (start == null) {
            val up = currentEvent.changes.firstOrNull { it.id == down.id }
            if (taps && up != null && !up.pressed && !up.isConsumed && (up.position - down.position).getDistance() < viewConfiguration.touchSlop) {
                up.consume()
                seek.hold(up.position.x / size.width)
                seek.release()
            }
            return@awaitEachGesture
        }
        seek.hold(start.position.x / size.width)
        val ended = drag(start.id) {
            seek.hold(it.position.x / size.width)
            it.consume()
        }
        if (ended) seek.release() else seek.cancel()
    }
}

/** Where the song is across [width] pixels, in whole ones: between two of them there is nothing to draw. */
@Composable
internal fun rememberSeekPixel(player: PlayerState, width: Int, live: Boolean): State<Int> {
    val length = player.duration ?: 0.0
    val step = if (width > 0) (length / width * 1000).toLong() else 500
    return rememberHeard(live, step.coerceIn(16, 500), length, width) { at ->
        if (length > 0) (at / length * width).roundToInt().coerceIn(0, width) else 0
    }
}

/** The seek bar to a screen reader: how far the song is, and a way to move it. */
@Composable
internal fun Modifier.seekSemantics(player: PlayerState, live: Boolean): Modifier {
    val length = player.duration ?: return this
    val at by rememberHeard(live, 1000, length) { it.coerceIn(0.0, length).toInt() }
    return semantics {
        contentDescription = "Seek"
        stateDescription = "${duration(at)} of ${duration(length.toInt())}"
        progressBarRangeInfo = ProgressBarRangeInfo(at.toFloat(), 0f..length.toFloat())
        setProgress { Core.send("Seek", it.toDouble()); true }
    }
}

// ---- Gestures -----------------------------------------------------------------------

/**
 * Drags that go one way or the other: each is asked of [takes] as it starts,
 * then told as it moves, and at its end how far it went and how fast (in
 * pixels, and pixels a second).
 */
internal suspend fun PointerInputScope.swipes(
    takes: (down: Offset, across: Boolean) -> Boolean,
    onMove: (across: Boolean, by: Float) -> Unit = { _, _ -> },
    onEnd: (across: Boolean, moved: Float, speed: Float) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    var over = Offset.Zero
    val start = awaitTouchSlopOrCancellation(down.id) { change, by ->
        over = by
        if (takes(down.position, abs(by.x) > abs(by.y))) change.consume()
    } ?: return@awaitEachGesture
    val across = abs(over.x) > abs(over.y)
    val pace = VelocityTracker()
    pace.addPointerInputChange(start)
    var moved = if (across) over.x else over.y
    onMove(across, moved)
    val ended = drag(start.id) {
        pace.addPointerInputChange(it)
        val by = it.positionChange()
        it.consume()
        val along = if (across) by.x else by.y
        moved += along
        onMove(across, along)
    }
    val speed = pace.calculateVelocity()
    onEnd(across, if (ended) moved else 0f, if (!ended) 0f else if (across) speed.x else speed.y)
}

// ---- Buttons --------------------------------------------------------------------------

/** Play or pause, in a white circle [size] across, or a turning ring while loading. */
@Composable
internal fun PlayButton(player: PlayerState, modifier: Modifier = Modifier, size: Dp = 44.dp, icon: Dp = 22.dp) {
    val source = remember { MutableInteractionSource() }
    val press = animateFloatAsState(if (source.collectIsPressedAsState().value) 0.9f else 1f, tween(80), label = "press")
    // Play turns into pause, and back, with a quick scale and fade.
    val morph = animateFloatAsState(if (player.playing) 1f else 0f, tween(160, easing = LinearEasing), label = "play")
    Box(
        modifier
            .size(size + 4.dp)
            .padding(2.dp)
            .clip(CircleShape)
            .background(Color.White)
            .clickable(source, LocalIndication.current, role = Role.Button) { Core.send("TogglePlay") }
            .semantics { contentDescription = if (player.playing) "Pause" else "Play" },
        contentAlignment = Alignment.Center,
    ) {
        if (player.busy) Spinner(size = icon + 4.dp, color = Color.Black)
        else for ((image, pause) in listOf(R.drawable.ic_pause_fill to true, R.drawable.ic_play_fill to false)) {
            Icon(
                painterResource(image), null,
                Modifier.offset(x = if (pause) 0.dp else icon * 0.07f).size(icon).graphicsLayer {
                    val amount = if (pause) morph.value else 1f - morph.value
                    alpha = amount
                    scaleX = (0.6f + 0.4f * amount) * press.value
                    scaleY = scaleX
                },
                tint = Color.Black,
            )
        }
    }
}

/** The small dot under a toggle that is on: just under the icon, whatever the button's size. */
@Composable
private fun Modifier.dot(on: Boolean): Modifier {
    val accent = look.accent
    return if (!on) this else drawBehind { drawCircle(accent, 2.dp.toPx(), Offset(center.x, center.y + 16.dp.toPx())) }
}

@Composable
internal fun ShuffleButton(player: PlayerState, modifier: Modifier = Modifier, size: Dp = 20.dp) =
    IconButton(R.drawable.ic_shuffle, if (player.shuffle) "Shuffle is on" else "Shuffle", modifier.dot(player.shuffle), size, if (player.shuffle) look.text else look.textFaint) {
        Core.send("ToggleShuffle")
    }

@Composable
internal fun RepeatButton(player: PlayerState, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val on = player.repeat != Repeat.Off
    val name = when (player.repeat) { Repeat.Off -> "Repeat"; Repeat.All -> "Repeat all"; Repeat.One -> "Repeat one" }
    IconButton(if (player.repeat == Repeat.One) R.drawable.ic_repeat_1 else R.drawable.ic_repeat, name, modifier.dot(on), size, if (on) look.text else look.textFaint) {
        Core.send("CycleRepeat")
    }
}

@Composable
internal fun DislikeButton(track: Track, like: Like?, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val on = like == Like.Disliked
    IconButton(if (on) R.drawable.ic_thumbs_down_fill else R.drawable.ic_thumbs_down, "Dislike", modifier.semantics { selected = on }, size) {
        Core.sendAll("Rate", track.videoId, if (on) "None" else "Dislike")
    }
}

/** Liking pops the thumb: up a third, and back. */
@Composable
internal fun LikeButton(track: Track, like: Like?, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val on = like == Like.Liked
    val pop = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    IconButton(
        if (on) R.drawable.ic_thumbs_up_fill else R.drawable.ic_thumbs_up, "Like",
        modifier.semantics { selected = on }.graphicsLayer {
            scaleX = 1f + 0.32f * sin(pop.value * PI.toFloat())
            scaleY = scaleX
        },
        size,
    ) {
        if (!on) scope.launch {
            pop.snapTo(0f)
            pop.animateTo(1f, tween(350, easing = LinearEasing))
        }
        Core.sendAll("Rate", track.videoId, if (on) "None" else "Like")
    }
}

/** A tap turns the visualiser on or off; holding it picks how it draws, and what it follows. */
@Composable
internal fun VisualiserButton(modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val settings by Core.settings.collectAsStateWithLifecycle()
    val on = settings.bool("visualiser", true)
    var styles by remember { mutableStateOf(false) }
    HoldButton(
        R.drawable.ic_audio_lines, if (on) "Visualiser is on" else "Visualiser", modifier.dot(on), size, if (on) look.text else look.textFaint,
        "Visualiser styles", { styles = true }, ::toggleVisualiser,
    )
    if (styles) VisualiserMenu { styles = false }
}

/** Kit's IconButton, with something more when held. */
@Composable
private fun HoldButton(@DrawableRes icon: Int, name: String, modifier: Modifier, size: Dp, tint: Color, held: String, onHold: () -> Unit, onClick: () -> Unit) = Box(
    modifier
        .size(44.dp)
        .clip(CircleShape)
        .combinedClickable(role = Role.Button, onLongClickLabel = held, onLongClick = onHold, onClick = onClick)
        .semantics { contentDescription = name },
    contentAlignment = Alignment.Center,
) { Icon(painterResource(icon), null, Modifier.size(size), tint = tint) }

/** Listen together: a dot while in a session, a larger one with unread chat. */
@Composable
internal fun TogetherButton(here: Boolean, modifier: Modifier = Modifier, size: Dp = 20.dp, onClick: () -> Unit) {
    val together by Core.together.collectAsStateWithLifecycle()
    val session = together.session
    val unread = (session?.unread ?: 0) > 0
    val accent = look.accent
    IconButton(
        R.drawable.ic_users, "Listen together",
        modifier.dot(session != null && !unread).drawBehind {
            if (unread) drawCircle(accent, 3.5.dp.toPx(), Offset(center.x + 13.dp.toPx(), center.y - 13.dp.toPx()))
        },
        size, if (here || session != null) look.text else look.textDim, onClick = onClick,
    )
}

/** The song's menu, and what else the player has. */
@Composable
internal fun MoreButton(track: Track, uid: Long?, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    var menu by remember { mutableStateOf(false) }
    var styles by remember { mutableStateOf(false) }
    IconButton(R.drawable.ic_ellipsis_vertical, "More", modifier, size) { menu = true }
    if (menu) TrackMenu(track, Place.Queue(uid ?: 0), extra = {
        Divider()
        Entry(R.drawable.ic_mic_vocal, "Lyrics") { showTab(SideTab.Lyrics) }
        Entry(R.drawable.ic_audio_lines, "Visualiser") { styles = true }
        Entry(R.drawable.ic_users, "Listen together") { showTab(SideTab.Together) }
    }) { menu = false }
    if (styles) VisualiserMenu { styles = false }
}

// ---- The tabs -------------------------------------------------------------------------

/**
 * The tab the panel beside the page shows. The engine keeps its own and does
 * not say which, so it is kept here too, where every change of it is made.
 */
internal object Beside {
    var tab by mutableStateOf(SideTab.UpNext)

    /** Whether there is such a panel: not on a phone. */
    var wide = false
}

/** Whether lyrics are on screen: the full player's panel, or the one beside the page. */
internal fun lyricsInSight(): Boolean {
    val (player, settings) = Core.player.value to Core.settings.value
    return if (player.fullView) player.fullTab == SideTab.Lyrics && !settings.bool("full_art_only")
    else Beside.wide && settings.bool("side_panel") && Beside.tab == SideTab.Lyrics
}

/** Shows a tab: the full player's (opened for it on a phone), or the panel's beside the page. */
internal fun showTab(tab: SideTab) {
    if (!Core.player.value.fullView) {
        if (Beside.wide) Beside.tab = tab else Core.send("FullView", true)
    }
    Core.send("ShowSidePanel", tab)
}

/**
 * UP NEXT, LYRICS, and TOGETHER while in a session, or once chosen. None is
 * picked while [current] is null. At the [foot] their line is above them.
 */
@Composable
internal fun SideTabs(current: SideTab?, modifier: Modifier = Modifier, foot: Boolean = false, onClose: (() -> Unit)? = null, onPick: (SideTab) -> Unit) {
    val together by Core.together.collectAsStateWithLifecycle()
    val (line, text, accent) = Triple(look.divider, look.text, look.accent)
    val unread = (together.session?.unread ?: 0) > 0
    val tabs = SideTab.entries.filter { it != SideTab.Together || together.session != null || current == it }
    Row(
        modifier.fillMaxWidth().height(if (foot) 46.dp else 40.dp).drawBehind {
            val y = if (foot) 0.5.dp.toPx() else size.height - 0.5.dp.toPx()
            drawLine(line, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        },
        Arrangement.Start, Alignment.CenterVertically,
    ) {
        for (tab in tabs) {
            val here = tab == current
            Box(
                Modifier.weight(1f).fillMaxHeight().clickable(role = Role.Tab) { onPick(tab) }.semantics { selected = here }.drawWithContent {
                    drawContent()
                    val high = 2.dp.toPx()
                    if (here) drawRect(text, Offset(0f, if (foot) 0f else size.height - high), Size(size.width, high))
                },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    tab.label,
                    if (tab != SideTab.Together || !unread) Modifier else Modifier.drawBehind { drawCircle(accent, 3.5.dp.toPx(), Offset(size.width + 8.dp.toPx(), center.y)) },
                    style = semibold(13.5), color = if (here) text else look.textDim, maxLines = 1,
                )
            }
        }
        if (onClose != null) IconButton(R.drawable.ic_x, "Close", Modifier.size(40.dp), 18.dp, look.textDim, onClick = onClose)
    }
}
