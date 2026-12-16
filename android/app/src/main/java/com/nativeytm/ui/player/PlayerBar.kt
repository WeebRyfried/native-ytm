package com.nativeytm.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.PlayerState
import com.nativeytm.core.Plays
import com.nativeytm.core.SideTab
import com.nativeytm.core.Track
import com.nativeytm.core.bool
import com.nativeytm.ui.Art
import com.nativeytm.ui.IconButton
import com.nativeytm.ui.Links
import com.nativeytm.ui.duration
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.regular
import com.nativeytm.ui.romanizedTitle
import com.nativeytm.ui.thousands
import com.nativeytm.ui.white
import kotlinx.coroutines.launch
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** The top of the phone's bar, which takes drags along the seek line. */
private val SEEK_GRAB = 20.dp

/** The bar at the foot while something plays (src/ui/player_bar.rs): on a phone the song and its transport, [wide] all of the desktop's. */
@Composable
fun PlayerBar(wide: Boolean) {
    SideEffect { Beside.wide = wide }
    PlayerBar(wide, full = false)
}

/** [full]: the full player's own, at its foot; the other rests while that shows. */
@Composable
internal fun PlayerBar(wide: Boolean, full: Boolean) {
    val player by Core.player.collectAsStateWithLifecycle()
    val track = player.track
    if (track == null) {
        // Connected to a device that plays nothing: the bar still says
        // which. Nothing here, and music elsewhere: it offers that.
        val devices by Core.devices.collectAsStateWithLifecycle()
        val suggested = devices.list.find { it.id == devices.suggested }
        Box(Modifier.fillMaxWidth().height(if (wide) 80.dp else 64.dp)) {
            if (player.device != null) ConnectedIdle(player, wide) else if (suggested != null) Suggestion(suggested, wide)
        }
        return
    }
    val seek = rememberSeek(player)
    val live = full || !player.fullView
    Box(Modifier.fillMaxWidth().height(if (wide) 80.dp else 64.dp)) {
        Visualiser(Modifier.offset(y = -VISUALISER_HEIGHT).fillMaxWidth().height(VISUALISER_HEIGHT), live)
        if (wide) WideBar(player, track, full, live, Modifier.seeking(seek, taps = true, zone = 14.dp)) else PhoneBar(player, track, seek)
        SeekLine(player, seek, live)
    }
}

/** The line along the bar's top edge; held, it thickens, its knob grows in, and the time shows over it. */
@Composable
private fun SeekLine(player: PlayerState, seek: Seek, live: Boolean) {
    var width by remember { mutableIntStateOf(0) }
    val at = rememberSeekPixel(player, width, live)
    val grow = animateFloatAsState(if (seek.held) 1f else 0f, tween(120), label = "seek")
    val words = rememberTextMeasurer(2)
    val (accent, text, popup) = Triple(look.accent, look.text, look.popup)
    val style = medium(13.0)
    val length = player.duration?.takeIf { it > 0 }
    Canvas(Modifier.fillMaxWidth().height(2.dp).onSizeChanged { width = it.width }.seekSemantics(player, live)) {
        val thick = (2 + 2 * grow.value).dp.toPx()
        val top = center.y - thick / 2
        fun line(to: Float, color: Color) = drawRect(color, Offset(0f, top), Size(to, thick))
        line(size.width, white(28))
        if (length == null) return@Canvas
        if (player.downloaded > 0 && player.token != 0L) line((size.width * player.downloaded.coerceAtMost(1f)).roundToInt().toFloat(), white(30))
        val to = seek.to
        val x = if (to != null) (to / length * size.width).toFloat() else at.value.toFloat()
        line(x, accent)
        if (grow.value > 0) drawCircle(accent, 7.dp.toPx() * grow.value, Offset(x, center.y))
        if (seek.held && to != null) {
            // Above the finger, as far as the bar's ends let it.
            val time = words.measure(duration(to.toInt()), style)
            val box = Size(time.size.width + 16.dp.toPx(), time.size.height + 8.dp.toPx())
            val edge = 4.dp.toPx()
            val corner = Offset((x - box.width / 2).coerceIn(edge, maxOf(edge, size.width - box.width - edge)), -38.dp.toPx() - box.height / 2)
            drawRoundRect(popup, corner, box, CornerRadius(4.dp.toPx()))
            drawText(time, text, corner + Offset(8.dp.toPx(), 4.dp.toPx()))
        }
    }
    if (length == null && player.busy) Sweep(Modifier.fillMaxWidth().height(2.dp))
}

