package com.nativeytm.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.nativeytm.core.Core
import com.nativeytm.core.Native
import com.nativeytm.core.Settings
import com.nativeytm.core.floats
import com.nativeytm.core.text
import com.nativeytm.ui.Chip
import com.nativeytm.ui.look
import com.nativeytm.ui.regular
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

// core/src/player/eq.rs's bands, how far each goes in dB, and its presets.
private val BANDS = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
private const val RANGE = 12f
private val PRESETS = listOf(
    "Flat" to List(10) { 0f },
    "Bass boost" to listOf(6f, 5f, 4f, 2f, 0.5f, 0f, 0f, 0f, 0f, 0f),
    "Bass reducer" to listOf(-6f, -5f, -4f, -2f, -0.5f, 0f, 0f, 0f, 0f, 0f),
    "Treble boost" to listOf(0f, 0f, 0f, 0f, 0f, 0.5f, 2f, 3.5f, 5f, 6f),
    "Vocal" to listOf(-2f, -2f, -1f, 1f, 3f, 3.5f, 3f, 1.5f, 0f, -1f),
    "Rock" to listOf(4.5f, 3.5f, 2f, 0f, -1f, -1f, 0.5f, 2.5f, 3.5f, 4f),
    "Pop" to listOf(-1f, 0f, 2f, 3f, 3.5f, 2f, 0.5f, -0.5f, -1f, -1f),
    "Electronic" to listOf(4.5f, 4f, 1.5f, 0f, -2f, 0f, 1f, 2f, 4f, 4.5f),
    "Acoustic" to listOf(3f, 3f, 2f, 1f, 1.5f, 1.5f, 2.5f, 3f, 2.5f, 1.5f),
    "Late night" to listOf(3.5f, 3f, 1f, 0f, -1f, -1.5f, -1f, 0f, 2f, 3f),
)

/** The equaliser's presets, what they make of the sound, then its ten bands, each a slider. */
@Composable
internal fun Equalizer(settings: Settings) {
    val saved = settings.floats("eq_gains").takeIf { it.size == BANDS.size } ?: PRESETS[0].second
    val preset = settings.text("eq_preset", "Flat")
    var gains by remember { mutableStateOf(saved) }
    var sent by remember { mutableStateOf(saved) }
    var holding by remember { mutableStateOf(false) }
    fun send(preset: String) {
        sent = gains
        Core.setting("eq_gains" to gains, "eq_preset" to preset)
    }
    // Heard while it is dragged, a few times a second.
    LaunchedEffect(holding) {
        while (holding) {
            if (gains != sent) send("Custom")
            delay(50)
        }
    }
    // The engine's word waits until the finger is off, and what it did is in.
    LaunchedEffect(holding, saved) {
        if (holding) return@LaunchedEffect
        delay(250)
        gains = saved
    }
    ChipRow(Modifier.padding(horizontal = INSET)) {
        for ((name, curve) in PRESETS) Chip(name, preset == name) {
            gains = curve
            send(name)
        }
        if (preset == "Custom") Chip("Custom", true) {}
    }
    Spacer(Modifier.height(12.dp))
    Curve(gains)
    Spacer(Modifier.height(10.dp))
    // Nearly to the card's edges: each band as wide as a thumb can have it.
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        for (band in BANDS.indices) Band(
            BANDS[band], gains[band],
            onHold = { on ->
                holding = on
                if (!on && gains != sent) send("Custom")
            },
            onGain = { gain -> if (gain != gains[band]) gains = gains.toMutableList().also { it[band] = gain } },
        )
    }
    Spacer(Modifier.height(10.dp))
}

/**
 * What the bands make of the sound, as a curve: the filters' combined
 * response from 20 Hz to 20 kHz (on a log scale, as heard), with 0 dB and a
 * mark at each band's centre.
 */
