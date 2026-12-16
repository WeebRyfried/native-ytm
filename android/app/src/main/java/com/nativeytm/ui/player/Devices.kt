package com.nativeytm.ui.player

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.ui.IconButton
import com.nativeytm.ui.Menu
import com.nativeytm.ui.look
import com.nativeytm.ui.regular

// The account's devices (src/devices.rs, src/app/devices.rs), behind the
// Devices button: picking one connects the player bar to it, as Spotify's
// does, the music moving there if it plays here.

@DrawableRes
internal fun deviceIcon(kind: String) = when (kind) {
    "phone" -> R.drawable.ic_smartphone
    "tablet" -> R.drawable.ic_tablet
    else -> R.drawable.ic_monitor
}

/** The Devices button: only with another device about; in the accent while one plays. */
@Composable
internal fun DevicesButton(modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val devices by Core.devices.collectAsStateWithLifecycle()
    if (devices.list.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    IconButton(R.drawable.ic_monitor_speaker, "Your devices", modifier, size, if (devices.shown != null) look.accentText else look.textDim) { open = true }
    if (open) DevicesMenu { open = false }
}

/** This device, then the others with what each plays: a tap connects to one. */
@Composable
internal fun DevicesMenu(onClose: () -> Unit) {
    val devices by Core.devices.collectAsStateWithLifecycle()
    val player by Core.player.collectAsStateWithLifecycle()
    val me = devices.me
    Menu(onClose) {
        val here = devices.shown == null
        val line = player.track?.takeIf { here }?.let { "This device · ${it.title}" } ?: "This device"
        Entry(deviceIcon(me.kind), me.name, line, here) { Core.send("PlayOn", me.id) }
        for (device in devices.list) {
            val what = device.track?.let { (if (device.playing) "" else "Paused: ") + "${it.title} · ${it.artistLine}" }.orEmpty()
            Entry(deviceIcon(device.kind), device.name, what, device.id == devices.shown) { Core.send("PlayOn", device.id) }
        }
    }
}

/** "Playing on …", in the accent: the bar is connected to another device. */
@Composable
internal fun PlayingOn(name: String, kind: String) = Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(painterResource(deviceIcon(kind)), null, Modifier.size(13.dp), tint = look.accentText)
    Text("Playing on $name", style = regular(13.0), color = look.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