/** A part of the line passing along it, while the song loads. */
@Composable
private fun Sweep(modifier: Modifier) {
    val t = rememberInfiniteTransition(label = "sweep").animateFloat(0f, 1f, infiniteRepeatable(tween(1250, easing = LinearEasing), RepeatMode.Restart), label = "sweep")
    val accent = look.accent.copy(alpha = 0.7f)
    Canvas(modifier) {
        val w = size.width * 0.25f
        val x = t.value * (size.width + w) - w
        val left = x.coerceAtLeast(0f)
        drawRect(accent, Offset(left, 0f), Size((x + w).coerceAtMost(size.width) - left, size.height))
    }
}

// ---- On a phone -----------------------------------------------------------------------

/** The song and its transport. A tap or a drag up opens the full player, a drag across skips. */
@Composable
private fun PhoneBar(player: PlayerState, track: Track, seek: Seek) {
    val scope = rememberCoroutineScope()
    val pull = remember { Animatable(0f) }
    Row(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                swipes(
                    takes = { down, across -> !across || down.y > SEEK_GRAB.toPx() },
                    onMove = { across, by -> if (across) scope.launch { pull.snapTo(pull.value + by) } },
                ) { across, moved, speed ->
                    if (!across) {
                        if (moved < -24.dp.toPx() || speed < -500.dp.toPx()) Core.send("FullView", true)
                    } else scope.launch {
                        val far = size.width * 0.4f
                        if (abs(moved) > 64.dp.toPx() || abs(speed) > 700.dp.toPx() && sign(speed) == sign(moved)) {
                            // Out one way, the next in from the other.
                            pull.animateTo(far * sign(moved), tween(120))
                            Core.send(if (moved < 0) "Next" else "Previous")
                            pull.snapTo(-far * 0.6f * sign(moved))
                        }
                        pull.animateTo(0f, tween(220))
                    }
                }
            }
            // Inside the other, so asked first: along the line, a drag
            // across is its own.
            .seeking(seek, taps = false, zone = SEEK_GRAB)
            .padding(start = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClickLabel = "Open the player") { Core.send("FullView", true) }
                .graphicsLayer {
                    translationX = pull.value
                    alpha = (1f - abs(pull.value) / (size.width * 0.6f)).coerceIn(0f, 1f)
                },
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Art(track.thumbnail, Modifier.size(48.dp), radius = 8.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(player.title ?: track.title, Modifier.basicMarquee(iterations = 2), style = medium(15.0), color = look.text, maxLines = 1)
                if (player.device != null) PlayingOn(player, short = true)
                else Text(player.artist ?: track.artistLine, style = regular(13.0), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        DevicesButton(size = 20.dp)
        IconButton(R.drawable.ic_skip_back, "Previous", size = 22.dp) { Core.send("Previous") }
        PlayButton(player)
        IconButton(R.drawable.ic_skip_forward, "Next", size = 22.dp) { Core.send("Next") }
    }
}

// ---- The desktop's bar -----------------------------------------------------------------

/** The bar's optional icons, the least needed first: when it is too narrow for them all they go in this order, so nothing overlaps. */
private enum class Extra { Visualiser, LastFm, FullView, Together, Devices, Dislike, Repeat, Shuffle, Lyrics, Like, Queue }

/** The narrowest the song's title and artists get before icons go. */
private const val MIN_TEXT = 150f
private const val ICON = 38f

/** Which icons fit in [room] dp. */
private fun fit(room: Float, left: Float, local: Boolean, lastfm: Boolean, devices: Boolean): Set<Extra> {
    fun width(extra: Extra) = when (extra) {
        Extra.LastFm -> if (lastfm) 60 + 12 + ICON + 12 else 0f
        Extra.Devices -> if (devices) ICON + 2 else 0f
        Extra.Dislike, Extra.Like -> if (local) 0f else ICON + 12
        else -> ICON + 2
    }
    val base = left + 16 + 48 + 12 + MIN_TEXT + 12 + ICON + 16
    val shown = Extra.entries.toMutableList()
    while (shown.isNotEmpty() && base + shown.map(::width).sum() > room) shown.removeAt(0)
    return shown.toSet()
}

@Composable
private fun WideBar(player: PlayerState, track: Track, full: Boolean, live: Boolean, modifier: Modifier) = BoxWithConstraints(
    modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 3.dp),
) {
    val tools by Core.tools.collectAsStateWithLifecycle()
    val settings by Core.settings.collectAsStateWithLifecycle()
    val lastfm = tools.lastfm.status == "Connected" && tools.lastfm.reads && !track.isLocal && track.artists.isNotEmpty()
    val left = minOf(260.dp, maxWidth * 0.3f)
    val devices by Core.devices.collectAsStateWithLifecycle()
    val shown = fit(maxWidth.value, left.value, track.isLocal, lastfm, devices.list.isNotEmpty())
    val button = Modifier.size(ICON.dp)
    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(left), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
            IconButton(R.drawable.ic_skip_back, "Previous", button, 22.dp) { Core.send("Previous") }
            PlayButton(player)
            IconButton(R.drawable.ic_skip_forward, "Next", button, 22.dp) { Core.send("Next") }
            Spacer(Modifier.width(10.dp))
            Clock(player, live)
        }
        Spacer(Modifier.width(16.dp))
        Row(Modifier.weight(1f), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            val name = if (full) "Close the player" else "Open the player"
            Art(
                track.thumbnail,
                Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClickLabel = name) { Core.send("FullView", !full) }.semantics { contentDescription = name },
                radius = 8.dp,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(player.title ?: track.title, style = medium(15.0), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (player.device != null) PlayingOn(player) else SongLinks(track, regular(13.0))
            }
            if (lastfm && Extra.LastFm in shown) PlayCounts(track, player.plays, stacked = true)
            if (!track.isLocal && player.device == null) {
                if (Extra.Dislike in shown) DislikeButton(track, player.like, button)
                if (Extra.Like in shown) LikeButton(track, player.like, button)
            }
            MoreButton(track, player.uid, button)
        }
        Spacer(Modifier.width(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            // In the full player these pick its tab; the panel there never
            // closes.
            val here = if (full) player.fullTab else Beside.tab.takeIf { settings.bool("side_panel") }
            fun pick(tab: SideTab) = if (here == tab && !full) Core.send("ToggleSidePanel") else showTab(tab)
            if (Extra.Devices in shown) DevicesButton(button)
            if (Extra.Repeat in shown) RepeatButton(player, button)
            if (Extra.Shuffle in shown) ShuffleButton(player, button)
            if (Extra.Together in shown) TogetherButton(here == SideTab.Together, button) { pick(SideTab.Together) }
            if (Extra.Queue in shown) IconButton(R.drawable.ic_list_music, "Up next", button, 20.dp, if (here == SideTab.UpNext) look.text else look.textDim) { pick(SideTab.UpNext) }
            if (Extra.Lyrics in shown) IconButton(R.drawable.ic_mic_vocal, "Lyrics", button, 20.dp, if (here == SideTab.Lyrics) look.text else look.textDim) { pick(SideTab.Lyrics) }
            if (Extra.Visualiser in shown) VisualiserButton(button)
            if (Extra.FullView in shown) IconButton(
                if (full) R.drawable.ic_minimize_2 else R.drawable.ic_maximize_2, if (full) "Close the player" else "Open the player", button, 19.dp, look.textDim,
            ) { Core.send("FullView", !full) }
        }
    }
}

