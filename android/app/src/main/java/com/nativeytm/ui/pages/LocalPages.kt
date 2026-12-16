package com.nativeytm.ui.pages

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.nativeytm.R
import com.nativeytm.core.ArtistInfo
import com.nativeytm.core.ArtistState
import com.nativeytm.core.Core
import com.nativeytm.core.Item
import com.nativeytm.core.Kind
import com.nativeytm.core.Link
import com.nativeytm.core.LocalAlbum
import com.nativeytm.core.LocalAlbumState
import com.nativeytm.core.Route
import com.nativeytm.core.SearchTarget
import com.nativeytm.core.Target
import com.nativeytm.ui.Art
import com.nativeytm.ui.Chip
import com.nativeytm.ui.Links
import com.nativeytm.ui.Loading
import com.nativeytm.ui.Pill
import com.nativeytm.ui.Place
import com.nativeytm.ui.ReadMore
import com.nativeytm.ui.black
import com.nativeytm.ui.bold
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.regular
import com.nativeytm.ui.semibold
import com.nativeytm.ui.sized
import com.nativeytm.ui.songs
import com.nativeytm.ui.thousands
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

// ---- An artist --------------------------------------------------------------------------

/**
 * An artist of songs on this phone, as YouTube Music shows one: their
 * picture (from YouTube Music), what Last.fm says of them, their songs here,
 * and their popular songs and albums, which play from YouTube Music.
 */
@Composable
fun LastFmArtistPage(name: String) {
    val now by Core.artist.collectAsStateWithLifecycle()
    // While one artist's page fades into another's, the slice is the next's.
    val held = remember(name) { arrayOf(ArtistState(name)) }
    if (now.name.equals(name, ignoreCase = true)) held[0] = now
    val state = held[0]
    val info = state.lastfm
    val shown = info?.name ?: name
    val keys = rememberKeys(state.songs, "songs")
    // The first song here with each title, to play Last.fm's from this phone.
    val here = remember(state.songs) { state.songs.withIndex().reversed().associate { (i, song) -> loose(song.title) to i } }
    PageList(top = 0.dp) { width ->
        item("header") { ArtistHeader(state, shown, width) }
        if (info != null && (info.bio.isNotEmpty() || info.tags.isNotEmpty())) item("about") { About(info) } else gap(8.dp)
        if (state.songs.isNotEmpty()) {
            item("here") { Heading("On this phone", Inset.padding(bottom = 10.dp)) }
            trackList(state.songs, keys, Source(shown))
            gap(28.dp)
        }
        if (state.loading) item("loading") { Loading() }
        else if (info == null) item("none") { NoLastFm(shown, state.connected) }
        else more(info, state, shown, here, width)
    }
}

@Composable
private fun ArtistHeader(state: ArtistState, name: String, width: Dp) = Box(Modifier.fillMaxWidth()) {
    val info = state.lastfm
    // Their picture: YouTube Music's, else an album cover, else a song's.
    val picture = state.youtube?.thumbnail ?: info?.albums?.firstNotNullOfOrNull { it.getOrNull(1)?.jsonPrimitive?.contentOrNull } ?: state.songs.firstNotNullOfOrNull { it.thumbnail }
    Band(picture)
    Lead(width, Inset.padding(top = 36.dp, bottom = 28.dp), {
        Art(picture, Modifier.dropShadow(CircleShape, Shadow(34.dp, black(120), offset = DpOffset(0.dp, 10.dp))).size(184.dp), round = true, size = 184.dp)
    }) { beside ->
        val align = if (beside) TextAlign.Start else TextAlign.Center
        if (beside) Spacer(Modifier.height(26.dp))
        Text("ARTIST", style = semibold(12.0), color = look.textDim)
        BigName(name, 44.0)
        val stats = listOfNotNull(
            info?.listeners?.let { "${thousands(it)} listeners" },
            info?.scrobbles?.let { "${thousands(it)} scrobbles on Last.fm" },
            if (state.songs.isEmpty()) null else "${songs(state.songs.size)} on this phone",
        )
        if (stats.isNotEmpty()) Text(stats.joinToString(" · "), style = regular(14.0), color = look.textDim, textAlign = align)
        val plays = info?.plays ?: 0
        if (plays > 0) Text("You've played them ${if (plays == 1L) "once" else "${thousands(plays)} times"}", style = regular(14.0), color = look.accentText, textAlign = align)
        Buttons(Modifier.padding(top = 14.dp), beside) {
            val source = Source(name)
            if (state.songs.isNotEmpty()) {
                Pill("Play", icon = R.drawable.ic_play_fill, primary = true) { playList(state.songs, false, source) }
                Pill("Shuffle", icon = R.drawable.ic_shuffle) { playList(state.songs, true, source) }
            }
            state.youtube?.target?.Browse?.let { to ->
                Pill("On YouTube Music", icon = R.drawable.ic_music, primary = state.songs.isEmpty()) { Core.navigate(Route.Browse(to.browseId, to.params)) }
            }
            info?.url?.takeIf { it.isNotEmpty() }?.let { url -> Pill("Last.fm", icon = R.drawable.ic_lastfm) { Core.send("OpenUrl", url) } }
        }
    }
}

