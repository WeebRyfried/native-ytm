package com.nativeytm.ui.pages

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.ArtistStats
import com.nativeytm.core.Core
import com.nativeytm.core.Header
import com.nativeytm.core.Item
import com.nativeytm.core.Layout
import com.nativeytm.core.Page
import com.nativeytm.core.PageState
import com.nativeytm.core.Route
import com.nativeytm.core.Track
import com.nativeytm.ui.Art
import com.nativeytm.ui.Chips
import com.nativeytm.ui.Failed
import com.nativeytm.ui.IconButton
import com.nativeytm.ui.Links
import com.nativeytm.ui.Loading
import com.nativeytm.ui.LocalRows
import com.nativeytm.ui.Menu
import com.nativeytm.ui.MenuHeader
import com.nativeytm.ui.PAGE_MARGIN
import com.nativeytm.ui.Pill
import com.nativeytm.ui.Place
import com.nativeytm.ui.ReadMore
import com.nativeytm.ui.black
import com.nativeytm.ui.bold
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.regular
import com.nativeytm.ui.thousands
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** Home, Explore, an album, a playlist, an artist, a mood: whatever [com.nativeytm.core.Core.page] holds for [key]. */
@Composable
fun BrowsePage(route: Route, key: String) = BrowseList(route, key) { page ->
    if (route == Route.Home) {
        gap(4.dp)
        if (page != null && page.chips.isNotEmpty()) item("chips") {
            Chips(page.chips, page.chips.firstOrNull { it.selected }, { it.title }, Modifier.padding(bottom = 20.dp)) { Core.send("Open", it.target) }
        }
    } else if (route == Route.Explore && page != null) item("title") { PageTitle("Explore", Inset.padding(top = 8.dp, bottom = 16.dp)) }
}

/**
 * The page for [key] as last heard of: while one page fades into the next,
 * [Core.page] is already about the next.
 */
@Composable
private fun pageOf(key: String): PageState? {
    val now by Core.page.collectAsStateWithLifecycle()
    val held = remember(key) { arrayOfNulls<PageState>(1) }
    if (now.key == key) held[0] = now
    return held[0]
}

