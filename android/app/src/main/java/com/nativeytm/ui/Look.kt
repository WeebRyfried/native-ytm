package com.nativeytm.ui

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.ThemeState
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** The colours in use (src/theme.rs's `Palette`). Read them as `look.accent`. */
@Immutable
data class Look(
    val bg: Color,
    val sidebar: Color,
    val player: Color,
    val surface: Color,
    val surfaceHover: Color,
    val surfaceActive: Color,
    val popup: Color,
    val text: Color,
    val textDim: Color,
    val textFaint: Color,
    val accent: Color,
    /** The accent as text: a little lighter, to read. */
    val accentText: Color,
    val divider: Color,
    /** The visualiser's second colour. */
    val glow: Color,
    /** The Artwork look: the artwork playing, blurred, is behind everything. */
    val washed: Boolean,
) {
    /** A panel's fill: nothing over the artwork's wash. */
    fun panel(fill: Color) = if (washed) Color.Transparent else fill
}

private val LocalLook = staticCompositionLocalOf<Look> { error("no look") }

val look: Look
    @Composable @ReadOnlyComposable get() = LocalLook.current

/** White over what is behind, `alpha` of 255: the desktop's `from_white_alpha`. */
fun white(alpha: Int) = Color.White.copy(alpha = alpha / 255f)
fun black(alpha: Int) = Color.Black.copy(alpha = alpha / 255f)

@OptIn(ExperimentalTextApi::class)
private fun inter(weight: Int) =
    Font(R.font.inter, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

val Inter = FontFamily(inter(400), inter(500), inter(600), inter(700))

private fun type(size: TextUnit, weight: Int) = TextStyle(
    fontFamily = Inter,
    fontSize = size,
    fontWeight = FontWeight(weight),
    lineHeight = size * 1.3f,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    platformStyle = PlatformTextStyle(includeFontPadding = false),
)

/** The desktop's fonts by name: `medium(14.5)`. */
fun regular(size: Double) = type(size.sp, 400)
fun medium(size: Double) = type(size.sp, 500)
fun semibold(size: Double) = type(size.sp, 600)
fun bold(size: Double) = type(size.sp, 700)

/** Eases out (fast, then settling): for things arriving. */
fun easeOut(t: Float) = 1f - (1f - t.coerceIn(0f, 1f)).let { it * it * it }

/** Eases in and out: for things that move and stop. */
fun easeInOut(t: Float) = t.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

/** Eases over the first and last fifth, at an even pace between: for fading out. */
fun easeEven(t: Float): Float {
    val ease = 0.2f
    val x = t.coerceIn(0f, 1f)
    val top = 1f / (1f - ease)
    return when {
        x < ease -> top * x * x / (2f * ease)
        x <= 1f - ease -> top * (x - ease / 2f)
        else -> 1f - top * (1f - x) * (1f - x) / (2f * ease)
    }
}

/** The app in its look, turning to a new one's colours over a moment. */
@Composable
fun LookProvider(content: @Composable () -> Unit) {
    val theme by Core.theme.collectAsStateWithLifecycle()
    val look = theme.look()
    val scheme = darkColorScheme(
        primary = look.accent, onPrimary = Color.White, background = look.bg, surface = look.bg, onBackground = look.text,
        onSurface = look.text, surfaceContainer = look.popup, surfaceContainerHigh = look.popup, surfaceContainerLow = look.popup,
        onSurfaceVariant = look.textDim, outline = look.divider, outlineVariant = look.divider,
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalLook provides look,
            LocalContentColor provides look.text,
            LocalIndication provides ripple(color = lerp(look.glow, Color.White, 0.35f)),
            content = content,
        )
    }
}

@Composable
private fun ThemeState.look(): Look {
    @Composable
    fun turning(argb: Long): Color {
        val colour by animateColorAsState(Color(argb), tween(800), label = "look")
        return colour
    }
    return Look(
        turning(bg), turning(sidebar), turning(player), turning(surface), turning(surfaceHover), turning(surfaceActive),
        turning(popup), turning(text), turning(textDim), turning(textFaint), turning(accent), turning(accentText),
        turning(divider), turning(glow), theme == "Artwork",
    )
}

// ---- The artwork's wash -----------------------------------------------------------

/** How much of the wash shows at the top and the bottom, dimmed towards black. */
val FULL_VIEW_LEVELS = 0.51f to 0.22f

/** The wash as the engine made it: 32 by 32, to be stretched smooth. */
@Composable
fun rememberWash(): ImageBitmap? {
    val theme by Core.theme.collectAsStateWithLifecycle()
    val pixels = theme.wash?.pixels ?: return null
    return remember(pixels) {
        val argb = IntArray(32 * 32) { i ->
            val rgb = pixels.substring(i * 8, i * 8 + 6).toInt(16)
            (0xff shl 24) or rgb
        }
        Bitmap.createBitmap(argb, 32, 32, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
}

/**
 * Over the whole of it, the square's proportions kept, its middle showing:
 * the rest cut off, or it would show past the edges (over the app, as the
 * full player is pulled down).
 */
fun DrawScope.drawWash(wash: ImageBitmap, alpha: Float = 1f) = clipRect {
    val side = maxOf(size.width, size.height)
    drawImage(
        wash,
        dstOffset = IntOffset(((size.width - side) / 2).toInt(), ((size.height - side) / 2).toInt()),
        dstSize = IntSize(side.toInt() + 1, side.toInt() + 1),
        alpha = alpha,
        filterQuality = FilterQuality.High,
    )
}

/**
 * The artwork playing, blurred and darkened to [levels] (at the top, and at
 * the bottom), changing with it over a moment.
 */
@Composable
fun Backdrop(modifier: Modifier = Modifier, levels: Pair<Float, Float> = FULL_VIEW_LEVELS) {
    val wash = rememberWash()
    val base = look.bg
    Crossfade(wash, modifier, tween(800), label = "wash") { shown ->
        Canvas(Modifier.fillMaxSize()) {
            drawRect(base)
            if (shown != null) {
                drawWash(shown)
                drawRect(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 1f - levels.first), Color.Black.copy(alpha = 1f - levels.second)),
                    ),
                )
            }
        }
    }
}

