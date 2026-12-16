package com.nativeytm.ui.player

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import coil3.compose.AsyncImage
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.PlayerState
import com.nativeytm.ui.look
import com.nativeytm.ui.regular
import com.nativeytm.ui.semibold
import com.nativeytm.ui.white
import kotlinx.coroutines.delay
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Eases to 1 with a small overshoot, for things that pop in. */
private fun easeOutBack(t: Float): Float {
    val (c1, c3) = 1.70158f to 2.70158f
    return 1 + c3 * (t - 1).pow(3) + c1 * (t - 1).pow(2)
}

/** The codecs with a symbol (in the app's assets), and its width for its height. */
private val CODECS = mapOf(
    "OPUS" to 193.2f / 129.2f, "AAC" to 908f / 783f, "FLAC" to 24f / 20f, "MP3" to 1f,
    "WAV" to 31f / 20f, "AIFF" to 31f / 20f, "ALAC" to 1f, "VORBIS" to 1f,
)

/**
 * The stream playing ("OPUS 257 KB/S"), small and quiet. On a quick start it
 * tells the story of the switch: a shimmer while the better stream is
 * fetched and while it waits its turn in the queue, then the new label
 * fading in with one pulse of the accent and a sparkle that stays.
 */
@Composable
internal fun QualityChip(player: PlayerState) {
    val (quality, upgrade) = player.quality to player.upgrade
    val phase = upgrade?.phase
    val label = when (phase) {
        "finding" -> upgrade.from ?: quality ?: "Starting"
        "switching" -> upgrade.from ?: quality
        "done" -> upgrade.to ?: quality
        else -> quality
    }.orEmpty().uppercase()
    val note = when (phase) {
        "finding" -> "GETTING 256 KB/S"
        "switching" -> "→ ${(upgrade.to ?: "256 kb/s").uppercase()}"
        else -> null
    }
    val premium = phase == "done" && upgrade.to != null
    val tip = when {
        phase == "finding" -> "Playing at once in standard quality while Premium quality is fetched"
        phase == "switching" -> "Transitioning to Premium quality…"
        premium -> "Switched to Premium quality seamlessly"
        else -> "The stream playing: its codec and bitrate"
    }

    // Seconds since the switch was heard, when it happened here.
    val since = remember(player.token) { Animatable(Float.MAX_VALUE) }
    var working by remember(player.token) { mutableStateOf(false) }
    LaunchedEffect(player.token, phase) {
        if (phase == "done" && working) {
            working = false
            since.snapTo(0f)
            since.animateTo(1.6f, tween(1600, easing = LinearEasing))
        } else working = note != null
    }
    // Thirty steps a second are enough for the shimmer.
    var time by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(note != null) {
        while (note != null) {
            withFrameNanos { time = floor(it / 1e9 * 30) / 30 }
            delay(25)
        }
    }

    val accent = look.accent
    val shape = RoundedCornerShape(4.dp)
    Tipped(tip) { open ->
        Row(
            Modifier
                .drawBehind {
                    // One pulse of the accent around the chip as the switch
                    // is heard.
                    val t = since.value / 1.6f
                    if (t >= 1f) return@drawBehind
                    val grow = (1 + 5 * t).dp.toPx()
                    drawRoundRect(
                        accent.copy(alpha = (1 - t).pow(2)), Offset(-grow, -grow), Size(size.width + grow * 2, size.height + grow * 2),
                        CornerRadius(6.dp.toPx()), Stroke(1.5.dp.toPx()),
                    )
                }
                .clip(shape)
                .clickable(onClick = open)
                .background(white(18))
                .drawBehind {
                    if (note == null) return@drawBehind
                    // A soft band of light sweeping across while the better
                    // stream comes.
                    val band = 46.dp.toPx()
                    val x = -band + (time * 0.55 % 1).toFloat() * (size.width + band * 2)
                    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, white(26), Color.Transparent), x, x + band * 2))
                }
                // It grows and shrinks with what it says.
                .animateContentSize(tween(280))
                .height(22.dp)
                .padding(horizontal = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The sparkle pops in with a little overshoot, then stays.
            if (premium) Icon(painterResource(R.drawable.ic_sparkles), null, Modifier.padding(end = 4.dp).size(11.dp).graphicsLayer {
                scaleX = easeOutBack((since.value / 0.45f).coerceAtMost(1f)).coerceAtLeast(0.09f)
                scaleY = scaleX
            }, tint = look.accentText)
            // The new label fades in over the old.
            val fresh = Modifier.graphicsLayer { alpha = (since.value / 0.4f).coerceAtMost(1f) }
            // The codec's own symbol before its name.
            val codec = label.substringBefore(' ')
            CODECS[codec]?.let { aspect ->
                AsyncImage("file:///android_asset/codecs/${codec.lowercase()}.svg", null, Modifier.padding(end = 5.dp).size((11 * aspect).dp, 11.dp).then(fresh))
            }
            Text(label, fresh, style = semibold(11.0), color = look.textDim, maxLines = 1)
            if (note != null) Text(
                note, Modifier.padding(start = 10.dp).graphicsLayer { alpha = 0.55f + 0.45f * (sin(time * 2.6).toFloat() * 0.5f + 0.5f) },
                style = semibold(11.0), color = look.text, maxLines = 1,
            )
        }
    }
}

/** Beside the quality, when the better stream could not be had: why, when tapped, and a way to try again. */
@Composable
internal fun QualityWarning(reason: String) = Tipped("$reason. Tap to try again.", { Core.send("RetryQuality") }) { open ->
    Box(
        Modifier.size(24.dp).clip(CircleShape).clickable(role = Role.Button, onClick = open).semantics { contentDescription = reason },
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(R.drawable.ic_circle_alert), null, Modifier.size(14.dp), tint = Color(0xfff5a524)) }
}

/** What the desktop says where the pointer rests: here over what was tapped, for a moment. Tapping [tip] itself does [onTip]. */
@Composable
private fun Tipped(tip: String, onTip: () -> Unit = {}, content: @Composable (open: () -> Unit) -> Unit) = Box {
    var shown by remember { mutableStateOf(false) }
    content { shown = true }
    if (!shown) return@Box
    LaunchedEffect(tip) {
        delay(5000)
        shown = false
    }
    val under = with(LocalDensity.current) { 30.dp.toPx().roundToInt() }
    Popup(Alignment.TopStart, IntOffset(0, under), { shown = false }) {
        Text(
            tip,
            Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(6.dp)).background(look.popup).clickable { shown = false; onTip() }.padding(horizontal = 12.dp, vertical = 8.dp),
            style = regular(13.0), color = look.text,
        )
    }
}

/** Whether there is anything to say about the stream. */
internal val PlayerState.hasQuality get() = quality != null || upgrade != null

/** The quality, the warning beside it, and the plays on Last.fm, in a line that keeps its place while empty. */
@Composable
internal fun QualityRow(player: PlayerState, plays: Boolean) = Row(
    Modifier.height(26.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
) {
    if (player.hasQuality) QualityChip(player)
    player.warning?.let { QualityWarning(it) }
    val track = player.track
    if (plays && track != null && player.plays != null) PlayCounts(track, player.plays, stacked = false)
}
