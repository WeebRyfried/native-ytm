package com.nativeytm.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.nativeytm.core.Core
import com.nativeytm.core.PlayerState
import com.nativeytm.ui.Art
import com.nativeytm.ui.black
import com.nativeytm.ui.easeOut
import com.nativeytm.ui.look
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.exp

// The artwork as a deck of cards (src/ui/now_playing.rs). Near a song's end
// the next one's artwork peeks out from behind it; as the next song comes
// in, its card comes to the front while this one slides away and fades, in
// time with the crossfade. Going back, the card before slides in on top
// instead. Here a finger can deal it too.

/** How long before the next song comes in its artwork starts to peek out from behind this one's, in seconds. */
private const val PEEK_LEAD = 8.0

/** How long the card behind takes to slide out, or back in. */
private const val PEEK_SECS = 0.9f

/** The card behind, to the size of the one in front... */
private const val BEHIND = 0.9f

/** ...poking out by this much of it... */
private const val POKE = 0.2f

/** ...and this much darker. */
private const val DIM = 0.35f

/** How far the card going slides away, of its size: clear of the one coming forward, so it never shows through it. */
private const val SLIDE = 1.05f

/** A turn with no crossfade to keep time with: a skip, a gapless change. */
private const val TURN_SECS = 0.6f

/** Eases in and out, for the deck's moves. */
internal fun smooth(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * t * (t * (t * 6 - 15) + 10)
}

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

private sealed interface Clock {
    /** In time with the crossfade: the song coming in, from its second [from], over [overlap] seconds. */
    class Music(val from: Double, val overlap: Double) : Clock

    /** On its own, from [since]. */
    class Wall(val since: Double) : Clock
}

@Stable
private class Swap(
    /** The artwork of the card going. */
    val leaving: String?,
    /** The next came forward; otherwise the one before came back. */
    val forward: Boolean,
    /** How far out the card coming forward already was. */
    val peeked: Float,
    /** How far a finger had pulled the card going. */
    val pulled: Float,
    val clock: Clock,
) {
    /** How far along, from 0 to 1, never going back. */
    var t by mutableFloatStateOf(0f)
}

internal enum class Card { Behind, Last, Front, Leaving }

/** Where a card is: its left edge beside the artwork's place, its size, how much darker it is, how much it shows. */
internal class Spot(val x: Float, val side: Float, val dim: Float, val alpha: Float)

@Stable
internal class Deck {
    /** The entry in front, by uid, and its artwork. */
    private var front: Long? = null
    private var frontUrl by mutableStateOf<String?>(null)

    /** The front's artwork changing under it, as when it arrives late: the last one, and how far the new one has faded in. */
    private var lastUrl by mutableStateOf<String?>(null)
    private var settled by mutableFloatStateOf(1f)
    private var arrivedAt = Double.NEGATIVE_INFINITY

    /** The entry behind, its artwork, and how far out it is (0 to 1). */
    private var behind: Long? = null
    private var behindUrl by mutableStateOf<String?>(null)
    private var peek by mutableFloatStateOf(0f)

    private var swap by mutableStateOf<Swap?>(null)

    /** How far a finger has pulled the front card, in pixels, and whether it still holds it or has asked for the song that way. */
    private var pull by mutableFloatStateOf(0f)
    private var held = false
    private var asked = false
    private var waitUntil = 0.0

    /** The artwork's size, and the room to its left and right for the card that peeks out, in pixels: told by whoever lays it out. */
    var size by mutableFloatStateOf(1f)
    var left = 0f
    var right = 0f
    var at: LayoutCoordinates? = null

    /** How far the turn to the song playing is; null while none goes on. */
    val turning get() = swap?.let { smooth(it.t) }

    // ---- A finger on it ----------------------------------------------------------

    fun pull(by: Float) {
        held = true
        pull += by
    }

    /** Let go: with [skips], it waits for the song that way. */
    fun letGo(skips: Boolean) {
        held = false
        asked = skips
    }

    /** How far out the card behind is for being uncovered by the finger. */
    private fun uncovered() = (-pull / (size * 0.5f)).coerceIn(0f, 1f)

    // ---- Moved on, frame by frame ------------------------------------------------

