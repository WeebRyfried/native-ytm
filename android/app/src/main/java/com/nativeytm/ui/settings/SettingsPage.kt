package com.nativeytm.ui.settings

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.Settings
import com.nativeytm.core.bool
import com.nativeytm.core.number
import com.nativeytm.core.strings
import com.nativeytm.core.text
import com.nativeytm.ui.Chip
import com.nativeytm.ui.IconButton
import com.nativeytm.ui.PAGE_MARGIN
import com.nativeytm.ui.Pill
import com.nativeytm.ui.Spinner
import com.nativeytm.ui.bold
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.regular
import com.nativeytm.ui.songs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Last.fm's API account as it is typed in: kept while other pages are looked at, until connecting. */
private object LastFmForm {
    var key by mutableStateOf("")
    var secret by mutableStateOf("")
    val ready get() = key.isNotBlank() && secret.isNotBlank()
}

/** yt-dlp's version is asked for once a run. */
private var ytdlpAsked = false

/**
 * Settings, in plain words: cards of switches and choices, with the
 * technical ones kept under Advanced (src/ui/settings.rs).
 */
@Composable
fun SettingsPage() {
    val settings by Core.settings.collectAsStateWithLifecycle()
    var advanced by rememberSaveable { mutableStateOf(false) }
    val lastfm = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // A column of readable width, however wide the screen.
        Column(Modifier.padding(start = PAGE_MARGIN, end = PAGE_MARGIN, top = 8.dp, bottom = 80.dp).widthIn(max = 860.dp).fillMaxWidth()) {
            Text("Settings", Modifier.semantics { heading() }, style = bold(30.0), color = look.text)
            Account()
            Playback(settings)
            Quality(settings)
            Lyrics(settings)
            YourMusic(settings)
            StorageCard(settings)
            Connections(settings) {
                // Its fields are under Advanced, further down.
                advanced = true
                scope.launch {
                    repeat(2) { withFrameNanos {} }
                    lastfm.bringIntoView()
                }
            }
            Appearance(settings)
            Updates(settings)
            Expander("Advanced", advanced) { advanced = !advanced }
            if (advanced) {
                YtDlp(settings)
                SettingsCard("Other") { Advanced(settings, Modifier.bringIntoViewRequester(lastfm)) }
            }
            About()
        }
    }
}

/** A setting that is only on or off, by its name in the engine. */
@Composable
private fun Toggle(settings: Settings, name: String, title: String, detail: String = "", otherwise: Boolean = true) =
    ToggleSetting(title, detail, settings.bool(name, otherwise)) { Core.setting(name to it) }

@Composable
private fun Account() = SettingsCard("Account") {
    val state by Core.account.collectAsStateWithLifecycle()
    if (state.signedIn) {
        val name = state.account?.let { a -> a.handle?.let { "${a.name} · $it" } ?: a.name } ?: "Your YouTube Music account"
        Setting(name) { Pill("Sign out", icon = R.drawable.ic_log_out) { Core.send("SignOut") } }
    } else {
        Setting("Not signed in") {
            Pill("Sign in", icon = R.drawable.ic_log_in, primary = true) { Core.send("OpenSignIn") }
        }
    }
}

@Composable
private fun Playback(settings: Settings) = SettingsCard("Playback") {
    Toggle(settings, "autoplay", "Autoplay similar songs")
    Divider()
    Toggle(settings, "normalize", "Even out loudness")
    Divider()
    Toggle(settings, "restore_session", "Restore last queue on start")
    Divider()
    Toggle(settings, "gapless", "Gapless playback")
    Divider()
    Toggle(settings, "crossfade", "Smart crossfade")
    if (settings.bool("crossfade", true)) {
        SliderSetting("Crossfade length", settings.number("crossfade_secs", 6f), 1f..12f, 1f, { "${it.roundToInt()} s" }) { Core.setting("crossfade_secs" to it) }
    }
}

