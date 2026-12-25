package com.nativeytm.ui.lyrics

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLocaleList
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.LyricSource
import com.nativeytm.core.LyricView
import com.nativeytm.core.Ruby
import com.nativeytm.core.Voice
import com.nativeytm.core.bool
import com.nativeytm.core.json
import com.nativeytm.core.text
import com.nativeytm.player.AudioOut
import com.nativeytm.ui.IconButton
import com.nativeytm.ui.Loading
import com.nativeytm.ui.Menu
import com.nativeytm.ui.Pill
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.regular
import com.nativeytm.ui.semibold
import com.nativeytm.ui.white
import java.util.Locale
import kotlin.math.floor
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive

// Lyrics, the way Apple Music shows them (src/ui/lyrics.rs): synced lines
// follow the song, the lines being sung bright and the rest dim, the view
// gliding to keep them in place, three dots breathing through breaks.
// Laid out in Laid.kt, moved in Stage.kt, drawn here.

/** How wide the soft edge of the singing is. */
private val SOFT = 12.5.dp

/** How long the corners' controls stay after a touch; on the desktop they come and go with the pointer. */
private const val CONTROLS_FOR = 3000L

/** The lyrics of the song playing, to fill the panel they are in; [big] in the full player. */
@Composable
fun LyricsPanel(big: Boolean, modifier: Modifier = Modifier) {
    val lyrics by Core.lyrics.collectAsStateWithLifecycle()
    val id = lyrics.videoId
    val view = lyrics.view
    BoxWithConstraints(modifier.fillMaxSize()) {
        // The desktop's letters, a little smaller at a phone's width.
        val size = if (!big) 22.0 else if (maxWidth < 420.dp) 28.0 else 32.0
        val (width, height) = constraints.maxWidth to constraints.maxHeight
        when {
            id == null -> Message("Play a song to see its lyrics")
            lyrics.state == "ready" && view != null -> {
                var touched by remember { mutableIntStateOf(0) }
                Box(
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            touched++
                        }
                    },
                ) {
                    if (view.lines.isEmpty()) Plain(view, width, big) else Synced(id, view, lyrics.offset, width, height, size, big)
                    Controls(id, view.sources, lyrics.offset.takeIf { view.lines.isNotEmpty() }, touched, Modifier.align(Alignment.BottomCenter))
                }
            }
            lyrics.state == "failed" -> Missing("Couldn't look up the lyrics just now")
            lyrics.state == "none" -> Missing("No lyrics for this song")
            else -> Loading()
        }
    }
}

@Composable
private fun Message(text: String, below: @Composable () -> Unit = {}) = Column(
    Modifier.fillMaxWidth().padding(top = 40.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(12.dp),
) {
    Text(text, style = regular(14.0), color = look.textDim)
    below()
}

/** No lyrics to show: why, and a button that looks again. */
@Composable
private fun Missing(text: String) = Message(text) {
    Pill("Try again", icon = R.drawable.ic_refresh_cw) { Core.send("RetryLyrics") }
}

/** What [make] lays out, off the main thread, as a long song takes longer than a frame. The last is kept until then. */
@Composable
private fun <T> laidOut(width: Int, vararg keys: Any?, make: (Layer) -> T): T? {
    val fonts = LocalFontFamilyResolver.current
    val density = LocalDensity.current
    val locales = LocalLocaleList.current
    val laid by produceState<T?>(null, width, fonts, density, locales, *keys) {
        value = withContext(Dispatchers.Default) {
            make(Layer(TextMeasurer(fonts, locales, density, LayoutDirection.Ltr, 0), density, width.coerceAtLeast(60)))
        }
    }
    return laid
}

/** Readings in kana rather than in Latin letters. */
@Composable
private fun kana(): Boolean {
    val settings by Core.settings.collectAsStateWithLifecycle()
    return settings.text("reading_style") == "Kana"
}

// ---- Without times ---------------------------------------------------------------------

@Composable
private fun Plain(view: LyricView, width: Int, big: Boolean) {
    val pad = if (big) 10.dp else 6.dp
    val size = if (big) 24.0 else 17.0
    val lines = remember(view) {
        view.plain.map { it[0].jsonPrimitive.content to json.decodeFromJsonElement<List<Ruby>>(it[1]) }
    }
    val read = big && lines.any { it.second.isNotEmpty() }
    val kana = kana()
    val inner = width - with(LocalDensity.current) { pad.roundToPx() } * 2
    val laid = laidOut(inner, lines, read, size, kana) { layer ->
        if (read) lines.map { (text, over) -> layer.line(text, semibold(size), over, kana) } else emptyList()
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = pad)) {
        item { Spacer(Modifier.height(12.dp)) }
        if (read) {
            // Line by line, each with its readings.
            items(laid.orEmpty()) { line ->
                val color = look.text
                val height = with(LocalDensity.current) { line.height.toDp() }.coerceAtLeast((size * 0.6).dp)
                val said = line.text.layoutInput.text.text
                Canvas(Modifier.padding(bottom = (size * 0.3).dp).fillMaxWidth().height(height).semantics { contentDescription = said }) {
                    paintLine(line, Offset.Zero, color)
                }
            }
        } else {
            item {
                SelectionContainer { Text(lines.joinToString("\n") { it.first }, style = semibold(size), color = look.text) }
            }
        }
        item {
            view.footer?.let { Text(it, Modifier.padding(top = 20.dp), style = regular(12.5), color = look.textFaint) }
            Spacer(Modifier.height(56.dp))
        }
    }
}

