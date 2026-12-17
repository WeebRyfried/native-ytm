package com.nativeytm.ui.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.Native
import com.nativeytm.core.bool
import com.nativeytm.core.text
import com.nativeytm.ui.Chip
import com.nativeytm.ui.Menu
import com.nativeytm.ui.look
import com.nativeytm.ui.regular
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.compose.foundation.Canvas as ComposeCanvas

// The visualiser (src/ui/visualiser.rs): the music's spectrum rising from
// the player bar's top edge, in the look's colours, the accent turning into
// its glow from one side to the other. It fades in as a song plays, and away
// when it stops; while nothing moves, nothing is drawn.

/** How far above the bar it reaches at the loudest. */
val VISUALISER_HEIGHT = 58.dp

enum class VisualiserMode { Bars, Wave, Mirror, Aurora }

/** What it follows most. */
enum class VisualiserFocus(val label: String) { All("Everything"), Drums("Drums"), Vocals("Vocals") }

/** To be [VISUALISER_HEIGHT] high, its foot on the bar. Not [live] (another shows in its place), it rests. [shade] rises behind the colours, so they sit on the bar's own. */
@Composable
fun Visualiser(modifier: Modifier = Modifier, live: Boolean = true, shade: Color = look.player) {
    val settings by Core.settings.collectAsStateWithLifecycle()
    val player by Core.player.collectAsStateWithLifecycle()
    // It hears this device: not with the bar on another.
    val moving = live && player.playing && player.device == null && settings.bool("visualiser", true)
    val shown = animateFloatAsState(if (moving) 1f else 0f, tween(if (moving) 350 else 600, easing = LinearEasing), label = "visualiser")
    val gone by remember { derivedStateOf { shown.value == 0f } }
    if (!live || gone && !moving) return
    val mode = VisualiserMode.entries.firstOrNull { it.name == settings.text("visualiser_mode") } ?: VisualiserMode.Wave
    var width by remember { mutableIntStateOf(0) }
    val across = width / LocalDensity.current.density
    val bands = when (mode) {
        VisualiserMode.Bars -> (across / 15).roundToInt().coerceIn(24, 112)
        VisualiserMode.Wave -> (across / 16).roundToInt().coerceIn(24, 96)
        VisualiserMode.Mirror -> (across / 32).roundToInt().coerceIn(14, 56)
        VisualiserMode.Aurora -> (across / 34).roundToInt().coerceIn(14, 48)
    }
    val heard = remember(bands) { FloatArray(bands * 2) }
    val painter = remember { Spectrum() }
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(moving, heard) {
        // Thirty times a second, however fast the screen is.
        do {
            val lit = Native.spectrum(heard, moving)
            step++
            delay(25)
            withFrameNanos {}
        } while (moving || lit)
    }
    val (accent, glow) = look.accent.toArgb() to look.glow.toArgb()
    val base = shade.toArgb()
    ComposeCanvas(modifier.onSizeChanged { width = it.width }) {
        if (step < 0 || size.width < 1f) return@ComposeCanvas
        drawIntoCanvas { painter.draw(it.nativeCanvas, size.width, size.height, density, heard, mode, accent, glow, base, shown.value) }
    }
}

/** Triangles of coloured points, kept from frame to frame. */
private class Mesh {
    private var points = FloatArray(1024)
    private var colours = IntArray(1024)
    private var corners = ShortArray(2048)
    private var used = 0
    private var indices = 0
    private val paint = Paint().apply { color = android.graphics.Color.WHITE }

    val next get() = used / 2

    fun clear() {
        used = 0
        indices = 0
    }

    fun vertex(x: Float, y: Float, colour: Int) {
        if (used + 2 > points.size) {
            points = points.copyOf(points.size * 2)
            colours = colours.copyOf(points.size)
        }
        colours[used / 2] = colour
        points[used++] = x
        points[used++] = y
    }