/** "1:05 / 3:39". */
@Composable
private fun Clock(player: PlayerState, live: Boolean) {
    val length = player.duration ?: return
    val at by rememberHeard(live, 250, length) { it.coerceIn(0.0, length).toInt() }
    Text("${duration(at)} / ${duration(length.toInt())}", style = regular(12.5), color = look.textDim, maxLines = 1)
}

/** The artists, then the album, each leading to its page. */
@Composable
internal fun SongLinks(track: Track, style: TextStyle, modifier: Modifier = Modifier) {
    val links = track.artists + listOfNotNull(track.album)
    if (links.isEmpty()) Text(track.extra.orEmpty(), modifier, style = style, color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    else Links(links, style, look.textDim, modifier)
}

/** How often the person has played the song, and its artist, on Last.fm, and the way to its page there. */
@Composable
internal fun PlayCounts(track: Track, plays: Plays?, stacked: Boolean) {
    val artist = track.artists.firstOrNull()?.name ?: return
    val shown by animateFloatAsState(if (plays != null) 1f else 0f, tween(250), label = "plays")
    val open = {
        fun part(name: String) = URLEncoder.encode(name.trim(), "UTF-8").replace("*", "%2A").replace("%7E", "~")
        Core.send("OpenUrl", "https://www.last.fm/music/${part(artist)}/_/${part(romanizedTitle(track.title))}")
    }
    fun times(n: Long?) = if (n == 1L) "once" else if (n == null) "–" else "${thousands(n)} times"
    val told = "On Last.fm you've played this song ${times(plays?.track)}, and $artist ${times(plays?.artist)}"

    @Composable
    fun Count(icon: Int, n: Long?) = Row(
        Modifier.graphicsLayer { alpha = shown },
        Arrangement.spacedBy(5.dp), Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(11.dp), tint = look.textFaint)
        Text(n?.let(::thousands) ?: "–", style = regular(11.5), color = look.textDim, maxLines = 1)
    }

    if (stacked) {
        Column(Modifier.clearAndSetSemantics { contentDescription = told }, Arrangement.spacedBy(3.dp)) {
            Count(R.drawable.ic_music, plays?.track)
            Count(R.drawable.ic_user, plays?.artist)
        }
        IconButton(R.drawable.ic_lastfm, "Open the song on Last.fm", Modifier.size(ICON.dp), 20.dp, onClick = open)
    } else Row(
        Modifier
            .clip(RoundedCornerShape(4.dp))
            .clickable(role = Role.Button, onClickLabel = "Open the song on Last.fm", onClick = open)
            .clearAndSetSemantics { contentDescription = told }
            .padding(horizontal = 6.dp, vertical = 3.dp),
        Arrangement.spacedBy(9.dp), Alignment.CenterVertically,
    ) {
        Count(R.drawable.ic_music, plays?.track)
        Count(R.drawable.ic_user, plays?.artist)
        Icon(painterResource(R.drawable.ic_lastfm), null, Modifier.size(15.dp), tint = look.textDim)
    }
}

