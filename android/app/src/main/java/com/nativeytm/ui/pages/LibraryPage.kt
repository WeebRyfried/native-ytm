package com.nativeytm.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.BrowseTarget
import com.nativeytm.core.Core
import com.nativeytm.core.Native
import com.nativeytm.core.DownloadsState
import com.nativeytm.core.Item
import com.nativeytm.core.Kind
import com.nativeytm.core.LibraryTab
import com.nativeytm.core.LocalAlbum
import com.nativeytm.core.LocalState
import com.nativeytm.core.Route
import com.nativeytm.core.Target
import com.nativeytm.core.Track
import com.nativeytm.core.strings
import com.nativeytm.ui.Chip
import com.nativeytm.ui.IconButton
import com.nativeytm.ui.Loading
import com.nativeytm.ui.LocalRows
import com.nativeytm.ui.Menu
import com.nativeytm.ui.OfflineMark
import com.nativeytm.ui.Pill
import com.nativeytm.ui.PlaylistRow
import com.nativeytm.ui.Spinner
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.megabytes
import com.nativeytm.ui.regular
import com.nativeytm.ui.semibold
import com.nativeytm.ui.songs
import com.nativeytm.ui.white
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val tabs = ChipsPlace()

@Composable
fun LibraryPage(tab: LibraryTab, key: String) {
    val account by Core.account.collectAsStateWithLifecycle()
    // Downloads and the songs on this phone are the person's whether signed
    // in or not.
    // What is reached for most first: the downloads before subscriptions and history.
    val all = if (account.signedIn) LibraryTab.entries.sortedBy { it in listOf(LibraryTab.Subscriptions, LibraryTab.History) }
    else listOf(LibraryTab.Cached, LibraryTab.Device)
    val lead: LazyListScope.() -> Unit = {
        item("library") { PageTitle("Library", Inset.padding(top = 8.dp, bottom = 12.dp)) }
        item("tabs") { PageChips(all, tab, { it.label }, tabs) { Core.navigate(Route.Library(it)) } }
        gap(20.dp)
    }
    when {
        tab == LibraryTab.Cached -> Cached(lead)
        tab == LibraryTab.Device -> Device(lead)
        !account.signedIn -> PageList {
            lead()
            item("sign in") {
                Box(Inset.padding(top = 4.dp)) { Pill("Sign in", icon = R.drawable.ic_log_in, primary = true) { Core.send("OpenSignIn") } }
            }
        }
        // The sidebar's part of the desktop: its button, and Liked music.
        tab == LibraryTab.Playlists -> BrowseList(Route.Library(tab), key, hide = { it.title == "New playlist" && it.kind != Kind.Playlist }) {
            lead()
            item("new") { Pill("New playlist", Inset, R.drawable.ic_plus) { Core.send("NewPlaylist", emptyList()) } }
            item("liked") { Box(Inset.padding(top = 10.dp, bottom = 16.dp)) { PlaylistRow("Liked music", "Auto playlist", null, here = false, liked = true) { Core.navigate(Route.Browse("VLLM")) } } }
        }
        else -> BrowseList(Route.Library(tab), key) { lead() }
    }
}

// ---- Cached ---------------------------------------------------------------------------

/**
 * The songs on this phone: the downloads, then the songs kept from recent
 * plays, every one playing without the network.
 */
@Composable
private fun Cached(lead: LazyListScope.() -> Unit) {
    val cached by Core.cached.collectAsStateWithLifecycle()
    val downloads by Core.downloads.collectAsStateWithLifecycle()
    val rows = LocalRows.current
    val savedKeys = rememberKeys(cached.saved, "saved")
    val keptKeys = rememberKeys(cached.kept, "kept")
    // Some are marked as downloaded, but the list has yet to come.
    val coming = cached.saved.isEmpty() && remember(rows.marks) { rows.marks.values.any { it == "saved" } }
    var menu by remember { mutableStateOf(false) }
    PageList {
        lead()
        if (downloads.active != null) item("downloading") { Progress(downloads) }
        else if (downloads.waiting > 0 && !rows.online) item("waiting") {
            Text("${songs(downloads.waiting)} wait for the connection to download.", Inset.padding(bottom = 16.dp), style = regular(14.0), color = look.textDim)
        }
        item("saved") {
            Titled("Downloaded", if (cached.saved.isEmpty()) null else "${songs(cached.saved.size)} · ${megabytes(cached.savedBytes)}", Inset.padding(bottom = 10.dp))
        }
        if (coming) item("coming") { Loading() }
        else if (cached.saved.isEmpty()) item("none") {
            Text("Nothing downloaded yet", Inset, style = regular(14.0), color = look.textDim)
        } else {
            val source = Source("Downloaded")
            item("play") {
                Buttons(Inset.padding(bottom = 8.dp)) {
                    Pill("Play", icon = R.drawable.ic_play_fill, primary = true) { playList(cached.saved, false, source) }
                    Pill("Shuffle", icon = R.drawable.ic_shuffle) { playList(cached.saved, true, source) }
                    IconButton(R.drawable.ic_ellipsis_vertical, "More") { menu = true }
                }
            }
            trackList(cached.saved, savedKeys, source)
        }
        // The songs kept from plays.
        if (cached.kept.isNotEmpty()) {
            item("kept") {
                Box(Inset.padding(top = 32.dp, bottom = 10.dp)) { Heading("Played lately") }
            }
            trackList(cached.kept, keptKeys, Source("Played lately"))
        }
    }
    if (menu) Menu({ menu = false }) { Entry(R.drawable.ic_trash_2, "Remove every download") { Core.send("ClearDownloads") } }
}

