package com.nativeytm.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.Item
import com.nativeytm.core.Kind
import com.nativeytm.core.Layout
import com.nativeytm.core.LibraryTab
import com.nativeytm.core.Route
import com.nativeytm.core.Section
import com.nativeytm.core.Track
import com.nativeytm.ui.Art
import com.nativeytm.ui.Card
import com.nativeytm.ui.Chip
import com.nativeytm.ui.ItemMenu
import com.nativeytm.ui.ItemRow
import com.nativeytm.ui.PAGE_MARGIN
import com.nativeytm.ui.Pill
import com.nativeytm.ui.Place
import com.nativeytm.ui.ROW_HEIGHT
import com.nativeytm.ui.TrackRow
import com.nativeytm.ui.bold
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.openItem
import com.nativeytm.ui.playItem
import com.nativeytm.ui.regular
import com.nativeytm.ui.semibold
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

// What the pages are laid out with (src/ui/widgets.rs, "Sections"): the list
// itself, its songs, and shelves of cards, songs and moods.

/** Within the page's margins. What scrolls sideways goes without, to the edges. */
val Inset = Modifier.padding(horizontal = PAGE_MARGIN)

private val CARD = 176.dp
private val CARD_GAP = 18.dp

/** This wide, a page's name and buttons go beside its artwork; on a phone, under it. */
private val BESIDE = 560.dp

// ---- The list ---------------------------------------------------------------------

/** A page's list. Its contents are told how wide they are, for their columns. */
@Composable
fun PageList(state: LazyListState = rememberLazyListState(), top: Dp = 8.dp, content: LazyListScope.(width: Dp) -> Unit) =
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth - PAGE_MARGIN * 2
        LazyColumn(Modifier.fillMaxSize(), state, PaddingValues(top = top, bottom = 80.dp)) { content(width) }
    }

fun LazyListScope.gap(height: Dp) = item(contentType = "gap") { Spacer(Modifier.height(height)) }

/** Calls [ask] within 900 dp of the list's end, and again as [since] changes with the end still near. */
@Composable
fun NearEnd(state: LazyListState, vararg since: Any?, ask: () -> Unit) {
    val reach = with(LocalDensity.current) { 900.dp.toPx() }
    val near by remember(state, reach) {
        derivedStateOf {
            val info = state.layoutInfo
            val shown = info.visibleItemsInfo
            val last = shown.lastOrNull() ?: return@derivedStateOf false
            // What is below is not measured: taken to be like what shows.
            val below = (info.totalItemsCount - 1 - last.index) * (shown.sumOf { it.size }.toFloat() / shown.size)
            last.offset + last.size - info.viewportEndOffset + below < reach
        }
    }
    val now by rememberUpdatedState(ask)
    LaunchedEffect(near, *since) {
        if (!near) return@LaunchedEffect
        // What just came is laid out first.
        withFrameNanos {}
        if (near) now()
    }
}

/** Where a row of chips was left, for the next page's. */
class ChipsPlace(var index: Int = 0, var offset: Int = 0)

/** Chips that each open a page with the same chips again: that row starts where this one was. */
@Composable
fun <T> PageChips(all: List<T>, selected: T?, label: (T) -> String, place: ChipsPlace, onPick: (T) -> Unit) {
    val row = rememberLazyListState(place.index, place.offset)
    LaunchedEffect(selected) {
        val at = all.indexOf(selected)
        if (at < 0) return@LaunchedEffect
        withFrameNanos {}
        val info = row.layoutInfo
        val whole = info.visibleItemsInfo.any { it.index == at && it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset }
        if (!whole) row.animateScrollToItem(maxOf(0, at - 1))
    }
    LazyRow(Modifier.fillMaxWidth(), row, PaddingValues(horizontal = PAGE_MARGIN), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(all) {
            Chip(label(it), it == selected) {
                place.index = row.firstVisibleItemIndex
                place.offset = row.firstVisibleItemScrollOffset
                if (it != selected) onPick(it)
            }
        }
    }
}

// ---- Songs ------------------------------------------------------------------------

