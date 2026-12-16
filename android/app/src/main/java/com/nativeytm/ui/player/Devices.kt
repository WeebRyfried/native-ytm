package com.nativeytm.ui.player

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.DeviceInfo
import com.nativeytm.core.PlayerState
import com.nativeytm.ui.Art
import com.nativeytm.ui.IconButton
import com.nativeytm.ui.Menu
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.regular
import com.nativeytm.ui.white

// The account's devices (src/devices.rs, src/app/devices.rs), behind the
// Devices button. Each plays its own music. Picking one connects the player
// bar to it, to show and control what plays there; picking this one, or
// Disconnect, brings it back. Music moves only with "Move here".

@DrawableRes
internal fun deviceIcon(kind: String) = when (kind) {
    "phone" -> R.drawable.ic_smartphone
    "tablet" -> R.drawable.ic_tablet
    else -> R.drawable.ic_monitor
}

/** The Devices button: only with another device about; in the accent while the bar is connected to one. */
@Composable
internal fun DevicesButton(modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val devices by Core.devices.collectAsStateWithLifecycle()
    if (devices.list.isEmpty() && devices.connected == null) return
    var open by remember { mutableStateOf(false) }
    IconButton(R.drawable.ic_monitor_speaker, "Your devices", modifier, size, if (devices.connected != null) look.accentText else look.textDim) { open = true }
    if (open) DevicesMenu { open = false }
}

/** This device, then the others with what each plays: a tap connects to one; "Move here" moves the bar's music to it. */
@Composable
internal fun DevicesMenu(onClose: () -> Unit) {
    val devices by Core.devices.collectAsStateWithLifecycle()
    val bar by Core.player.collectAsStateWithLifecycle()
    val here by Core.here.collectAsStateWithLifecycle()
    val me = devices.me
    val connected = devices.connected
    // What could move: the bar's song (one saved on this phone stays here).
    val music = bar.track
    Menu(onClose) {
        val line = here.track?.let { "This device · " + (if (here.playing) "" else "Paused: ") + it.title } ?: "This device"
        val live = devices.list.any { it.id == connected && !it.away }
        val moveHere = ("Move here" to { Core.send("MoveTo", me.id) }).takeIf { connected != null && live && music != null }
        Entry(deviceIcon(me.kind), me.name, line, connected == null, moveHere) { Core.send("Disconnect") }
        for (device in devices.list) {
            val what = if (device.away) "Reconnecting…" else device.track?.let { (if (device.playing) "" else "Paused: ") + "${it.title} · ${it.artistLine}" }.orEmpty()
            val active = device.id == connected
            val move = ("Move here" to { Core.send("MoveTo", device.id) }).takeIf { !active && !device.away && music != null && !music.isLocal }
            Entry(deviceIcon(device.kind), device.name, what, active, move) { Core.send("Connect", device.id) }
        }
        if (connected != null) {
            Divider()
            Entry(R.drawable.ic_x, "Disconnect") { Core.send("Disconnect") }
        }
    }
}

/**
 * Under the title, while the bar is connected to another device: "Playing on X" in the accent
 * ("Connected to X" with nothing playing there, "Reconnecting to X…" while it is away; [short],
 * on a phone's bar, the name alone). A tap opens the devices; the cross disconnects.
 */
@Composable
internal fun PlayingOn(player: PlayerState, short: Boolean = false) {
    val name = player.device ?: return
    var open by remember { mutableStateOf(false) }
    val color = if (player.reconnecting) look.textDim else look.accentText
    val words = when {
        player.reconnecting -> if (short) "Reconnecting…" else "Reconnecting to $name…"
        player.track != null -> if (short) name else "Playing on $name"
        else -> "Connected to $name"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f, fill = false).clip(RoundedCornerShape(4.dp)).clickable(role = Role.Button, onClickLabel = "Your devices") { open = true },
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(deviceIcon(player.deviceKind)), null, Modifier.size(13.dp), tint = color)
            Text(words, style = regular(13.0), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(R.drawable.ic_x, "Disconnect", Modifier.size(24.dp), 12.dp, look.textDim) { Core.send("Disconnect") }
    }
    if (open) DevicesMenu { open = false }
}

/** Nothing here, and music on another device: what plays there, and a button to connect the bar to it. Nothing goes there until then. */
@Composable
internal fun Suggestion(device: DeviceInfo, wide: Boolean) = Row(
    Modifier
        .fillMaxSize()
        .clickable(role = Role.Button, onClickLabel = "Connect") { Core.send("Connect", device.id) }
        .padding(start = if (wide) 16.dp else 8.dp, end = if (wide) 16.dp else 12.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Art(device.track?.thumbnail, Modifier.size(48.dp), radius = 8.dp)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(device.track?.title.orEmpty(), style = medium(15.0), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(deviceIcon(device.kind)), null, Modifier.size(13.dp), tint = look.textDim)
            Text("Playing on ${device.name}", style = regular(13.0), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Text(
        "Connect",
        Modifier.clip(CircleShape).background(white(28)).clickable(role = Role.Button) { Core.send("Connect", device.id) }.padding(horizontal = 14.dp, vertical = 8.dp),
        style = medium(13.0), color = look.text, maxLines = 1,
    )
}

/** The bar while connected to a device that plays nothing: its icon where the artwork goes, and which it is. */
@Composable
internal fun ConnectedIdle(player: PlayerState, wide: Boolean) = Row(
    Modifier.fillMaxSize().padding(start = if (wide) 16.dp else 8.dp, end = if (wide) 16.dp else 4.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(white(20)), Alignment.Center) {
        Icon(painterResource(deviceIcon(player.deviceKind)), null, Modifier.size(24.dp), tint = look.textDim)
    }
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Nothing playing", style = medium(15.0), color = look.textDim, maxLines = 1)
        PlayingOn(player)
    }
    DevicesButton(size = 20.dp)
    Spacer(Modifier.width(4.dp))
}
