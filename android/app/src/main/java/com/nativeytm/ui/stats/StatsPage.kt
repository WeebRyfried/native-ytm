package com.nativeytm.ui.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.BrowseTarget
import com.nativeytm.core.Core
import com.nativeytm.core.Item
import com.nativeytm.core.Kind
import com.nativeytm.core.LocalState
import com.nativeytm.core.Period
import com.nativeytm.core.Ranked
import com.nativeytm.core.Route
import com.nativeytm.core.SearchTarget
import com.nativeytm.core.StatsSource
import com.nativeytm.core.StatsState
import com.nativeytm.core.Summary
import com.nativeytm.core.Target
import com.nativeytm.ui.Art
import com.nativeytm.ui.Card
import com.nativeytm.ui.Chip
import com.nativeytm.ui.Chips
import com.nativeytm.ui.Loading
import com.nativeytm.ui.PAGE_MARGIN
import com.nativeytm.ui.Pill
import com.nativeytm.ui.white
import com.nativeytm.ui.Menu
import com.nativeytm.ui.bold
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.regular
import com.nativeytm.ui.semibold
import com.nativeytm.ui.thousands
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Listening stats (src/ui/stats.rs): what the person listened to most over
 * a stretch of time, from Last.fm or from the plays the app has kept.
 * Totals first, then how the plays fell over the days, then the top
 * artists, songs and albums. The engine asks for them as the page opens.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsPage() {
    val stats by Core.stats.collectAsStateWithLifecycle()
    val local by Core.local.collectAsStateWithLifecycle()
    var refreshing by remember { mutableStateOf(false) }
    // Last.fm's stay up while they are asked for again: the turning arc is only a word back.
    LaunchedEffect(refreshing) {
        delay(1000)
        refreshing = false
    }
    PullToRefreshBox(refreshing, { refreshing = true; Core.send("RefreshStats") }, Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = maxWidth - PAGE_MARGIN * 2
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 80.dp)) {
                line {
                    Row(Modifier.padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Your stats", Modifier.weight(1f).semantics { heading() }, style = bold(30.0), color = look.text)
                        if (width < 680.dp) Stretch(stats)
                    }
                }
                item { Choices(stats, width) }
                body(stats, local, width)
            }
        }
    }
}

/** Something across the page, within its margins. */
private fun LazyListScope.line(content: @Composable () -> Unit) =
    item { Box(Modifier.fillMaxWidth().padding(horizontal = PAGE_MARGIN)) { content() } }

private fun show(source: StatsSource, period: Period) = Core.send("ShowStats", "source" to source, "period" to period)

/** Where the stats come from, once Last.fm is connected; and on a wide screen, the stretch they cover. */
@Composable
private fun Choices(stats: StatsState, width: Dp) {
    val sources = stats.connected || stats.source == StatsSource.LastFm
    val wide = width >= 680.dp
    if (!sources && !wide) return Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth().padding(start = PAGE_MARGIN, end = PAGE_MARGIN, bottom = 24.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (sources) for ((source, label) in listOf(StatsSource.LastFm to "Last.fm", StatsSource.App to "This app")) {
            Chip(label, stats.source == source) { if (stats.source != source) show(source, stats.period) }
        }
        if (wide) {
            if (sources) Box(Modifier.width(14.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(1.dp, 20.dp).background(look.divider)) }
            for (period in Period.entries) Chip(period.label, period == stats.period) { if (period != stats.period) show(stats.source, period) }
        }
    }
}

/** The stretch the stats cover, as a menu: a phone's title has room for it beside. */
@Composable
private fun Stretch(stats: StatsState) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.height(34.dp).clip(RoundedCornerShape(8.dp)).background(white(20)).clickable(role = Role.DropdownList) { menu = true }
            .padding(start = 12.dp, end = 8.dp),
        Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
    ) {
        Text(stats.period.label, style = medium(14.0), color = look.text)
        Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(16.dp), tint = look.textDim)
    }
    if (menu) Menu({ menu = false }) {
        for (period in Period.entries) Choice(period.label, period == stats.period) { if (period != stats.period) show(stats.source, period) }
    }
}