/** A playlist may be thousands of songs: put into words away from the screen's thread, in order. */
private val sending = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

/** What a list of songs is, for the queue it becomes (src/queue.rs's `Source`). */
data class Source(val title: String? = null, val playlistId: String? = null, val continuation: String? = null)

/** Plays [tracks] as the queue from [start], first turning shuffle on or off if told to. */
fun playFrom(tracks: List<Track>, start: Int, source: Source, shuffle: Boolean? = null) {
    if (tracks.isEmpty()) return
    sending.launch {
        if (shuffle != null) Core.send("SetShuffle", shuffle)
        Core.playTracks(tracks, start, source.title, source.playlistId, source.continuation)
    }
}

/** All of them in order, or a random song first, then the rest in random order. */
fun playList(tracks: List<Track>, shuffle: Boolean, source: Source) {
    if (tracks.isNotEmpty()) playFrom(tracks, if (shuffle) Random.nextInt(tracks.size) else 0, source, shuffle)
}

/** Each song's key in a list: itself, and which time it is there. */
@Composable
fun rememberKeys(tracks: List<Track>, list: String): List<String> = remember(tracks, list) {
    val seen = HashMap<String, Int>(tracks.size * 2)
    tracks.map { track ->
        val id = track.setVideoId ?: track.videoId
        val times = (seen[id] ?: 0) + 1
        seen[id] = times
        "$list/$id/$times"
    }
}

/** A list of songs that plays as a queue from whichever is chosen. [keys] from [rememberKeys]; [all] when [tracks] are only its first. */
fun LazyListScope.trackList(
    tracks: List<Track>, keys: List<String>, source: Source, place: Place = Place.List, showAlbum: Boolean = true, all: List<Track> = tracks,
) = items(tracks.size, { keys[it] }, { "track" }) { i ->
    TrackRow(tracks[i], Inset, place, number = i + 1, showAlbum = showAlbum) { playFrom(all, i, source) }
}

/** Looks for [track]'s stream from the moment a finger is down, so that the tap plays at once. */
fun Modifier.prewarms(track: Track?, online: Boolean) = if (track == null || track.isLocal || !online) this else pointerInput(track.videoId) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        Core.send("Prewarm", track)
    }
}

// ---- Headings ---------------------------------------------------------------------

@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier) = Text(text, modifier.semantics { heading() }, style = bold(30.0), color = look.text)

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) = Text(text, modifier.semantics { heading() }, style = bold(22.0), color = look.text)

/** A name on one line, as large up to [size] as fits there. */
@Composable
fun BigName(text: String, size: Double, modifier: Modifier = Modifier) = BasicText(
    text, modifier.semantics { heading() },
    style = bold(size).copy(color = Color.White, lineHeight = 1.25.em),
    overflow = TextOverflow.Ellipsis, maxLines = 1,
    autoSize = TextAutoSize.StepBased(26.sp, size.sp, 1.sp),
)

/** Artwork and, beside it, what it is: under it and in the middle on a phone. Both are told which. */
@Composable
fun Lead(width: Dp, modifier: Modifier = Modifier, picture: @Composable (beside: Boolean) -> Unit, words: @Composable ColumnScope.(beside: Boolean) -> Unit) {
    if (width >= BESIDE) Row(modifier.fillMaxWidth(), Arrangement.spacedBy(28.dp)) {
        picture(true)
        Column(Modifier.weight(1f)) { words(true) }
    } else Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        picture(false)
        Spacer(Modifier.height(16.dp))
        words(false)
    }
}

/** How large an album's cover is at its page's head. */
fun coverSize(width: Dp) = if (width > 760.dp) 232.dp else if (width >= BESIDE) 168.dp else min(232.dp, width)

/** A page's buttons, wrapping where they do not fit. */
@Composable
fun Buttons(modifier: Modifier = Modifier, start: Boolean = true, content: @Composable () -> Unit) = FlowRow(
    modifier, Arrangement.spacedBy(10.dp, if (start) Alignment.Start else Alignment.CenterHorizontally),
    Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
) { content() }

