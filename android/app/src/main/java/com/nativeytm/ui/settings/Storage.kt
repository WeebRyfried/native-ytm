package com.nativeytm.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.LibraryTab
import com.nativeytm.core.Route
import com.nativeytm.core.Settings
import com.nativeytm.core.Sizes
import com.nativeytm.core.number
import com.nativeytm.ui.Pill
import com.nativeytm.ui.bold
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.regular
import com.nativeytm.ui.songs
import kotlin.math.roundToInt

@Composable
internal fun StorageCard(settings: Settings) = SettingsCard("Downloads and storage") {
    val storage by Core.storage.collectAsStateWithLifecycle()
    val sizes = storage.sizes
    fun measured(bytes: (Sizes) -> Long) = sizes?.let { size(bytes(it)) } ?: "measuring…"
    StorageBar(sizes)
    Divider()
    Setting(
        "Downloaded songs",
        if (storage.saved == 0) "None yet"
        else "${songs(storage.saved)} · ${measured { it.downloads }}",
    ) { Pill("Open", icon = R.drawable.ic_circle_check) { Core.navigate(Route.Library(LibraryTab.Cached)) } }
    Divider()
    Setting(
        "Recently played",
        "${songs(storage.kept)} · ${measured { it.recent }}",
    ) { Clear("ClearSongCache") }
    SliderSetting("Keep up to", settings.number("cached_songs", 100f), 0f..1000f, 10f, { "${it.roundToInt()} songs" }) {
        Core.setting("cached_songs" to it.roundToInt())
    }
    Divider()
    Setting("Artwork", measured { it.artwork }) { Clear("ClearImageCache") }
    Divider()
    Setting("Lyrics", measured { it.lyrics }) { Clear("ClearLyricsCache") }
}

@Composable
private fun Clear(action: String) = Pill("Clear", icon = R.drawable.ic_trash_2) { Core.send(action) }

/** As the desktop's Settings has sizes: small ones in KB, which [com.nativeytm.ui.megabytes] leaves out. */
private fun size(bytes: Long): String {
    val (kb, mb) = bytes / 1024.0 to bytes / 1_048_576.0
    return when {
        mb >= 1024 -> "%.1f GB".format(mb / 1024)
        mb >= 1 || bytes == 0L -> "%.0f MB".format(mb)
        kb >= 999.5 -> "1 MB"
        else -> "%.0f KB".format(maxOf(kb, 1.0))
    }
}

/**
 * The widths of a bar's segments for their [shares] of [total]: each at
 * least [least], the larger ones narrowed in proportion to make room.
 */
internal fun segmentWidths(shares: List<Float>, total: Float, least: Float): List<Float> {
    val floor = minOf(least, total / maxOf(shares.size, 1))
    val small = BooleanArray(shares.size)
    // Raising one to the least can push another under it: settle.
    while (true) {
        val room = maxOf(total - small.count { it } * floor, 0f)
        val rest = maxOf(shares.filterIndexed { i, _ -> !small[i] }.sum(), 1e-7f)
        val pushed = shares.indices.filter { !small[it] && shares[it] / rest * room < floor }
        if (pushed.isEmpty()) return shares.mapIndexed { i, share -> if (small[i]) floor else share / rest * room }
        for (i in pushed) small[i] = true
    }
}

private class Part(val name: String, val bytes: Long, val colour: Color)

/**
 * What the app keeps on this phone, as one bar of a colour per kind, with a
 * key beneath: a tap on either picks out that kind.
 */
@Composable
private fun StorageBar(sizes: Sizes?) = Column(Modifier.padding(horizontal = INSET, vertical = 18.dp)) {
    if (sizes == null) {
        Text("Measuring…", style = regular(14.0), color = look.textDim)
        return@Column
    }
    val parts = listOf(
        Part("Downloads", sizes.downloads, look.accent),
        Part("Recently played", sizes.recent, Color(0xffff9f0a)),
        Part("Artwork", sizes.artwork, Color(0xff0a84ff)),
        Part("Music on this phone", sizes.local, Color(0xff30d158)),
        Part("Lyrics", sizes.lyrics, Color(0xffbf5af2)),
        Part("Other", sizes.other, Color(0xff8e8e8e)),
    )
    val total = parts.sumOf { it.bytes }
    var picked by remember { mutableStateOf<String?>(null) }
    fun pick(part: Part) { picked = part.name.takeIf { it != picked } }

    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Text(size(total), style = bold(22.0), color = look.text)
            Text(if (sizes.music > 0) "used by Native YTM and your music" else "used by Native YTM", style = regular(14.0), color = look.textDim)
        }
        sizes.free?.let { Text("${size(it)} free on this phone", style = regular(13.0), color = look.textDim) }
    }

    // Each grows into its share; however small, wide enough to be seen and
    // tapped, the rest giving way.
    val shares = parts.map { part ->
        val share by animateFloatAsState(part.bytes.toFloat() / maxOf(total, 1), tween(450), label = part.name)
        share
    }
    val shown = parts.indices.filter { parts[it].bytes > 0 }
    val rail = look.surfaceActive
    val tap by rememberUpdatedState { x: Float, width: Float, least: Float ->
        var right = 0f
        val at = segmentWidths(shown.map { shares[it] }, width, least).indexOfFirst { right += it; x < right }
        shown.getOrNull(at)?.let { pick(parts[it]) }
    }
    // Taller than it looks, for a finger.
    Canvas(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).height(34.dp)
            .pointerInput(Unit) { detectTapGestures { tap(it.x, size.width.toFloat(), 12.dp.toPx()) } },
    ) {
        val bar = Rect(0f, center.y - 7.dp.toPx(), size.width, center.y + 7.dp.toPx())
        clipPath(Path().apply { addRoundRect(RoundRect(bar, CornerRadius(7.dp.toPx()))) }) {
            drawRect(rail, bar.topLeft, bar.size)
            var x = 0f
            segmentWidths(shown.map { shares[it] }, size.width, 12.dp.toPx()).forEachIndexed { n, width ->
                val part = parts[shown[n]]
                // A hairline of the card between kinds.
                val gap = if (n == shown.lastIndex) 0f else 2.dp.toPx()
                val faded = picked != null && picked != part.name
                drawRect(if (faded) part.colour.copy(alpha = 0.35f) else part.colour, Offset(x, bar.top), Size(width - gap, bar.height))
                x += width
            }
        }
    }

    // The key: a dot of each colour, the kind, its size; its share once picked.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        for (i in shown) {
            val part = parts[i]
            val faded = picked != null && picked != part.name
            Row(
                Modifier.heightIn(min = 32.dp).clickable(remember { MutableInteractionSource() }, null) { pick(part) }.alpha(if (faded) 0.45f else 1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(9.dp).background(part.colour, CircleShape))
                Text(part.name, Modifier.padding(start = 5.dp, end = 6.dp), style = medium(13.0), color = look.text)
                val percent = if (picked == part.name) " (%.0f%%)".format(part.bytes * 100.0 / maxOf(total, 1)) else ""
                Text(size(part.bytes) + percent, style = regular(13.0), color = look.textDim)
            }
        }
    }
}