// ---- With times ------------------------------------------------------------------------

/** How much later the lines come for being heard over Bluetooth: not at all when the bar's song plays on another device. */
@Composable
private fun bluetoothDelay(): Double {
    val delay by AudioOut.bluetoothDelay.collectAsStateWithLifecycle()
    val settings by Core.settings.collectAsStateWithLifecycle()
    val player by Core.player.collectAsStateWithLifecycle()
    return if (settings.bool("lyric_bluetooth", true) && player.device == null) delay else 0.0
}

@Composable
private fun Synced(id: String, view: LyricView, offset: Double, width: Int, height: Int, size: Double, big: Boolean) {
    val density = LocalDensity.current
    val pad = with(density) { (if (big) 10.dp else 6.dp).toPx() }
    val kana = kana()
    // Kept as the song's lines are laid out anew (another source, its
    // translations come), so the view glides on from where it is.
    val stage = remember(id) { Stage() }
    val laid = laidOut(width - (pad * 2).toInt(), id, view, size, big, kana) { id to it.lyrics(view, size, big, kana) }
    LaunchedEffect(stage, laid) { if (laid != null && laid.first == id) stage.show(laid.second) }
    val later = if (offset != 0.0) offset else bluetoothDelay()
    LaunchedEffect(stage, later, height, big, density) {
        stage.later = later
        stage.height = height.toFloat()
        stage.anchorAt = if (big) 0.36f else 0.3f
        stage.fade = with(density) { (if (big) 72.dp else 40.dp).toPx() }
        stage.poke()
    }
    val scroll = rememberScrollableState(stage::scroll)
    LaunchedEffect(stage, scroll.isScrollInProgress) {
        // A finger resting on the lyrics holds them too.
        while (scroll.isScrollInProgress) {
            stage.hold()
            delay(1000)
        }
    }

    val owner = LocalLifecycleOwner.current
    LaunchedEffect(stage, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Playing, paused, or somewhere else in the song.
            launch { Core.player.collect { stage.poke() } }
            var last = 0L
            while (true) {
                var nanos = withFrameNanos { it }
                // At most 60 a second on a 120 Hz screen: every other one.
                while (nanos - last < 10_000_000) nanos = withFrameNanos { it }
                last = nanos
                stage.step(nanos / 1e9, Core.position(), Core.player.value.playing)
                // Nothing moving: until something is.
                if (stage.rest > 0.02) stage.wait(Core::position)
            }
        }
    }

    val colours = voiceColours()
    val faint = look.textFaint
    val said = remember(view) { view.lines.filter { !it.isBreak }.joinToString("\n") { it.text.ifEmpty { it.backing } } }
    val play by rememberUpdatedState { time: Double -> Core.send("Seek", (time + offset).coerceAtLeast(0.0)) }
    Canvas(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .scrollable(scroll, Orientation.Vertical)
            .pointerInput(stage) {
                detectTapGestures(
                    onPress = {
                        stage.pressed = stage.lineAt(it.y)
                        tryAwaitRelease()
                        stage.pressed = -1
                    },
                    // Plays from the line, and follows again from there.
                    onTap = { at ->
                        stage.laid?.lines?.getOrNull(stage.lineAt(at.y))?.let {
                            play(it.line.time)
                            stage.follow()
                        }
                    },
                )
            }
            .semantics { contentDescription = said },
    ) { paint(stage, pad, colours, faint) }
}

/**
 * The colour each singer's lines are drawn in, in a song with more than
 * one: the first in white, the second in the look's accent and a third in
 * its glow (both made light enough to read), all of them together in
 * between the first two.
 */
@Composable
private fun voiceColours(): List<Color> {
    val (accent, glow) = look.accent to look.glow
    return remember(accent, glow) {
        val second = mix(accent, Color.White, 0.4f)
        Voice.entries.map {
            when (it) {
                Voice.First -> Color.White
                Voice.Second -> second
                Voice.Third -> mix(glow, Color.White, 0.4f)
                Voice.Together -> mix(Color.White, second, 0.5f)
            }
        }
    }
}

