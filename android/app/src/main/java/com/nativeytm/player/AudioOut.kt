package com.nativeytm.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import com.nativeytm.core.Native

/**
 * The phone's output: a thread that asks the engine for each block to be
 * heard and writes it to an [AudioTrack], which moves between the speaker,
 * headphones and Bluetooth by itself. While paused the track is paused and
 * the thread sleeps.
 */
object AudioOut {
    /** The rate the phone mixes at, so nothing is resampled twice. */
    val rate: Int = AudioTrack.getNativeOutputSampleRate(android.media.AudioManager.STREAM_MUSIC).takeIf { it in 8_000..192_000 } ?: 48_000

    /** 10 ms at a time. */
    private val frames = rate / 100

    private val lock = Object()
    private var playing = false
    private var thread: Thread? = null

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

    private fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val block = FloatArray(frames * 2)
        var track: AudioTrack? = null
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
                val out = track ?: open().also { track = it }
                if (out.playState != AudioTrack.PLAYSTATE_PLAYING) out.play()
                Native.render(block)
                val wrote = out.write(block, 0, block.size, AudioTrack.WRITE_BLOCKING)
                if (wrote < 0) error("write: $wrote")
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