/** A page of YouTube Music's, under [lead]. [hide] leaves items out of its shelves. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseList(route: Route, key: String, hide: ((Item) -> Boolean)? = null, lead: LazyListScope.(Page?) -> Unit) {
    val state = pageOf(key)
    val page = state?.page
    val waiting = state?.state == "loading"
    LaunchedEffect(key, waiting) {
        if (!waiting) return@LaunchedEffect
        // Still nothing: perhaps it was never asked for.
        delay(5000)
        if (Core.page.value.let { it.key == key && it.state == "loading" }) Core.send("Refresh")
    }
    val list = rememberLazyListState()
    if (state != null && page != null) {
        val songs = page.tracksContinuation
        val more = page.continuation ?: page.sections.lastOrNull()?.continuation
        NearEnd(list, songs, more, state.loadingTracks, state.loadingMore) {
            if (Core.page.value.key != key) return@NearEnd
            if (songs != null && !state.loadingTracks) Core.send("LoadMoreTracks", key)
            else if (more != null && !state.loadingMore) Core.send("LoadMore", key)
        }
    }
    val id = (route as? Route.Browse)?.browseId.orEmpty()
    val header = page?.header
    val artist = header != null && (header.banner || id.startsWith("UC") && header.channelId != null)
    val keys = rememberKeys(page?.tracks.orEmpty(), "songs")
    // Pulled down, the page is asked for afresh (the desktop's F5).
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(pulled) {
        if (pulled) delay(600)
        pulled = false
    }
    PullToRefreshBox(pulled, { pulled = true; Core.send("Refresh") }, Modifier.fillMaxSize()) {
        PageList(list, if (artist) 0.dp else 8.dp) { width ->
            lead(page)
            when {
                state != null && page != null -> browse(page, state, id, keys, artist, width, hide)
                state?.state != "failed" -> item("loading") { Loading() }
                !state.online -> item("offline") { OfflineNote() }
                else -> item("failed") { Failed(trouble(state.error.orEmpty())) { Core.send("Refresh") } }
            }
        }
    }
}

private fun LazyListScope.browse(page: Page, state: PageState, id: String, keys: List<String>, artist: Boolean, width: Dp, hide: ((Item) -> Boolean)?) {
    val header = page.header
    // An artist's description, up top rather than at the foot.
    val about = if (artist) page.sections.indexOfFirst { it.layout == Layout.Text && it.text != null } else -1
    if (header != null && artist) {
        item("header") { ArtistHeader(header, state.artistStats, width) }
        page.sections.getOrNull(about)?.text?.let { text ->
            item("about") { ReadMore(text, Inset.padding(bottom = 28.dp).widthIn(max = 760.dp).fillMaxWidth()) }
        }
    } else if (header != null) item("header") { CollectionHeader(header, page, id, width) }
    else if (page.tracks.isNotEmpty()) gap(8.dp)
    if (page.tracks.isNotEmpty()) {
        val place = if (id.startsWith("MPRE")) Place.Album else if (header?.editable == true) Place.OwnPlaylist(id.removePrefix("VL")) else Place.List
        gap(8.dp)
        trackList(page.tracks, keys, Source(header?.title, header?.playlistId, page.tracksContinuation), place, showAlbum = place != Place.Album)
        gap(24.dp)
    }
    if (page.sections.isEmpty() && page.tracks.isEmpty() && header == null) item("nothing") { Nothing("Nothing here yet", Modifier.padding(top = 40.dp)) }
    page.sections.forEachIndexed { i, section ->
        if (i == about) return@forEachIndexed
        section(if (hide == null) section else section.copy(items = section.items.filterNot(hide)), "section$i", width)
        gap(28.dp)
    }
    if (state.loadingMore || state.loadingTracks) item("more") { Loading() }
}

// ---- Albums and playlists -----------------------------------------------------------

@Composable
private fun CollectionHeader(header: Header, page: Page, id: String, width: Dp) {
    val rows = LocalRows.current
    val tracks = page.tracks
    val playlist = header.playlistId
    val more = page.tracksContinuation != null
    val art = coverSize(width)
    var menu by remember { mutableStateOf(false) }
    Lead(width, Inset.padding(top = 16.dp, bottom = 20.dp), { Art(header.thumbnail, Modifier.size(art), radius = 8.dp, size = art) }) { beside ->
        val align = if (beside) TextAlign.Start else TextAlign.Center
        if (beside) Spacer(Modifier.height(8.dp))
        Text(header.title, Modifier.padding(bottom = 6.dp), style = bold(32.0), color = look.text, textAlign = align)
        header.author?.let { Links(listOf(it), medium(15.0), look.text, Modifier.padding(bottom = 4.dp)) }
        header.subtitle?.let { Text(it, Modifier.padding(bottom = 4.dp), style = regular(14.0), color = look.textDim, textAlign = align) }
        header.secondSubtitle?.let { Text(it, style = regular(14.0), color = look.textDim, textAlign = align) }
        header.description?.let { ReadMore(it, Modifier.padding(top = 8.dp), regular(14.0).copy(textAlign = align)) }
        Buttons(Modifier.padding(top = 16.dp), beside) {
            val source = Source(header.title, playlist, page.tracksContinuation)
            Pill("Play", Modifier.prewarms(tracks.firstOrNull(), rows.online), R.drawable.ic_play_fill, primary = true) { playAll(tracks, playlist, more, false, source) }
            Pill("Shuffle", icon = R.drawable.ic_shuffle) { playAll(tracks, playlist, more, true, source) }
            // Beside the cover there is room for words; under it, on a
            // phone, Save and Download are icons, so the buttons are one line.
            val saved = header.saved
            if (saved != null && playlist != null && !header.editable) {
                val save = { Core.sendAll("SavePlaylist", if (id.startsWith("MPRE")) playlist else id.removePrefix("VL"), !saved) }
                val icon = if (saved) R.drawable.ic_bookmark_fill else R.drawable.ic_bookmark
                if (beside) Pill(if (saved) "Saved" else "Save", icon = icon, onClick = save)
                else IconButton(icon, if (saved) "Saved to your library" else "Save to your library", size = 22.dp, onClick = save)
            }
            DownloadPill(tracks, playlist, more, header.title, words = beside)
            IconButton(R.drawable.ic_ellipsis_vertical, "More") { menu = true }
        }
    }
    if (menu) CollectionMenu(header, tracks, id) { menu = false }
}

@Composable
private fun CollectionMenu(header: Header, tracks: List<Track>, id: String, onClose: () -> Unit) {
    val rows = LocalRows.current
    val playlist = header.playlistId
    Menu(onClose, header = { MenuHeader(header.title, header.subtitle.orEmpty(), header.thumbnail) }) {
        if (tracks.isNotEmpty()) {
            Entry(R.drawable.ic_list_start, "Play next") { Core.send("PlayNext", tracks) }
            Entry(R.drawable.ic_list_plus, "Add to queue") { Core.send("AddToQueue", tracks) }
            if (rows.signedIn) Entry(R.drawable.ic_plus, "Save to playlist") { Core.send("PickPlaylist", tracks) }
        }
        val radio = header.radio
        if (radio != null) Entry(R.drawable.ic_radio, "Start radio") { Core.send("Open", radio) }
        else if (playlist != null) Entry(R.drawable.ic_radio, "Start radio") { Core.playWatch(null, "RDAMPL$playlist", "wAEB", "${header.title} radio") }
        val own = id.removePrefix("VL")
        // The account's own playlist: renamed, or deleted.
        if (header.editable && id.startsWith("VL") && own != "LM" && own != "SE") {
            Divider()
            Entry(R.drawable.ic_pencil, "Rename") { Core.send("OpenRenamePlaylist", "playlist_id" to own, "title" to header.title) }
            Entry(R.drawable.ic_trash_2, "Delete playlist") { Core.send("OpenDeletePlaylist", "playlist_id" to own, "title" to header.title) }
            Divider()
        }
        (if (id.startsWith("MPRE")) playlist else own)?.let {
            val url = "https://music.youtube.com/playlist?list=$it"
            Entry(R.drawable.ic_copy, "Copy link") { Core.send("CopyLink", url) }
            Entry(R.drawable.ic_external_link, "Open in browser") { Core.send("OpenUrl", url) }
        }
    }
}

/**
 * Download, for a whole album or playlist: "Downloaded" once every song is,
 * "Downloading" with how far while they come.
 */