/** As the desktop mixes them, channel by channel. */
private fun mix(a: Color, b: Color, t: Float) = Color(a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t)

private fun DrawScope.paint(stage: Stage, pad: Float, colours: List<Color>, faint: Color) {
    // Drawn again with each step; the rest of the stage is not watched.
    if (stage.frame == 0L) return
    val laid = stage.laid ?: return
    val sung = stage.heard + LEAD
    for ((i, line) in laid.lines.withIndex()) {
        val h = stage.heights[i]
        val at = Offset(pad, stage.tops[i] - stage.offset)
        if (h == 0f || at.y > size.height || at.y + h < 0) continue
        if (line.line.isBreak) {
            dots(at, h, laid.size, stage.through(i))
            continue
        }
        if (i == stage.pressed) {
            val around = laid.gap / 3
            drawRoundRect(white(12), Offset(0f, at.y - around), Size(size.width, h + around * 2), CornerRadius(8.dp.toPx()))
        }
        // A part of a line goes straight from its rest (with the edges'
        // fade) to its brightest as it lights: one still lit is not dimmed
        // by the edge, so it dims at the pace of its own fade.
        val atEdge = 0.25f + 0.75f * stage.edge[i]
        val base = colours[line.voice.ordinal]
        fun ink(rest: Float, full: Float, lit: Float) = base.copy(alpha = (rest * atEdge + (full - rest * atEdge) * lit).coerceIn(0f, 1f))

        val lit = light(line.line.time, line.over, sung, line.line.fade)
        if (line.main != null && line.mainSwept != null && lit > 0) {
            // Timed by the word: lit as far as the singing has come, the
            // rest a little brighter than the lines around it.
            val upto = line.mainSwept.words.sung(stage.heard)
            val dim = ink(0.32f, 0.46f, lit)
            val bright = ink(0.32f, 1f, lit)
            paintSwept(line.mainSwept, at, upto, dim, bright)
            for (reading in line.main.readings) paintReading(reading, at, if (upto > reading.at) bright else dim)
        } else if (line.main != null) {
            paintLine(line.main, at, ink(0.32f, 1f, lit))
        }
        if (line.backing != null) {
            val glow = light(line.line.time, line.backingOver, sung, line.line.backingFade)
            val under = at + Offset(0f, line.backingY)
            fun level(full: Float) = ink(0.32f * 0.7f, full, glow)
            if (line.backingSwept != null) paintSwept(line.backingSwept, under, line.backingSwept.words.sung(stage.heard), level(0.26f), level(0.78f))
            else drawText(line.backing, level(0.7f), under)
        }
        if (line.translation != null) drawText(line.translation, ink(0.32f * 0.62f, 0.62f, lit), at + Offset(0f, line.translationY))
    }
    val footer = stage.footerTop
    if (laid.footer != null && footer < size.height && footer > -laid.footer.size.height) drawText(laid.footer, faint, Offset(pad, footer))
}

/** A laid line, its readings a little fainter than it. */
private fun DrawScope.paintLine(line: LaidText, at: Offset, color: Color) {
    drawText(line.text, color, at)
    for (reading in line.readings) paintReading(reading, at, color)
}

private fun DrawScope.paintReading(reading: Reading, at: Offset, color: Color) =
    drawText(reading.text, color.copy(alpha = color.alpha * 0.72f), at + Offset(reading.x, reading.y))

/**
 * Text [dim], and [bright] as far as [upto] (in characters), the edge
 * between them soft: the rows above the one being sung bright, those under
 * it dim, and that one going from one to the other at the edge. Each part
 * is painted once, as see-through colours over one another would add up.
 */
internal fun DrawScope.paintSwept(line: Swept, at: Offset, upto: Float, dim: Color, bright: Color) {
    val text = line.text
    val whole = upto.toInt()
    if (upto <= 0f) return drawText(text, dim, at)
    if (whole >= line.length) return drawText(text, bright, at)
    val row = text.getLineForOffset(whole)
    val edge = line.edge(whole, upto - whole)
    val soft = SOFT.toPx()
    val sweep = if (line.rightToLeft(whole)) Brush.horizontalGradient(listOf(dim, bright), edge - soft, edge)
    else Brush.horizontalGradient(listOf(bright, dim), edge, edge + soft)
    // Opaque, or the text's paint keeps the alpha of the colour it was last
    // drawn in (the line dim, just before), and the sweep is only that bright.
    if (text.lineCount == 1) return drawText(text, sweep, at, alpha = 1f)
    // Past the text's ends a little more shows, for marks that reach out of their row.
    val more = 16.dp.toPx()
    val top = if (row == 0) -more else text.getLineTop(row)
    val bottom = if (row == text.lineCount - 1) text.size.height + more else text.getLineBottom(row)
    fun rows(from: Float, to: Float, draw: DrawScope.() -> Unit) =
        clipRect(at.x - more, at.y + from, at.x + text.size.width + more, at.y + to, block = draw)
    if (row > 0) rows(-more, top) { drawText(text, bright, at) }
    rows(top, bottom) { drawText(text, sweep, at, alpha = 1f) }
    if (row < text.lineCount - 1) rows(bottom, text.size.height + more) { drawText(text, dim, at) }
}

