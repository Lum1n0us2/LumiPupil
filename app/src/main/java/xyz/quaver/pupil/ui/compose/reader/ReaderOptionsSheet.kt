/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2026  tom5079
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

package xyz.quaver.pupil.ui.compose.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import xyz.quaver.pupil.R
import xyz.quaver.pupil.settings
import xyz.quaver.pupil.util.ReaderLayout
import xyz.quaver.pupil.util.ReaderOrientation
import xyz.quaver.pupil.util.Settings
import kotlin.math.roundToInt

private val SheetCornerRadius = 32.dp
private val HandleRadius = 32.dp
private val SheetElevation = 16.dp
private const val ScrimAlpha = 0.32f

private enum class SheetValue { Hidden, Expanded }

/**
 * The reader options, in a sheet pulled down from under the top bar by the handle
 * hanging from its bottom edge. The handle slides out of sight while
 * [handleVisible] is false.
 */
@Composable
fun ReaderOptionsSheet(handleVisible: Boolean, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()

    val state = remember { AnchoredDraggableState(SheetValue.Hidden) }
    var sheetHeight by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(sheetHeight) {
        if (sheetHeight > 0f)
            state.updateAnchors(
                DraggableAnchors {
                    SheetValue.Hidden at -sheetHeight
                    SheetValue.Expanded at 0f
                }
            )
    }

    val expanded = state.targetValue == SheetValue.Expanded
    val flingBehavior = AnchoredDraggableDefaults.flingBehavior(state)

    fun animateTo(value: SheetValue) {
        scope.launch { state.animateTo(value) }
    }

    BackHandler(expanded) { animateTo(SheetValue.Hidden) }

    val scrimAlpha by animateFloatAsState(if (expanded) ScrimAlpha else 0f, label = "ReaderOptionsScrim")
    val handleOffset by animateDpAsState(
        if (handleVisible || expanded) 0.dp else -HandleRadius - 4.dp,
        label = "ReaderOptionsHandle",
    )

    Box(modifier.fillMaxSize()) {
        if (scrimAlpha > 0f) {
            val scrim = MaterialTheme.colorScheme.scrim

            Canvas(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { animateTo(SheetValue.Hidden) } }
            ) {
                drawRect(scrim, alpha = scrimAlpha)
            }
        }

        Box(
            Modifier
                .fillMaxWidth()
                .offset { IntOffset(0, handleOffset.roundToPx()) }
        ) {
            val offset = state.offset.takeUnless { it.isNaN() } ?: -sheetHeight

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { sheetHeight = it.height.toFloat() }
                    .offset { IntOffset(0, offset.roundToInt()) }
                    .alpha(if (sheetHeight > 0f) 1f else 0f)
                    .anchoredDraggable(state, Orientation.Vertical, flingBehavior = flingBehavior),
                shape = TopSheetShape(SheetCornerRadius, HandleRadius),
                shadowElevation = SheetElevation,
            ) {
                Box {
                    ReaderOptions(settings.value) { transform -> settings.update(transform) }

                    Icon(
                        Icons.Default.ArrowDropDown,
                        contentDescription = stringResource(R.string.reader_options),
                        modifier = Modifier
                            .size(32.dp)
                            .align(Alignment.BottomCenter)
                            .offset(y = HandleRadius),
                    )
                }
            }

            if (!expanded)
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .size(HandleRadius * 2, HandleRadius)
                        .anchoredDraggable(state, Orientation.Vertical, flingBehavior = flingBehavior)
                        .pointerInput(Unit) { detectTapGestures { animateTo(SheetValue.Expanded) } }
                )
        }
    }
}

@Composable
private fun ReaderOptions(options: Settings, onChange: ((Settings) -> Settings) -> Unit) {
    val vertical = options.readerOrientation == ReaderOrientation.VERTICAL

    Column(Modifier.padding(horizontal = 16.dp)) {
        OptionRow(stringResource(R.string.reader_option_layout)) {
            Row {
                listOf(
                    Triple(ReaderLayout.SINGLE, SingleImage, R.string.reader_option_layout_single),
                    Triple(ReaderLayout.DOUBLE, DoubleImage, R.string.reader_option_layout_double),
                    Triple(ReaderLayout.AUTO, Icons.Default.AutoFixHigh, R.string.reader_option_layout_auto),
                ).forEach { (layout, icon, label) ->
                    IconButton(onClick = { onChange { it.copy(readerLayout = layout) } }) {
                        Icon(
                            icon,
                            contentDescription = stringResource(label),
                            tint =
                                if (options.readerLayout == layout) MaterialTheme.colorScheme.primary
                                else LocalContentColor.current,
                        )
                    }
                }
            }
        }

        OrientationPreview(
            vertical = vertical,
            reversed = options.readerReverse,
            snap = options.readerSnap,
            padding = options.readerPadding,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )

        OptionRow(stringResource(R.string.reader_option_orientation)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.reader_option_horizontal), style = MaterialTheme.typography.labelMedium)
                Switch(
                    checked = vertical,
                    onCheckedChange = { toVertical ->
                        onChange {
                            it.copy(
                                readerOrientation =
                                    if (toVertical) ReaderOrientation.VERTICAL else ReaderOrientation.HORIZONTAL
                            )
                        }
                    },
                )
                Text(stringResource(R.string.reader_option_vertical), style = MaterialTheme.typography.labelMedium)
            }
        }

        SwitchOption(stringResource(R.string.reader_option_reverse), options.readerReverse) { reverse ->
            onChange { it.copy(readerReverse = reverse) }
        }
        SwitchOption(stringResource(R.string.reader_option_snap), options.readerSnap) { snap ->
            onChange { it.copy(readerSnap = snap) }
        }
        SwitchOption(stringResource(R.string.reader_option_padding), options.readerPadding) { padding ->
            onChange { it.copy(readerPadding = padding) }
        }

        Box(Modifier.height(8.dp))
    }
}