// ---- The full player's, on a phone -------------------------------------------------------

/** The seek bar with its knob, and the times under it. */
@Composable
internal fun SeekBar(player: PlayerState, seek: Seek, live: Boolean, modifier: Modifier = Modifier) {
    var width by remember { mutableIntStateOf(0) }
    val at = rememberSeekPixel(player, width, live)
    val grow = animateFloatAsState(if (seek.held) 1f else 0f, tween(120), label = "seek")
    val accent = look.accent
    val length = player.duration?.takeIf { it > 0 }
    Column(modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(26.dp).seeking(seek, taps = true), Alignment.Center) {
            Canvas(Modifier.fillMaxWidth().height(4.dp).onSizeChanged { width = it.width }.seekSemantics(player, live)) {
                val thick = (4 + 2 * grow.value).dp.toPx()
                fun line(to: Float, color: Color) = drawRoundRect(color, Offset(0f, center.y - thick / 2), Size(to, thick), CornerRadius(thick / 2))
                line(size.width, white(28))
                if (length == null) return@Canvas
                if (player.downloaded > 0 && player.token != 0L) line((size.width * player.downloaded.coerceAtMost(1f)).roundToInt().toFloat(), white(30))
                val x = seek.to?.let { (it / length * size.width).toFloat() } ?: at.value.toFloat()
                line(x, accent)
                drawCircle(accent, (6 + 3 * grow.value).dp.toPx(), Offset(x, center.y))
            }
            if (length == null && player.busy) Sweep(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)))
        }
        val heard by rememberHeard(live, 250, length) { it.coerceIn(0.0, length ?: 0.0).toInt() }
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, Arrangement.SpaceBetween) {
            Text(if (length == null) "" else duration(seek.to?.toInt() ?: heard), style = regular(12.5), color = if (seek.held) look.text else look.textDim)
            Text(length?.let { duration(it.toInt()) }.orEmpty(), style = regular(12.5), color = look.textDim)
        }
    }
}