/** Three dots that fill in turn over a break, breathing. */
private fun DrawScope.dots(at: Offset, height: Float, size: Float, through: Double) {
    // In steps of the twentieth of a second they are drawn at.
    val breath = 1f + 0.12f * sin(floor(System.nanoTime() / 5e7) / 20 * 2.4).toFloat()
    val r = size * 0.13f * breath
    for (k in 0 until 3) {
        val lit = (through * 3 - k).coerceIn(0.0, 1.0).toFloat()
        drawCircle(Color.White.copy(alpha = 0.28f + 0.72f * lit), r, Offset(at.x + r + k * size * 0.48f, at.y + height / 2))
    }
}

// ---- The corners -----------------------------------------------------------------------

/**
 * Whose lyrics these are, and (for those with times) moving them earlier
 * or later. They fade in with a touch and out a moment after, as the
 * desktop's do with the pointer; for a screen reader they stay.
 */
@Composable
private fun Controls(id: String, sources: List<LyricSource>, offset: Double?, touched: Int, modifier: Modifier) {
    val context = LocalContext.current
    val spoken = remember { context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled }
    var shown by remember { mutableStateOf(spoken) }
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(touched, menu) {
        if (spoken || touched == 0) return@LaunchedEffect
        shown = true
        if (menu) return@LaunchedEffect
        delay(CONTROLS_FOR)
        shown = false
    }
    AnimatedVisibility(shown, modifier, fadeIn(tween(200)), fadeOut(tween(200))) {
        Row(Modifier.fillMaxWidth().padding(10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Corner(Modifier.clickable(role = Role.Button, onClickLabel = "Where the lyrics are from") { menu = true }.padding(horizontal = 14.dp), 8.dp) {
                    val name = sources.firstOrNull { it.chosen }?.provider ?: "Lyrics"
                    Text(name, Modifier.weight(1f, fill = false), style = medium(12.5), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(14.dp), tint = look.textDim)
                }
            }
            if (offset != null) Nudge(id, offset)
        }
    }
    if (menu) Menu({ menu = false }) {
        sources.forEachIndexed { i, source ->
            Entry(if (source.chosen) R.drawable.ic_check else R.drawable.ic_mic_vocal, "${source.provider}  ·  ${source.timing}") {
                // The first is the one found first: no choice at all.
                Core.send("ChooseLyrics", "video_id" to id, "choice" to source.choice.takeIf { i != 0 })
            }
        }
        Divider()
        Entry(R.drawable.ic_refresh_cw, "Look again") { Core.send("RetryLyrics") }
    }
}

@Composable
private fun Corner(inside: Modifier, gap: Dp, content: @Composable RowScope.() -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.height(36.dp).clip(shape).background(look.popup).border(1.dp, look.divider, shape).then(inside),
        Arrangement.spacedBy(gap), Alignment.CenterVertically, content = content,
    )
}

/** Lines earlier or later by half a second; a tap on the amount puts them back. */
@Composable
private fun Nudge(id: String, offset: Double) = Corner(Modifier, 0.dp) {
    fun by(seconds: Double) = Core.send("NudgeLyrics", "video_id" to id, "by" to seconds)
    IconButton(R.drawable.ic_minus, "Lines come half a second earlier", size = 16.dp, tint = look.textDim) { by(-0.5) }
    Box(
        Modifier.fillMaxHeight()
            .clickable(offset != 0.0, "Back to the lyrics' own timing", Role.Button) { Core.send("ResetLyrics", id) }
            .padding(horizontal = 8.dp),
        Alignment.Center,
    ) {
        val label = when {
            offset > 0 -> String.format(Locale.US, "%.1f s later", offset)
            offset < 0 -> String.format(Locale.US, "%.1f s earlier", -offset)
            else -> "In time"
        }
        Text(label, style = medium(12.5), color = if (offset != 0.0) look.accentText else look.textDim, maxLines = 1)
    }
    IconButton(R.drawable.ic_plus, "Lines come half a second later", size = 16.dp, tint = look.textDim) { by(0.5) }
}
