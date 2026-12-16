package com.nativeytm.ui.lyrics

import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nativeytm.core.LyricLine
import com.nativeytm.core.LyricView
import com.nativeytm.core.Ruby
import com.nativeytm.core.Voice
import com.nativeytm.ui.bold
import com.nativeytm.ui.medium
import com.nativeytm.ui.regular
import com.nativeytm.ui.semibold
import kotlin.math.max
import kotlin.math.min

// The lyrics laid out: once per song, source, width and size, not every
// frame. All in pixels.

/** A row of the desktop's text is this many times its size tall. */
private const val ROW = 1.21f

/** Half of the stretch of time the sweep is smoothed over, in seconds. */
private const val SMOOTH = 0.1

/** A reading: where it is drawn, from the line's top left, and the character its word starts at. */
internal class Reading(val text: TextLayoutResult, val x: Float, val y: Float, val at: Int)

/** A line laid out, with the readings over it. */
internal class LaidText(val text: TextLayoutResult, val readings: List<Reading>) {
    val height get() = text.size.height.toFloat()
}

/** Words' times, and the characters each covers in its line's text. */
internal class Spans(words: List<List<Double>>) {
    private val start = DoubleArray(words.size) { words[it][0] }
    private val end = DoubleArray(words.size) { words[it][1] }
    private val from = DoubleArray(words.size) { words[it][2] }
    private val to = DoubleArray(words.size) { words[it][3] }

    /**
     * How far through the text the singing is at [time], in characters,
     * averaged over [SMOOTH] either side: followed word by word as given,
     * the edge would change speed all at once between words, a quick word a
     * jump. Worked out exactly, so seeking is followed at once.
     */
    fun sung(time: Double) = ((area(time + SMOOTH) - area(time - SMOOTH)) / (2 * SMOOTH)).toFloat().coerceIn(0f, to.last().toFloat())

    /** How far it is, summed over time, from the first word's start up to [time]. */
    private fun area(time: Double): Double {
        var area = 0.0
        var level = 0.0
        var at = start[0]
        for (i in start.indices) {
            val begins = max(start[i], at)
            // Held where the last word ended, until this one starts.
            if (time <= begins) return area + level * max(time - at, 0.0)
            area += level * (begins - at)
            if (time < end[i]) {
                val into = time - begins
                val now = from[i] + (to[i] - from[i]) * into / (end[i] - begins)
                return area + (from[i] + now) / 2 * into
            }
            val long = max(end[i] - begins, 0.0)
            area += (from[i] + to[i]) / 2 * long
            level = to[i]
            at = begins + long
        }
        return area + level * max(time - at, 0.0)
    }

    /**
     * When the sweep next needs a frame, in seconds from [time]: while a
     * word is sung, once its edge has moved a pixel ([perChar] pixels a
     * character); between words, when the next begins; never, once all are.
     */
    fun wait(time: Double, perChar: Float): Double {
        for (i in start.indices) {
            if (time < start[i] - SMOOTH) return start[i] - SMOOTH - time
            if (time < end[i] + SMOOTH) {
                val speed = (to[i] - from[i]) / max(end[i] - start[i], 0.01) * perChar
                return min(1.0 / max(speed, 1.0), 0.25)
            }
        }
        return Double.POSITIVE_INFINITY
    }
}

/** Text timed by the word: its spans, and where each character is. */
internal class Swept(val text: TextLayoutResult, val words: Spans) {
    val length = text.layoutInput.text.length
    private val boxes = FloatArray(length * 4).also { text.multiParagraph.fillBoundingBoxes(TextRange(0, length), it, 0) }

    /** How wide a character is, on average. */
    val perChar = (0 until text.lineCount).sumOf { (text.getLineRight(it) - text.getLineLeft(it)).toDouble() }.toFloat() / length

    fun rightToLeft(at: Int) = text.getBidiRunDirection(at) == ResolvedTextDirection.Rtl

    /** Where the singing is across its row: [part] of the way through the character [at]. */
    fun edge(at: Int, part: Float): Float {
        val (left, right) = boxes[at * 4] to boxes[at * 4 + 2]
        return if (rightToLeft(at)) right + (left - right) * part else left + (right - left) * part
    }
}

/** A synced line laid out: the words, the backing vocals and the translation under them. */
internal class LaidLine(
    val line: LyricLine,
    val voice: Voice,
    val main: LaidText?,
    val mainSwept: Swept?,
    val backing: TextLayoutResult?,
    val backingSwept: Swept?,
    val backingY: Float,
    val translation: TextLayoutResult?,
    val translationY: Float,
    val height: Float,
) {
    val over = line.over ?: Double.POSITIVE_INFINITY

    /** Backing vocals stay lit while their line is, and for as long as they are sung after it. */
    val backingOver = max(over, (line.backingOver ?: line.time) + LEAD)
}

