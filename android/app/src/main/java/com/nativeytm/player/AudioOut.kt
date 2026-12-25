package com.nativeytm.player

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import com.nativeytm.core.Native
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The phone's output: a thread that asks the engine for each block to be
 * heard and writes it to an [AudioTrack], which moves between the speaker,
 * headphones and Bluetooth by itself. While paused the track is paused and
 * the thread sleeps.
 */
object AudioOut {
    /** AudioDeviceInfo's TYPE_BLE_HEADSET, _SPEAKER and _BROADCAST are newer than the oldest Android the app runs on. */
    private val BLUETOOTH = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 23, 26, 27, 30)

    /** A Bluetooth output's delay, when it does not tell. */
    private const val USUAL = 0.2

    /** The rate the phone mixes at, so nothing is resampled twice. */
    val rate: Int = AudioTrack.getNativeOutputSampleRate(android.media.AudioManager.STREAM_MUSIC).takeIf { it in 8_000..192_000 } ?: 48_000

    /** 10 ms at a time. */
    private val frames = rate / 100

    private val lock = Object()
    private var playing = false
    private var thread: Thread? = null

    /** How much later than a wired output a Bluetooth one is heard, in seconds: 0 for any other. */
    val bluetoothDelay: StateFlow<Double> get() = delay.asStateFlow()
    private val delay = MutableStateFlow(0.0)
    private val stamp = AudioTimestamp()

    fun play() = synchronized(lock) {
        playing = true
        if (thread == null) thread = Thread(::run, "audio").apply { start() }
        lock.notifyAll()
    }

    fun pause() = synchronized(lock) {
        playing = false
        lock.notifyAll()
    }

    private fun open(): AudioTrack {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val least = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        // A tenth of a second, as on the desktop, unless the phone wants more.
        val bytes = maxOf(least, rate / 10 * 2 * Float.SIZE_BYTES)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(format)
            .setBufferSizeInBytes(bytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    /**
     * How long after [written] frames were handed over the last is heard,
     * past the track's own buffer, as the phone tells it (with the
     * headphones' own delay, where they report it). Where it does not say,
     * or says less than Bluetooth can do, what is usual.
     */
    private fun measure(track: AudioTrack, written: Long) {
        if (track.routedDevice?.type !in BLUETOOTH) {
            delay.value = 0.0
            return
        }
        var late = USUAL
        if (track.getTimestamp(stamp) && stamp.framePosition > 0) {
            // From before a pause: not until it is told anew.
            if (System.nanoTime() - stamp.nanoTime > 2_000_000_000 && delay.value > 0) return
            val heard = stamp.framePosition / rate.toDouble() + (System.nanoTime() - stamp.nanoTime) / 1e9
            val told = (written - track.bufferSizeInFrames) / rate.toDouble() - heard
            if (told > 0.04) late = told.coerceAtMost(1.0)
        }
        // It wavers by a few milliseconds: held until it moves for real.
        if (abs(late - delay.value) > 0.03) delay.value = late
    }

    private fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val block = FloatArray(frames * 2)
        var track: AudioTrack? = null
        var written = 0L
        while (true) {
            val go = synchronized(lock) {
                if (!playing) {
                    track?.pause()
                    // A pause this long lets the device go.
                    if (track != null) lock.wait(30_000) else lock.wait()
                }
                playing
            }
            if (!go) {
                track?.release()
                track = null
                continue
            }
            try {
                val out = track ?: open().also { track = it; written = 0 }
                if (out.playState != AudioTrack.PLAYSTATE_PLAYING) out.play()
                Native.render(block)
                val wrote = out.write(block, 0, block.size, AudioTrack.WRITE_BLOCKING)
                if (wrote < 0) error("write: $wrote")
                written += wrote / 2
                // Twice a second.
                if (written / frames % 50 == 0L) measure(out, written)
            } catch (error: Exception) {
                // The output went away (a device unplugged, the media server
                // restarted): opened again.
                Log.w("native-ytm", "audio output: ${error.message}")
                track?.release()
                track = null
                Thread.sleep(200)
            }
        }
    }
}
