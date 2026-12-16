package com.nativeytm.ui

import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.Item
import com.nativeytm.core.Kind
import com.nativeytm.core.Link
import com.nativeytm.core.Track
import com.nativeytm.core.bool
import java.io.File
import java.util.Locale
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

// The pieces every page is made of (src/ui/widgets.rs): artwork, buttons,
// song rows, menus, cards. Sizes are the desktop's, in dp.

val ROW_HEIGHT = 56.dp

/** The page's margin: the desktop's 32 narrows to 16 on a phone. */
val PAGE_MARGIN = 16.dp

// ---- What the rows share ------------------------------------------------------------

/** What is playing and kept, for the rows (the desktop's `Cx`). One for the whole app, from [RowsProvider]. */
@Immutable
data class Rows(
    val current: String? = null,
    val currentUid: Long? = null,
    val playing: Boolean = false,
    val signedIn: Boolean = false,
    val marks: Map<String, String> = emptyMap(),
    val online: Boolean = true,
    val romanized: Boolean = true,
)

val LocalRows = staticCompositionLocalOf { Rows() }

@Composable
fun RowsProvider(content: @Composable () -> Unit) {
    val player by Core.player.collectAsStateWithLifecycle()
    val account by Core.account.collectAsStateWithLifecycle()
    val marks by Core.marks.collectAsStateWithLifecycle()
    val settings by Core.settings.collectAsStateWithLifecycle()
    val rows = Rows(
        player.track?.videoId, player.uid, player.playing, account.signedIn, marks, account.online,
        settings.bool("romanized_titles", true),
    )
    CompositionLocalProvider(LocalRows provides rows, content = content)
}

/** A song's title as the settings would have it shown. */
@Composable
fun shownTitle(title: String) = if (LocalRows.current.romanized) romanizedTitle(title) else title

// ---- Words --------------------------------------------------------------------------

/** "1 song", "12 songs". */
fun songs(n: Int) = if (n == 1) "1 song" else "$n songs"

/** 1248 as "1,248". */
fun thousands(n: Long) = String.format(Locale.US, "%,d", n)

