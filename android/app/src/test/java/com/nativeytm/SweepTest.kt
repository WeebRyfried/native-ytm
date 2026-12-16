package com.nativeytm

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import com.nativeytm.ui.lyrics.Spans
import com.nativeytm.ui.lyrics.Swept
import com.nativeytm.ui.lyrics.paintSwept
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Words sung so far are drawn at full brightness, however the line was drawn before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SweepTest {
    @Test
    fun sungWordsAreFullyLit() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val density = Density(1f)
        val text = TextMeasurer(createFontFamilyResolver(context), density, LayoutDirection.Ltr)
            .measure("WWWW WWWW", TextStyle(fontSize = 48.sp))
        val line = Swept(text, Spans(listOf(listOf(0.0, 1.0, 0.0, 5.0), listOf(1.0, 2.0, 5.0, 9.0))))
        val (width, height) = text.size.width to text.size.height
        val image = ImageBitmap(width, height)
        val dim = Color.White.copy(alpha = 0.3f)
        CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(image), Size(width.toFloat(), height.toFloat())) {
            // Not yet sung, then wiped, then sung as far as the space.
            paintSwept(line, Offset.Zero, 0f, dim, Color.White)
            drawRect(Color.Black, blendMode = BlendMode.Src)
            paintSwept(line, Offset.Zero, 4f, dim, Color.White)
        }
        val pixels = IntArray(width * height)
        image.readPixels(pixels)
        val sung = line.edge(4, 0f).toInt() - 1
        val brightest = (0 until height).maxOf { y -> (0 until sung).maxOf { x -> pixels[y * width + x] and 0xff } }
        assertEquals(255, brightest)
    }
}
