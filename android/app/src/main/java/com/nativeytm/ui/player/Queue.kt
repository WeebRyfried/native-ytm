package com.nativeytm.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.Session
import com.nativeytm.core.SideTab
import com.nativeytm.core.Track
import com.nativeytm.core.bool
import com.nativeytm.ui.IconButton
import com.nativeytm.ui.LocalRows
import com.nativeytm.ui.Place
import com.nativeytm.ui.TrackRow
import com.nativeytm.ui.look
import com.nativeytm.ui.lyrics.LyricsPanel
import com.nativeytm.ui.regular
import com.nativeytm.ui.semibold
import com.nativeytm.ui.together.TogetherPanel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

// src/ui/side_panel.rs: what plays next, and the panel beside the page.

/** The grip's width, and the room right of it that the row's menu button takes. */
private val GRIP = 36.dp
private val DOTS = 44.dp

/** A row of either queue: one's own, or the host's. */
private class Entry(val uid: Long, val track: Track, val by: String?, val current: Boolean)

/** Up Next, to fill the panel it is in. */
@Composable
fun QueuePanel(modifier: Modifier = Modifier) {
    val together by Core.together.collectAsStateWithLifecycle()
    val session = together.session
    if (session != null && !session.hosting) return SharedQueue(session, modifier)
    val queue by Core.queue.collectAsStateWithLifecycle()
    if (queue.entries.isEmpty()) return Column(modifier.fillMaxSize().padding(top = 40.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
        Text("Nothing in the queue", style = regular(14.0), color = look.textDim)
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Text("Playing from", style = regular(12.0), color = look.textDim)
                Text(queue.title ?: "Your queue", style = semibold(15.0), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(R.drawable.ic_list_x, "Clear what comes next", size = 18.dp, tint = look.textDim) { Core.send("ClearQueue") }
        }
        val entries = remember(queue) { queue.entries.mapIndexed { i, it -> Entry(it.uid, it.track, queue.addedBy["${it.uid}"], i == queue.current) } }
        Entries(entries, acts = true, Modifier.weight(1f), movable = { true }) { from, to ->
            val at = if (to > from) to - 1 else to
            if (at != from) Core.sendAll("MoveInQueue", from, at)
        }
    }
}

/**
 * Listening along: the host's Up Next, as the host shares it. Songs can be
 * added (their menus send them to the host); where the host allows it, the
 * rows act on the host's queue as they do on one's own.
 */
@Composable
private fun SharedQueue(session: Session, modifier: Modifier) = Column(modifier) {
    Text("${session.hostName}'s queue", Modifier.padding(start = 8.dp, bottom = 8.dp), style = semibold(15.0), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    val entries = remember(session.queue) { session.queue.map { Entry(it.uid, it.track, it.addedBy, it.current) } }
    // The rows know the song playing by its place in the host's queue.
    val rows = LocalRows.current.copy(currentUid = entries.firstOrNull { it.current }?.uid)
    CompositionLocalProvider(LocalRows provides rows) {
        Entries(entries, session.perms.queue, Modifier.weight(1f), movable = { !it.current && it.uid != 0L }) { from, to ->
            // Not onto itself, nor above the song playing.
            if (to != from && to != from + 1 && entries.getOrNull(to)?.current != true) {
                Core.sendAll("TogetherMove", entries[from].uid, entries.getOrNull(to)?.uid)
            }
        }
    }
}

/** A row held by its grip: which, and where the finger is in the list. */
private class Held(val uid: Long, y: Float) {
    var y by mutableFloatStateOf(y)
}

/**
 * The rows of a queue, the current one in view. With [acts], a tap plays
 * one, a swipe takes it away, and its grip moves it: [onMove] is told from
 * where, and to before which.
 */
@Composable
private fun Entries(entries: List<Entry>, acts: Boolean, modifier: Modifier, movable: (Entry) -> Boolean, onMove: (from: Int, to: Int) -> Unit) {
    val list = rememberLazyListState()
    val now by rememberUpdatedState(entries)
    val move by rememberUpdatedState(onMove)
    val able by rememberUpdatedState(movable)
    val haptics = LocalHapticFeedback.current
    var held by remember { mutableStateOf<Held?>(null) }
    val accent = look.accent

    val current = entries.indexOfFirst { it.current }
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(entries.getOrNull(current)?.uid) {
        if (current < 0 || held != null) return@LaunchedEffect
        snapshotFlow { list.layoutInfo.viewportSize.height }.first { it > 0 }
        list.middle(current, opened)
        opened = true
    }

    // Near the edges the list moves along under a held row, the faster the
    // nearer.
    val dp = LocalDensity.current.density
    LaunchedEffect(held) {
        val row = held ?: return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val frame = withFrameNanos { it }
            val dt = (frame - last) / 1e9f
            last = frame
            val high = list.layoutInfo.viewportSize.height
            val edge = minOf(64 * dp, high / 4f)
            val past = if (row.y < edge) row.y - edge else (row.y - (high - edge)).coerceAtLeast(0f)
            if (past != 0f) list.scrollBy((past / edge).coerceIn(-1f, 1f) * 700 * dp * dt)
        }
    }

    // Two rows with one id would be one row: the second goes by its place.
    val keys = remember(entries) {
        val seen = HashSet<Long>()
        entries.mapIndexed { i, entry -> if (entry.uid != 0L && seen.add(entry.uid)) entry.uid else "at $i" }
    }
    LazyColumn(
        modifier
            .fillMaxSize()
            .pointerInput(acts) {
                if (!acts) return@pointerInput
                // Taken here, before the rows and the list: a row scrolled
                // out of sight would let its drag go.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val right = size.width - down.position.x
                    if (right < DOTS.toPx() || right > (DOTS + GRIP).toPx()) return@awaitEachGesture
                    val row = list.layoutInfo.visibleItemsInfo.firstOrNull { down.position.y.toInt() in it.offset until it.offset + it.size } ?: return@awaitEachGesture
                    val entry = now.getOrNull(row.index)?.takeIf { able(it) } ?: return@awaitEachGesture
                    down.consume()
                    try {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            val y = change.position.y
                            if (!change.pressed) {
                                val from = now.indexOfFirst { it.uid == entry.uid }
                                if (held != null && from >= 0) list.target(y)?.let { move(from, it) }
                                break
                            }
                            val row = held
                            if (row != null) row.y = y
                            else if (abs(y - down.position.y) > viewConfiguration.touchSlop / 2) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                held = Held(entry.uid, y)
                            }
                        }
                    } finally {
                        held = null
                    }
                }
            }
            .drawWithContent {
                drawContent()
                // Where it would go.
                val to = held?.let { list.target(it.y) } ?: return@drawWithContent
                val rows = list.layoutInfo.visibleItemsInfo
                val y = rows.firstOrNull { it.index == to }?.offset ?: rows.lastOrNull()?.let { it.offset + it.size } ?: return@drawWithContent
                val thick = 2.dp.toPx()
                drawRect(accent, Offset(0f, (y - thick / 2).coerceIn(0f, size.height - thick)), Size(size.width, thick))
            },
        list,
    ) {
        itemsIndexed(entries, key = { i, _ -> keys[i] }) { index, entry ->
            val mine = acts && entry.uid != 0L
            val moves = mine && movable(entry)
            SwipeAway(mine, { Core.send("RemoveFromQueue", entry.uid) }, Modifier.animateItem()) {
                TrackRow(
                    entry.track,
                    Modifier
                        .graphicsLayer { alpha = if (mine && held?.uid == entry.uid) 0.5f else 1f }
                        .drawWithContent {
                            drawContent()
                            if (entry.current) drawRoundRect(accent, size = Size(3.dp.toPx(), size.height), cornerRadius = CornerRadius(1.dp.toPx()))
                        }
                        .semantics {
                            if (moves) customActions = buildList {
                                if (index > 0) add(CustomAccessibilityAction("Move up") { move(index, index - 1); true })
                                if (index < entries.lastIndex) add(CustomAccessibilityAction("Move down") { move(index, index + 2); true })
                            }
                        },
                    place = if (mine) Place.Queue(entry.uid) else Place.List,
                    addedBy = entry.by,
                    trailing = if (!acts) null else {
                        {
                            Box(Modifier.width(GRIP).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                if (moves) Icon(painterResource(R.drawable.ic_grip), null, Modifier.size(18.dp), tint = look.textFaint)
                            }
                        }
                    },
                ) { if (mine && (able(entry) || !entry.current)) Core.send("PlayQueueEntry", entry.uid) }
            }
        }
    }
}