private fun LazyListScope.body(stats: StatsState, local: LocalState, width: Dp) {
    val summary = stats.summary
    when {
        stats.state == "failed" -> line { Trouble(stats) }
        stats.state != "ready" || summary == null -> item { Loading() }
        else -> {
            // Last.fm's stats as they were kept: said to be from then.
            stats.stale?.takeIf { stats.source == StatsSource.LastFm }?.let { stale -> line { StaleNote(stale.at, stale.trouble) } }
            if (summary.plays == 0L || summary.topArtists.isEmpty() && summary.topSongs.isEmpty()) line { Nothing(stats, summary) }
            else filled(stats.source, summary, local, width)
        }
    }
}

@Composable
private fun StaleNote(at: Long, trouble: String?) = Column(Modifier.padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    val then = ago(at, System.currentTimeMillis() / 1000)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(painterResource(R.drawable.ic_lastfm), null, Modifier.size(16.dp), tint = look.textDim)
        Text(
            if (trouble != null) "Last.fm can't give these out right now, so they're as they were $then." else "As they were $then; asking Last.fm for the latest…",
            style = regular(14.0), color = look.textDim,
        )
    }
    if (trouble != null) Pill("Try again") { Core.send("RefreshStats") }
}

@Composable
private fun Trouble(stats: StatsState) = Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(painterResource(R.drawable.ic_lastfm), null, Modifier.size(18.dp), tint = look.textDim)
        Text(stats.error.orEmpty(), style = regular(14.0), color = look.textDim)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!stats.connected) Pill("Open Settings", icon = R.drawable.ic_settings) { Core.navigate(Route.Settings) }
        else Pill("Try again") { Core.send("RefreshStats") }
        Pill("See this app's instead") { show(StatsSource.App, stats.period) }
    }
}

@Composable
private fun Nothing(stats: StatsState, summary: Summary) = Text(
    when {
        stats.period == Period.All || stats.source == StatsSource.App && summary.since == null -> "No plays yet"
        else -> "No plays in the last ${stats.period.label.lowercase()}"
    },
    Modifier.padding(top = 12.dp), style = regular(14.0), color = look.textDim,
)