    fun triangle(a: Int, b: Int, c: Int) {
        if (indices + 3 > corners.size) corners = corners.copyOf(corners.size * 2)
        corners[indices++] = a.toShort()
        corners[indices++] = b.toShort()
        corners[indices++] = c.toShort()
    }

    /** The last four points as two triangles, around or (with [strip]) in a Z. */
    fun quad(strip: Boolean = false) {
        val i = next - 4
        triangle(i, i + 1, i + 2)
        if (strip) triangle(i + 1, i + 3, i + 2) else triangle(i, i + 2, i + 3)
    }

    fun draw(canvas: Canvas) {
        if (indices > 0) canvas.drawVertices(Canvas.VertexMode.TRIANGLES, used, points, 0, null, 0, colours, 0, corners, 0, indices, paint)
    }
}

private class Spectrum {
    private val mesh = Mesh()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val dark = Paint()
    private val path = Path()
    private var knots = FloatArray(0)
    private var curve = FloatArray(0)
    private var both = FloatArray(0)
    private var flat: Bitmap? = null

    private var w = 0f
    private var h = 0f
    private var dp = 1f
    private var from = 0
    private var to = 0
    private var alpha = 0f
    private var mirrored = false

    fun draw(canvas: Canvas, w: Float, h: Float, dp: Float, heard: FloatArray, mode: VisualiserMode, from: Int, to: Int, shade: Int, alpha: Float) {
        // The graphics chip draws coloured triangles only from Android 10
        // on: before, they are drawn to a picture first.
        if (Build.VERSION.SDK_INT < 29 && canvas.isHardwareAccelerated) {
            val (pw, ph) = w.roundToInt() to h.roundToInt()
            val picture = flat?.takeIf { it.width == pw && it.height == ph } ?: Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888).also { flat = it }
            picture.eraseColor(0)
            draw(Canvas(picture), w, h, dp, heard, mode, from, to, shade, alpha)
            canvas.drawBitmap(picture, 0f, 0f, null)
            return
        }
        this.w = w
        this.h = h
        this.dp = dp
        this.from = from
        this.to = to
        this.alpha = alpha
        mirrored = mode == VisualiserMode.Mirror
        if (shade ushr 24 != 0) {
            val clear = shade and 0xffffff
            dark.shader = LinearGradient(0f, 0f, 0f, h, clear, clear or ((150 * alpha).toInt() shl 24), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, h, dark)
        }
        val n = heard.size / 2
        when (mode) {
            VisualiserMode.Bars -> bars(canvas, heard, n)
            VisualiserMode.Wave -> {
                wave(canvas, heights(heard, n, n), 0.10f, false)
                wave(canvas, heights(heard, 0, n), 0.34f, true)
            }
            VisualiserMode.Mirror -> {
                wave(canvas, heights(mirror(heard, n, n), 0, n * 2 - 1), 0.10f, false)
                wave(canvas, heights(mirror(heard, 0, n), 0, n * 2 - 1), 0.34f, true)
            }
            VisualiserMode.Aurora -> aurora(canvas, heard, n)
        }
    }

    /** The colour at `t` across (0 to 1; mirrored, from the middle out), at `opacity`. */
    private fun at(t: Float, opacity: Float): Int {
        val x = (if (mirrored) abs(t - 0.5f) * 2 else t).coerceIn(0f, 1f)
        fun mix(shift: Int): Int {
            val (a, b) = (from shr shift and 255) to (to shr shift and 255)
            return (a + (b - a) * x).roundToInt() shl shift
        }
        return ((opacity * alpha).coerceIn(0f, 1f) * 255).roundToInt() shl 24 or mix(16) or mix(8) or mix(0)
    }

    private fun mirror(values: FloatArray, start: Int, n: Int): FloatArray {
        if (both.size != n * 2 - 1) both = FloatArray(n * 2 - 1)
        for (i in 0 until n) {
            both[n - 1 - i] = values[start + i]
            both[n - 1 + i] = values[start + i]
        }
        return both
    }

    /** Slim bars with round tops, brighter at the foot, and a cap above each that falls behind it. */
    private fun bars(canvas: Canvas, heard: FloatArray, n: Int) {
        val step = w / n
        val wide = (step * 0.5f).coerceIn(2.5f * dp, 9 * dp)
        val r = wide / 2
        val tall = h - 6 * dp
        mesh.clear()
        for (i in 0 until n) {
            val (level, peak) = heard[i] to heard[n + i]
            val t = (i + 0.5f) / n
            val x = step * (i + 0.5f)
            val high = level * tall
            if (high >= dp) {
                val (foot, head) = at(t, 0.9f) to at(t, 0.5f)
                val top = h - maxOf(high, wide)
                // The body, from the foot to where the round top begins.
                mesh.vertex(x - r, h, foot)
                mesh.vertex(x + r, h, foot)
                mesh.vertex(x + r, top + r, head)
                mesh.vertex(x - r, top + r, head)
                mesh.quad()
                fan(x, top + r, r, head)
            }
            // The cap, a short dash, while it is above the bar.
            if (peak * tall > high + 3 * dp) {
                val cap = h - peak * tall - 4 * dp
                val c = at(t, 0.65f)
                mesh.vertex(x - r, cap - dp, c)
                mesh.vertex(x + r, cap - dp, c)
                mesh.vertex(x + r, cap + dp, c)
                mesh.vertex(x - r, cap + dp, c)
                mesh.quad()
            }
        }
        mesh.draw(canvas)
    }

    /** The upper half of a disc. */
    private fun fan(x: Float, y: Float, r: Float, colour: Int) {
        val steps = 6
        val c = mesh.next
        mesh.vertex(x, y, colour)
        for (s in 0..steps) {
            val a = PI.toFloat() * (1 + s.toFloat() / steps)
            mesh.vertex(x + r * cos(a), y + r * sin(a), colour)
        }
        for (s in 0 until steps) mesh.triangle(c, c + 1 + s, c + 2 + s)
    }

    /** The points (x, y in turn) of a smooth curve through `n` values, meeting the bar at both ends. */
    private fun heights(values: FloatArray, start: Int, n: Int): FloatArray {
        val tall = h - 4 * dp
        // The ends rest on the bar, half a step out.
        val step = w / n
        val last = n + 1
        if (knots.size != (n + 2) * 2) knots = FloatArray((n + 2) * 2)
        knots[0] = 0f
        knots[1] = h
        for (i in 0 until n) {
            knots[i * 2 + 2] = step * (i + 0.5f)
            knots[i * 2 + 3] = h - values[start + i] * tall
        }
        knots[last * 2] = w
        knots[last * 2 + 1] = h
        // Catmull-Rom between each pair of knots.
        val sub = 6
        if (curve.size != (last * sub + 1) * 2) curve = FloatArray((last * sub + 1) * 2)
        var out = 0
        for (k in 0 until last) {
            val (p0, p1) = maxOf(k - 1, 0) * 2 to k * 2
            val (p2, p3) = (k + 1) * 2 to minOf(k + 2, last) * 2
            for (s in 0 until sub) {
                val t = s.toFloat() / sub
                val (t2, t3) = t * t to t * t * t
                fun blend(o: Int): Float {
                    val (a, b) = knots[p0 + o] to knots[p1 + o]
                    val (c, d) = knots[p2 + o] to knots[p3 + o]
                    return 0.5f * (2 * b + (c - a) * t + (2 * a - 5 * b + 4 * c - d) * t2 + (3 * b - a - 3 * c + d) * t3)
                }
                curve[out++] = blend(0)
                curve[out++] = minOf(blend(1), h)
            }
        }
        curve[out++] = w
        curve[out] = h
        return curve
    }

    /** The area under `points` filled, strong under the line and clear at the bar; with `lined`, the line itself. */
    private fun wave(canvas: Canvas, points: FloatArray, fill: Float, lined: Boolean) {
        mesh.clear()
        for (i in points.indices step 2) {
            val (x, y) = points[i] to points[i + 1]
            val lift = ((h - y) / h).coerceIn(0f, 1f)
            mesh.vertex(x, y, at(x / w, fill * (0.4f + 0.6f * lift)))
            mesh.vertex(x, h, at(x / w, fill * 0.15f))
            if (i > 0) mesh.quad(strip = true)
        }
        mesh.draw(canvas)
        if (!lined) return
        path.rewind()
        path.moveTo(points[0], points[1])
        for (i in 2 until points.size step 2) path.lineTo(points[i], points[i + 1])
        line.strokeWidth = 1.6f * dp
        line.shader = LinearGradient(0f, 0f, w, 0f, intArrayOf(at(0f, 0.95f), at(0.5f, 0.95f), at(1f, 0.95f)), null, Shader.TileMode.CLAMP)
        canvas.drawPath(path, line)
    }

    /** Soft columns of light, each fading to the sides and upward, running into their neighbours, with a thin glow along the bar. */
    private fun aurora(canvas: Canvas, heard: FloatArray, n: Int) {
        val step = w / n
        val half = step * 1.4f
        var overall = 0f
        mesh.clear()
        for (i in 0 until n) {
            val level = heard[i]
            overall += level / n
            if (level < 0.01f) continue
            val t = (i + 0.5f) / n
            val x = step * (i + 0.5f)
            val high = minOf((0.15f + level * 1.5f) * h, h)
            val clear = at(t, 0f)
            val i0 = mesh.next
            // Three columns (edge, centre, edge) by three rows (foot,
            // middle, top): only the centre's foot and middle carry colour.
            for (row in 0..2) {
                val y = h - high * (if (row == 0) 0f else if (row == 1) 0.55f else 1f)
                val strong = 0.3f + 0.45f * level
                mesh.vertex(x - half, y, clear)
                mesh.vertex(x, y, if (row == 0) at(t, strong) else if (row == 1) at(t, strong * 0.45f) else clear)
                mesh.vertex(x + half, y, clear)
            }
            for (row in 0..1) for (col in 0..1) {
                val a = i0 + row * 3 + col
                mesh.triangle(a, a + 1, a + 4)
                mesh.triangle(a, a + 4, a + 3)
            }
        }
        // The glow along the bar, as loud as the music is overall.
        for (k in 0..2) {
            val t = k / 2f
            mesh.vertex(w * t, h - 3 * dp, at(t, 0f))
            mesh.vertex(w * t, h, at(t, 0.25f + 0.6f * overall))
            if (k > 0) mesh.quad(strip = true)
        }
        mesh.draw(canvas)
    }
}