@Composable
private fun OptionRow(title: String, control: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        control()
    }
}

@Composable
private fun SwitchOption(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    OptionRow(title) {
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** Pages sliding the way the options make them move: gliding, or stopping at each one. */
@Composable
private fun OrientationPreview(
    vertical: Boolean,
    reversed: Boolean,
    snap: Boolean,
    padding: Boolean,
    modifier: Modifier = Modifier,
) {
    val direction = if (reversed) -1f else 1f
    val spacing by animateFloatAsState(if (padding) 48f else 32f, label = "PreviewSpacing")
    val rotation by animateFloatAsState(if (vertical) 90f else 0f, label = "PreviewRotation")

    val offset by rememberInfiniteTransition(label = "Preview").animateFloat(
        initialValue = direction * (if (snap) 0f else spacing / 2),
        targetValue = direction * (if (snap) -spacing else -spacing / 2),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = if (snap) FastOutSlowInEasing else LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "PreviewOffset",
    )

    Box(
        modifier
            .size(48.dp)
            .clipToBounds()
            .rotate(rotation)
    ) {
        for (i in 0..4)
            Icon(
                SingleImage,
                contentDescription = null,
                modifier = Modifier
                    .size(48.dp)
                    .align(Alignment.CenterStart)
                    .offset { IntOffset((offset + spacing * (i - 2)).dp.roundToPx(), 0) },
            )
    }
}

/** A sheet with rounded bottom corners and a half-circle handle hanging from the middle of its bottom edge. */
private class TopSheetShape(private val cornerRadius: Dp, private val handleRadius: Dp) : Shape {

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val corner = with(density) { cornerRadius.toPx() }
        val handle = with(density) { handleRadius.toPx() }

        return Outline.Generic(
            Path().apply {
                lineTo(size.width, 0f)
                lineTo(size.width, size.height - corner)
                arcTo(
                    Rect(size.width - 2 * corner, size.height - 2 * corner, size.width, size.height),
                    startAngleDegrees = 0f,
                    sweepAngleDegrees = 90f,
                    forceMoveTo = false,
                )
                lineTo(size.width / 2 + handle, size.height)
                arcTo(
                    Rect(size.width / 2 - handle, size.height - handle, size.width / 2 + handle, size.height + handle),
                    startAngleDegrees = 0f,
                    sweepAngleDegrees = 180f,
                    forceMoveTo = false,
                )
                lineTo(corner, size.height)
                arcTo(
                    Rect(0f, size.height - 2 * corner, 2 * corner, size.height),
                    startAngleDegrees = 90f,
                    sweepAngleDegrees = 90f,
                    forceMoveTo = false,
                )
                close()
            }
        )
    }
}

private val SingleImage: ImageVector by lazy {
    materialIcon(name = "Reader.SingleImage") {
        materialPath {
            moveTo(17.0f, 3.0f)
            lineTo(7.0f, 3.0f)
            curveToRelative(-1.1f, 0.0f, -2.0f, 0.9f, -2.0f, 2.0f)
            verticalLineToRelative(14.0f)
            curveToRelative(0.0f, 1.1f, 0.9f, 2.0f, 2.0f, 2.0f)
            horizontalLineToRelative(10.0f)
            curveToRelative(1.1f, 0.0f, 2.0f, -0.9f, 2.0f, -2.0f)
            lineTo(19.0f, 5.0f)
            curveToRelative(0.0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
            close()
            moveTo(17.0f, 19.0f)
            lineTo(7.0f, 19.0f)
            lineTo(7.0f, 5.0f)
            horizontalLineToRelative(10.0f)
            verticalLineToRelative(14.0f)
            close()
        }
    }
}

private val DoubleImage: ImageVector by lazy {
    materialIcon(name = "Reader.DoubleImage") {
        materialPath {
            moveTo(9.0f, 3.0f)
            lineTo(2.0f, 3.0f)
            curveToRelative(-1.1f, 0.0f, -2.0f, 0.9f, -2.0f, 2.0f)
            verticalLineToRelative(14.0f)
            curveToRelative(0.0f, 1.1f, 0.9f, 2.0f, 2.0f, 2.0f)
            horizontalLineToRelative(7.0f)
            curveToRelative(1.1f, 0.0f, 2.0f, -0.9f, 2.0f, -2.0f)
            lineTo(11.0f, 5.0f)
            curveToRelative(0.0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
            close()
            moveTo(9.0f, 19.0f)
            lineTo(2.0f, 19.0f)
            lineTo(2.0f, 5.0f)
            horizontalLineToRelative(7.0f)
            verticalLineToRelative(14.0f)
            close()
            moveTo(21.0f, 3.0f)
            lineTo(14.0f, 3.0f)
            curveToRelative(-1.1f, 0.0f, -2.0f, 0.9f, -2.0f, 2.0f)
            verticalLineToRelative(14.0f)
            curveToRelative(0.0f, 1.1f, 0.9f, 2.0f, 2.0f, 2.0f)
            horizontalLineToRelative(7.0f)
            curveToRelative(1.1f, 0.0f, 2.0f, -0.9f, 2.0f, -2.0f)
            lineTo(23.0f, 5.0f)
            curveToRelative(0.0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
            close()
            moveTo(21.0f, 19.0f)
            lineTo(14.0f, 19.0f)
            lineTo(14.0f, 5.0f)
            horizontalLineToRelative(7.0f)
            verticalLineToRelative(14.0f)
            close()
        }
    }
}
