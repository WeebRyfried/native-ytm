package com.nativeytm.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.nativeytm.MainActivity
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.Like
import com.nativeytm.core.PlayerState
import com.nativeytm.core.Repeat
import com.nativeytm.ui.sized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Keeps the music playing with the app away, and is where the phone meets
 * it: the notification, the lock screen, headphone and car buttons, calls
 * and other apps' sound.
 */
class PlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSession
    private lateinit var audio: AudioManager
    private lateinit var wake: PowerManager.WakeLock
    private lateinit var wifi: WifiManager.WifiLock
    private var art: Pair<String, Bitmap>? = null
    private var fetching: Job? = null
    private var resting: Job? = null
    private var focused = false
    /** Paused for a call or another app, to carry on after it. */
    private var interrupted = false
    private var foreground = false

    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            .setOnAudioFocusChangeListener(::onFocus)
            .build()
    }

    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = pause()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        audio = getSystemService(AudioManager::class.java)
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "native-ytm:play")
        @Suppress("DEPRECATION")
        wifi = applicationContext.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "native-ytm:play")
        wake.setReferenceCounted(false)
        wifi.setReferenceCounted(false)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        session = MediaSession(this, "native-ytm").apply {
            setCallback(callback)
            setSessionActivity(open())
            isActive = true
        }
        registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        scope.launch {
            Core.here.map(::Shown).distinctUntilChanged().collect { show(Core.here.value) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            TOGGLE -> Core.sendHere("TogglePlay")
            NEXT -> Core.sendHere("Next")
            PREVIOUS -> Core.sendHere("Previous")
            LIKE -> like()
        }
        // Asked for in the foreground: it must show at once, whatever plays.
        show(Core.here.value, starting = true)
        return START_NOT_STICKY
    }

    /** What the notification and the session change for; not every tick of a download. */
    private data class Shown(
        val uid: Long?, val title: String?, val artist: String?, val art: String?, val playing: Boolean, val moving: Boolean,
        val duration: Double?, val position: Double?, val like: Like?, val shuffle: Boolean, val repeat: Repeat,
    ) {
        constructor(p: PlayerState) :
            this(p.uid, p.title, p.artist, p.track?.thumbnail, p.playing, p.moving, p.duration, p.position, p.like, p.shuffle, p.repeat)
    }

    private fun show(state: PlayerState, starting: Boolean = false) {
        val track = state.track
        if (track == null && !starting) {
            rest()
            return
        }
        if (state.playing) {
            resting?.cancel()
            takeFocus()
            wake.acquire(6 * 3600 * 1000L)
            wifi.acquire()
        } else {
            if (wake.isHeld) wake.release()
            if (wifi.isHeld) wifi.release()
        }
        val url = track?.thumbnail?.let { sized(it, 544) }
        if (url != null && art?.first != url) fetch(url)
        val bitmap = art?.takeIf { it.first == url }?.second
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, state.title ?: "Native YTM")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, state.artist.orEmpty())
                .putString(MediaMetadata.METADATA_KEY_ALBUM, track?.album?.name.orEmpty())
                .putLong(MediaMetadata.METADATA_KEY_DURATION, ((state.duration ?: 0.0) * 1000).toLong())
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, bitmap)
                .build(),
        )
        session.setPlaybackState(playback(state))
        val notification = notification(state, bitmap)
        if (state.playing || starting) {
            begin(notification)
            if (!state.playing) rest()
        } else {
            getSystemService(NotificationManager::class.java).notify(ID, notification)
            rest()
        }
    }

    private fun begin(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(ID, notification)
            foreground = true
        } catch (error: Exception) {
            Log.w("native-ytm", "foreground: ${error.message}")
        }
    }

    /** Paused: after a while the service goes, and the phone may clear the app away. */
    private fun rest() {
        if (resting?.isActive == true) return
        resting = scope.launch {
            delay(10 * 60_000L)
            if (Core.here.value.playing) return@launch
            Core.send("Save")
            leaveFocus()
            if (foreground) stopForeground(STOP_FOREGROUND_DETACH)
            foreground = false
            stopSelf()
        }
    }

    private fun playback(state: PlayerState): PlaybackState {
        val now = when {
            state.track == null -> PlaybackState.STATE_NONE
            state.playing && !state.moving -> PlaybackState.STATE_BUFFERING
            state.playing -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        val liked = state.like == Like.Liked
        return PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or
                    PlaybackState.ACTION_STOP or PlaybackState.ACTION_PLAY_FROM_SEARCH,
            )
            .setState(now, (Core.herePosition() * 1000).toLong(), if (state.playing && state.moving) 1f else 0f)
            .addCustomAction(LIKE, if (liked) "Remove like" else "Like", if (liked) R.drawable.ic_thumbs_up_fill else R.drawable.ic_thumbs_up)
            .addCustomAction(SHUFFLE, if (state.shuffle) "Shuffle off" else "Shuffle", R.drawable.ic_shuffle)
            .build()
    }

    private fun notification(state: PlayerState, bitmap: Bitmap?): Notification {
        fun action(icon: Int, name: String, action: String) = Notification.Action.Builder(
            Icon.createWithResource(this, icon),
            name,
            PendingIntent.getService(this, action.hashCode(), Intent(this, PlaybackService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(state.title ?: "Native YTM")
            .setContentText(state.artist.orEmpty())
            .setLargeIcon(bitmap)
            .setContentIntent(open())
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(state.playing)
            .setShowWhen(false)
            .addAction(action(R.drawable.ic_skip_back, "Previous", PREVIOUS))
            .addAction(if (state.playing) action(R.drawable.ic_pause_fill, "Pause", TOGGLE) else action(R.drawable.ic_play_fill, "Play", TOGGLE))
            .addAction(action(R.drawable.ic_skip_forward, "Next", NEXT))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun open() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).putExtra(MainActivity.OPEN_PLAYER, true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun fetch(url: String) {
        fetching?.cancel()
        fetching = scope.launch {
            val request = ImageRequest.Builder(this@PlaybackService).data(url).allowHardware(false).build()
            val image = (SingletonImageLoader.get(this@PlaybackService).execute(request) as? SuccessResult)?.image ?: return@launch
            art = url to image.toBitmap()
            show(Core.here.value)
        }
    }

    // ---- The phone's other sound ----------------------------------------------------

    private fun takeFocus() {
        if (focused) return
        focused = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun leaveFocus() {
        if (focused) audio.abandonAudioFocusRequest(focus)
        focused = false
    }

    private fun onFocus(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                focused = true
                if (interrupted && !Core.here.value.playing) Core.sendHere("TogglePlay")
                interrupted = false
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                focused = false
                interrupted = false
                pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                interrupted = Core.here.value.playing
                pause()
            }
            // A notification's sound: Android turns the music down itself.
        }
    }

    private fun pause() {
        if (Core.here.value.playing) Core.sendHere("TogglePlay")
    }

    private fun like() {
        val state = Core.here.value
        val id = state.track?.videoId ?: return
        Core.sendAll("Rate", id, if (state.like == Like.Liked) "None" else "Like")
    }

    private val callback = object : MediaSession.Callback() {
        override fun onPlay() {
            if (!Core.here.value.playing) Core.sendHere("TogglePlay")
        }

        override fun onPause() = pause()
        override fun onStop() = pause()
        override fun onSkipToNext() = Core.sendHere("Next")
        override fun onSkipToPrevious() = Core.sendHere("Previous")
        override fun onSeekTo(pos: Long) = Core.sendHere("Seek", pos / 1000.0)
        override fun onPlayFromSearch(query: String?, extras: Bundle?) {
            if (query.isNullOrBlank()) onPlay() else Core.sendHere("PlaySong", JsonObject(mapOf("query" to JsonPrimitive(query), "artist" to JsonNull)))
        }

        override fun onCustomAction(action: String, extras: Bundle?) {
            when (action) {
                LIKE -> like()
                SHUFFLE -> Core.sendHere("ToggleShuffle")
            }
        }
    }

    /** Swiped away: the music carries on; with none playing, the app goes. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Core.send("Save")
        if (!Core.here.value.playing) stopSelf()
    }

    override fun onDestroy() {
        Core.send("Save")
        unregisterReceiver(unplugged)
        leaveFocus()
        if (wake.isHeld) wake.release()
        if (wifi.isHeld) wifi.release()
        session.release()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "playback"
        private const val ID = 1
        private const val TOGGLE = "com.nativeytm.TOGGLE"
        private const val NEXT = "com.nativeytm.NEXT"
        private const val PREVIOUS = "com.nativeytm.PREVIOUS"
        private const val LIKE = "com.nativeytm.LIKE"
        private const val SHUFFLE = "com.nativeytm.SHUFFLE"

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, PlaybackService::class.java))
            } catch (error: Exception) {
                // Asked for while the app may not start one: it plays on,
                // and the service comes when the app is next opened.
                Log.w("native-ytm", "playback service: ${error.message}")
            }
        }
    }
}