    /** Moves on to this frame: how many milliseconds until there is more to do (0: the next one), or null for nothing until something changes. */
    fun deal(player: PlayerState, now: Double, dt: Float): Long? {
        val url = player.track?.thumbnail
        val uid = player.uid
        if (front != null && uid != front) {
            // Back one: the song that was in front comes after this one again.
            val entries = Core.queue.value.entries
            val was = entries.indexOfFirst { it.uid == front }
            val back = behind != uid && was > 0 && entries.indexOfFirst { it.uid == uid } + 1 == was
            val blend = player.blend
            val clock = if (blend != null && !back && blend.token == player.token && blend.overlap >= 0.5) Clock.Music(blend.from, blend.overlap) else Clock.Wall(now)
            val peeked = if (behind == uid) maxOf(peek, uncovered()) else 0f
            // The same artwork (the next song of one album): nothing to turn,
            // but for a finger's pull.
            if (frontUrl != url || pull != 0f) {
                swap = Swap(frontUrl, !back, peeked, pull, clock)
                pull = 0f
            }
            waitUntil = 0.0
            asked = false
            behind = null
            behindUrl = null
            peek = 0f
        }
        val first = front == null
        front = uid
        if (frontUrl != url) {
            lastUrl = if (swap != null || first) null else frontUrl
            frontUrl = url
            arrivedAt = if (first) Double.NEGATIVE_INFINITY else now
        } else if (swap != null) lastUrl = null
        settled = easeOut(((now - arrivedAt) / 0.38).coerceIn(0.0, 1.0).toFloat())
        if (settled >= 1f) lastUrl = null

        swap?.let { swap ->
            val t = when (val clock = swap.clock) {
                // Sought back out of the crossfade: it is over.
                is Clock.Music -> Core.position().let { if (it < clock.from - 0.5) 1f else ((it - clock.from) / clock.overlap).toFloat() }
                is Clock.Wall -> ((now - clock.since) / TURN_SECS).toFloat()
            }
            swap.t = maxOf(swap.t, t.coerceIn(0f, 1f))
            if (swap.t >= 1f) this.swap = null
        }

        // The card behind comes out once the next song is a few seconds
        // off: where the crossfade has it come in, or else at the end.
        var out = false
        val coming = player.coming
        if (coming != null) {
            if (behind != coming.uid) {
                behind = coming.uid
                peek = 0f
            }
            behindUrl = coming.track.thumbnail
            val comesIn = player.blend?.takeIf { it.token == coming.token }?.at ?: player.duration
            if (comesIn != null) {
                val left = comesIn - Core.position()
                out = left <= PEEK_LEAD && swap == null && behindUrl != frontUrl
            }
        } else if (peek == 0f) {
            // Nothing after this: the card behind goes back in, and away.
            behind = null
            behindUrl = null
        }
        val step = dt / PEEK_SECS
        val before = peek
        peek = if (out) minOf(peek + step, 1f) else maxOf(peek - step, 0f)

        // Let go and not skipped (or nothing there to skip to): back into place.
        if (asked) {
            asked = false
            waitUntil = now + 0.7
        }
        if (!held && pull != 0f && now >= waitUntil) {
            pull *= exp(-dt * 14)
            if (abs(pull) < 1f) pull = 0f
        }

        val swap = swap
        return when {
            swap != null -> if (swap.clock is Clock.Music && !player.moving) 100 else 0
            settled < 1f || peek != before || out && peek < 1f || pull != 0f -> 0
            player.moving && coming != null -> 300
            else -> null
        }
    }

    /** While anything moves, or soon may. */
    suspend fun run(player: () -> PlayerState) {
        var last: Double? = null
        while (true) {
            val wait = withFrameNanos { nanos ->
                val now = nanos / 1e9
                val dt = (now - (last ?: now)).coerceIn(0.0, 0.1).toFloat()
                last = now
                deal(player(), now, dt)
            }
            when (wait) {
                0L -> {}
                null -> snapshotFlow { pull != 0f }.first { it }
                else -> withTimeoutOrNull(wait) { snapshotFlow { pull != 0f }.first { it } }
            }
        }
    }

    // ---- Where the cards are -------------------------------------------------------

    // The card behind pokes out to the right. The deck stays about where the
    // artwork was: the front card moves left to make room.
    private fun wanted() = minOf(size * POKE, left + right)
    private fun shift() = maxOf(wanted() * 0.5f, wanted() - right).coerceAtMost(left)
    private fun frontAt(q: Float) = -shift() * q
    private fun behindAt(q: Float, front: Float = frontAt(q)) = front + size + minOf(wanted(), right + shift()) * q - size * BEHIND

    /** How far the front card has moved over, for the titles to keep to it. */
    fun moved() = if (swap == null) frontAt(smooth(peek)) else 0f

