/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2019  tom5079
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package xyz.quaver.pupil.ui.compose

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ink = Color(0xFF1A1A1A)
private val Graphite = Color(0xFF4A4A4A)
private val Blue = Color(0xFF0066FF)
private val Sky = Color(0xFF8FB8FF)
private val Paper = Color.White

internal val LightColorScheme = lightColorScheme(
    primary = Blue, onPrimary = Paper,
    primaryContainer = Color(0xFFE5EFFF), onPrimaryContainer = Color(0xFF003F9E),
    inversePrimary = Sky,
    secondary = Graphite, onSecondary = Paper,
    secondaryContainer = Color(0xFFECEEF1), onSecondaryContainer = Ink,
    tertiary = Ink, onTertiary = Paper,
    tertiaryContainer = Color(0xFFE5EFFF), onTertiaryContainer = Color(0xFF003F9E),
    background = Paper, onBackground = Ink,
    surface = Paper, onSurface = Ink,
    surfaceVariant = Color(0xFFF1F3F6), onSurfaceVariant = Graphite,
    surfaceTint = Color.Transparent,
    inverseSurface = Ink, inverseOnSurface = Paper,
    outline = Color(0xFF787B81), outlineVariant = Color(0xFFDBDEE3),
    scrim = Ink,
    surfaceBright = Paper, surfaceDim = Color(0xFFDFE1E5),
    surfaceContainer = Color(0xFFF4F5F7),
    surfaceContainerHigh = Color(0xFFEEF0F3),
    surfaceContainerHighest = Color(0xFFE7E9ED),
    surfaceContainerLow = Color(0xFFF8F9FA),
    surfaceContainerLowest = Paper,
)

internal val DarkColorScheme = darkColorScheme(
    primary = Sky, onPrimary = Color(0xFF092248),
    primaryContainer = Color(0xFF17345E), onPrimaryContainer = Color(0xFFDDEBFF),
    inversePrimary = Blue,
    secondary = Color(0xFFCCD0D6), onSecondary = Ink,
    secondaryContainer = Color(0xFF34373D), onSecondaryContainer = Paper,
    tertiary = Paper, onTertiary = Ink,
    tertiaryContainer = Color(0xFF17345E), onTertiaryContainer = Color(0xFFDDEBFF),
    background = Color(0xFF141414), onBackground = Paper,
    surface = Ink, onSurface = Paper,
    surfaceVariant = Color(0xFF2A2C30), onSurfaceVariant = Color(0xFFCCCFD5),
    surfaceTint = Color.Transparent,
    inverseSurface = Paper, inverseOnSurface = Ink,
    outline = Color(0xFF90949C), outlineVariant = Color(0xFF41444A),
    scrim = Color(0xFF0D0D0D),
    surfaceBright = Color(0xFF383A3F), surfaceDim = Color(0xFF141414),
    surfaceContainer = Color(0xFF222326),
    surfaceContainerHigh = Color(0xFF292B2E),
    surfaceContainerHighest = Color(0xFF33353A),
    surfaceContainerLow = Ink,
    surfaceContainerLowest = Color(0xFF141414),
)

internal data class TagColors(val container: Color, val content: Color)

internal class TagPalette(
    val female: TagColors,
    val male: TagColors,
    val favorite: TagColors,
    val neutral: TagColors,
) {
    fun colors(area: String?, isFavorite: Boolean) = when {
        isFavorite -> favorite
        area == "female" -> female
        area == "male" -> male
        else -> neutral
    }
}

private val LightTags = TagPalette(
    female = TagColors(Color(0xFFFFE5EF), Color(0xFFA31651)),
    male = TagColors(LightColorScheme.primaryContainer, Color(0xFF084DAF)),
    favorite = TagColors(Color(0xFFFFEEC5), Color(0xFF834800)),
    neutral = TagColors(LightColorScheme.surfaceVariant, LightColorScheme.onSurfaceVariant),
)

private val DarkTags = TagPalette(
    female = TagColors(Color(0xFF502138), Color(0xFFFFB3D1)),
    male = TagColors(DarkColorScheme.primaryContainer, Color(0xFFABCDFF)),
    favorite = TagColors(Color(0xFF493415), Color(0xFFFFD179)),
    neutral = TagColors(DarkColorScheme.surfaceVariant, DarkColorScheme.onSurfaceVariant),
)

internal val ColorScheme.tags: TagPalette
    get() = if (surface.luminance() < 0.5f) DarkTags else LightTags

private val FlatShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = RoundedCornerShape(2.dp),
    medium = RoundedCornerShape(4.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(8.dp),
)

private fun type(size: Int, height: Int, weight: FontWeight, tracking: Float = 0f) =
    TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = weight,
        fontSize = size.sp, lineHeight = height.sp, letterSpacing = tracking.sp,
    )

private val FlatTypography = Typography(
    displaySmall = type(36, 44, FontWeight.Bold, -0.8f),
    headlineMedium = type(28, 36, FontWeight.Bold, -0.6f),
    headlineSmall = type(24, 32, FontWeight.Bold, -0.4f),
    titleLarge = type(20, 27, FontWeight.Bold, -0.25f),
    titleMedium = type(16, 23, FontWeight.SemiBold),
    titleSmall = type(14, 20, FontWeight.SemiBold),
    bodyLarge = type(16, 25, FontWeight.Normal),
    bodyMedium = type(14, 21, FontWeight.Normal),
    bodySmall = type(12, 18, FontWeight.Normal),
    labelLarge = type(14, 20, FontWeight.SemiBold, 0.1f),
    labelMedium = type(12, 16, FontWeight.Medium, 0.15f),
    labelSmall = type(11, 16, FontWeight.Medium, 0.15f),
)

@Composable
fun PupilTheme(
    useDarkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (useDarkTheme) DarkColorScheme else LightColorScheme,
        shapes = FlatShapes,
        typography = FlatTypography,
        content = content,
    )
}