// ---- When there is no page ----------------------------------------------------------

/** Why a page did not load (pages.rs's `friendly`). */
fun trouble(error: String) = when {
    "error sending request" in error || "dns" in error || "connect" in error -> "Can't reach YouTube Music"
    "sign in" in error.lowercase() -> "Sign in to see this."
    else -> "Something went wrong: $error"
}

/** In place of a page that cannot load without the network. */
@Composable
fun OfflineNote() = Column(Inset.fillMaxWidth().padding(top = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Icon(painterResource(R.drawable.ic_wifi_off), null, Modifier.size(40.dp), tint = look.textDim)
    Text("You're offline", Modifier.padding(top = 12.dp), style = semibold(20.0), color = look.text)
    Pill("Downloads", Modifier.padding(top = 16.dp), R.drawable.ic_circle_check, primary = true) { Core.navigate(Route.Library(LibraryTab.Cached)) }
}

/** A line in the middle of an otherwise empty page. */
@Composable
fun Nothing(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.then(Inset).fillMaxWidth(), style = regular(14.0), color = look.textDim, textAlign = TextAlign.Center)

// ---- Shelves ------------------------------------------------------------------------

/** A shelf of a page, its rows the page's own, so that a long one costs nothing. [at] tells it from the others. */
fun LazyListScope.section(section: Section, at: String, width: Dp) {
    val items = section.items
    if (section.layout == Layout.Text) return item("$at/text") { LongText(section) }
    if (section.title.isNotEmpty()) item("$at/title", "title") { SectionTitle(section) }
    if (items.isEmpty()) return
    val moods = items.all { it.kind == Kind.Category }
    when (section.layout) {
        Layout.Card -> item("$at/top") { TopResult(items.first()) }
        Layout.Carousel -> if (moods) categoryGrid(items, at, width) else item("$at/carousel", "carousel") { Carousel(items, width) }
        Layout.Grid ->
            if (items.all { it.track != null }) item("$at/songs", "songs") { SongGrid(items, width) }
            else if (moods) categoryGrid(items, at, width)
            else cardGrid(items, at, width)
        else -> items(items.size, { "$at/$it" }, { if (items[it].track != null) "track" else "row" }) { ItemRow(items[it], Inset) }
    }
}

@Composable
private fun SectionTitle(section: Section) = Column(Inset.padding(bottom = 10.dp)) {
    val more = section.more
    val opens = more != null && (more.Browse != null || more.Search != null)
    section.strapline?.let { Text(it.uppercase(), style = medium(12.0), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        val open = { if (more != null) Core.send("Open", more) }
        Heading(section.title, Modifier.weight(1f).then(if (opens) Modifier.clickable(role = Role.Button, onClick = open) else Modifier))
        // A shelf of songs made for the person (Quick picks, Your daily
        // discover) plays them all, as YouTube Music's button there does;
        // any other opens its page.
        if (opens) Pill("More", onClick = open)
        more?.Watch?.let { to -> Pill("Play all", icon = R.drawable.ic_play_fill) { Core.playWatch(to.videoId, to.playlistId, to.params, section.title) } }
        more?.WatchPlaylist?.let { to -> Pill("Play all", icon = R.drawable.ic_play_fill) { Core.playWatch(null, to.playlistId, to.params, section.title) } }
    }
}

@Composable
private fun LongText(section: Section) = Column(Inset) {
    if (section.title.isNotEmpty()) Heading(section.title, Modifier.padding(bottom = 8.dp))
    val text = section.text ?: return@Column
    var open by rememberSaveable(text) { mutableStateOf(false) }
    Text(if (open || text.length < 600) text else "${text.take(560)}…", style = regular(14.5), color = look.textDim)
    if (text.length >= 600) Text(
        if (open) "Show less" else "Show more",
        Modifier.clickable(role = Role.Button) { open = !open }.padding(vertical = 8.dp), style = medium(14.0), color = look.text,
    )
}

/** What a search most likely meant, large. */
@Composable
private fun TopResult(item: Item) {
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    Row(
        Inset.padding(bottom = 8.dp).widthIn(max = 560.dp).fillMaxWidth().height(124.dp)
            .clip(RoundedCornerShape(10.dp)).background(look.surface)
            .combinedClickable(onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true }) { openItem(item) }
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Art(item.thumbnail, Modifier.size(92.dp), radius = 6.dp, round = item.kind.round, size = 92.dp)
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
            Text(item.title, style = bold(22.0), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.subtitle, style = regular(14.0), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if ((item.track != null || item.playPlaylist != null) && item.kind != Kind.Artist) {
                Pill("Play", Modifier.padding(top = 2.dp), R.drawable.ic_play_fill, primary = true) { playItem(item) }
            }
        }
    }
    if (menu) ItemMenu(item) { menu = false }
}

/** Cards in a row that scrolls sideways. On a phone they are small enough for the next to show that there is more. */
@Composable
private fun Carousel(items: List<Item>, width: Dp) {
    val card = if (width < 480.dp) 140.dp else {
        val columns = maxOf(2, ((width + CARD_GAP) / (CARD + CARD_GAP)).toInt())
        ((width + CARD_GAP) / columns - CARD_GAP).coerceIn(140.dp, 210.dp)
    }
    LazyRow(contentPadding = PaddingValues(horizontal = PAGE_MARGIN), horizontalArrangement = Arrangement.spacedBy(CARD_GAP)) {
        itemsIndexed(items, { i, _ -> i }, { _, _ -> "card" }) { _, item -> Card(item, card) }
    }
}

fun LazyListScope.cardGrid(items: List<Item>, at: String, width: Dp) {
    val columns = maxOf(2, ((width + CARD_GAP) / (CARD + CARD_GAP)).toInt())
    val card = (width + CARD_GAP) / columns - CARD_GAP
    items((items.size + columns - 1) / columns, { "$at/cards$it" }, { "cards" }) { row ->
        Row(Inset.padding(bottom = 12.dp), Arrangement.spacedBy(CARD_GAP)) {
            for (i in row * columns until minOf(items.size, (row + 1) * columns)) Card(items[i], card)
        }
    }
}

/** Quick picks: songs in columns of four, paged sideways. */
@Composable
private fun SongGrid(items: List<Item>, width: Dp) {
    val column = min(width / maxOf(1, (width / 380.dp).toInt()), 460.dp) - 12.dp
    val columns = remember(items) { items.chunked(4) }
    val state = rememberLazyListState()
    LazyRow(
        Modifier.padding(bottom = 8.dp).height(ROW_HEIGHT * minOf(4, items.size)), state, PaddingValues(horizontal = PAGE_MARGIN),
        horizontalArrangement = Arrangement.spacedBy(12.dp), flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start),
    ) {
        itemsIndexed(columns, { i, _ -> i }) { _, songs ->
            Column(Modifier.width(column)) { for (item in songs) item.track?.let { TrackRow(it) { openItem(item) } } }
        }
    }
}

/** Moods and genres: buttons, each with its colour. */
private fun LazyListScope.categoryGrid(items: List<Item>, at: String, width: Dp) {
    val columns = maxOf(2, ((width + 12.dp) / 212.dp).toInt())
    val button = (width + 12.dp) / columns - 12.dp
    items((items.size + columns - 1) / columns, { "$at/moods$it" }, { "moods" }) { row ->
        Row(Inset.padding(bottom = 12.dp), Arrangement.spacedBy(12.dp)) {
            for (i in row * columns until minOf(items.size, (row + 1) * columns)) Category(items[i], button)
        }
    }
}

@Composable
private fun Category(item: Item, width: Dp) = Row(
    Modifier.size(width, 48.dp).clip(RoundedCornerShape(6.dp)).background(look.surface).clickable(role = Role.Button) { openItem(item) },
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Box(Modifier.width(6.dp).fillMaxHeight().background(item.color?.let { Color(0xff000000 or (it and 0xffffff)) } ?: look.accent))
    Text(item.title, Modifier.weight(1f).padding(end = 12.dp), style = medium(14.5), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
