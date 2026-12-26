package xyz.quaver.pupil.ui.compose

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlatThemeTest {
    @Test fun lightThemeTextContrast() = checkContrast(LightColorScheme)

    @Test fun darkThemeTextContrast() = checkContrast(DarkColorScheme)

    @Test fun favoriteColorWinsWithoutChangingOrdinaryTagColors() {
        for (theme in listOf(LightColorScheme, DarkColorScheme)) {
            val palette = theme.tags
            assertEquals(palette.female, palette.colors("female", false))
            assertEquals(palette.male, palette.colors("male", false))
            assertEquals(palette.neutral, palette.colors("artist", false))
            assertEquals(palette.neutral, palette.colors(null, false))
            for (area in listOf("female", "male", "tag", "artist", null)) {
                assertEquals(palette.favorite, palette.colors(area, true))
            }
            val roles = listOf(palette.female, palette.male, palette.favorite, palette.neutral)
            assertEquals(4, roles.map { it.container }.distinct().size)
        }
    }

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
        for (colors in listOf(tags.female, tags.male, tags.favorite, tags.neutral)) {
            assertContrast(colors.content, colors.container)
            assertContrast(colors.content, surface)
            assertContrast(colors.content, surfaceContainer)
        }
        assertContrast(tags.female.content, tags.favorite.container)
        assertContrast(tags.male.content, tags.favorite.container)
    }

    private fun assertContrast(foreground: Color, background: Color) {
        val a = foreground.luminance()
        val b = background.luminance()
        val ratio = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        assertTrue("$foreground on $background has a contrast ratio of $ratio", ratio >= 4.5f)
    }
}