/** Scrolls row [index] to the middle. */
private suspend fun LazyListState.middle(index: Int, smoothly: Boolean) {
    val row = layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 0
    val above = -(layoutInfo.viewportSize.height - row) / 2
    if (smoothly) animateScrollToItem(index, above) else scrollToItem(index, above)
}

/** Before which row one held at [y] would go: the one under the finger, or after it on its lower half. */
private fun LazyListState.target(y: Float): Int? {
    val rows = layoutInfo.visibleItemsInfo
    val row = rows.firstOrNull { y < it.offset + it.size } ?: rows.lastOrNull() ?: return null
    return if (y < row.offset + row.size / 2f) row.index else row.index + 1
}

/** A row that a swipe, either way, takes away: [onAway], once it is out. Refused, it comes back. */
@Composable
private fun SwipeAway(enabled: Boolean, onAway: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    val slid = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var width by remember { mutableFloatStateOf(1f) }
    val fast = with(LocalDensity.current) { 700.dp.toPx() }
    Box(
        modifier.fillMaxWidth().draggable(
            rememberDraggableState { by -> scope.launch { slid.snapTo(slid.value + by) } },
            Orientation.Horizontal, enabled,
            onDragStopped = { speed ->
                val far = slid.value
                if (abs(far) > width * 0.4f || abs(speed) > fast && sign(speed) == sign(far) && abs(far) > width * 0.1f) {
                    slid.animateTo(width * sign(far), tween(140))
                    onAway()
                    delay(900)
                }
                slid.animateTo(0f, tween(180))
            },
        ),
    ) {
        Row(Modifier.matchParentSize().padding(horizontal = 20.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            for (side in floatArrayOf(1f, -1f)) Icon(
                painterResource(R.drawable.ic_trash_2), null,
                Modifier.size(18.dp).graphicsLayer { alpha = (slid.value * side / (width * 0.3f)).coerceIn(0f, 1f) }, tint = look.textDim,
            )
        }
        Box(
            Modifier.graphicsLayer {
                width = size.width.coerceAtLeast(1f)
                translationX = slid.value
                alpha = 1f - (abs(slid.value) / width).coerceAtMost(1f) * 0.6f
            },
        ) { content() }
    }
}

// ---- Beside the page -------------------------------------------------------------------------

/** On a wide screen: the queue, the lyrics or Listen together beside the page, while settings' side_panel says so. */
@Composable
fun SidePanel() {
    val settings by Core.settings.collectAsStateWithLifecycle()
    if (!settings.bool("side_panel")) return
    Column(Modifier.width(360.dp).fillMaxHeight().background(look.panel(look.sidebar)).padding(12.dp)) {
        SideTabs(Beside.tab, onClose = { Core.send("ToggleSidePanel") }) { showTab(it) }
        Panel(Beside.tab, big = false, Modifier.weight(1f).padding(top = 10.dp))
    }
}

/** What the tabs show, beside the page or ([big]) in the full player. */
@Composable
internal fun Panel(tab: SideTab, big: Boolean, modifier: Modifier = Modifier) = Box(modifier) {
    when (tab) {
        SideTab.UpNext -> QueuePanel(Modifier.fillMaxSize())
        SideTab.Lyrics -> LyricsPanel(big, Modifier.fillMaxSize())
        SideTab.Together -> TogetherPanel(Modifier.fillMaxSize())
    }
}