// ---- Its options ------------------------------------------------------------------

/** Turns it on or off, as it was set up. */
internal fun toggleVisualiser() {
    val settings = Core.settings.value
    setVisualiser(!settings.bool("visualiser", true), settings.text("visualiser_mode", "Wave"), settings.text("visualiser_focus", "All"))
}

private fun setVisualiser(on: Boolean, mode: String, focus: String) = Core.send("SetVisualiser", "on" to on, "mode" to mode, "focus" to focus)

/** How it draws, and what it follows. It stays open, to try them. */
@Composable
fun VisualiserMenu(onClose: () -> Unit) {
    val settings by Core.settings.collectAsStateWithLifecycle()
    val on = settings.bool("visualiser", true)
    val (mode, focus) = settings.text("visualiser_mode", "Wave") to settings.text("visualiser_focus", "All")
    Menu(onClose) {
        val row = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
        FlowRow(row, Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
            for (choice in VisualiserMode.entries) Chip(choice.name, on && choice.name == mode) { setVisualiser(true, choice.name, focus) }
        }
        Text("Reacts to", Modifier.padding(start = 24.dp, top = 8.dp), style = regular(12.0), color = look.textDim)
        FlowRow(row, Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
            for (choice in VisualiserFocus.entries) Chip(choice.label, choice.name == focus) { setVisualiser(true, mode, choice.name) }
        }
        if (on) {
            Divider()
            Entry(R.drawable.ic_x, "Turn off") { setVisualiser(false, mode, focus) }
        }
    }
}