    fun spot(card: Card): Spot {
        val swap = swap
        return when (card) {
            Card.Behind -> {
                val q = smooth(maxOf(peek, uncovered()))
                Spot(behindAt(q, frontAt(smooth(peek))), size * BEHIND, DIM, q)
            }
            Card.Last -> Spot(frontAt(smooth(peek)) + pull, size, 0f, 1f - settled)
            Card.Front -> if (swap == null) {
                // Artwork arriving late settles from a touch smaller.
                val inset = size * 0.015f * (1f - settled)
                Spot(frontAt(smooth(peek)) + pull + inset, size - inset * 2, 0f, if (lastUrl != null) settled else 1f)
            } else if (swap.forward) {
                // The card behind comes forward and brightens...
                val e = smooth(swap.t)
                Spot(lerp(behindAt(smooth(swap.peeked)), 0f, e), lerp(size * BEHIND, size, e), DIM * (1f - e), 1f)
            } else {
                // Back: the card before slides in on top from the left...
                val e = smooth(swap.t)
                val small = 1f - 0.06f * (1f - e)
                Spot(-size * SLIDE * (1f - e) + size * (1f - small) / 2, size * small, 0f, smooth(swap.t / 0.5f))
            }
            Card.Leaving -> if (swap == null) Spot(0f, size, 0f, 0f) else if (swap.forward) {
                // ...and the one in front is dealt off to the left, fading
                // once it is clear.
                val e = smooth(swap.t)
                val small = 1f - 0.06f * e
                val from = if (swap.pulled != 0f) swap.pulled else frontAt(smooth(swap.peeked))
                Spot(lerp(from, 0f, e) - size * SLIDE * e + size * (1f - small) / 2, size * small, 0f, 1f - smooth((swap.t - 0.45f) / 0.5f))
            } else {
                // ...and the one that was in front goes behind it.
                val e = smooth(swap.t)
                Spot(lerp(swap.pulled, behindAt(0f), e), lerp(size, size * BEHIND, e), DIM * e, 1f)
            }
        }
    }

    /** The cards there are, from the bottom up. */
    fun cards(): List<Pair<Card, String?>> {
        val swap = swap
        val front = Card.Front to frontUrl
        if (swap != null) return (Card.Leaving to swap.leaving).let { if (swap.forward) listOf(front, it) else listOf(it, front) }
        return buildList {
            // There from the start, unseen, so a finger uncovers the next
            // song's artwork and not the wait for it.
            if (behindUrl != null && (behindUrl != frontUrl || pull < 0f)) add(Card.Behind to behindUrl)
            if (lastUrl != null) add(Card.Last to lastUrl)
            add(front)
        }
    }
}

/** A deck that follows the song playing for as long as it is shown. */
@Composable
internal fun rememberDeck(player: PlayerState): Deck {
    val deck = remember { Deck() }
    val now by rememberUpdatedState(player)
    LaunchedEffect(player.uid, player.track?.thumbnail, player.moving, player.position, player.coming, player.blend, player.duration) { deck.run { now } }
    return deck
}

/** The deck drawn where the artwork goes: a square. */
@Composable
internal fun DeckView(deck: Deck, modifier: Modifier = Modifier) = BoxWithConstraints(
    modifier.onSizeChanged { deck.size = it.width.toFloat().coerceAtLeast(1f) }.onGloballyPositioned { deck.at = it },
) {
    val side = maxWidth
    val shape = RoundedCornerShape(12.dp)
    val shadow = Shadow(radius = 40.dp, color = black(150), offset = DpOffset(0.dp, 18.dp))
    // Each card keeps its picture as it changes places (two of one album
    // told apart by how many are above).
    val cards = deck.cards()
    for ((i, at) in cards.withIndex()) key(at.second, cards.drop(i + 1).count { it.second == at.second }) {
        val (card, url) = at
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val spot = deck.spot(card)
                transformOrigin = TransformOrigin(0f, 0.5f)
                translationX = spot.x
                scaleX = spot.side / deck.size
                scaleY = scaleX
            },
        ) {
            // The shadow reaches past its card: it fades by itself, for a
            // layer that fades is cut at its edges.
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    alpha = deck.spot(card).alpha
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }.dropShadow(shape, shadow),
            )
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = deck.spot(card).alpha }.clip(shape).background(look.surface).drawWithContent {
                    drawContent()
                    val dim = deck.spot(card).dim
                    if (dim > 0f) drawRect(Color.Black, alpha = dim)
                },
            ) { Art(url, Modifier.fillMaxSize(), radius = 0.dp, size = side) }
        }
    }
}