fun duration(seconds: Int): String {
    val (h, m, s) = Triple(seconds / 3600, seconds / 60 % 60, seconds % 60)
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun megabytes(bytes: Long): String {
    val mb = bytes / 1_048_576.0
    return when {
        mb >= 1024 -> "%.1f GB".format(mb / 1024)
        mb >= 10 || mb == 0.0 -> "%.0f MB".format(mb)
        else -> "%.1f MB".format(mb)
    }
}

/** Why a page did not load, in plain words. */
fun friendly(error: String): String {
    val lower = error.lowercase()
    return when {
        listOf("error sending request", "dns", "connect").any { it in lower } -> "Can't reach YouTube Music"
        "timed out" in lower -> "YouTube Music took too long to answer."
        else -> error
    }
}

/** A thumbnail's address at about [px]: Google's hosts and Last.fm's take the size in it (src/images.rs). */
fun sized(url: String, px: Int): String {
    val size = intArrayOf(60, 120, 226, 544, 1200).firstOrNull { it >= px } ?: 1200
    if (".freetls.fastly.net/i/u/" in url) {
        val (base, rest) = url.split("/i/u/", limit = 2)
        val folder = when { size <= 64 -> "64s/"; size <= 174 -> "174s/"; size <= 300 -> "300x300/"; else -> "" }
        return "$base/i/u/$folder${rest.substringAfterLast('/')}"
    }
    if ("googleusercontent.com" in url || "ggpht.com" in url) {
        val at = url.lastIndexOf('=')
        if (at > 0 && url.getOrNull(at + 1) in listOf('w', 's')) return "${url.take(at)}=w$size-h$size-l90-rj"
    }
    // A video shown larger than an icon: its full frame.
    if (size > 160) {
        val id = Regex("""^https://i\.ytimg\.com/vi(?:_webp)?/([\w-]{11})/""").find(url)?.groupValues?.get(1)
        if (id != null) return "https://i.ytimg.com/vi/$id/hq720.jpg"
    }
    return url
}

private val CJK_LETTER = Regex("[\\u3040-\\u30FF\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF\\uFF66-\\uFF9F\\uAC00-\\uD7AF\\u1100-\\u11FF\\u3130-\\u318F]")
private val CJK = Regex("[\\u3000-\\u303F\\uFF00-\\uFFEF]|" + CJK_LETTER.pattern)
private val VERSION_WORDS = setOf(
    "tv", "size", "instrumental", "inst", "off", "vocal", "acoustic", "ver", "version", "remix", "mix", "live",
    "remaster", "remastered", "edit", "radio", "short", "full", "karaoke", "demo", "piano", "english",
)

/** "Tsubasa" for "ツバサ - Tsubasa"; anything else as it is (src/api/model.rs). */
fun romanizedTitle(title: String): String {
    val cuts = Regex(" - ").findAll(title).map { it.range.first }.toList()
    if (cuts.size % 2 == 0) return title
    val cut = cuts[cuts.size / 2]
    val original = title.take(cut)
    val romanised = title.drop(cut + 3).trim()
    val words = romanised.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { w -> w.any(Char::isLetter) }
    val onlyVersion = words.isNotEmpty() && words.all(VERSION_WORDS::contains)
    val latin = romanised.any { it in 'a'..'z' || it in 'A'..'Z' }
    return if (CJK_LETTER !in original || CJK in romanised || !latin || onlyVersion) title else romanised
}

// ---- Artwork ------------------------------------------------------------------------

/** Artwork filling its box, cropped to its shape, over a quiet placeholder while it loads. */
@Composable
fun Art(url: String?, modifier: Modifier = Modifier, radius: Dp = 4.dp, round: Boolean = false, size: Dp = 48.dp, description: String? = null) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val shape = if (round) CircleShape else RoundedCornerShape(radius)
    Box(modifier.clip(shape).background(look.surface), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_music), null, Modifier.size((size * 0.36f).coerceIn(14.dp, 64.dp)), tint = look.textFaint)
        if (url != null) {
            // The listing's own size, should the one asked for not be there.
            var plain by remember(url) { mutableStateOf(false) }
            val model: Any = if (url.startsWith("file:")) File(url.removePrefix("file:")) else if (plain) url else sized(url, px)
            AsyncImage(model, description, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onError = { plain = true })
        }
    }
}

// ---- Buttons ------------------------------------------------------------------------

/** An icon on a round touch highlight. [name] is what it does, for a screen reader. */
@Composable
fun IconButton(@DrawableRes icon: Int, name: String, modifier: Modifier = Modifier, size: Dp = 20.dp, tint: Color = look.text, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier
            .defaultMinSize(44.dp, 44.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = name, onClick = onClick)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(icon), null, Modifier.size(size), tint = tint) }
}

/** A rounded pill: white for the main action, outlined for the others. */
@Composable
fun Pill(text: String, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val colour = (if (primary) Color.Black else look.text).copy(alpha = if (enabled) 1f else 0.5f)
    Row(
        modifier
            .height(36.dp)
            .clip(shape)
            .background(if (primary) Color.White.copy(alpha = if (enabled) 1f else 0.5f) else white(10))
            .then(if (primary) Modifier else Modifier.border(1.dp, white(40), shape))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(20.dp), tint = colour)
        Text(text, style = medium(14.0), color = colour, maxLines = 1)
    }
}

/** A chip, as for search filters and moods. */
@Composable
fun Chip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) = Box(
    modifier
        .height(32.dp)
        .clip(RoundedCornerShape(8.dp))
        .background(if (selected) Color.White else white(20))
        .clickable(role = Role.Tab, onClick = onClick)
        .padding(horizontal = 12.dp),
    contentAlignment = Alignment.Center,
) { Text(text, style = regular(13.5), color = if (selected) Color.Black else look.text, maxLines = 1) }

/** A row of chips that scrolls sideways to the page's edges. */
@Composable
fun <T> Chips(all: List<T>, selected: T?, label: (T) -> String, modifier: Modifier = Modifier, onPick: (T) -> Unit) = LazyRow(
    modifier.fillMaxWidth(),
    contentPadding = PaddingValues(horizontal = PAGE_MARGIN),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
) { items(all) { Chip(label(it), it == selected) { onPick(it) } } }

