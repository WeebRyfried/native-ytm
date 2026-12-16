package com.nativeytm.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.LookSample
import com.nativeytm.core.Settings
import com.nativeytm.core.text
import com.nativeytm.ui.look
import com.nativeytm.ui.medium

/** The Artwork look not yet on: shown in an artwork's violet. */
private val VIOLET = LookSample(
    "Artwork", "Artwork", bg = 0xff0b0917, surface = 0xff1d1b2b, player = 0xff171524, text = 0xfff0eff5,
    textDim = 0xffacaabf, accent = 0xff9f88fe, glow = 0xffeea6f3,
)

/** What [LookSample] leaves out, from core/src/theme.rs: the sidebar, and the faint text. */
private val REST = mapOf(
    "Classic" to (0xff030303 to 0xff717171),
    "Midnight" to (0xff05070d to 0xff667189),
    "Sakura" to (0xff0a0609 to 0xff816c77),
    "Matcha" to (0xff050906 to 0xff6a7c71),
)

/** The looks side by side, or three to a line on a phone, taken on at once. */
@Composable
internal fun Themes(settings: Settings) {
    val theme by Core.theme.collectAsStateWithLifecycle()
    val chosen = settings.text("theme", "Artwork")
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = INSET)) {
        val columns = if (maxWidth >= 536.dp) 5 else 3
        val gap = if (columns == 5) 14.dp else 12.dp
        val width = (maxWidth - gap * (columns - 1)) / columns
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            for (line in theme.looks.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                for (sample in line) {
                    val shown = if (sample.theme == "Artwork" && theme.theme != "Artwork") VIOLET else sample
                    Tile(shown, width, chosen == sample.theme) { Core.setting("theme" to sample.theme) }
                }
            }
        }
    }
}

/** A little picture of the app in a look's colours: the sidebar, a card, the player bar with its seek line. */
@Composable
private fun Tile(p: LookSample, width: Dp, picked: Boolean, onPick: () -> Unit) = Column(
    Modifier.width(width).selectable(picked, remember { MutableInteractionSource() }, null, role = Role.RadioButton, onClick = onPick),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(10.dp),
) {
    val accent = Color(p.accent)
    Canvas(
        Modifier.fillMaxWidth().height(width * 0.6f)
            // Picked: a ring in its accent.
            .drawBehind {
                if (!picked) return@drawBehind
                val out = 2.dp.toPx()
                drawRoundRect(
                    accent, Offset(-out, -out), Size(size.width + out * 2, size.height + out * 2),
                    CornerRadius(12.dp.toPx()), Stroke(2.dp.toPx()),
                )
            }
            .clip(RoundedCornerShape(10.dp)).background(Color(p.bg)),
    ) {
        // The desktop's picture, 153 points wide there, at this size.
        val u = size.width / 153f
        val (glow, text, dim) = Triple(Color(p.glow), Color(p.text), Color(p.textDim))
        val (sidebar, faint) = REST[p.theme]?.let { (side, faint) -> Color(side) to Color(faint) } ?: (Color(p.bg) to lerp(dim, Color(p.bg), 0.35f))
        fun box(colour: Color, x: Float, y: Float, w: Float, h: Float, r: Float = 0f) = drawRoundRect(colour, Offset(x, y), Size(w, h), CornerRadius(r))
        val side = size.width * 0.24f
        box(sidebar, 0f, 0f, side, size.height)
        floatArrayOf(0.6f, 0.45f, 0.5f).forEachIndexed { k, w ->
            box(if (k == 0) dim else faint, 8 * u, (12 + k * 9) * u, (side - 16 * u) * w / 0.6f, 4 * u, 2 * u)
        }
        val playerH = size.height * 0.24f
        val top = size.height - playerH
        val (left, right) = side + 10 * u to size.width - 10 * u
        val (bodyTop, bodyH) = 10 * u to top - 18 * u
        val cardW = (right - left) * 0.46f
        box(Color(p.surface), left, bodyTop, cardW, bodyH, 5 * u)
        // A cover in the theme's colours, the accent into its glow.
        val cover = left + cardW + 8 * u
        drawRect(
            Brush.linearGradient(listOf(accent, glow), Offset(cover, bodyTop), Offset(right, bodyTop + bodyH)),
            Offset(cover, bodyTop), Size(right - cover, bodyH),
        )
        box(text, left + 7 * u, bodyTop + bodyH - 13 * u, cardW * 0.6f, 4 * u, 2 * u)
        box(Color(p.player), 0f, top, size.width, playerH)
        // The seek line, the accent turning into its glow.
        val seek = size.width * 0.62f
        drawRect(Brush.horizontalGradient(listOf(accent, glow), 0f, seek), Offset(0f, top), Size(seek, 2 * u))
        val dot = Offset(14 * u, top + playerH / 2 + u)
        drawCircle(text, maxOf(playerH * 0.22f, 3 * u), dot)
        box(dim, dot.x + 12 * u, dot.y - 2 * u, size.width * 0.3f, 4 * u, 2 * u)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (picked) Icon(painterResource(R.drawable.ic_circle_check), null, Modifier.size(16.dp), tint = accent)
        Text(p.name, style = medium(14.0), color = if (picked) look.text else look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
