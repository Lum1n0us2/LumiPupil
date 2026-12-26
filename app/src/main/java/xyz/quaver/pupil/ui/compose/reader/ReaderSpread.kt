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

import android.net.Uri
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.request.ImageRequest
import coil3.request.error
import coil3.size.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState
import xyz.quaver.pupil.R
import xyz.quaver.pupil.util.downloader.Cache
import xyz.quaver.pupil.util.downloader.DownloadFailure
import xyz.quaver.pupil.util.downloader.Downloads
import xyz.quaver.pupil.util.downloader.ImageProgress
import xyz.quaver.pupil.util.downloader.message
import xyz.quaver.pupil.util.spreadImages

private const val PROGRESS_POLL_INTERVAL = 1000L

private const val SINGLE_PAGE_MAX_ZOOM = 2f
private const val SPREAD_MAX_ZOOM = 4f

private sealed interface SpreadImage {
    data class Loading(val progress: Float) : SpreadImage
    data class Failed(val reason: DownloadFailure) : SpreadImage
    data class Ready(val images: List<Uri>, val originals: List<Uri>) : SpreadImage
}

/**
 * The pages of a spread, in physical left-to-right order. When the combined
 * image is unavailable each page can still be read and zoomed independently.
 *
 * [onTap] is handed where across the spread the tap landed, from 0 at the left
 * edge to 1 at the right, and [onLongPress] the page pressed.
 *
 * [size] is the box the spread is laid out in. The image is asked for at that
 * size rather than at the one the drawn node reports, so a spread composed ahead
 * of being shown -- the one a page turn is about to land on -- can finish
 * loading while it is still off screen instead of starting when it arrives.
 */
@Composable
fun ReaderSpread(
    galleryID: Int,
    cache: Cache,
    pages: List<Int>,
    label: String,
    size: IntSize,
    contentScale: ContentScale,
    onTap: (Float) -> Unit,
    onLongPress: (Int) -> Unit,
    modifier: Modifier = Modifier,
    visiblePages: IntRange = IntRange.EMPTY,
    onDisplayed: (Int) -> Unit = {},
) = key(galleryID, pages) {
    val context = LocalContext.current
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)

    var width by remember { mutableIntStateOf(0) }

    // Image progress is not snapshot state, and a failed page can be put back on
    // its way by a retry, so it is asked after until the spread is on disk.
    val image by produceState<SpreadImage>(SpreadImage.Loading(0f), galleryID, pages) {
        while (true) {
            val progress = pages.map { Downloads.imageProgress(galleryID, it) }

            if (progress.all { it is ImageProgress.Complete }) {
                val images = withContext(Dispatchers.IO) { pages.map { cache.getImage(it) } }

                if (images.all { it != null }) {
                    val originals = images.map { it!!.uri }
                    value = SpreadImage.Ready(context.spreadImages(cache, pages, originals), originals)
                    return@produceState
                }
            }

            value = progress.filterIsInstance<ImageProgress.Failed>().minOfOrNull { it.reason }
                ?.let { SpreadImage.Failed(it) }
                ?: SpreadImage.Loading(
                    progress.minOf {
                        when (it) {
                            is ImageProgress.Complete -> 1f
                            is ImageProgress.Downloading -> it.fraction
                            else -> 0f
                        }
                    }
                )

            delay(PROGRESS_POLL_INTERVAL)
        }
    }

    Box(
        modifier.onSizeChanged { width = it.width },
        contentAlignment = Alignment.Center,
    ) {
        when (val current = image) {
            is SpreadImage.Ready -> {
                var useOriginals by remember { mutableStateOf(false) }
                val images = if (useOriginals) current.originals else current.images
                val split = images.size > 1
                val displayed = images.mapIndexed { index, uri ->
                    key(index, uri) {
                        var loaded by remember(size) { mutableStateOf(false) }
                        val request = remember(size) {
                            ImageRequest.Builder(context)
                                .data(uri)
                                .size(Size((size.width / images.size).coerceAtLeast(1), size.height.coerceAtLeast(1)))
                                .error(R.drawable.image_broken_variant)
                                .listener(
                                    onError = { _, _ ->
                                        loaded = false
                                        useOriginals = true
                                    },
                                    onSuccess = { _, _ -> loaded = true },
                                )
                                .build()
                        }
                        val maxZoom = if (pages.size > 1 && !split) SPREAD_MAX_ZOOM else SINGLE_PAGE_MAX_ZOOM
                        val state = rememberZoomableImageState(
                            rememberZoomableState(ZoomSpec(maxZoomFactor = maxZoom))
                        )
                        // Changing the listener while Telephoto waits for a double tap drops the first tap.
                        val onClick = remember {
                            { offset: Offset -> currentOnTap(spreadTap(index, offset.x, width)) }
                        }
                        val onLongClick = remember {
                            { offset: Offset ->
                                currentOnLongPress(
                                    if (split) pages[index] else pressedPage(pages, offset.x / width.coerceAtLeast(1))
                                )
                            }
                        }
                        ZoomableAsyncImage(
                            model = request,
                            contentDescription = null,
                            modifier = if (split) Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(0.5f)
                                .align(if (index == 0) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight)
                            else Modifier.fillMaxSize(),
                            state = state,
                            contentScale = if (split) ContentScale.Fit else contentScale,
                            onClick = onClick,
                            onLongClick = onLongClick,
                        )
                        loaded && state.isImageDisplayed
                    }
                }
                displayedSpreadEnd(pages, visiblePages, displayed)?.let { last ->
                    SideEffect { onDisplayed(last) }
                }
            }

            else -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { currentOnTap(it.x / size.width.coerceAtLeast(1)) },
                            onLongPress = {
                                currentOnLongPress(
                                    pressedPage(pages, it.x / size.width.coerceAtLeast(1))
                                )
                            },
                        )
                    },
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (current is SpreadImage.Failed)
                    Text(
                        stringResource(current.reason.message()),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                else {
                    LinearProgressIndicator(progress = { (current as SpreadImage.Loading).progress })
                    Text(label, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** The page of a spread under a press, from the fraction across it. */
private fun pressedPage(pages: List<Int>, x: Float) = pages[if (x < 0.5f) 0 else pages.lastIndex]

internal fun spreadTap(index: Int, x: Float, width: Int) = index * 0.5f + x / width.coerceAtLeast(1)

/** Paper turns and lazy lists also compose and load offscreen neighbors. */
internal fun displayedSpreadEnd(pages: List<Int>, visiblePages: IntRange, displayed: List<Boolean>): Int? {
    if (displayed.isEmpty() || !displayed.all { it } || pages.any { it + 1 !in visiblePages }) return null
    return pages.max() + 1
}