@Composable
private fun Quality(settings: Settings) = SettingsCard("Sound quality") {
    val account by Core.account.collectAsStateWithLifecycle()
    val tools by Core.tools.collectAsStateWithLifecycle()
    val player by Core.player.collectAsStateWithLifecycle()
    Toggle(settings, "premium_quality", "Premium quality (256 kb/s)")
    if (settings.bool("premium_quality", true)) {
        if (!account.signedIn) Note(R.drawable.ic_info, "Sign in with a Premium account.")
        else if (!tools.ytdlp.found) Note(R.drawable.ic_info, "Needs yt-dlp (Advanced).")
    }
    player.quality?.let { quality ->
        Divider()
        Setting("Playing now") { Text(quality, style = medium(13.5), color = look.textDim) }
    }
    Divider()
    Toggle(settings, "eq", "Equalizer", otherwise = false)
    if (settings.bool("eq")) Equalizer(settings)
}

@Composable
private fun Lyrics(settings: Settings) = SettingsCard("Lyrics") {
    Toggle(settings, "synced_lyrics", "Synced lyrics")
    if (settings.bool("synced_lyrics", true)) {
        Divider()
        Toggle(settings, "lyric_translations", "Translations")
    }
    Divider()
    Toggle(settings, "lyric_readings", "Readings over Japanese")
    if (settings.bool("lyric_readings", true)) {
        ChipRow(Modifier.padding(start = INSET, end = INSET, bottom = 16.dp)) {
            for ((style, label) in listOf("Romaji" to "Romaji", "Kana" to "Furigana")) {
                Chip(label, settings.text("reading_style", "Romaji") == style) { Core.setting("reading_style" to style) }
            }
        }
    }
    Divider()
    Toggle(settings, "lyric_bluetooth", "Match lyrics to Bluetooth delay")
}

/** The folders of the person's own music. */
@Composable
private fun YourMusic(settings: Settings) = SettingsCard("Music on this phone") {
    val local by Core.local.collectAsStateWithLifecycle()
    val folders = settings.strings("local_folders")
    val detail = when {
        folders.isEmpty() -> ""
        // What the engine last told of the music was before these folders.
        local.folders != folders -> ""
        local.scanning != null -> "Scanning… ${local.scanning} files"
        !local.scanned -> ""
        else -> "${songs(local.songs.size)} · ${if (local.albums.size == 1) "1 album" else "${local.albums.size} albums"}"
    }
    Setting("Your folders", detail) {
        Pill("Add a folder", icon = R.drawable.ic_folder_plus, primary = folders.isEmpty()) { Core.send("AddLocalFolder") }
        if (folders.isNotEmpty()) {
            IconButton(R.drawable.ic_refresh_cw, "Look through the folders again", size = 18.dp, tint = look.textDim) { Core.send("RescanLocal") }
        }
    }
    for (folder in folders) {
        Divider()
        Row(Modifier.fillMaxWidth().height(46.dp).padding(start = INSET, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_folder), null, Modifier.width(18.dp), tint = look.textDim)
            // Where it is matters least at the start, "/storage/emulated/0".
            Text(folder, Modifier.weight(1f).padding(start = 14.dp, end = 8.dp), style = regular(14.0), color = look.text, maxLines = 1, overflow = TextOverflow.StartEllipsis)
            IconButton(R.drawable.ic_x, "Stop playing music from this folder", size = 16.dp, tint = look.textDim) { Core.send("RemoveLocalFolder", folder) }
        }
    }
    if (folders.isNotEmpty()) Spacer(Modifier.height(6.dp))
}

/** [onForm] shows where Last.fm's API account is typed in. */
@Composable
private fun Connections(settings: Settings, onForm: () -> Unit) = SettingsCard("Sharing") {
    val account by Core.account.collectAsStateWithLifecycle()
    val tools by Core.tools.collectAsStateWithLifecycle()
    val lastfm = tools.lastfm
    if (account.signedIn) {
        Toggle(settings, "history", "Add plays to YouTube history")
        Divider()
        Toggle(settings, "devices", "Control your other devices")
        Divider()
    }
    when (lastfm.status) {
        "Connected" -> {
            val waiting = if (lastfm.waiting > 0) " · ${lastfm.waiting} to send" else ""
            Setting("Last.fm", "${lastfm.user ?: "Connected"}$waiting") {
                Pill("Disconnect", icon = R.drawable.ic_log_out) { Core.send("LastFmDisconnect") }
            }
            Divider()
            Toggle(settings, "scrobble", "Scrobble")
        }
        "Authorising" -> Setting("Last.fm", "Allow access in your browser…") { Spinner(size = 18.dp) }
        else -> Setting("Last.fm", if (LastFmForm.ready) "" else "Needs an API key (Advanced)") {
            Pill("Connect", primary = LastFmForm.ready) {
                // Without both the engine says to enter them first.
                if (!LastFmForm.ready) onForm()
                Core.sendAll("LastFmForm", LastFmForm.key.trim(), LastFmForm.secret.trim())
                Core.send("LastFmConnect")
                if (LastFmForm.ready) {
                    LastFmForm.key = ""
                    LastFmForm.secret = ""
                }
            }
        }
    }
}

