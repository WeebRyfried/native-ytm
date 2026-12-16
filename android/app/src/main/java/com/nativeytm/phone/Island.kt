package com.nativeytm.phone

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import coil3.SingletonImageLoader
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Scale
import coil3.toBitmap
import com.nativeytm.ui.easeInOut
import com.nativeytm.ui.easeOut
import org.json.JSONObject
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The island (src/overlay.rs): as one song gives way to the next while the
 * app is not in front, a black pill comes down from above the top of the
 * screen and springs open to the song ending, its artwork beside its title;
 * that slides away as the song coming in slides in, and a few seconds later
 * the island closes and goes back up. Its window is made for a change and
 * gone once it has gone back up; it is never touched, and it draws only
 * while something moves.
 */
object Island {
    private var shown: IslandView? = null

    /** [change] is {"from": {title, artist, art}, "to": {…}}. On the main thread. */
    fun show(context: Context, change: String) {
        if (!Settings.canDrawOverlays(context)) return
        try {
            val json = JSONObject(change)
            val (from, to) = Song(json.getJSONObject("from")) to Song(json.getJSONObject("to"))
            shown?.let { return it.changeTo(from, to) }
            val on = windowContext(context)
            if (busy(on)) return
            shown = IslandView(on, from, to) { shown = null }.also { it.open() }
        } catch (error: Exception) {
            // The permission taken back meanwhile, say.
            Log.w("native-ytm", "island: ${error.message}")
            shown = null
        }
    }

    private fun windowContext(context: Context): Context {
        if (Build.VERSION.SDK_INT < 30) return context
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        return context.createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    }

    /** Whether something fills the screen (a video, a game), or no one is there to see it. */
    private fun busy(context: Context): Boolean {
        if (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) return true
        if (!context.getSystemService(PowerManager::class.java).isInteractive) return true
        if (context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return true
        return Build.VERSION.SDK_INT >= 30 &&
            !context.getSystemService(WindowManager::class.java).currentWindowMetrics.windowInsets.isVisible(WindowInsets.Type.statusBars())
    }
}

private class Song(json: JSONObject) {
    val title = json.optString("title")
    val artist = json.optString("artist")
    val art = if (json.isNull("art")) null else json.optString("art").ifEmpty { null }
}

// ---- The course of a change ---------------------------------------------------------

/** A spring, as Apple gives them: the seconds of one swing, and how soon it settles (1 without going past, less to go a little past and back). */
private class Spring(response: Float, private val damping: Float) {
    private val w = 2 * PI.toFloat() / response

    /** When it has settled: within a thousandth of 1 from then on. */
    val settles = if (damping < 1) ln(1000 / sqrt(1 - damping * damping)) / (damping * w) else 9.25f / w

    /** Its way from 0 to 1, `t` seconds after it was let go. */
    fun at(t: Float): Float {
        if (t <= 0) return 0f
        if (t >= settles) return 1f
        val decay = exp(-damping * w * t)
        if (damping >= 1) return 1 - decay * (1 + w * t)
        val wd = w * sqrt(1 - damping * damping)
        return 1 - decay * (cos(wd * t) + damping * w / wd * sin(wd * t))
    }
}

/** Coming down from above the screen, a little past its place and back; opening from a small pill to its size a moment after, springing a little past it; and its content coming in. */
private val DROP = Spring(0.42f, 0.82f)
private val OPEN = Spring(0.5f, 0.66f)
private const val OPEN_AFTER = 0.08f
private const val SHOW_AFTER = 0.18f
private const val SHOW = 0.32f

/** When the song coming in takes over: a second after the song ending shows, at once on an island showing already, or a moment after one that was going opens again. */
private const val CROSS_AT = 1.45f
private const val CROSS_AGAIN = 0.1f
private const val CROSS_REOPENED = 0.4f

/** The move on: the song ending fading quickly as it slides away, and the one coming in once that has all but gone, sliding in to rest; the island swelling a little as they change, and taking the new song's width. */
private const val GO_FADE = 0.18f
private const val GO = 0.26f
private const val COME_AFTER = 0.12f
private const val COME = 0.4f
private const val COME_SLIDE = 0.5f
private const val SWELL = 0.5f
private val RESHAPE = Spring(0.5f, 0.78f)
private val CROSSING = maxOf(GO, COME_AFTER + COME_SLIDE, SWELL, RESHAPE.settles)

/** How long the song coming in shows, still, before the island goes. */
private const val STAY = 3f

/** Going: closing to the pill as its content goes, and back up. */
private const val HIDE = 0.18f
private val CLOSE = Spring(0.36f, 1f)
private const val RISE_AFTER = 0.08f
private const val RISE = 0.34f

/** Artwork come after its song showed fading in. */
private const val ART_FADE = 0.25f

/** Eases in (slow, then quicker): for what leaves. */
private fun easeIn(t: Float) = t.coerceIn(0f, 1f).let { it * it }

/** How the island looks at a moment of a change. */
private class Pose(
    /** How far it has come down, how far it has opened, how much of its content shows. */
    val drop: Float, val open: Float, val shown: Float,
    /** The song ending: how much of it shows, and how far it has slid away; the one coming in, and how far it has still to slide. */
    val from: Float, val fromSlide: Float, val to: Float, val toSlide: Float,
    /** Its width from the one song's to the other's, and how far it has swelled as they change. */
    val reshape: Float, val swell: Float,
)

/** A change's course: where the island was as it came (all 0 when there was none), and when the song coming in takes over. */
private class Course(val drop: Float = 0f, val open: Float = 0f, val shown: Float = 0f, val crossAt: Float = CROSS_AT) {
    val crossedAt = crossAt + CROSSING
    val leaveAt = crossedAt + STAY
    val goneAt = leaveAt + RISE_AFTER + RISE

