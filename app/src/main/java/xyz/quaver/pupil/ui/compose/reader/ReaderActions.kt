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

import androidx.compose.animation.graphics.ExperimentalAnimationGraphicsApi
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.clickable
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import kotlinx.coroutines.delay
import xyz.quaver.pupil.R

class ReaderAction(
    val label: String,
    val icon: @Composable () -> Painter,
    val onClick: () -> Unit,
)

@Composable
fun ReaderActionItem(action: ReaderAction, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(action.label) },
        leadingContent = { Icon(action.icon(), contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/** The download arrow, drawn over and over for as long as it is composed. */
@OptIn(ExperimentalAnimationGraphicsApi::class)
@Composable
fun downloadingPainter(): Painter {
    val image = AnimatedImageVector.animatedVectorResource(R.drawable.ic_downloading)
    var cycle by remember { mutableIntStateOf(0) }

    LaunchedEffect(image) {
        while (true) {
            delay(image.totalDuration.toLong())
            cycle++
        }
    }

    return key(cycle) {
        var atEnd by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) { atEnd = true }

        rememberAnimatedVectorPainter(image, atEnd)
    }
}
