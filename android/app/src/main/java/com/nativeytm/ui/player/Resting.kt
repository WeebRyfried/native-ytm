package com.nativeytm.ui.player

import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/** How long after the last touch (or a mouse's move) they go. */
private const val REST = 2500L

/** What goes away in the full player while nothing touches it, as on the desktop: the arrow, and the tabs' names. */
internal class Resting {
    var awake by mutableStateOf(true)
    private var last = 0L
    private var pressed = false

    /** The touch going on brought them back: it is not also a tap on one. */
    private var waking = false
    lateinit var alpha: State<Float>

    fun touch() {
        last = SystemClock.uptimeMillis()
        awake = true
    }

    /** Until nothing has touched it for a while. */
    suspend fun rest() {
        while (true) {
            val left = last + REST - SystemClock.uptimeMillis()
            if (left <= 0 && !pressed) break
            delay(left.coerceAtLeast(200))
        }
        awake = false
    }

    /** On the whole player: any touch counts, whoever takes it. */
    val watched = Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                if (!pressed && changes.any { it.changedToDownIgnoreConsumed() }) waking = !awake
                pressed = changes.any { it.pressed }
                touch()
            }
        }
    }

    /** On what goes away. Its place is kept. */
    val shown = Modifier.graphicsLayer { alpha = this@Resting.alpha.value }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                if (waking) changes.forEach { it.consume() }
            }
        }
    }
}

@Composable
internal fun rememberResting(open: Boolean): Resting {
    val context = LocalContext.current
    // For a screen reader they stay.
    val spoken = remember { context.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled }
    val resting = remember { Resting() }
    resting.alpha = animateFloatAsState(if (resting.awake) 1f else 0f, tween(if (resting.awake) 180 else 450), label = "resting")
    LaunchedEffect(open) { resting.touch() }
    LaunchedEffect(open, resting.awake) { if (open && resting.awake && !spoken) resting.rest() }
    return resting
}