/** A few lines of what Last.fm says of them, the rest a tap away, and their tags. */
@Composable
private fun About(info: ArtistInfo) = Column(Inset.padding(bottom = 32.dp).widthIn(max = 760.dp).fillMaxWidth(), Arrangement.spacedBy(14.dp)) {
    if (info.bio.isNotEmpty()) ReadMore(info.bio)
    if (info.tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (tag in info.tags) Chip(tag, false) { Core.send("Search", tag) }
    }
}

/** No Last.fm account, or Last.fm does not know them. */
@Composable
private fun NoLastFm(name: String, connected: Boolean) = Column(Inset, Arrangement.spacedBy(10.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.ic_lastfm), null, Modifier.size(18.dp), tint = look.textDim)
        Text(
            if (connected) "Last.fm has nothing on $name yet." else "Connect Last.fm in Settings, under Sharing, to see $name's story, popular songs and albums here.",
            style = regular(14.0), color = look.textDim,
        )
    }
    if (!connected) Pill("Open Settings", icon = R.drawable.ic_settings) { Core.navigate(Route.Settings) }
}

private fun LazyListScope.more(info: ArtistInfo, state: ArtistState, name: String, here: Map<String, Int>, width: Dp) {
    // Their most played songs, which play from this phone when they are here
    // and from YouTube Music when not.
    if (info.topTracks.isNotEmpty()) {
        item("popular") { Heading("Popular on Last.fm", Inset.padding(bottom = 10.dp)) }
        items(info.topTracks.size, { "popular/$it" }, { "popular" }) { i ->
            val title = info.topTracks[i].getOrNull(0)?.jsonPrimitive?.contentOrNull.orEmpty()
            val start = here[loose(title)]
            PopularRow(i + 1, title, info.topTracks[i].getOrNull(1)?.jsonPrimitive?.longOrNull, start != null) {
                if (start != null) playFrom(state.songs, start, Source(name)) else Core.send("PlaySong", "query" to "$name $title", "artist" to name)
            }
        }
        gap(28.dp)
    }
    // Their albums: a tap looks them up on YouTube Music.
    if (info.albums.isNotEmpty()) {
        item("albums") { Heading("Albums", Inset.padding(bottom = 10.dp)) }
        cardGrid(
            info.albums.map {
                val title = it.getOrNull(0)?.jsonPrimitive?.contentOrNull.orEmpty()
                Item(Kind.Album, title, name, it.getOrNull(1)?.jsonPrimitive?.contentOrNull, Target(Search = SearchTarget("$name $title")))
            },
            "albums", width,
        )
        gap(20.dp)
    }
    if (info.similar.isNotEmpty()) item("similar") {
        Column(Inset, Arrangement.spacedBy(10.dp)) {
            Heading("Fans also like")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (other in info.similar) Pill(other, icon = R.drawable.ic_user) { Core.navigate(Route.Artist(other)) }
            }
        }
    }
}

@Composable
private fun PopularRow(number: Int, title: String, listeners: Long?, here: Boolean, onPlay: () -> Unit) = Row(
    Inset.widthIn(max = 760.dp).fillMaxWidth().height(46.dp).clip(RoundedCornerShape(6.dp)).clickable(role = Role.Button, onClick = onPlay).padding(end = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text("$number", Modifier.width(44.dp), style = regular(14.0), color = look.textDim, textAlign = TextAlign.Center)
    Row(Modifier.weight(1f).padding(start = 8.dp, end = 12.dp), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f, fill = false), style = medium(14.5), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (here) Icon(painterResource(R.drawable.ic_smartphone), "On this phone", Modifier.size(14.dp), tint = look.textDim)
    }
    if (listeners != null) Text("${thousands(listeners)} listeners", style = regular(13.0), color = look.textDim, maxLines = 1)
}

/** A wash of the picture's colours behind the top of the page, fading into it. */
@Composable
private fun Band(picture: String?) {
    val wash = rememberWashOf(picture) ?: return
    Canvas(Modifier.fillMaxWidth().height(300.dp).graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        // Its middle, as wide as the page.
        drawImage(
            wash, IntOffset(0, 10), IntSize(32, 12), IntOffset.Zero, IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.High,
        )
        drawRect(Color.Black.copy(alpha = 0.58f))
        drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent)), blendMode = BlendMode.DstIn)
    }
}

/** [url]'s picture blurred to 32 by 32, as the engine makes the one of what plays (core/src/images.rs). */
@Composable
private fun rememberWashOf(url: String?): ImageBitmap? {
    val context = LocalContext.current
    val wash by produceState<ImageBitmap?>(null, url) {
        value = null
        if (url == null) return@produceState
        val from: Any = if (url.startsWith("file:")) File(url.removePrefix("file:")) else sized(url, 120)
        val image = SingletonImageLoader.get(context).execute(ImageRequest.Builder(context).data(from).size(128).allowHardware(false).build()).image ?: return@produceState
        value = withContext(Dispatchers.Default) { blurred(image.toBitmap()) }
    }
    return wash
}

