package com.nativeytm

import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioTrack
import android.os.Looper
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.nativeytm.core.Core
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/** An output that takes sound no faster than it would be heard, and listens to it. */
@Implements(AudioTrack::class)
class Speaker : ShadowAudioTrack() {
    @Implementation
    fun write(audioData: FloatArray, offsetInFloats: Int, sizeInFloats: Int, writeMode: Int): Int {
        Thread.sleep(10)
        frames.addAndGet(sizeInFloats / 2L)
        for (s in audioData) loudest = maxOf(loudest, abs(s))
        return sizeInFloats
    }

    companion object {
        val frames = AtomicLong()
        @Volatile var loudest = 0f
    }
}

/**
 * The real app against the real YouTube Music, on this PC: what it shows,
 * saved as pictures. `-Dytm.script=FILE` picks the steps, apart by semicolons.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi", shadows = [Speaker::class])
class Screens {
    private val rule = createAndroidComposeRule<MainActivity>()

    /** A phone in a hand: touched, so nothing takes the focus as it opens. */
    private val size = System.getProperty("ytm.size")

    private val touched = object : ExternalResource() {
        override fun before() {
            size?.let { RuntimeEnvironment.setQualifiers(it) }
            InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        }
    }

    @get:Rule val rules: RuleChain = RuleChain.outerRule(touched).around(rule)

    private val out = File(System.getProperty("ytm.shots") ?: "build/shots").apply { mkdirs() }

    /** Lets the app run for [ms] of real time. */
    private fun run(ms: Long) {
        rule.mainClock.autoAdvance = false
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            rule.mainClock.advanceTimeBy(32)
            Thread.sleep(16)
        }
    }

    private fun until(what: String, ms: Long = 25_000, done: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!done()) {
            if (System.currentTimeMillis() > end) return println("!! gave up waiting for $what")
            run(100)
        }
    }

    private fun shot(name: String) {
        run(1200)
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        // Dialogs and menus are windows of their own, over the app's.
        val over = ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        fun draw() {
            bitmap.eraseColor(0)
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            for (dialog in over) {
                canvas.drawColor(0x99000000.toInt())
                canvas.save()
                canvas.translate((view.width - dialog.width) / 2f, (view.height - dialog.height) / 2f)
                dialog.draw(canvas)
                canvas.restore()
            }
        }
        // What fades in starts to as it is first drawn.
        repeat(3) { draw(); run(300) }
        draw()
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
        println("shot $name: ${view.width} by ${view.height}")
    }

    private fun page(key: String) = until(key) { Core.page.value.run { this.key.startsWith(key) && state != "loading" } }

    @Test
    fun tour() {
        com.nativeytm.core.Native.online(true)
        val steps = (File(System.getProperty("ytm.script") ?: "").takeIf { it.isFile }?.readText() ?: "home").trim().split(";")
        for ((i, step) in steps.withIndex()) {
            val name = "%02d-%s".format(i, step.replace(Regex("[^A-Za-z0-9]+"), "-").take(40))
            when {
                step == "home" -> page("home")
                step == "play" -> {
                    Core.send("PlaySong", "query" to "Pretender Official HIGE DANdism", "artist" to null)
                    until("sound") { Speaker.loudest > 0.01f }
                }
                step == "full" -> Core.send("FullView", true)
                step == "lyrics" -> {
                    Core.send("ShowSidePanel", "Lyrics")
                    until("lyrics") { Core.lyrics.value.state !in listOf("loading") }
                }
                step == "tap search" -> rule.onNodeWithContentDescription("Search").performClick()
                step.startsWith("search ") -> {
                    Core.send("Search", step.drop(7))
                    until("results") { Core.search.value.run { state != "loading" && sections != null } }
                }
                // The first album, artist, playlist… found, or on the page.
                step.startsWith("open ") -> {
                    val kind = com.nativeytm.core.Kind.valueOf(step.drop(5))
                    val sections = Core.search.value.sections.orEmpty() + Core.page.value.page?.sections.orEmpty()
                    val item = sections.flatMap { it.items }.firstOrNull { it.kind == kind && it.target != null }
                    if (item == null) println("!! no $kind") else {
                        val before = Core.page.value.key
                        Core.send("Open", item.target!!)
                        until("page") { Core.page.value.run { key != before && state != "loading" } }
                    }
                }
                // A tap on the first thing showing this text.
                step.startsWith("taptext ") -> rule.onAllNodes(androidx.compose.ui.test.hasText(step.drop(8), substring = true))[0].performClick()
                // A tap on the first thing so called.
                step.startsWith("tap ") -> rule.onAllNodes(androidx.compose.ui.test.hasContentDescription(step.drop(4), substring = true))[0].performClick()
                step.startsWith("wait ") -> run(step.drop(5).toLong())
                // A finger put down at X Y (as parts of the screen) and moved down by PIXELS, still held.
                step.startsWith("drag ") -> {
                    val (x, y, by) = step.drop(5).split(" ").map(String::toFloat)
                    rule.onRoot().performTouchInput {
                        down(androidx.compose.ui.geometry.Offset(width * x, height * y))
                        repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(0f, by / 10)) }
                    }
                }
                // The same, moved across.
                step.startsWith("pull ") -> {
                    val (x, y, by) = step.drop(5).split(" ").map(String::toFloat)
                    rule.onRoot().performTouchInput {
                        down(androidx.compose.ui.geometry.Offset(width * x, height * y))
                        repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(by / 10, 0f)) }
                    }
                }
                // The finger lifted.
                step == "up" -> rule.onRoot().performTouchInput { up() }
                // Anything else is a message for the engine, as it is.
                else -> com.nativeytm.core.Native.dispatch(step)?.let { println("refused: $it") }
            }
            if (!step.startsWith("wait ")) shot(name)
        }
        val p = Core.player.value
        println("playing ${p.title} / ${p.artist}: ${p.quality}, at %.1f s; heard ${Speaker.frames.get()} frames, loudest ${Speaker.loudest}".format(Core.position()))
    }
}