@Composable
private fun Curve(gains: List<Float>) {
    val curve = remember(gains) { FloatArray(161).also { Native.eqCurve(gains.toFloatArray(), it) } }
    val colours = look
    Canvas(Modifier.fillMaxWidth().height(120.dp).padding(horizontal = INSET, vertical = 10.dp)) {
        // ±6 dB, or the whole ±12 once a band goes past 6: a gentle curve
        // still reads as one.
        val scale = if (gains.any { abs(it) > RANGE / 2 }) RANGE else RANGE / 2
        fun y(db: Float) = center.y - (db / scale).coerceIn(-1f, 1f) * size.height / 2
        val line = 1.dp.toPx()
        // 0 dB, and halfway either way, faint.
        drawLine(colours.divider, Offset(0f, y(0f)), Offset(size.width, y(0f)), line)
        for (db in listOf(-scale / 2, scale / 2)) drawLine(colours.divider.copy(alpha = 0.45f), Offset(0f, y(db)), Offset(size.width, y(db)), line)
        fun trace(path: Path) = curve.forEachIndexed { i, db ->
            val x = size.width * i / (curve.size - 1)
            if (i == 0) path.moveTo(x, y(db)) else path.lineTo(x, y(db))
        }
        // The area between the curve and 0 dB, softly, then the curve.
        val area = Path().also(::trace).apply {
            lineTo(size.width, y(0f))
            lineTo(0f, y(0f))
            close()
        }
        drawPath(area, colours.accent.copy(alpha = 0.18f))
        drawPath(Path().also(::trace), colours.accent, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
        for ((band, freq) in BANDS.withIndex()) {
            val at = ln(freq / 20f) / ln(1000f)
            val lifted = abs(gains[band]) >= 0.05f
            val db = curve[(at * (curve.size - 1)).roundToInt()]
            drawCircle(if (lifted) colours.text else colours.textFaint, (if (lifted) 3.5f else 2.5f).dp.toPx(), Offset(size.width * at, y(db)))
        }
    }
}

private fun snapped(gain: Float) = ((gain * 2).roundToInt() / 2f).coerceIn(-RANGE, RANGE)

/**
 * A band: dragged by its knob, so the page still scrolls under a finger that
 * lands beside one; a tap moves the knob there, and two set it back to 0.
 */
@Composable
private fun RowScope.Band(freq: Int, gain: Float, onHold: (Boolean) -> Unit, onGain: (Float) -> Unit) {
    val now by rememberUpdatedState(gain)
    val hold by rememberUpdatedState(onHold)
    val set by rememberUpdatedState(onGain)
    fun put(to: Float) {
        hold(true)
        set(to)
        hold(false)
    }
    val colours = look
    Column(
        Modifier.weight(1f).clearAndSetSemantics {
            contentDescription = if (freq >= 1000) "${freq / 1000} kilohertz" else "$freq hertz"
            stateDescription = String.format(Locale.US, "%+.1f dB", gain)
            progressBarRangeInfo = ProgressBarRangeInfo(gain, -RANGE..RANGE, 47)
            setProgress { to ->
                put(snapped(to))
                true
            }
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val value = if (gain == 0f) "0" else String.format(Locale.US, if (gain % 1f == 0f) "%+.0f" else "%+.1f", gain)
        Text(value, style = regular(10.0), color = if (gain == 0f) colours.textFaint else colours.text, maxLines = 1, softWrap = false)
        Canvas(
            Modifier.fillMaxWidth().height(148.dp).pointerInput(Unit) {
                val edge = 12.dp.toPx()
                val perDb = (size.height - edge * 2) / (RANGE * 2)
                var tapped = 0L
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val start = now
                    val from = down.position.y
                    if (abs(from - (edge + (RANGE - start) * perDb)) <= 24.dp.toPx()) {
                        down.consume()
                        hold(true)
                        // Where the drag proper began, past a finger's tremble.
                        var began = Float.NaN
                        try {
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                val y = change.position.y
                                if (began.isNaN() && abs(y - from) > viewConfiguration.touchSlop / 2) began = y
                                if (!began.isNaN()) set(snapped(start - (y - began) / perDb))
                                change.consume()
                            }
                        } finally {
                            hold(false)
                        }
                        if (!began.isNaN()) return@awaitEachGesture
                    } else {
                        waitForUpOrCancellation() ?: return@awaitEachGesture
                        put(snapped(RANGE - (from - edge) / perDb))
                    }
                    if (down.uptimeMillis - tapped < viewConfiguration.doubleTapTimeoutMillis) put(0f)
                    tapped = down.uptimeMillis
                }
            },
        ) {
            val edge = 12.dp.toPx()
            val rail = 4.dp.toPx()
            val y = edge + (RANGE - gain) / (RANGE * 2) * (size.height - edge * 2)
            fun bar(top: Float, bottom: Float, colour: Color) =
                drawRoundRect(colour, Offset(center.x - rail / 2, top), Size(rail, bottom - top), CornerRadius(rail / 2))
            bar(edge, size.height - edge, colours.surfaceActive)
            // Filled from 0 dB to the knob.
            bar(minOf(y, center.y), maxOf(y, center.y), colours.accent)
            drawCircle(colours.text, 9.dp.toPx(), Offset(center.x, y))
        }
        Text(if (freq >= 1000) "${freq / 1000}k" else "$freq", style = regular(11.5), color = colours.textDim, maxLines = 1, softWrap = false)
    }
}