@Composable
private fun Appearance(settings: Settings) {
    SettingsCard("Theme") {
        Spacer(Modifier.height(14.dp))
        Themes(settings)
        Spacer(Modifier.height(14.dp))
    }
    SettingsCard("Visualiser") {
        val on = settings.bool("visualiser", true)
        Toggle(settings, "visualiser", "Visualiser")
        Divider()
        Setting("Style") {
            ChipRow {
                for (mode in listOf("Bars", "Wave", "Mirror", "Aurora")) {
                    Chip(mode, on && settings.text("visualiser_mode", "Wave") == mode) { Core.setting("visualiser_mode" to mode, "visualiser" to true) }
                }
            }
        }
        Divider()
        val focus = settings.text("visualiser_focus", "All")
        Setting("Reacts to") {
            ChipRow {
                for ((name, label) in listOf("All" to "Everything", "Drums" to "Drums", "Vocals" to "Vocals")) {
                    Chip(label, focus == name) { Core.setting("visualiser_focus" to name, "visualiser" to true) }
                }
            }
        }
    }
    SettingsCard("Interface") {
        Toggle(settings, "romanized_titles", "Titles in Latin letters")
        Divider()
        SongNote(settings)
    }
}

/** The island as songs change: on only where Android also lets the app draw over others, which turning it on asks for. */
@Composable
private fun SongNote(settings: Settings) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(android.provider.Settings.canDrawOverlays(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = android.provider.Settings.canDrawOverlays(context)
        onPauseOrDispose {}
    }
    val wanted = settings.bool("song_note", true)
    ToggleSetting("Song change pop-up", "", wanted && allowed) { on ->
        if (on != wanted) Core.setting("song_note" to on)
        if (on && !allowed) askToDrawOver(context)
    }
}

private fun askToDrawOver(context: Context) {
    val intent = Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())
    try {
        context.startActivity(intent)
    } catch (error: Exception) {
        // A few phones have no such page.
        Log.w("native-ytm", "drawing over other apps: ${error.message}")
    }
}

/** Whether a newer version is out, and moving to it in one tap. */
@Composable
private fun Updates(settings: Settings) = SettingsCard("Updates") {
    val tools by Core.tools.collectAsStateWithLifecycle()
    val update = tools.update
    val version = update.version.orEmpty()
    val (title, detail) = when (update.state) {
        "checking" -> "Native YTM ${tools.version}" to "Checking…"
        "up_to_date" -> "Native YTM ${tools.version}" to "Up to date"
        "available" -> "Version $version is out" to update.summary.orEmpty()
        "downloading" -> "Updating to $version" to "Downloading… ${(update.progress * 100).roundToInt()}%"
        "ready" -> "Installing…" to ""
        "failed" -> "Native YTM ${tools.version}" to update.error.orEmpty()
        else -> "Native YTM ${tools.version}" to ""
    }
    Setting(title, detail) {
        when (update.state) {
            "available" -> {
                Pill("Update now", icon = R.drawable.ic_circle_arrow_down, primary = true) { Core.send("InstallUpdate") }
                update.page?.let { page ->
                    IconButton(R.drawable.ic_external_link, "What's new, on GitHub", size = 16.dp, tint = look.textDim) { Core.send("OpenUrl", page) }
                }
            }
            "checking", "downloading", "ready" -> Spinner(size = 18.dp)
            else -> {
                Pill("Check", icon = R.drawable.ic_refresh_cw) { Core.send("CheckForUpdates") }
                IconButton(R.drawable.ic_sparkles, "What's new in each version", size = 16.dp, tint = look.textDim) { Core.send("ShowWhatsNew") }
            }
        }
    }
    if (update.state == "downloading") {
        val shape = RoundedCornerShape(2.dp)
        Box(Modifier.padding(start = INSET, end = INSET, bottom = 14.dp).fillMaxWidth().height(4.dp).clip(shape).background(look.surfaceActive)) {
            Box(Modifier.fillMaxWidth(update.progress.coerceIn(0f, 1f)).fillMaxHeight().background(look.accent, shape))
        }
    }
    Divider()
    Toggle(settings, "check_updates", "Check for updates automatically")
}