    /** When what was still to come in has settled. */
    private val inBy = maxOf(
        if (drop < 1) DROP.settles else 0f,
        if (open != 1f) OPEN_AFTER * max(1 - open, 0f) + OPEN.settles else 0f,
        if (shown < 1) SHOW_AFTER * (1 - shown) + SHOW else 0f,
    )

    fun crossing(t: Float) = t >= crossAt && t < crossedAt

    fun pose(t: Float): Pose {
        fun toward(from: Float, x: Float) = from + (1 - from) * x
        val u = t - leaveAt
        val going = u >= 0
        val c = t - crossAt
        val swell = if (c in 0f..SWELL) sin(PI.toFloat() * c / SWELL) else 0f
        return Pose(
            if (going) 1 - easeIn((u - RISE_AFTER) / RISE) else toward(drop, DROP.at(t)),
            if (going) 1 - CLOSE.at(u) else toward(open, OPEN.at(t - OPEN_AFTER * max(1 - open, 0f))),
            if (going) 1 - easeInOut(u / HIDE) else toward(shown, easeOut((t - SHOW_AFTER * (1 - shown)) / SHOW)),
            1 - easeOut(c / GO_FADE), easeIn(c / GO),
            easeOut((c - COME_AFTER) / COME), 1 - easeOut((c - COME_AFTER) / COME_SLIDE),
            RESHAPE.at(c), swell * swell,
        )
    }

    /** Seconds from `t` until the island looks different: none while it moves. */
    fun stillFor(t: Float) = when {
        t < inBy || crossing(t) || t >= leaveAt -> 0f
        t < crossAt -> crossAt - t
        else -> leaveAt - t
    }
}

// ---- The island drawn ------------------------------------------------------------------

/** Its measures, in dp, as on the desktop. */
private const val HEIGHT = 56f
private const val PILL_W = 104f
private const val PILL_H = 30f
private const val TOP = 8f
private const val ART = 38f
private const val ART_RADIUS = 10f
private const val WORDS_GAP = 12f
private const val END = 22f
private const val MIN_WORDS = 96f
private const val MAX_WORDS = 260f
private const val SLIDE = 18f
private const val ART_SLIDE = 10f
private const val ART_SHRINK = 0.1f
private const val SWELL_W = 10f
private const val SWELL_H = 4f

/** Room for the shadow around it. */
private const val ROOM = 15f
private const val LINE_GAP = 1f

@SuppressLint("ViewConstructor")
private class IslandView(context: Context, from: Song, to: Song, private val onGone: () -> Unit) : View(context) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private val dp = resources.displayMetrics.density
    private val screen = resources.displayMetrics.widthPixels
    private val rest = statusBar() + TOP * dp