// ---- The logo ---------------------------------------------------------------------

/** The hue of the logo's blue, in OKLCh's degrees. */
private const val LOGO_HUE = 251.6f

private fun linear(v: Int) = (v / 255f).let { if (it <= 0.04045f) it / 12.92f else ((it + 0.055f) / 1.055f).pow(2.4f) }
private fun gamma(v: Float) = v.coerceIn(0f, 1f).let { if (it <= 0.0031308f) it * 12.92f else 1.055f * it.pow(1 / 2.4f) - 0.055f }.let { (it * 255).roundToInt() }

private fun oklab(r: Float, g: Float, b: Float, out: FloatArray) {
    val l = cbrt(0.41222147f * r + 0.53633255f * g + 0.05144599f * b)
    val m = cbrt(0.2119035f * r + 0.6806995f * g + 0.10739696f * b)
    val s = cbrt(0.08830246f * r + 0.28171885f * g + 0.6299787f * b)
    out[0] = 0.21045426f * l + 0.7936178f * m - 0.004072047f * s
    out[1] = 1.9779985f * l - 2.4285922f * m + 0.4505937f * s
    out[2] = 0.025904037f * l + 0.78277177f * m - 0.80867577f * s
}

private fun linearFromOklab(l: Float, a: Float, b: Float, out: FloatArray) {
    val x = (l + 0.39633778f * a + 0.21580376f * b).let { it * it * it }
    val y = (l - 0.105561346f * a - 0.06385417f * b).let { it * it * it }
    val z = (l - 0.08948418f * a - 1.2914855f * b).let { it * it * it }
    out[0] = 4.0767417f * x - 3.3077116f * y + 0.23096994f * z
    out[1] = -1.268438f * x + 2.6097574f * y - 0.3413194f * z
    out[2] = -0.0041960863f * x - 0.7034186f * y + 1.7076147f * z
}

/**
 * The logo turned from its blue to [accent]'s hue, each pixel as light and
 * as colourful as it was, less so where a screen cannot show that.
 */
fun tintedLogo(logo: Bitmap, accent: Int): Bitmap {
    val lab = FloatArray(3)
    val rgb = FloatArray(3)
    oklab(linear(accent shr 16 and 255), linear(accent shr 8 and 255), linear(accent and 255), lab)
    val turn = atan2(lab[2], lab[1]) - Math.toRadians(LOGO_HUE.toDouble()).toFloat()
    val (sin, cos) = sin(turn) to cos(turn)
    val pixels = IntArray(logo.width * logo.height)
    logo.getPixels(pixels, 0, logo.width, 0, 0, logo.width, logo.height)
    for (i in pixels.indices) {
        val p = pixels[i]
        if (p ushr 24 == 0) continue
        oklab(linear(p shr 16 and 255), linear(p shr 8 and 255), linear(p and 255), lab)
        val a = lab[1] * cos - lab[2] * sin
        val b = lab[1] * sin + lab[2] * cos
        var colour = 1f
        linearFromOklab(lab[0], a, b, rgb)
        while (colour > 0.3f && rgb.any { it < -1e-4f || it > 1.0001f }) {
            colour *= 0.95f
            linearFromOklab(lab[0], a * colour, b * colour, rgb)
        }
        pixels[i] = (p and (0xff shl 24)) or (gamma(rgb[0]) shl 16) or (gamma(rgb[1]) shl 8) or gamma(rgb[2])
    }
    return Bitmap.createBitmap(pixels, logo.width, logo.height, Bitmap.Config.ARGB_8888)
}