private fun LazyListScope.filled(source: StatsSource, summary: Summary, local: LocalState, width: Dp) {
    line { Totals(source, summary, width) }
    if (summary.bins.any { it > 0 }) line { Activity(summary) }

    // The top artists and songs, side by side when there is room.
    val (artists, songs) = summary.topArtists to summary.topSongs
    val (mostArtist, mostSong) = most(artists) to most(songs)
    val openArtist = { ranked: Ranked -> Core.navigate(Route.Artist(ranked.name)) }
    val playSong = { ranked: Ranked -> play(ranked, local) }
    if (width > 880.dp) {
        line {
            Row(Modifier.padding(top = 30.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Title("Top artists", Modifier.weight(1f))
                Title("Top songs", Modifier.weight(1f))
            }
        }
        items(maxOf(artists.size, songs.size)) { i ->
            Row(Modifier.padding(horizontal = PAGE_MARGIN), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Box(Modifier.weight(1f)) { artists.getOrNull(i)?.let { RankedRow(i + 1, it, mostArtist, true, openArtist) } }
                Box(Modifier.weight(1f)) { songs.getOrNull(i)?.let { RankedRow(i + 1, it, mostSong, false, playSong) } }
            }
        }
    } else {
        line { Title("Top artists", Modifier.padding(top = 30.dp)) }
        items(artists.size) { i -> Box(Modifier.padding(horizontal = PAGE_MARGIN)) { RankedRow(i + 1, artists[i], mostArtist, true, openArtist) } }
        line { Title("Top songs", Modifier.padding(top = 26.dp)) }
        items(songs.size) { i -> Box(Modifier.padding(horizontal = PAGE_MARGIN)) { RankedRow(i + 1, songs[i], mostSong, false, playSong) } }
    }

    // The top albums, as covers.
    if (summary.topAlbums.isNotEmpty()) {
        line { Title("Top albums", Modifier.padding(top = 30.dp)) }
        val gap = 18.dp
        val columns = maxOf(((width + gap) / (176.dp + gap)).toInt(), 2)
        val card = (width + gap) / columns - gap
        items(summary.topAlbums.map { albumCard(it, local) }.chunked(columns)) { row ->
            Row(Modifier.padding(start = PAGE_MARGIN, end = PAGE_MARGIN, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(gap)) {
                for (album in row) Card(album, card)
            }
        }
    }

    summary.since?.let { since ->
        line {
            val what = if (source == StatsSource.LastFm) "Scrobbling" else "Counting plays"
            Text("$what since ${monthYear(since)}", Modifier.padding(top = 24.dp), style = regular(12.5), color = look.textFaint)
        }
    }
}

@Composable
private fun Title(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(bottom = 10.dp).semantics { heading() }, style = bold(22.0), color = look.text)

private fun most(list: List<Ranked>) = maxOf(list.maxOfOrNull { it.plays } ?: 1, 1)

private fun plays(n: Long) = if (n == 1L) "1 play" else "${thousands(n)} plays"

/**
 * The song the app heard plays again (from this phone when it is one of its
 * own); a Last.fm one is found on YouTube Music.
 */
private fun play(song: Ranked, local: LocalState) {
    val track = song.track
    val own = track?.videoId?.startsWith("local:") == true
    val found = if (own && !track.isLocal) local.songs.firstOrNull { it.videoId == track.videoId } else track
    if (found != null) Core.send("PlayTrack", found)
    else Core.send("PlaySong", "query" to "${song.by.orEmpty()} ${song.name}".trim(), "artist" to song.by)
}

/** One of this phone's opens its page there; any other is looked up. */
private fun albumCard(album: Ranked, local: LocalState): Item {
    val by = album.by.orEmpty()
    val own = local.albums.firstOrNull { it.title.equals(album.name, true) && (by.isEmpty() || it.artist.equals(by, true)) }
    return Item(
        kind = Kind.Album,
        title = album.name,
        subtitle = if (by.isEmpty()) plays(album.plays) else "$by • ${plays(album.plays)}",
        thumbnail = album.art ?: own?.art,
        target = if (own != null) Target(Browse = BrowseTarget("localalbum:${own.key}")) else Target(Search = SearchTarget("$by ${album.name}".trim())),
    )
}

// ---- The totals --------------------------------------------------------------------

/** The totals, as tiles: in a line where they fit, else two and two. */
@Composable
private fun Totals(source: StatsSource, summary: Summary, width: Dp) {
    val tiles = listOfNotNull(
        summary.plays?.let { thousands(it) to if (source == StatsSource.LastFm) "scrobbles" else "plays" },
        summary.seconds?.let { listeningTime(it) to "listened" },
        summary.artists?.let { thousands(it) to if (it == 1L) "artist" else "artists" },
        summary.songs?.let { thousands(it) to if (it == 1L) "song" else "songs" },
    )
    if (tiles.isEmpty()) return
    val gap = 12.dp
    val fits = ((width + gap) / (140.dp + gap)).toInt()
    val columns = if (tiles.size <= fits) tiles.size else 2
    val tile = ((width - gap * (columns - 1)) / columns).coerceAtMost(260.dp)
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        for (line in tiles.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            for ((value, label) in line) Column(
                Modifier.width(tile).height(84.dp).background(look.surface, RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(value, style = bold(if (value.length > 9) 20.0 else 26.0), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(label, style = regular(13.5), color = look.textDim, maxLines = 1)
            }
        }
    }
}

// ---- How the plays fell ------------------------------------------------------------

/** When a bar was, [back] from the newest. */
private fun whenOf(bin: String, back: Int) = when (bin) {
    "Days" -> when (back) { 0 -> "Today"; 1 -> "Yesterday"; else -> "$back days ago" }
    "Weeks" -> when (back) { 0 -> "This week"; 1 -> "1 week ago"; else -> "$back weeks ago" }
    else -> when (back) { 0 -> "This month"; 1 -> "1 month ago"; else -> "$back months ago" }
}

/** The plays over the stretch as bars, oldest first; a finger on one, or along them, says how many. */
@Composable
private fun Activity(summary: Summary) = Column(Modifier.padding(top = 26.dp).widthIn(max = 900.dp).fillMaxWidth()) {
    val bins = summary.bins
    var pointed by remember(bins) { mutableStateOf<Int?>(null) }
    val title = when (summary.bin) { "Days" -> "Each day"; "Weeks" -> "Each week"; else -> "Each month" }
    Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = semibold(15.0), color = look.textDim)
        pointed?.let { Text("${whenOf(summary.bin, bins.size - 1 - it)}: ${plays(bins[it].toLong())}", style = medium(13.0), color = look.text) }
    }
    val colours = look
    val most = maxOf(bins.max(), 1).toFloat()
    val unit = summary.bin.lowercase()
    Canvas(
        Modifier.fillMaxWidth().height(96.dp)
            .semantics { contentDescription = "$title, at most ${plays(most.toLong())}" }
            .pointerInput(bins) {
                fun at(x: Float) = (x / size.width * bins.size).toInt().coerceIn(bins.indices)
                detectTapGestures { tap -> pointed = at(tap.x).takeIf { it != pointed } }
            }
            .pointerInput(bins) {
                fun at(x: Float) = (x / size.width * bins.size).toInt().coerceIn(bins.indices)
                detectHorizontalDragGestures(onDragStart = { pointed = at(it.x) }) { change, _ ->
                    change.consume()
                    pointed = at(change.position.x)
                }
            },
    ) {
        val slot = size.width / bins.size
        val bar = (slot * 0.68f).coerceIn(3.dp.toPx(), 28.dp.toPx()).coerceAtMost(slot)
        bins.forEachIndexed { i, n ->
            val h = if (n == 0) 2.dp.toPx() else maxOf(n / most * size.height, 4.dp.toPx())
            val colour = when {
                n == 0 -> colours.surfaceActive
                i == pointed -> colours.accentText
                else -> colours.accent.copy(alpha = 0.8f)
            }
            drawRoundRect(colour, Offset(slot * i + (slot - bar) / 2, size.height - h), Size(bar, h), CornerRadius(minOf(3.dp.toPx(), bar / 2)))
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), Arrangement.SpaceBetween) {
        Text("${bins.size} $unit ago", style = regular(11.5), color = look.textFaint)
        Text("now", style = regular(11.5), color = look.textFaint)
    }
}

// ---- A top list --------------------------------------------------------------------

/** One of a top list: its rank, picture, name and plays, over a faint bar of its plays against the first's. */
@Composable
private fun RankedRow(rank: Int, ranked: Ranked, most: Long, round: Boolean, onClick: (Ranked) -> Unit) {
    val bar = look.accent.copy(alpha = 0.09f)
    val share = ranked.plays.toFloat() / most
    Row(
        Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(8.dp)).drawBehind { shareBar(bar, share) }
            .clickable(role = Role.Button) { onClick(ranked) }.padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$rank", Modifier.width(36.dp), style = semibold(14.0), color = look.textDim, textAlign = TextAlign.Center)
        if (ranked.art != null || round) Art(ranked.art, Modifier.padding(start = 2.dp, end = 12.dp).size(40.dp), round = round, size = 40.dp)
        Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(ranked.name, style = medium(14.5), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ranked.by?.let { Text(it, style = regular(12.5), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Text(plays(ranked.plays), style = regular(13.0), color = look.textDim, maxLines = 1)
    }
}

private fun DrawScope.shareBar(colour: Color, share: Float) =
    drawRoundRect(colour, size = size.copy(width = size.width * share), cornerRadius = CornerRadius(8.dp.toPx()))

// ---- Words -------------------------------------------------------------------------

/** "3 h 20 min", or "45 min". */
internal fun listeningTime(seconds: Long): String {
    val minutes = (seconds + 30) / 60
    return when {
        minutes >= 24 * 60 * 2 -> "${thousands(minutes / (24 * 60))} days"
        minutes >= 60 -> "${minutes / 60} h ${minutes % 60} min"
        else -> "$minutes min"
    }
}

private val MONTH_YEAR = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH).withZone(ZoneOffset.UTC)

/** "October 2026", from Unix seconds. */
internal fun monthYear(unix: Long): String = MONTH_YEAR.format(Instant.ofEpochSecond(unix))

/** "3 hours ago", as core/src/stats.rs says it. */
internal fun ago(at: Long, now: Long): String {
    val secs = maxOf(now - at, 0)
    val (n, unit) = when {
        secs < 60 -> return "just now"
        secs < 3600 -> secs / 60 to "minute"
        secs < 86_400 -> secs / 3600 to "hour"
        else -> secs / 86_400 to "day"
    }
    return "$n $unit${if (n == 1L) "" else "s"} ago"
}