@Composable
private fun DownloadPill(tracks: List<Track>, playlist: String?, more: Boolean, title: String, words: Boolean = true) {
    if (tracks.isEmpty() && playlist == null) return
    val marks = LocalRows.current.marks
    val (saved, coming) = remember(tracks, marks) {
        val all = tracks.mapNotNull { marks[it.videoId] }
        all.count { it == "saved" } to all.count { it != "saved" && it != "kept" }
    }
    val remove = { Core.send("RemoveOffline", JsonArray(tracks.map { JsonPrimitive(it.videoId) })) }
    val download = {
        if (playlist != null && (more || tracks.isEmpty())) Core.send("SaveOfflinePlaylist", "playlist_id" to playlist, "title" to title)
        else Core.send("SaveOffline", tracks)
    }
    when {
        // How far it is.
        coming > 0 -> Pill(if (words) "Downloading ${saved + 1} of ${saved + coming}" else "$saved/${saved + coming}", icon = R.drawable.ic_download) {}
        tracks.isNotEmpty() && saved == tracks.size && !more ->
            if (words) Pill("Downloaded", icon = R.drawable.ic_circle_check, onClick = remove)
            else IconButton(R.drawable.ic_circle_check, "Downloaded: remove the download", size = 22.dp, tint = look.accentText, onClick = remove)
        words -> Pill("Download", icon = R.drawable.ic_download, onClick = download)
        else -> IconButton(R.drawable.ic_download, "Download", size = 22.dp, onClick = download)
    }
}