internal class LaidLyrics(val lines: List<LaidLine>, val size: Float, val gap: Float, val footer: TextLayoutResult?)

/** Lays text out; on any thread. */
internal class Layer(private val measurer: TextMeasurer, private val density: Density, private val width: Int) {
    private fun lay(text: String, style: TextStyle, align: TextAlign = TextAlign.Left) = measurer.measure(
        text,
        style.copy(textAlign = align),
        overflow = TextOverflow.Visible,
        constraints = Constraints(minWidth = width, maxWidth = width),
    )

    private fun TextStyle.rows(by: Float = ROW) = copy(lineHeight = fontSize * by)

    /** A line, with room above each row for the readings of its words. */
    fun line(text: String, font: TextStyle, readings: List<Ruby>, kana: Boolean, align: TextAlign = TextAlign.Left): LaidText {
        if (readings.isEmpty() || text.isEmpty()) return LaidText(lay(text, font.rows(), align), emptyList())
        val share = if (kana) 0.44f else 0.4f
        val size = with(density) { font.fontSize.toPx() }
        val small = size * share
        val lift = small * 1.3f
        // The room goes over the words: each row sits at its own foot.
        val laid = lay(
            text,
            font.rows(ROW + share * 1.3f).copy(lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Bottom, LineHeightStyle.Trim.None)),
            align,
        )
        val placed = readings.filter { it.start < it.end && it.end <= text.length }.map { ruby ->
            val row = laid.getLineForOffset(ruby.start)
            val first = laid.getBoundingBox(ruby.start)
            // A word broken over two rows has its reading over its first part.
            val right = if (laid.getLineForOffset(ruby.end - 1) == row) laid.getBoundingBox(ruby.end - 1).right else first.left + size
            val room = right - first.left + size * 0.35f
            fun said(px: Float) =
                measurer.measure(ruby.text, medium(1.0).copy(fontSize = with(density) { px.toSp() }).rows(), softWrap = false, maxLines = 1)
            var over = said(small)
            // Too long for its word: a little smaller, so neighbours stay apart.
            if (over.size.width > room) over = said(max(small * room / over.size.width, small * 0.72f))
            val middle = laid.multiParagraph.getLineBaseline(row) - size * 0.969f - lift / 2
            Reading(over, (first.left + right - over.size.width) / 2, middle - over.size.height / 2f, ruby.start)
        }
        return LaidText(laid, placed)
    }

    /** Synced lyrics, in letters of [size] sp. */
    fun lyrics(view: LyricView, size: Double, big: Boolean, kana: Boolean): LaidLyrics {
        val px = with(density) { size.sp.toPx() }
        val lines = view.lines.map { line ->
            val voice = Voice.of(line.voice)
            val align = when (voice) {
                Voice.First -> TextAlign.Left
                Voice.Second, Voice.Third -> TextAlign.Right
                Voice.Together -> TextAlign.Center
            }
            val main = if (line.text.isEmpty()) null else line(line.text, bold(size), if (big) line.readings else emptyList(), kana, align)
            var height = main?.height ?: 0f
            var backingY = 0f
            val backing = if (line.backing.isEmpty()) null else lay(line.backing, semibold(size * 0.62).rows(), align).also {
                backingY = height + if (height > 0) px * 0.12f else 0f
                height = backingY + it.size.height
            }
            var translationY = 0f
            val translation = if (line.isBreak) null else line.translation?.let { said ->
                lay(said, medium(size * 0.5).rows(), align).also {
                    translationY = height + px * 0.18f
                    height = translationY + it.size.height
                }
            }
            val mainSwept = if (main != null && line.words.isNotEmpty()) Swept(main.text, Spans(line.words)) else null
            // Swept as sung only when the line is timed by the word.
            val backingSwept = if (mainSwept != null && backing != null && line.backingWords.isNotEmpty()) Swept(backing, Spans(line.backingWords)) else null
            LaidLine(line, voice, main, mainSwept, backing, backingSwept, backingY, translation, translationY, height)
        }
        val gap = with(density) { (if (big) 26 * size / 32 else 16.0).dp.toPx() }
        return LaidLyrics(lines, px, gap, view.footer?.let { lay(it, regular(12.5)) })
    }
}