/** What is downloading, how far it is, and how many are to come. */
@Composable
private fun Progress(downloads: DownloadsState) {
    val now = downloads.active ?: return
    Row(
        Inset.padding(bottom = 20.dp).widthIn(max = 640.dp).fillMaxWidth().heightIn(min = 64.dp)
            .background(look.surface, RoundedCornerShape(10.dp)).padding(horizontal = 16.dp, vertical = 10.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        OfflineMark(now.progress.toString())
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            val rest = if (downloads.waiting > 0) " · ${downloads.waiting} more to go" else ""
            Text("Downloading “${now.track.title}”$rest", style = medium(14.0), color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${(now.progress * 100).roundToInt()}%", style = regular(12.5), color = look.textDim)
        }
        Pill("Stop") { Core.send("CancelDownloads") }
    }
}

/** A heading with its numbers beside it, or under it where they do not fit. */
@Composable
private fun Titled(title: String, line: String?, modifier: Modifier = Modifier, busy: Boolean = false) = FlowRow(
    modifier, Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically,
) {
    Heading(title)
    if (line != null) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(line, Modifier.weight(1f, fill = false), style = regular(14.0), color = look.textDim)
        if (busy) Spinner(size = 14.dp)
    }
}

// ---- On this phone ----------------------------------------------------------------------

/**
 * The songs in the person's own folders: all of them, to play, shuffle or
 * filter; or, before any folder is added, how to add one.
 */
@Composable
private fun Device(lead: LazyListScope.() -> Unit) {
    val local by Core.local.collectAsStateWithLifecycle()
    val settings by Core.settings.collectAsStateWithLifecycle()
    if (settings.strings("local_folders").isEmpty()) return PageList {
        lead()
        item("welcome") { DeviceWelcome() }
    }
    var filter by rememberSaveable { mutableStateOf("") }
    var view by rememberSaveable { mutableIntStateOf(0) }
    val wanted = filter.trim()
    val all = local.songs
    val words = remember(all) { lazy { all.map(::Words) } }
    val shown by produceState(all, all, wanted) {
        value = if (wanted.isEmpty()) all else withContext(Dispatchers.Default) { find(words.value, wanted) }
    }
    val cards by produceState(view to emptyList<Item>(), view, local, wanted) {
        value = view to withContext(Dispatchers.Default) { if (view == 1) albumCards(local.albums, wanted) else if (view == 2) artistCards(local, wanted) else emptyList() }
    }
    val keys = rememberKeys(shown, "song")
    val source = Source("On this phone")
    PageList { width ->
        lead()
        item("title") { Titled("Your music", counted(local), Inset.padding(bottom = 12.dp), busy = local.scanning != null) }
        item("play") {
            Buttons(Inset.padding(bottom = 12.dp)) {
                if (all.isNotEmpty()) {
                    Pill("Play", icon = R.drawable.ic_play_fill, primary = true) { playList(shown, false, source) }
                    Pill("Shuffle", icon = R.drawable.ic_shuffle) { playList(shown, true, source) }
                }
                Pill("Add a folder", icon = R.drawable.ic_folder_plus) { Core.send("AddLocalFolder") }
                IconButton(R.drawable.ic_refresh_cw, "Look through the folders again", size = 18.dp, tint = look.textDim) { Core.send("RescanLocal") }
            }
        }
        if (all.isEmpty()) {
            if (!local.scanned || local.scanning != null) item("looking") { Loading() }
            else item("none") {
                Text("No music in these folders", Inset.padding(top = 20.dp), style = regular(14.0), color = look.textDim)
            }
            return@PageList
        }
        item("filter") { FilterField(filter, Inset.padding(bottom = 12.dp)) { filter = it } }
        // Songs, albums or artists: the songs one list, the rest cards.
        item("views") {
            Row(Inset.padding(bottom = 16.dp), Arrangement.spacedBy(8.dp)) {
                for ((n, label) in listOf("Songs", "Albums", "Artists").withIndex()) Chip(label, view == n) { view = n }
            }
        }
        if (view == 0) {
            if (shown.isEmpty()) item("nothing") { NothingMatches(wanted) } else trackList(shown, keys, source)
        } else if (cards.first == view) {
            if (cards.second.isEmpty()) item("nothing") { NothingMatches(wanted) } else cardGrid(cards.second, "view$view", width)
        }
    }
}

