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

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.geometry.Rect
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
import me.saket.telephoto.ExperimentalTelephotoApi
import me.saket.telephoto.zoomable.Viewport
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.ZoomableImageState
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.spatial.CoordinateSpace
import xyz.quaver.pupil.R
import xyz.quaver.pupil.util.SpreadBitmap
import xyz.quaver.pupil.util.SpreadLayout
import xyz.quaver.pupil.util.downloader.Cache
import xyz.quaver.pupil.util.downloader.DownloadFailure
import xyz.quaver.pupil.util.downloader.DownloadState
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
    data object Partial : SpreadImage
    data object Missing : SpreadImage
    data class Ready(val images: List<SpreadBitmap>, val originals: List<SpreadBitmap>) : SpreadImage
}

internal fun hasReadableHalf(progress: List<ImageProgress?>): Boolean =
    progress.size == 2 && progress.any { it is ImageProgress.Complete } && progress.any { it is ImageProgress.Failed }

private fun Modifier.spreadHalf(scope: BoxScope, index: Int) = with(scope) {
    this@spreadHalf.fillMaxHeight()
        .fillMaxWidth(0.5f)
        .align(if (index == 0) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight)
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
    onDisplayed: (Int, Int) -> Unit = { _, _ -> },
    onReadyChange: (Boolean) -> Unit = {},
    onRecover: () -> Unit = {},
): Unit = key(galleryID, pages) {
    val context = LocalContext.current
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)

    var width by remember { mutableIntStateOf(0) }

    // Image progress is not snapshot state, and a failed page can be put back on
    // its way by a retry, so it is asked after until the spread is on disk.
    val settled by remember {
        derivedStateOf {
            when (Downloads.state(galleryID)) {
                is DownloadState.Complete, is DownloadState.Failed, DownloadState.Paused -> true
                else -> false
            }
        }
    }
    var retry by remember { mutableIntStateOf(0) }
    val recover = {
        retry++
        onRecover()
    }
    val image by produceState<SpreadImage>(SpreadImage.Loading(0f), settled, retry) {
        var checked = false
        while (true) {
            val progress = pages.map { Downloads.imageProgress(galleryID, it) }

            if (progress.all { it is ImageProgress.Complete }) {
                val images = withContext(Dispatchers.IO) {
                    pages.map { page ->
                        try {
                            cache.getImage(page)
                        } catch (_: java.io.IOException) {
                            null
                        } catch (_: SecurityException) {
                            null
                        }
                    }
                }

                if (images.all { it != null }) {
                    val originals = images.map { SpreadBitmap(it!!.uri) }
                    value = SpreadImage.Ready(context.spreadImages(cache, pages, originals), originals)
                    return@produceState
                }
                // A provider may briefly miss a page during publication. Once the
                // transfer has stopped, confirm the miss and wait for a new request.
                if (settled && checked) {
                    value = if (images.any { it != null }) SpreadImage.Partial else SpreadImage.Missing
                    return@produceState
                }
                checked = settled
            } else checked = false

            value = if (hasReadableHalf(progress)) SpreadImage.Partial
            else progress.filterIsInstance<ImageProgress.Failed>().minOfOrNull { it.reason }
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
            // Preserve the spread's position and physical page order. Each side
            // reports only its own displayed page. The whole spread stays unready
            // for automatic turns until the missing side has been repaired.
            SpreadImage.Partial -> pages.forEachIndexed { index, page ->
                ReaderSpread(
                    galleryID = galleryID,
                    cache = cache,
                    pages = listOf(page),
                    label = (page + 1).toString(),
                    size = IntSize((size.width / 2).coerceAtLeast(1), size.height),
                    contentScale = ContentScale.Fit,
                    onTap = { x -> currentOnTap((index + x) / 2f) },
                    onLongPress = currentOnLongPress,
                    modifier = Modifier.spreadHalf(this, index),
                    visiblePages = visiblePages,
                    onDisplayed = onDisplayed,
                    onRecover = recover,
                )
            }
            is SpreadImage.Ready -> {
                var useOriginals by remember { mutableStateOf(false) }
                val images = if (useOriginals) current.originals else current.images
                val split = images.size > 1
                val displayed = images.mapIndexed { index, bitmap ->
                    key(index, bitmap) {
                        var loaded by remember(size) { mutableStateOf(false) }
                        val request = remember(size) {
                            ImageRequest.Builder(context)
                                .data(bitmap.uri)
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
                        val onLongClick = remember(state, size) {
                            { offset: Offset ->
                                if (loaded && state.isImageDisplayed) {
                                    val page = pressedPage(pages, index, bitmap.layout, state.imageBounds(), offset)
                                    if (page != null) currentOnLongPress(page)
                                }
                            }
                        }
                        ZoomableAsyncImage(
                            model = request,
                            contentDescription = null,
                            modifier = if (split) Modifier.spreadHalf(this, index) else Modifier.fillMaxSize(),
                            state = state,
                            contentScale = if (split) ContentScale.Fit else contentScale,
                            onClick = onClick,
                            onLongClick = onLongClick,
                        )
                        loaded && state.isImageDisplayed
                    }
                }
                if (displayed.isNotEmpty() && displayed.all { it }) {
                    DisposableEffect(Unit) {
                        onReadyChange(true)
                        onDispose { onReadyChange(false) }
                    }
                }
                displayedSpreadEnd(pages, visiblePages, displayed)?.let { last ->
                    SideEffect { onDisplayed(pages.min() + 1, last) }
                }
            }

            else -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { currentOnTap(it.x / size.width.coerceAtLeast(1)) },
                            // Consume the hold without turning a page while no image is available.
                            onLongPress = {},
                        )
                    },
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (current is SpreadImage.Failed || current == SpreadImage.Missing) {
                    Text(
                        if (current is SpreadImage.Failed) stringResource(current.reason.message())
                        else stringResource(R.string.reader_missing_pages, pages.sorted().joinToString(", ") { (it + 1).toString() }),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    if (current == SpreadImage.Missing) TextButton(onClick = recover) {
                        Text(stringResource(R.string.audit_repair))
                    }
                } else {
                    LinearProgressIndicator(progress = { (current as SpreadImage.Loading).progress })
                    Text(label, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** Measure the full transformed image, including the portions outside the viewport. */
@OptIn(ExperimentalTelephotoApi::class)
private fun ZoomableImageState.imageBounds(): Rect = with(zoomableState.coordinateSystem) {
    contentBounds(clipToViewport = false).rectIn(CoordinateSpace.Viewport)
}

internal fun pressedPage(
    pages: List<Int>,
    imageIndex: Int,
    layout: SpreadLayout?,
    bounds: Rect,
    press: Offset,
): Int? {
    if (press !in bounds) return null
    // Each fallback image has its own viewport and gesture detector.
    if (layout == null) return pages.getOrNull(imageIndex)

    val x = (press.x - bounds.left) * layout.width / bounds.width
    val y = (press.y - bounds.top) * layout.height / bounds.height
    val index = layout.pages.indexOfFirst {
        x >= it.left && x < it.right && y >= it.top && y < it.bottom
    }
    return pages.getOrNull(index)
}

internal fun spreadTap(index: Int, x: Float, width: Int) = index * 0.5f + x / width.coerceAtLeast(1)

/** Paper turns and lazy lists also compose and load offscreen neighbors. */
internal fun displayedSpreadEnd(pages: List<Int>, visiblePages: IntRange, displayed: List<Boolean>): Int? {
    if (displayed.isEmpty() || !displayed.all { it } || pages.any { it + 1 !in visiblePages }) return null
    return pages.max() + 1
}
