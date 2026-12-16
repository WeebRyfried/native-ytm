package com.nativeytm.ui.lyrics

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import com.nativeytm.ui.easeEven
import com.nativeytm.ui.easeOut
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** How long after a scroll by hand the view takes over again. */
private const val HAND_SCROLL = 3.0

/** Lines light up this much before their time, as a line is read just before it is sung. */
internal const val LEAD = 0.2

/** How long the view glides to a new line, and a line takes to light. */
private const val GLIDE = 0.45f
private const val LIGHT = 0.35

/** How long a line takes to dim (or brighten) toward the view's edges as the view moves on. */
private const val EDGE_EASE = 0.5

/**
 * How lit a line (or its backing vocals) is at [position], 0 to 1: coming
 * in over [LIGHT] from its [time], and once [over], going out over [out]
 * seconds. By the song's own time, so it holds still while paused.
 */
internal fun light(time: Double, over: Double, position: Double, out: Float): Float {
    val on = if (position >= time) easeOut(((position - time) / LIGHT).toFloat()) else 0f
    val off = if (position >= over) easeEven(((position - over) / max(out, 0.01f)).toFloat()) else 0f
    return (on * (1 - off)).coerceIn(0f, 1f)
}

/**
 * Where everything in the lyrics is, moved on a frame at a time by [step]
 * and only then drawn: the view gliding after the lines being sung, and
 * each line's place in the fade at the view's edges.
 */
internal class Stage {
    /** Changes as anything moves: the drawing reads it, nothing else does. */
    var frame by mutableLongStateOf(0L)
        private set

    /** The line a finger is on. */
    var pressed by mutableIntStateOf(-1)

    var laid: LaidLyrics? = null
        private set
    private var coming: LaidLyrics? = null

    // Set from outside, before a [poke].
    var height = 0f
    var anchorAt = 0.36f
    var fade = 1f

    /** How much later than their own time the lines come. */
    var later = 0.0

    var tops = FloatArray(0)
        private set
    var heights = FloatArray(0)
        private set
    private var active = BooleanArray(0)

    /** How far each line is into the edges' fade: from, to, since when, and now. */
    private var edgeFrom = FloatArray(0)
    private var edgeTo = FloatArray(0)
    private var edgeSince = DoubleArray(0)
    var edge = FloatArray(0)
        private set

    /** Where the view is, and the glide it is on. */
    var offset = 0f
        private set
    private var from = 0f
    private var to = 0f
    private var since = 0.0
    private var placed = false
    private var total = 0f
    private var byHand = false
    private var handUntil = 0.0

    /** Where the song is, and when that was read. */
    private var at = 0.0
    private var readAt = 0.0
    private var playing = false

    /** Where it is for the lines, as they are moved. */
    var heard = 0.0
        private set

    /** Seconds until the picture next changes by itself. */
    var rest = 0.0
        private set
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Something changed: the next frame looks at it. */
    fun poke() {
        wake.trySend(Unit)
    }

    /** New lines (or the same at another width), taken with the next frame: the view glides on from where it is. */
    fun show(lyrics: LaidLyrics) {
        coming = lyrics
        poke()
    }

    private fun take(lyrics: LaidLyrics) {
        laid = lyrics
        val n = lyrics.lines.size
        if (tops.size == n) return
        tops = FloatArray(n)
        heights = FloatArray(n)
        active = BooleanArray(n)
        edgeFrom = FloatArray(n)
        edgeTo = FloatArray(n) { Float.NaN }
        edgeSince = DoubleArray(n)
        edge = FloatArray(n)
    }