private fun counted(local: LocalState): String {
    val albums = if (local.albums.size == 1) "1 album" else "${local.albums.size} albums"
    return when {
        local.scanning != null && local.songs.isEmpty() -> "Looking through your folders… ${local.scanning} files so far"
        local.scanning != null -> "${songs(local.songs.size)} · $albums · looking for changes"
        else -> "${songs(local.songs.size)} · $albums"
    }
}

@Composable
private fun NothingMatches(filter: String) = Text("Nothing matches “$filter”", Inset.padding(top = 12.dp), style = regular(14.0), color = look.textDim)

@Composable
private fun FilterField(text: String, modifier: Modifier, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    val hint = "Filter"
    BasicTextField(
        text, onChange, modifier.widthIn(max = 420.dp).fillMaxWidth().height(40.dp).semantics { contentDescription = hint },
        textStyle = regular(14.0).copy(color = look.text), singleLine = true, cursorBrush = SolidColor(look.accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions { focus.clearFocus() },
    ) { field ->
        Row(Modifier.background(white(16), RoundedCornerShape(8.dp)).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (text.isEmpty()) Text(hint, style = regular(14.0), color = look.textFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                field()
            }
            if (text.isNotEmpty()) IconButton(R.drawable.ic_x, "Clear", Modifier.size(40.dp), size = 18.dp, tint = look.textDim) { onChange("") }
        }
    }
}

/** Before any folder: what the page is for, and the way to begin. */
@Composable
private fun DeviceWelcome() = Column(Inset.fillMaxWidth().padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Box(Modifier.size(72.dp).background(white(14), CircleShape), Alignment.Center) {
        Icon(painterResource(R.drawable.ic_folder), null, Modifier.size(32.dp), tint = look.text)
    }
    Spacer(Modifier.height(18.dp))
    Text("Music on this phone", style = semibold(20.0), color = look.text, textAlign = TextAlign.Center)
    Spacer(Modifier.height(18.dp))
    Pill("Add a folder", icon = R.drawable.ic_folder_plus, primary = true) { Core.send("AddLocalFolder") }
}

// ---- Finding among them (core/src/local.rs) ------------------------------------------------

/** Words as searches compare them, Japanese as it sounds: "torikago" finds トリカゴ. */
internal fun loose(text: String): String = Native.loose(text)

/** A song's words for the filter. */
private class Words(val track: Track) {
    val title = track.title.lowercase()
    val artists = track.artists.joinToString(", ") { it.name }.lowercase()
    val text = "$title\n$artists\n${track.album?.name.orEmpty().lowercase()}"
    val looseTitle = loose(title)
    val looseArtists = loose(artists)
    val loose = text.lines().joinToString("\n") { loose(it) }
}

/** The songs with every word of [filter], titles first, then artists, then albums. */
private fun find(all: List<Words>, filter: String): List<Track> {
    val wanted = filter.lowercase()
    val each = wanted.split(Regex("\\s+"))
    val run = loose(wanted)
    return all.filter { w -> each.all { it in w.text } || run.length >= 2 && run in w.loose }.sortedBy {
        when {
            it.title.startsWith(wanted) -> 0
            wanted in it.title || run in it.looseTitle -> 1
            wanted in it.artists || run in it.looseArtists -> 2
            else -> 3
        }
    }.map { it.track }
}

private fun matches(text: String, filter: String) = filter.isEmpty() || text.contains(filter, ignoreCase = true) || loose(filter).let { it.isNotEmpty() && it in loose(text) }

/** A card that leads to an album of the music on this phone. */
internal fun albumCard(album: LocalAlbum, line: String) =
    Item(Kind.Album, album.title, line, album.art, Target(Browse = BrowseTarget("localalbum:${album.key}")))

private fun albumCards(albums: List<LocalAlbum>, filter: String) = albums.filter { matches(it.title, filter) || matches(it.artist, filter) }
    .map { albumCard(it, listOfNotNull(it.artist, it.year?.toString()).joinToString(" • ")) }

/** Each artist once, with how many songs and an album's cover. */
private fun artistCards(local: LocalState, filter: String): List<Item> {
    class Found(val name: String, var songs: Int = 0, var art: String? = null)
    val found = LinkedHashMap<String, Found>()
    for (song in local.songs) for (artist in song.artists) found.getOrPut(artist.name.lowercase()) { Found(artist.name) }.let {
        it.songs += 1
        if (it.art == null) it.art = song.thumbnail
    }
    return found.entries.sortedBy { it.key }.map { it.value }.filter { matches(it.name, filter) }
        .map { Item(Kind.Artist, it.name, songs(it.songs), it.art, Target(Browse = BrowseTarget("artist:${it.name}"))) }
}