/** A turning arc. */
@Composable
fun Spinner(modifier: Modifier = Modifier, size: Dp = 28.dp, color: Color = look.textDim) {
    val turn by rememberInfiniteTransition(label = "spinner").animateFloat(0f, 360f, infiniteRepeatable(tween(1257, easing = LinearEasing)), label = "turn")
    Canvas(modifier.size(size)) {
        val inset = 2.dp.toPx()
        drawArc(color, turn, 252f, false, Offset(inset, inset), Size(this.size.width - inset * 2, this.size.height - inset * 2), style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
    }
}

@Composable
fun Loading(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) { Spinner() }

/** What went wrong, and a button that tries again. */
@Composable
fun Failed(message: String, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) = Column(
    modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(12.dp),
) {
    Icon(painterResource(R.drawable.ic_circle_alert), null, Modifier.size(32.dp), tint = look.textDim)
    Text(message, style = regular(14.0), color = look.textDim, textAlign = TextAlign.Center)
    if (onRetry != null) Pill("Try again", icon = R.drawable.ic_refresh_cw, onClick = onRetry)
}

/** A setting's switch, in the look's accent. */
@Composable
fun Switch(on: Boolean, modifier: Modifier = Modifier) {
    val t by animateFloatAsState(if (on) 1f else 0f, tween(120), label = "switch")
    val (accent, off) = look.accent to look.surfaceActive
    Canvas(modifier.size(40.dp, 22.dp)) {
        drawRoundRect(lerp(off, accent, t), cornerRadius = CornerRadius(size.height / 2))
        val r = size.height / 2
        drawCircle(Color.White, r - 3.dp.toPx(), Offset(r + (size.width - 2 * r) * t, r))
    }
}

/** Text cut to [rows] lines, opened in full by a tap, unfolding smoothly. */
@Composable
fun ReadMore(text: String, modifier: Modifier = Modifier, style: TextStyle = regular(14.5), color: Color = look.textDim, rows: Int = 3) {
    var open by rememberSaveable(text) { mutableStateOf(false) }
    var cut by remember(text) { mutableStateOf(false) }
    Column(modifier.animateContentSize().clickable(remember { MutableInteractionSource() }, null, enabled = cut || open) { open = !open }) {
        // Shut, its paragraphs run together, so the lines shown are all words.
        Text(
            if (open) text else text.split(Regex("\\s+")).joinToString(" "),
            style = style, color = color, maxLines = if (open) Int.MAX_VALUE else rows, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!open) cut = it.hasVisualOverflow },
        )
        if (cut || open) Text(if (open) "Show less" else "Read more", Modifier.padding(top = 4.dp), style = medium(14.0), color = look.text)
    }
}

// ---- Menus, sheets and dialogs --------------------------------------------------------

/** What a menu's entries do: each closes it. */
class MenuScope(private val column: ColumnScope, private val close: () -> Unit) : ColumnScope by column {
    @Composable
    fun Entry(@DrawableRes icon: Int, text: String, onClick: () -> Unit) = Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { close(); onClick() }
            .padding(horizontal = 24.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(20.dp), tint = look.text)
        Text(text, style = regular(15.0), color = look.text)
    }

    /** An entry with a second line under it; the one in use in the accent. With [button], a small one at its end of its own. */
    @Composable
    fun Entry(@DrawableRes icon: Int, text: String, line: String, active: Boolean, button: Pair<String, () -> Unit>? = null, onClick: () -> Unit) = Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { close(); onClick() }
            .padding(start = 24.dp, end = if (button != null) 16.dp else 24.dp, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (active) look.accentText else look.text
        Icon(painterResource(icon), null, Modifier.size(22.dp), tint = tint)
        Column(Modifier.weight(1f)) {
            Text(text, style = medium(15.0), color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line.isNotEmpty()) Text(line, style = regular(13.0), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (button != null) Text(
            button.first,
            Modifier
                .clip(CircleShape)
                .background(white(28))
                .clickable(role = Role.Button) { this@MenuScope.close(); button.second() }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            style = medium(13.0), color = look.text, maxLines = 1,
        )
    }

    /** One of a few choices, the one made ticked. */
    @Composable
    fun Choice(text: String, chosen: Boolean, onClick: () -> Unit) = Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.RadioButton) { close(); onClick() }
            .padding(horizontal = 24.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(20.dp)) { if (chosen) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp), tint = look.accentText) }
        Text(text, style = if (chosen) medium(15.0) else regular(15.0), color = look.text)
    }

    @Composable
    fun Divider() = Box(Modifier.padding(horizontal = 24.dp, vertical = 6.dp).fillMaxWidth().height(1.dp).background(look.divider))
}