    private fun words(size: Float, weight: Int, level: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size * dp
        color = Color.rgb(level, level, level)
        typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, weight, false)
        else if (weight > 400) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
    }

    private val titles = words(14.5f, 600, 245)
    private val artists = words(12.5f, 400, 160)
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; setShadowLayer(12 * dp, 0f, 3 * dp, Color.argb(89, 0, 0, 0)) }

    /** A hairline lighter at its edge, to show it on black. */
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f; color = Color.argb(26, 255, 255, 255) }
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val standIn = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(43, 43, 48) }
    private val matrix = Matrix()

    /** A song made ready to draw: its words cut to the room there is, its artwork once that is here, and the island's width around it. */
    private inner class Side(song: Song) {
        private val most = min(MAX_WORDS, screen / dp - 24 - WORDS_X - END - SWELL_W) * dp
        val title = TextUtils.ellipsize(song.title, titles, most, TextUtils.TruncateAt.END).toString()
        val artist = TextUtils.ellipsize(song.artist, artists, most, TextUtils.TruncateAt.END).toString()
        val width = WORDS_X * dp + maxOf(titles.measureText(title), artists.measureText(artist), MIN_WORDS * dp) + END * dp
        var art: BitmapShader? = null
        private var artW = 0
        private var artH = 0

        /** When its artwork came, in the course's seconds; long ago for one there from the start. */
        var artAt = Float.NEGATIVE_INFINITY
        private var asked: Disposable? = null

        init {
            val url = song.art
            if (url != null) asked = SingletonImageLoader.get(context).enqueue(
                ImageRequest.Builder(context)
                    .data(if (url.startsWith("file:")) File(url.removePrefix("file:")) else url)
                    .size((ART * dp).toInt())
                    .scale(Scale.FILL)
                    .allowHardware(false)
                    .target(onSuccess = { came(it.toBitmap()) })
                    .build(),
            )
        }

        private fun came(bitmap: Bitmap) {
            artW = bitmap.width
            artH = bitmap.height
            art = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val t = now()
            // Fading in, if its song shows already.
            val seen = if (this === this@IslandView.from) t in 0.3f..course.crossAt + GO_FADE else this === this@IslandView.to && t >= course.crossAt + COME_AFTER
            artAt = if (seen) t else Float.NEGATIVE_INFINITY
            wake()
        }

        fun forget() {
            asked?.dispose()
        }

        fun fading(t: Float) = art != null && t - artAt < ART_FADE

        /** Drawn with its left end at `x` and its middle at `mid`, slid by `slide` of the way. */
        fun draw(canvas: Canvas, x: Float, mid: Float, alpha: Float, slide: Float, shrink: Float, t: Float) {
            if (alpha <= 0) return
            val a = (alpha * 255).toInt()
            val half = ART * dp / 2 * (1 - ART_SHRINK * shrink)
            val cx = x + (INSET + ART / 2 + slide * ART_SLIDE) * dp
            val r = ART_RADIUS * dp * (1 - ART_SHRINK * shrink)
            standIn.alpha = a
            canvas.drawRoundRect(cx - half, mid - half, cx + half, mid + half, r, r, standIn)
            art?.let { shader ->
                // Cut square from its middle.
                val k = half * 2 / min(artW, artH)
                matrix.setScale(k, k)
                matrix.postTranslate(cx - artW * k / 2, mid - artH * k / 2)
                shader.setLocalMatrix(matrix)
                picture.shader = shader
                picture.alpha = (a * easeInOut((t - artAt) / ART_FADE)).toInt()
                canvas.drawRoundRect(cx - half, mid - half, cx + half, mid + half, r, r, picture)
            }
            titles.alpha = a
            artists.alpha = a
            val wx = x + (WORDS_X + slide * SLIDE) * dp
            val (high, low) = titles.fontMetrics to artists.fontMetrics
            val (titleH, artistH) = high.descent - high.ascent to low.descent - low.ascent
            val top = mid - (titleH + LINE_GAP * dp + artistH) / 2
            canvas.drawText(title, wx, top - high.ascent, titles)
            canvas.drawText(artist, wx, top + titleH + LINE_GAP * dp - low.ascent, artists)
        }
    }

    private var started = SystemClock.uptimeMillis()
    private var course = Course()

    // Set one by one: artwork at hand comes while its side is being made.
    private var from: Side? = null
    private var to: Side? = null
    private var waiting: Song? = null
    private val next = Runnable { invalidate() }

    init {
        this.from = Side(from)
        this.to = Side(to)
    }

    private fun now() = (SystemClock.uptimeMillis() - started) / 1000f

    private fun statusBar(): Int {
        if (Build.VERSION.SDK_INT >= 30) {
            return windows.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
        }
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id != 0) resources.getDimensionPixelSize(id) else (24 * dp).toInt()
    }

    /** As wide as the island at its widest, and no more: touches under an overlay may be kept from the app there. */
    private fun room() = min((maxOf(from?.width ?: 0f, to?.width ?: 0f) * 1.12f + ROOM * 2 * dp).toInt(), screen)

    private fun params() = WindowManager.LayoutParams(
        room(), (rest + (HEIGHT * 1.12f + ROOM * 2) * dp).toInt(),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        title = "Native YTM"
        if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
    }

    fun open() {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        windows.addView(this, params())
        started = SystemClock.uptimeMillis()
    }

    /** Another change while the island shows: on to it from where the island is, once it has moved on to the one before. */
    fun changeTo(song: Song, next: Song) {
        val t = now()
        when {
            course.crossing(t) -> waiting = next
            t < course.crossAt -> {
                // Not moved on yet: on to this one instead.
                to?.forget()
                to = Side(next)
            }
            else -> {
                val pose = course.pose(t)
                from?.forget()
                from = to?.also { it.artAt = Float.NEGATIVE_INFINITY } ?: Side(song)
                val still = pose.drop >= 1 && pose.open == 1f && pose.shown >= 1
                course = Course(pose.drop, pose.open, pose.shown, if (still) CROSS_AGAIN else CROSS_REOPENED)
                started = SystemClock.uptimeMillis()
                to = Side(next)
            }
        }
        if (isAttachedToWindow) windows.updateViewLayout(this, params())
        wake()
    }

    private fun wake() {
        removeCallbacks(next)
        invalidate()
    }

    private fun gone() {
        removeCallbacks(next)
        from?.forget()
        to?.forget()
        // Not while it draws.
        post { if (isAttachedToWindow) windows.removeViewImmediate(this) }
        onGone()
    }

    /** The phone turned on its side: out of the way. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) finish()
    }

    private var finished = false
    private fun finish() {
        if (finished) return
        finished = true
        gone()
    }

    override fun onDraw(canvas: Canvas) {
        if (finished) return
        val t = now()
        val song = waiting
        if (song != null && !course.crossing(t)) {
            waiting = null
            post { if (!finished) changeTo(song, song) }
        }
        if (t >= course.goneAt) return finish()
        val (from, to) = (from ?: return) to (to ?: return)
        val pose = course.pose(t)
        val wide = from.width + (to.width - from.width) * pose.reshape
        val w = PILL_W * dp + (wide - PILL_W * dp) * pose.open + SWELL_W * dp * pose.swell
        val h = (PILL_H + (HEIGHT - PILL_H) * pose.open + SWELL_H * pose.swell) * dp
        val x = (width - w) / 2
        // Down from all above the screen, its shadow too.
        val y = rest - (1 - pose.drop) * (rest + (PILL_H + ROOM) * dp) - SWELL_H * dp * pose.swell / 2
        val r = h / 2
        canvas.drawRoundRect(x, y, x + w, y + h, r, r, body)
        canvas.drawRoundRect(x + 0.5f, y + 0.5f, x + w - 0.5f, y + h - 0.5f, r, r, edge)
        canvas.save()
        canvas.clipRect(x, y, x + w, y + h)
        from.draw(canvas, x, y + r, pose.shown * pose.from, -pose.fromSlide, pose.fromSlide, t)
        to.draw(canvas, x, y + r, pose.shown * pose.to, pose.toSlide, pose.toSlide, t)
        canvas.restore()

        // The next frame while something moves, none while it holds still.
        val still = if (from.fading(t) || to.fading(t) || waiting != null) 0f else course.stillFor(t)
        removeCallbacks(next)
        if (still <= 0) postInvalidateOnAnimation() else postDelayed(next, (still * 1000).toLong() + 1)
    }

    private companion object {
        /** How far in the artwork is from the island's end (and its top), and where the words start. */
        const val INSET = (HEIGHT - ART) / 2
        const val WORDS_X = INSET + ART + WORDS_GAP
    }
}