    fun step(now: Double, position: Double, playing: Boolean) {
        val laid = coming ?: laid
        if (laid == null || laid.lines.isEmpty() || height <= 0f) {
            // Nothing to show yet: until there is.
            this.playing = false
            rest = Double.POSITIVE_INFINITY
            return
        }
        if (coming != null) take(laid)
        coming = null
        // Told now and then and reckoned between, it may step back by a hair: held instead.
        at = if (playing && this.playing && position < at && at - position < 0.08) at else position
        readAt = now
        this.playing = playing
        heard = at - later
        val sung = heard + LEAD
        val lines = laid.lines

        // Where each line sits. A break takes room only while it is the one playing.
        var y = 0f
        var middle = 0f
        var singing = 0
        for (i in lines.indices) {
            val line = lines[i]
            active[i] = line.line.time <= sung && sung < line.over
            val h = if (!line.line.isBreak) line.height else if (active[i]) laid.size * 0.9f else 0f
            tops[i] = y
            heights[i] = h
            if (active[i]) {
                middle += y + h / 2
                singing++
            }
            if (h > 0) y += h + laid.gap
        }
        total = y

        // Follow the lines being sung (the middle of them), unless scrolled by hand a moment ago.
        val target = (if (singing > 0) middle / singing else tops[0] + heights[0] / 2) - height * anchorAt
        if (!placed) {
            placed = true
            offset = target
            from = target
            to = target
        }
        if (byHand && now > handUntil) {
            byHand = false
            to = Float.NaN
        }
        var moving = false
        if (!byHand) {
            if (to.isNaN() || abs(target - to) > 0.5f) {
                from = offset
                to = target
                since = now
            }
            val g = ((now - since).toFloat() / GLIDE).coerceIn(0f, 1f)
            offset = from + (to - from) * easeOut(g)
            // Its last stretch is less than a pixel: there already.
            if (g < 1 && abs(to - offset) > 0.25f) moving = true else offset = to
        }

        var next = Double.POSITIVE_INFINITY
        for (i in lines.indices) {
            val line = lines[i]
            val time = line.line.time
            if (time > sung) next = min(next, time - sung)
            if (line.over > sung) next = min(next, line.over - sung)
            val h = heights[i]
            val top = tops[i] - offset
            if (h == 0f || top > height || top + h < 0) {
                // Out of view: placed afresh when it comes back.
                edgeTo[i] = Float.NaN
                continue
            }
            // Dimmed toward the edges by where the view is going, at a pace
            // of its own: the glide is quick, and would dim a line all at once.
            val bound = if (byHand) top else tops[i] - to
            if (ease(i, min(bound / fade, (height - bound - h) / fade).coerceIn(0f, 1f), now)) moving = true
            if (!playing) continue
            if (line.line.isBreak) {
                // The breathing is slow: twenty frames a second draw it as smoothly.
                next = min(next, 0.05)
                continue
            }
            val lit = light(time, line.over, sung, line.line.fade)
            if (lit > 0 && lit < 1) moving = true
            if (active[i] && line.mainSwept != null) next = min(next, line.mainSwept.words.wait(heard, line.mainSwept.perChar))
            if (line.backing != null) {
                val glow = light(time, line.backingOver, sung, line.line.backingFade)
                if (glow > 0 && glow < 1) moving = true
                if (line.backingOver > sung) next = min(next, line.backingOver - sung)
                if (glow > 0 && line.backingSwept != null) next = min(next, line.backingSwept.words.wait(heard, line.backingSwept.perChar))
            }
        }
        if (!playing) next = Double.POSITIVE_INFINITY
        if (byHand) next = min(next, handUntil - now)
        rest = if (moving) 0.0 else next
        frame++
    }

    /** Moves line [i]'s place in the edges' fade toward [target], at once while scrolled by hand. Whether it is still on its way. */
    private fun ease(i: Int, target: Float, now: Double): Boolean {
        fun at() = edgeFrom[i] + (edgeTo[i] - edgeFrom[i]) * easeEven(((now - edgeSince[i]) / EDGE_EASE).toFloat())
        if (byHand || edgeTo[i].isNaN()) {
            edgeFrom[i] = target
            edgeTo[i] = target
            edgeSince[i] = now
        } else if (abs(edgeTo[i] - target) > 1e-3f) {
            edgeFrom[i] = at()
            edgeTo[i] = target
            edgeSince[i] = now
        }
        edge[i] = at()
        return abs(edge[i] - edgeTo[i]) > 1e-4f
    }

    /** Waits out [rest], or until something happens: [position] is looked at now and then, for a seek. */
    suspend fun wait(position: () -> Double) {
        val until = now() + rest
        while (true) {
            val left = until - now()
            if (left <= 0) return
            // Paused, only a [poke] changes anything.
            val most = if (playing) min(left, 0.1) else left
            val poked = if (most.isInfinite()) wake.receive() else withTimeoutOrNull((most * 1000).toLong().coerceAtLeast(1)) { wake.receive() }
            if (poked != null || playing && abs(position() - (at + now() - readAt)) > 0.15) return
        }
    }

    /** Scrolled by [delta] pixels; how much of it there was room for. */
    fun scroll(delta: Float): Float {
        val anchor = height * anchorAt
        val before = offset
        offset = (before - delta).coerceIn(-anchor, max(total - anchor, -anchor))
        hold()
        return before - offset
    }

    /** A hand is on it: not followed for a while. */
    fun hold() {
        byHand = true
        handUntil = now() + HAND_SCROLL
        poke()
    }

    /** Back to following, from where it is. */
    fun follow() {
        byHand = false
        to = Float.NaN
        poke()
    }

    /** The line (not a break) at [y] of the view; -1 for none. */
    fun lineAt(y: Float): Int {
        val laid = laid ?: return -1
        val around = laid.gap / 2
        return laid.lines.indices.firstOrNull { i ->
            heights[i] > 0 && !laid.lines[i].line.isBreak && y + offset >= tops[i] - around && y + offset <= tops[i] + heights[i] + around
        } ?: -1
    }

    /** Where the footer goes, under the last line. */
    val footerTop get() = total - offset + (laid?.gap ?: 0f)

    /** How much of the break at [i] has gone. */
    fun through(i: Int): Double {
        val lines = laid?.lines ?: return 0.0
        val time = lines[i].line.time
        val next = lines.getOrNull(i + 1)?.line?.time ?: (time + 4)
        return (heard + LEAD - time) / max(next - time, 0.5)
    }

    /** The frame clock's time, in seconds. */
    private fun now() = System.nanoTime() / 1e9
}