private fun blurred(picture: Bitmap): ImageBitmap {
    val n = 32
    val pixels = IntArray(n * n)
    Bitmap.createScaledBitmap(picture, n, n, true).getPixels(pixels, 0, n, 0, 0, n, n)
    val colours = Array(3) { c -> FloatArray(n * n) { (pixels[it] shr (16 - c * 8) and 255).toFloat() } }
    // Three box blurs come close to a Gaussian. Edges repeat, so the colours
    // do not darken there.
    fun pass(from: FloatArray, across: Boolean) = FloatArray(n * n) { at ->
        val (x, y) = at % n to at / n
        var sum = 0f
        for (d in -4..4) sum += if (across) from[y * n + (x + d).coerceIn(0, n - 1)] else from[(y + d).coerceIn(0, n - 1) * n + x]
        sum / 9
    }
    for (c in colours.indices) repeat(3) { colours[c] = pass(pass(colours[c], true), false) }
    for (i in pixels.indices) {
        // A little more colour, as blurring greys it.
        val mean = (colours[0][i] + colours[1][i] + colours[2][i]) / 3
        fun lively(c: Int) = (mean + (colours[c][i] - mean) * 1.35f).toInt().coerceIn(0, 255)
        pixels[i] = (0xff shl 24) or (lively(0) shl 16) or (lively(1) shl 8) or lively(2)
    }
    return Bitmap.createBitmap(pixels, n, n, Bitmap.Config.ARGB_8888).asImageBitmap()
}

// ---- An album ---------------------------------------------------------------------------

private const val VARIOUS = "Various artists"

/**
 * An album of the music on this phone, made from its files: its cover, its
 * names, how it sounds, its songs in order, and the artist's other albums
 * here.
 */
@Composable
fun LocalAlbumPage(key: String) {
    val now by Core.localAlbum.collectAsStateWithLifecycle()
    // While one album's page fades into another's, the slice is the next's.
    val held = remember(key) { arrayOf(LocalAlbumState(key)) }
    if (now.key == key) held[0] = now
    val state = held[0]
    val album = state.album
    val keys = rememberKeys(state.songs, "songs")
    PageList { width ->
        if (album == null) {
            if (state.scanned) item("gone") { Nothing("This album is no longer on this phone", Modifier.padding(top = 40.dp)) } else item("loading") { Loading() }
            return@PageList
        }
        item("header") { AlbumHeader(state, album, width) }
        trackList(state.songs, keys, Source(album.title), Place.Album, showAlbum = false)
        // The artist's other albums on this phone.
        if (state.more.isNotEmpty()) {
            item("more") { Heading("More by ${album.artist}", Inset.padding(top = 32.dp, bottom = 10.dp)) }
            cardGrid(state.more.map { albumCard(it, it.year?.toString() ?: songs(it.songs)) }, "more", width)
        }
    }
}

@Composable
private fun AlbumHeader(state: LocalAlbumState, album: LocalAlbum, width: Dp) {
    val art = coverSize(width)
    Lead(width, Inset.padding(top = 16.dp, bottom = 24.dp), {
        Art(album.art, Modifier.dropShadow(RoundedCornerShape(8.dp), Shadow(28.dp, black(110), offset = DpOffset(0.dp, 8.dp))).size(art), radius = 8.dp, size = art)
    }) { beside ->
        val align = if (beside) TextAlign.Start else TextAlign.Center
        if (beside) Spacer(Modifier.height(8.dp))
        Text("ALBUM · ON THIS PHONE", style = semibold(12.0), color = look.textDim)
        Text(album.title, Modifier.padding(top = 4.dp, bottom = 6.dp), style = bold(32.0), color = look.text, textAlign = align)
        // The artist leads to their page, unless the album is many artists'.
        Links(listOf(Link(album.artist, if (album.artist == VARIOUS) null else "artist:${album.artist}")), medium(15.0), look.text, Modifier.padding(bottom = 4.dp))
        val line = listOfNotNull("Album", album.year?.toString(), songs(album.songs), length(album.seconds))
        Text(line.joinToString(" • "), style = regular(14.0), color = look.textDim, textAlign = align)
        state.quality?.let { Text(it, Modifier.padding(top = 4.dp), style = regular(13.0), color = look.textFaint, textAlign = align) }
        Buttons(Modifier.padding(top = 16.dp), beside) {
            val source = Source(album.title)
            Pill("Play", icon = R.drawable.ic_play_fill, primary = true) { playList(state.songs, false, source) }
            Pill("Shuffle", icon = R.drawable.ic_shuffle) { playList(state.songs, true, source) }
            state.songs.firstOrNull()?.let { first -> Pill("Start radio", icon = R.drawable.ic_radio) { Core.send("StartRadio", first) } }
        }
    }
}

private fun length(seconds: Long): String {
    val minutes = (seconds + 30) / 60
    return if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else if (minutes > 0) "$minutes min" else "$seconds sec"
}