/** A menu, as a sheet from the bottom: the desktop's pop-up, where a thumb reaches it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Menu(onClose: () -> Unit, header: (@Composable () -> Unit)? = null, entries: @Composable MenuScope.() -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onClose, sheetState = state, containerColor = look.popup, contentColor = look.text, scrimColor = black(160), dragHandle = {
        Box(Modifier.padding(vertical = 10.dp).size(36.dp, 4.dp).clip(CircleShape).background(white(40)))
    }) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 8.dp)) {
            header?.invoke()
            MenuScope(this) { scope.launch { state.hide() }.invokeOnCompletion { onClose() } }.entries()
        }
    }
}

/** A song at the head of its menu. */
@Composable
fun MenuHeader(title: String, line: String, art: String?, round: Boolean = false) = Column {
    Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Art(art, Modifier.size(48.dp), round = round)
        Column(Modifier.weight(1f)) {
            Text(title, style = medium(15.0), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line.isNotEmpty()) Text(line, style = regular(13.0), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Box(Modifier.padding(top = 6.dp, bottom = 4.dp).fillMaxWidth().height(1.dp).background(look.divider))
}

/** A dialog in the app's own frame: a title, what it holds, and its buttons at the end. */
@Composable
fun Sheet(title: String, onClose: () -> Unit, buttons: (@Composable RowScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) = Dialog(onClose) {
    Column(
        Modifier
            .widthIn(max = 460.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(look.popup)
            .border(1.dp, look.divider, RoundedCornerShape(12.dp))
            .padding(22.dp),
    ) {
        Text(title, style = bold(19.0), color = look.text)
        Spacer(Modifier.height(12.dp))
        Column(Modifier.weight(1f, fill = false), content = content)
        if (buttons != null) Row(
            Modifier.fillMaxWidth().padding(top = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
            content = buttons,
        )
    }
}

// ---- Songs --------------------------------------------------------------------------

/** Where a row is, which decides its menu and how it leads. */
sealed interface Place {
    data object List : Place
    data object Album : Place
    data class OwnPlaylist(val id: String) : Place
    data class Queue(val uid: Long) : Place
}

/** The three bars of what is playing, still while paused. */
@Composable
fun PlayingBars(playing: Boolean, modifier: Modifier = Modifier, color: Color = look.accent) {
    val t = if (playing) {
        val time by rememberInfiniteTransition(label = "bars").animateFloat(0f, 6.2832f * 4, infiniteRepeatable(tween(3590, easing = LinearEasing), RepeatMode.Restart), label = "time")
        time
    } else null
    Canvas(modifier.size(18.dp, 14.dp)) {
        for ((i, phase) in floatArrayOf(0f, 1.7f, 3.1f).withIndex()) {
            val h = (if (t != null) 5f + 9f * (0.5f + 0.5f * sin(t + phase)) else floatArrayOf(8f, 13f, 6f)[i]).dp.toPx()
            drawRoundRect(color, Offset((1 + i * 6).dp.toPx(), size.height - h), Size(4.dp.toPx(), h), CornerRadius(1.dp.toPx()))
        }
    }
}

/** A filled tick once downloaded, an outline while only kept from a play, a ring while downloading. */
@Composable
fun OfflineMark(mark: String, modifier: Modifier = Modifier, size: Dp = 13.dp) {
    val (dim, faint, bg) = Triple(look.textDim, look.textFaint, look.bg)
    val name = when (mark) { "saved" -> "Downloaded"; "kept" -> "Plays offline for now"; "waiting" -> "Waiting to download"; else -> "Downloading" }
    Canvas(modifier.size(size).semantics { contentDescription = name }) {
        val c = center
        val r = this.size.width / 2 - 0.5.dp.toPx()
        fun tick(colour: Color) = drawPath(
            Path().apply {
                moveTo(c.x - 3.dp.toPx(), c.y + 0.1.dp.toPx())
                lineTo(c.x - 0.9.dp.toPx(), c.y + 2.2.dp.toPx())
                lineTo(c.x + 3.dp.toPx(), c.y - 2.dp.toPx())
            },
            colour, style = Stroke(1.5.dp.toPx()),
        )
        when (mark) {
            "saved" -> { drawCircle(dim, r); tick(bg) }
            "kept" -> { drawCircle(faint, r - 0.6.dp.toPx(), style = Stroke(1.2.dp.toPx())); tick(faint) }
            else -> {
                drawCircle(white(36), r - 0.8.dp.toPx(), style = Stroke(1.6.dp.toPx()))
                val done = mark.toFloatOrNull() ?: 0f
                val inset = this.size.width / 2 - r + 0.8.dp.toPx()
                if (done > 0f) drawArc(dim, -90f, 360f * min(done, 1f), false, Offset(inset, inset), Size(this.size.width - inset * 2, this.size.height - inset * 2), style = Stroke(1.6.dp.toPx()))
            }
        }
    }
}

@Composable
private fun ExplicitBadge() = Box(Modifier.size(15.dp).background(Color(0xffaaaaaa), RoundedCornerShape(2.dp)), contentAlignment = Alignment.Center) {
    Text("E", style = bold(10.0), color = Color.Black)
}

/** The artists' names in a line, each leading to its page. */
@Composable
fun Links(links: List<Link>, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    // As the rest of the line, not as a web page's.
    val plain = TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.None), pressedStyle = SpanStyle(color = look.text))
    val text = buildAnnotatedString {
        links.forEachIndexed { i, link ->
            if (i > 0) append(", ")
            val id = link.id
            if (id == null) append(link.name) else {
                pushLink(LinkAnnotation.Clickable("link", plain) { Core.browse(id) })
                append(link.name)
                pop()
            }
        }
    }
    Text(text, modifier, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/**
 * A song's row: a tap plays it, a long press or the dots open its menu. Its
 * stream is looked for from the moment a finger is on it, so the tap plays
 * at once (the desktop does so while the pointer rests there).
 */
@Composable
fun TrackRow(
    track: Track,
    modifier: Modifier = Modifier,
    place: Place = Place.List,
    number: Int? = null,
    showAlbum: Boolean = false,
    addedBy: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onPlay: () -> Unit,
) {
    val rows = LocalRows.current
    val current = if (place is Place.Queue) rows.currentUid == place.uid else rows.current == track.videoId
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val height = if (place is Place.Queue) 52.dp else ROW_HEIGHT
    Row(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(6.dp))
            .then(if (current && place is Place.Queue) Modifier.background(white(10)) else Modifier)
            .pointerInput(track.videoId, rows.online) {
                if (track.isLocal || !rows.online) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    Core.send("Prewarm", track)
                }
            }
            .combinedClickable(onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true }, onClick = onPlay)
            .padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val art = height - 16.dp
        Box(Modifier.size(art), contentAlignment = Alignment.Center) {
            if (place == Place.Album) {
                if (current) PlayingBars(rows.playing) else Text(number?.toString().orEmpty(), style = regular(14.0), color = look.textDim)
            } else {
                Art(track.thumbnail, Modifier.fillMaxSize(), size = art)
                if (current) {
                    Box(Modifier.fillMaxSize().background(black(140), RoundedCornerShape(4.dp)))
                    PlayingBars(rows.playing)
                }
            }
        }
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (track.explicit) ExplicitBadge()
                Text(shownTitle(track.title), style = medium(14.5), color = if (current) look.accentText else look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                rows.marks[track.videoId]?.let { OfflineMark(it) }
                val album = track.album?.name?.takeIf { showAlbum && it.isNotEmpty() }
                Text(
                    listOfNotNull(track.artistLine.ifEmpty { null }, album).joinToString(" • "),
                    Modifier.weight(1f, fill = false), style = regular(13.0), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (addedBy != null) Text("Added by $addedBy", style = regular(12.0), color = look.textFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        // Up Next has its grip there instead: a row needs only so much at its end.
        if (place !is Place.Queue) track.duration?.let { Text(duration(it), style = regular(13.5), color = look.textDim) }
        if (trailing != null) trailing()
        IconButton(R.drawable.ic_ellipsis_vertical, "More for ${track.title}", tint = look.textDim) { menu = true }
    }
    if (menu) TrackMenu(track, place) { menu = false }
}

/** A song's menu. [extra] adds entries at its end. */
@Composable
fun TrackMenu(track: Track, place: Place = Place.List, extra: (@Composable MenuScope.() -> Unit)? = null, onClose: () -> Unit) {
    val rows = LocalRows.current
    Menu(onClose, header = { MenuHeader(shownTitle(track.title), track.artistLine, track.thumbnail) }) {
        Entry(R.drawable.ic_radio, "Start radio") { Core.send("StartRadio", track) }
        if (place !is Place.Queue) {
            Entry(R.drawable.ic_list_start, "Play next") { Core.send("PlayNext", listOf(track)) }
            Entry(R.drawable.ic_list_plus, "Add to queue") { Core.send("AddToQueue", listOf(track)) }
        }
        if (!track.isLocal) {
            Divider()
            when (rows.marks[track.videoId]) {
                null, "kept" -> Entry(R.drawable.ic_download, "Download") { Core.send("SaveOffline", listOf(track)) }
                else -> Entry(R.drawable.ic_circle_check, "Remove download") { Core.send("RemoveOffline", JsonArray(listOf(JsonPrimitive(track.videoId)))) }
            }
            Entry(R.drawable.ic_thumbs_up, "Like") { Core.sendAll("Rate", track.videoId, "Like") }
            Entry(R.drawable.ic_plus, "Save to playlist") { Core.send("PickPlaylist", listOf(track)) }
            if (place is Place.OwnPlaylist && track.setVideoId != null) {
                Entry(R.drawable.ic_trash_2, "Remove from playlist") { Core.send("RemoveFromPlaylist", "playlist_id" to place.id, "track" to track) }
            }
        }
        if (place is Place.Queue) Entry(R.drawable.ic_x, "Remove from queue") { Core.send("RemoveFromQueue", place.uid) }
        val album = track.album?.id
        val artist = track.artists.firstOrNull { it.id != null }?.id
        if (album != null || artist != null || !track.isLocal) Divider()
        if (album != null) Entry(R.drawable.ic_disc, "Go to album") { Core.browse(album) }
        if (artist != null) Entry(R.drawable.ic_user, "Go to artist") { Core.browse(artist) }
        if (!track.isLocal) Entry(R.drawable.ic_copy, "Copy link") { Core.send("CopyLink", "https://music.youtube.com/watch?v=${track.videoId}") }
        extra?.invoke(this)
    }
}

// ---- Cards --------------------------------------------------------------------------

/** What happens when an item is chosen. */
fun openItem(item: Item) {
    val track = item.track
    val watch = item.target?.Watch
    when {
        track != null && watch?.playlistId != null && !watch.playlistId.startsWith("RDAMVM") -> Core.playWatch(watch.videoId, watch.playlistId, watch.params)
        track != null -> Core.send("PlayTrack", track)
        item.target != null -> Core.send("Open", item.target)
    }
}

/** What its play button does. */
fun playItem(item: Item) {
    if (item.track == null && item.playPlaylist != null) Core.playWatch(playlistId = item.playPlaylist, title = item.title) else openItem(item)
}

/** A card: artwork with a play button, a title and a subtitle. */
@Composable
fun Card(item: Item, width: Dp, modifier: Modifier = Modifier) {
    val wide = item.kind == Kind.Video || item.thumbnail?.contains("i.ytimg.com") == true && item.kind != Kind.Song
    val round = item.kind.round
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    Column(
        modifier
            .width(width)
            .clip(RoundedCornerShape(6.dp))
            .combinedClickable(onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true }) { openItem(item) },
        horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box {
            Art(item.thumbnail, Modifier.fillMaxWidth().aspectRatio(if (wide) 16f / 9 else 1f), radius = 6.dp, round = round, size = width)
            if (!round && (item.track != null || item.playPlaylist != null)) PlayDot { playItem(item) }
        }
        Spacer(Modifier.height(6.dp))
        Text(if (item.track != null) shownTitle(item.title) else item.title, style = medium(14.5), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(item.subtitle.ifEmpty { item.kind.label }, style = regular(13.0), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(8.dp))
    }
    if (menu) ItemMenu(item) { menu = false }
}

@Composable
private fun BoxScope.PlayDot(onClick: () -> Unit) = Box(
    Modifier.align(Alignment.BottomEnd).padding(8.dp).size(40.dp).clip(CircleShape).background(black(170))
        .clickable(role = Role.Button, onClickLabel = "Play", onClick = onClick).semantics { contentDescription = "Play" },
    contentAlignment = Alignment.Center,
) { Icon(painterResource(R.drawable.ic_play_fill), null, Modifier.size(18.dp), tint = Color.White) }

/** The menu of anything that is not a song: a playlist, an album, an artist. */
@Composable
fun ItemMenu(item: Item, onClose: () -> Unit) {
    if (item.track != null) return TrackMenu(item.track, onClose = onClose)
    val rows = LocalRows.current
    Menu(onClose, header = { MenuHeader(item.title, item.subtitle, item.thumbnail, item.kind.round) }) {
        item.playPlaylist?.let { id ->
            Entry(R.drawable.ic_play_fill, "Play") { playItem(item) }
            Entry(R.drawable.ic_list_start, "Play next") { Core.send("QueuePlaylist", "playlist_id" to id, "title" to item.title, "next" to true) }
            Entry(R.drawable.ic_list_plus, "Add to queue") { Core.send("QueuePlaylist", "playlist_id" to id, "title" to item.title, "next" to false) }
            Entry(R.drawable.ic_shuffle, "Shuffle play") { Core.send("PlayPlaylist", "playlist_id" to id, "shuffle" to true, "title" to item.title) }
            Entry(R.drawable.ic_radio, "Start radio") { Core.playWatch(playlistId = "RDAMPL$id", params = "wAEB", title = "${item.title} radio") }
            if (rows.signedIn) Entry(R.drawable.ic_bookmark, "Save to library") { Core.sendAll("SavePlaylist", id, true) }
        }
        item.target?.Browse?.browseId?.let { id ->
            val url = when (item.kind) {
                Kind.Artist, Kind.Profile -> "https://music.youtube.com/channel/$id"
                Kind.Playlist -> "https://music.youtube.com/playlist?list=${id.removePrefix("VL")}"
                else -> "https://music.youtube.com/browse/$id"
            }
            Entry(R.drawable.ic_copy, "Copy link") { Core.send("CopyLink", url) }
        }
    }
}

/** A result row for anything: a song's own row, or an album's, an artist's. */
@Composable
fun ItemRow(item: Item, modifier: Modifier = Modifier) {
    if (item.track != null) return TrackRow(item.track, modifier, showAlbum = true) { openItem(item) }
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().height(ROW_HEIGHT).clip(RoundedCornerShape(6.dp))
            .combinedClickable(onLongClick = { menu = true }) { openItem(item) }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Art(item.thumbnail, Modifier.size(40.dp), round = item.kind.round, size = 40.dp)
        Column(Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.title, style = medium(14.5), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val named = item.kind in listOf(Kind.Artist, Kind.Playlist, Kind.Profile, Kind.Podcast) && !item.subtitle.startsWith(item.kind.label)
            val line = if (item.subtitle.isEmpty()) item.kind.label else if (named) "${item.kind.label} • ${item.subtitle}" else item.subtitle
            Text(line, style = regular(13.0), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (menu) ItemMenu(item) { menu = false }
}

/** The app's logo in the look's colour. */
@Composable
fun Logo(modifier: Modifier = Modifier) {
    val theme by Core.theme.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val logo by produceState<ImageBitmap?>(null, theme.accent) {
        value = withContext(Dispatchers.Default) {
            val plain = BitmapFactory.decodeResource(resources, R.drawable.logo, BitmapFactory.Options().apply { inScaled = false })
            tintedLogo(plain, theme.accent.toInt()).asImageBitmap()
        }
    }
    Box(modifier) { logo?.let { Image(it, null, Modifier.fillMaxSize()) } }
}
