package xyz.quaver.pupil.ui.compose

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class FlatThemeTest {
    @Test fun lightThemeTextContrast() = checkContrast(LightColorScheme)

    @Test fun darkThemeTextContrast() = checkContrast(DarkColorScheme)

    private fun checkContrast(colors: ColorScheme) = with(colors) {
        assertContrast(onSurface, surface)
        assertContrast(onSurfaceVariant, surface)
        assertContrast(onSurfaceVariant, surfaceVariant)
        assertContrast(onBackground, background)
        assertContrast(primary, surface)
        assertContrast(onPrimary, primary)
        assertContrast(onPrimaryContainer, primaryContainer)
        assertContrast(onSecondaryContainer, secondaryContainer)
        assertContrast(error, surface)
    }

    private fun assertContrast(foreground: Color, background: Color) {
        val a = foreground.luminance()
        val b = background.luminance()
        val ratio = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        assertTrue("$foreground on $background has a contrast ratio of $ratio", ratio >= 4.5f)
    }
}