/**
 * Plays every song of a page: the list in hand when it is all there, or the
 * playlist in full when the page has more to load.
 */
private fun playAll(tracks: List<Track>, playlist: String?, more: Boolean, shuffle: Boolean, source: Source) {
    if (playlist != null && (more || tracks.isEmpty())) Core.send("PlayPlaylist", "playlist_id" to playlist, "shuffle" to shuffle, "title" to source.title)
    else playList(tracks, shuffle, source)
}

// ---- Artists --------------------------------------------------------------------------

@Composable
private fun ArtistHeader(header: Header, stats: ArtistStats?, width: Dp) {
    val full = width + PAGE_MARGIN * 2
    Box(Modifier.fillMaxWidth().padding(bottom = 12.dp).heightIn(min = (full * 0.32f).coerceIn(240.dp, 400.dp)), Alignment.BottomStart) {
        // It fades out towards the bottom, so the name reads and the banner
        // has no edge, whatever the page is over.
        Art(
            header.thumbnail,
            Modifier.matchParentSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                drawContent()
                drawRect(black(50))
                drawRect(
                    Brush.verticalGradient(
                        0f to Color.Black, 0.45f to Color.Black.copy(alpha = 0.45f), 0.8f to Color.Black.copy(alpha = 0.1f), 1f to Color.Transparent,
                        startY = size.height * 0.25f, endY = size.height,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
            radius = 0.dp, size = full,
        )
        Column(Inset.fillMaxWidth().padding(top = 96.dp, bottom = 16.dp)) {
            BigName(header.title, 46.0)
            header.subtitle?.let { Text(it, style = regular(14.0), color = look.textDim) }
            if (stats != null) LastFmLine(stats)
            Buttons(Modifier.padding(top = 14.dp)) {
                header.shuffle?.let { Pill("Shuffle", icon = R.drawable.ic_shuffle, primary = true) { Core.send("Open", it) } }
                header.radio?.let { Pill("Radio", icon = R.drawable.ic_radio) { Core.send("Open", it) } }
                header.channelId?.let { channel ->
                    val subscribed = header.subscribed == true
                    val label = if (subscribed) "Subscribed" else listOfNotNull("Subscribe", header.subscribers).joinToString(" • ")
                    Pill(label) { Core.sendAll("Subscribe", channel, !subscribed) }
                }
            }
        }
    }
}

/** The person's scrobbles of an artist, and everyone's listeners, beside Last.fm's mark. A tap adds everyone's scrobbles. */
@Composable
private fun LastFmLine(stats: ArtistStats) {
    var all by remember { mutableStateOf(false) }
    Row(
        Modifier.padding(top = 6.dp).clickable(remember { MutableInteractionSource() }, null, enabled = stats.scrobbles != null) { all = !all },
        Arrangement.spacedBy(6.dp),
    ) {
        Icon(painterResource(R.drawable.ic_lastfm), null, Modifier.padding(top = 1.dp).size(16.dp), tint = look.accentText)
        val plays = stats.plays ?: 0
        val mine = when (plays) {
            0L -> "Not in your scrobbles yet"
            1L -> "You've scrobbled them once"
            else -> "You've scrobbled them ${thousands(plays)} times"
        }
        val tint = look.accentText
        Text(
            buildAnnotatedString {
                withStyle(medium(14.0).toSpanStyle().merge(SpanStyle(color = tint))) { append(mine) }
                stats.listeners?.let { append(" · ${thousands(it)} listeners on Last.fm") }
                if (all) stats.scrobbles?.let { append(" · ${thousands(it)} scrobbles of theirs on Last.fm, all told") }
            },
            style = regular(14.0), color = look.textDim,
        )
    }
}
