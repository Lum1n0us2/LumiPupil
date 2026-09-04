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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlin.math.roundToInt
import xyz.quaver.pupil.R
import xyz.quaver.pupil.ui.viewmodel.GalleryListViewModel

/**
 * The gallery list every top level destination is built from: a floating search
 * bar over a page of [GalleryBlockCard]s, with the pull-to-turn gesture around
 * it and the detail dialog on top.
 *
 * [actions] fills the collapsed search bar's trailing row.
 */
@Composable
fun GalleryList(
    viewModel: GalleryListViewModel,
    modifier: Modifier = Modifier,
    onGalleryClick: (Int) -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val density = LocalDensity.current
    // The bar is 64dp tall including its margin. The status bar inset is already
    // applied (and consumed) by the Scaffold, so it must not be added again here.
    val searchBarSpace = 64.dp
    val searchBarHeightPx = with(density) { searchBarSpace.roundToPx() }

    // Slides the search bar away as the list scrolls down, mirroring the
    // reference implementation's SearchLayout.
    val nestedScroll = remember(searchBarHeightPx, viewModel) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                viewModel.searchBarOffset =
                    (viewModel.searchBarOffset + available.y.roundToInt())
                        .coerceIn(-searchBarHeightPx, 0)
                return Offset.Zero
            }
        }
    }

    var searchBarState by rememberSaveable { mutableStateOf(HitomiSearchBarState.NORMAL) }

    // A detail opened from another detail stacks, the way the dialogs did.
    val detailStack = rememberSaveable(saver = detailStackSaver) { mutableStateListOf() }

    // A page turn replaces the whole list, so start it back at the top the way
    // rebinding the RecyclerView did.
    val listState = rememberLazyListState()

    LaunchedEffect(viewModel.currentPage) { listState.scrollToItem(0) }

    HitomiSearchBar(
        query = viewModel.query,
        onQueryChange = viewModel::onQueryChange,
        topOffset = viewModel.searchBarOffset,
        onTopOffsetChange = { viewModel.searchBarOffset = it },
        state = searchBarState,
        onStateChange = { searchBarState = it },
        onOpenGallery = { galleryID ->
            searchBarState = HitomiSearchBarState.NORMAL
            detailStack.add(galleryID)
        },
        actions = actions,
    ) {
        PageTurnBox(
            currentPage = viewModel.currentPage,
            // Turning while a page is still loading would race the fetch.
            canTurnPrev = viewModel.prevPageAvailable && !viewModel.loading,
            canTurnNext = viewModel.nextPageAvailable && !viewModel.loading,
            onPageTurn = viewModel::goToPage,
            modifier = modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                val exception = viewModel.exception

                when {
                    exception != null -> ErrorState(
                        modifier = Modifier.align(Alignment.Center),
                        throwable = exception,
                        onRetry = viewModel::load,
                    )

                    viewModel.loading && viewModel.galleries.isEmpty() ->
                        CircularProgressIndicator(Modifier.align(Alignment.Center))

                    viewModel.galleries.isEmpty() -> ErrorMessage(
                        modifier = Modifier.align(Alignment.Center),
                        kaomoji = "(ﾟoﾟ;;",
                    ) {
                        Text(stringResource(R.string.main_no_result))
                    }

                    else -> LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(nestedScroll),
                        // Leave room for the floating search bar.
                        contentPadding = PaddingValues(
                            start = 8.dp,
                            end = 8.dp,
                            top = searchBarSpace + 8.dp,
                            bottom = 8.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(viewModel.galleries, key = { it.id }) { galleryBlock ->
                            GalleryBlockCard(
                                galleryBlock = galleryBlock,
                                onClick = { onGalleryClick(galleryBlock.id) },
                                onLongClick = { detailStack.add(galleryBlock.id) },
                            )
                        }
                    }
                }
            }
        }
    }

    // Keyed, so a detail opened from a detail starts at its own top instead of
    // inheriting the scroll position of the one underneath it.
    detailStack.lastOrNull()?.let { galleryID ->
        key(galleryID) {
            GalleryDetailDialog(
                galleryID = galleryID,
                onDismiss = { detailStack.removeAt(detailStack.lastIndex) },
                onOpen = onGalleryClick,
                onTagClick = { tag ->
                    viewModel.onQueryChange(tag)
                    detailStack.clear()
                },
                onRelatedLongClick = { detailStack.add(it) },
            )
        }
    }
}

private val detailStackSaver = listSaver<SnapshotStateList<Int>, Int>(
    save = { it.toList() },
    restore = { it.toMutableStateList() },
)

@Composable
private fun ErrorState(modifier: Modifier, throwable: Throwable, onRetry: () -> Unit) {
    var showDetail by remember { mutableStateOf(false) }

    ErrorMessage(modifier = modifier, kaomoji = "(×_×)⌒☆") {
        Text(stringResource(R.string.search_error_title))
        Row {
            TextButton(onClick = { showDetail = true }) {
                Text(stringResource(R.string.search_error_detail))
            }
            TextButton(onClick = onRetry) {
                Text(stringResource(R.string.reader_fab_retry))
            }
        }
    }

    if (showDetail) {
        Dialog(onDismissRequest = { showDetail = false }) {
            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = throwable::class.simpleName ?: "Exception",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = throwable.stackTraceToString(),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                    )
                    TextButton(
                        modifier = Modifier.align(Alignment.End),
                        onClick = { showDetail = false },
                    ) { Text(stringResource(android.R.string.ok)) }
                }
            }
        }
    }
}

/** Kaomoji + message, matching the reference implementation's empty/error states. */
@Composable
fun ErrorMessage(
    modifier: Modifier = Modifier,
    kaomoji: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = kaomoji,
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        content()
    }
}