/** Whether [latest] is newer than [have] (both dotted dates), as core/src/ytdlp.rs compares them. */
private fun newer(latest: String, have: String): Boolean {
    fun parts(version: String) = version.trim().split('.', '-').mapNotNull(String::toLongOrNull)
    val (a, b) = parts(latest) to parts(have)
    for ((x, y) in a.zip(b)) if (x != y) return x > y
    return a.size > b.size
}

/** yt-dlp, which comes with the app: whether it is ready and up to date, and updating it in a tap. */
@Composable
private fun YtDlp(settings: Settings) = SettingsCard("yt-dlp") {
    val tools by Core.tools.collectAsStateWithLifecycle()
    val state = tools.ytdlp
    val (version, latest, said) = Triple(state.version, state.latest, state.said)
    val newest = latest?.takeIf { version != null && newer(it, version) }
    val detail = when {
        state.job != null -> "${state.job}…"
        !state.found -> "Not ready"
        newest != null -> "$newest is out"
        said != null -> said.text
        else -> ""
    }
    Setting(if (version != null && state.found) "yt-dlp $version" else "yt-dlp", detail) {
        when {
            state.job != null -> Spinner(size = 18.dp)
            !state.found -> {}
            newest != null -> Pill("Update", icon = R.drawable.ic_circle_arrow_down, primary = true) { Core.send("UpdateYtDlp") }
            else -> Pill("Check for update", icon = R.drawable.ic_refresh_cw) { Core.send("CheckYtDlp") }
        }
    }
    if (said != null && said.bad && !state.found) Note(R.drawable.ic_circle_alert, said.text)
    Divider()
    Toggle(settings, "ytdlp_auto_update", "Update automatically")
    Divider()
    Toggle(settings, "use_ytdlp", "Use yt-dlp when a stream fails")
    // Its version, the first time this is seen.
    LaunchedEffect(state.found) {
        if (state.found && state.version == null && state.job == null && !ytdlpAsked) {
            ytdlpAsked = true
            Core.send("CheckYtDlp")
        }
    }
}

/** [form] goes on Last.fm's fields, for them to be scrolled to. */
@Composable
private fun Advanced(settings: Settings, form: Modifier) {
    Setting("Language") {
        SettingField(settings.text("language", "en"), "Language", Modifier.width(90.dp), "en") { Core.setting("language" to it.ifEmpty { "en" }) }
    }
    Divider()
    Setting("Region") {
        SettingField(settings.text("region"), "Region", Modifier.width(90.dp), "Auto") { Core.setting("region" to it) }
    }
    Divider()
    val tools by Core.tools.collectAsStateWithLifecycle()
    Setting("Listen together server") {
        SettingField(settings.text("together_relay"), "Listen together server", Modifier.width(200.dp), "Default", KeyboardType.Uri) { Core.setting("together_relay" to it) }
    }
    if (tools.lastfm.status == "Disconnected") {
        Divider()
        Column(form) {
            Setting("Last.fm API account") {
                Pill("Create one", icon = R.drawable.ic_external_link) { Core.send("OpenUrl", "https://www.last.fm/api/account/create") }
            }
            FormRow("API key", LastFmForm.key, false) { LastFmForm.key = it }
            FormRow("Shared secret", LastFmForm.secret, true) { LastFmForm.secret = it }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun FormRow(name: String, text: String, secret: Boolean, onText: (String) -> Unit) = Row(
    Modifier.padding(start = INSET, end = INSET, bottom = 8.dp).fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(name, Modifier.width(110.dp), style = regular(14.0), color = look.textDim)
    Field(text, name, Modifier.weight(1f, fill = false).widthIn(max = 320.dp).fillMaxWidth(), secret = secret, onText = onText)
}

@Composable
private fun About() = Column(Modifier.fillMaxWidth().padding(top = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    val tools by Core.tools.collectAsStateWithLifecycle()
    Text("Native YTM ${tools.version}", style = medium(13.5), color = look.textDim)
    Text("Not affiliated with Google or YouTube.", style = regular(12.5), color = look.textFaint, textAlign = TextAlign.Center)
}
