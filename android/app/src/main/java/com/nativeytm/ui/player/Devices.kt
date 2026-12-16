package com.nativeytm.ui.player

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.DeviceInfo
import com.nativeytm.ui.Art
import com.nativeytm.ui.IconButton
import com.nativeytm.ui.Menu
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.regular
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The account's other devices (src/devices.rs, src/app/devices.rs): the
// list behind the Devices button, and the strip while another plays.

@DrawableRes
internal fun deviceIcon(kind: String) = when (kind) {
    "phone" -> R.drawable.ic_smartphone
    "tablet" -> R.drawable.ic_tablet
    else -> R.drawable.ic_monitor
}

/** A command for another device: "toggle", "next", "previous". */
private fun control(id: String, what: String) = Core.sendAll("DeviceControl", id, JsonObject(mapOf("do" to JsonPrimitive(what))))

/** The Devices button: only with another device about; in the accent while one plays. */
@Composable
internal fun DevicesButton(modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val devices by Core.devices.collectAsStateWithLifecycle()
    if (devices.list.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    IconButton(R.drawable.ic_monitor_speaker, "Your devices", modifier, size, if (devices.shown != null) look.accentText else look.textDim) { open = true }
    if (open) DevicesMenu { open = false }
}

/** This device, then the others with what each plays: a tap moves the music there. */
@Composable
internal fun DevicesMenu(onClose: () -> Unit) {
    val devices by Core.devices.collectAsStateWithLifecycle()
    val player by Core.player.collectAsStateWithLifecycle()
    val me = devices.me
    Menu(onClose) {
        val here = devices.shown == null && player.track != null
        val line = player.track?.takeIf { here }?.let { "${it.title} · ${it.artistLine}" } ?: "This device"
        Entry(deviceIcon(me.kind), me.name, line, here) { Core.send("PlayOn", me.id) }
        for (device in devices.list) {
            val what = device.track?.let { (if (device.playing) "" else "Paused: ") + "${it.title} · ${it.artistLine}" }.orEmpty()
            Entry(deviceIcon(device.kind), device.name, what, device.id == devices.shown) { Core.send("PlayOn", device.id) }
        }
    }
}

/** Where another device is in its song, moving on with this phone's clock. */
@Composable
private fun rememberWhere(device: DeviceInfo): Double {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(device.playing, device.at) {
        while (device.playing) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    return device.position(now)
}

/** What another device plays, over the bar: the song, "Playing on …", and its controls. A tap opens the list. */
@Composable
internal fun ElsewhereBar(wide: Boolean, modifier: Modifier = Modifier) {
    val devices by Core.devices.collectAsStateWithLifecycle()
    val device = devices.list.firstOrNull { it.id == devices.shown } ?: return
    val track = device.track ?: return
    var menu by remember { mutableStateOf(false) }
    val accent = look.accent
    val faint = look.textFaint
    val where = rememberWhere(device)
    val length = track.duration?.toDouble() ?: 0.0
    Column(modifier.fillMaxWidth()) {
        // Where it is, along the top.
        Canvas(Modifier.fillMaxWidth().height(2.dp)) {
            drawLine(faint.copy(alpha = 0.4f), Offset(0f, center.y), Offset(size.width, center.y), size.height)
            if (length > 0) drawLine(accent, Offset(0f, center.y), Offset(size.width * (where / length).coerceIn(0.0, 1.0).toFloat(), center.y), size.height)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClickLabel = "Your devices") { menu = true }
                    .padding(start = if (wide) 16.dp else 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Art(track.thumbnail, Modifier.size(36.dp), radius = 4.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text("${track.title} · ${track.artistLine}", style = medium(13.5), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(deviceIcon(device.kind)), null, Modifier.size(13.dp), tint = look.accentText)
                        Text("Playing on ${device.name}", style = regular(12.0), color = look.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (wide) IconButton(R.drawable.ic_skip_back, "Previous", size = 18.dp) { control(device.id, "previous") }
                IconButton(if (device.playing) R.drawable.ic_pause_fill else R.drawable.ic_play_fill, if (device.playing) "Pause" else "Play", size = 20.dp) { control(device.id, "toggle") }
                IconButton(R.drawable.ic_skip_forward, "Next", size = 18.dp) { control(device.id, "next") }
                if (wide) {
                    Spacer(Modifier.width(4.dp))
                    com.nativeytm.ui.Pill("Play here", icon = deviceIcon(devices.me.kind)) { Core.send("PlayOn", devices.me.id) }
                    Spacer(Modifier.width(12.dp))
                }
            }
        }
    }
    if (menu) DevicesMenu { menu = false }
}

/** Whether the strip shows: another device plays, or the music went there. */
@Composable
internal fun elsewhere(): Boolean {
    val devices by Core.devices.collectAsStateWithLifecycle()
    return devices.list.any { it.id == devices.shown && it.track != null }
}
