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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlin.math.roundToInt
import xyz.quaver.pupil.R
import xyz.quaver.pupil.hitomi.GalleryBlock
import xyz.quaver.pupil.hitomi.SortMode
import xyz.quaver.pupil.ui.viewmodel.SearchViewModel

private val sortModeLabels = listOf(
    SortMode.DATE_ADDED to "Date Added",
    SortMode.DATE_PUBLISHED to "Date Published",
    SortMode.POPULAR_TODAY to "Popular: Today",
    SortMode.POPULAR_WEEK to "Popular: Week",
    SortMode.POPULAR_MONTH to "Popular: Month",
    SortMode.POPULAR_YEAR to "Popular: Year",
    SortMode.RANDOM to "Random",
)

@Composable
fun SearchScreen(
    modifier: Modifier = Modifier,
    onGalleryClick: (Int) -> Unit = {},
    viewModel: SearchViewModel = viewModel(),
) {
    // Kick off the first page once, rather than on every recomposition.
    LaunchedEffect(Unit) {
        if (viewModel.searchResults.isEmpty() && viewModel.exception == null) viewModel.search()
    }

    val density = LocalDensity.current
    // Matches the reference: the bar is 64dp tall and sits below the status bar,
    // so the list has to start below that and may slide up by the same amount.
    val statusBarPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val searchBarSpace = statusBarPadding + 64.dp
    val searchBarHeightPx = with(density) { searchBarSpace.roundToPx() }

    // Slides the search bar away as the list scrolls down, mirroring the
    // reference implementation's SearchLayout.
    val nestedScroll = remember(searchBarHeightPx) {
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

    HitomiSearchBar(
        tags = viewModel.tags,
        onTagsChange = viewModel::onTagsChange,
        defaultTags = viewModel.defaultTags,
        onDefaultTagsChange = viewModel::onDefaultTagsChange,
        favoriteTags = viewModel.favoriteTagSet.toSet(),
        onFavoriteToggle = viewModel::onFavoriteToggle,
        text = viewModel.searchText,
        onTextChange = viewModel::onSearchTextChange,
        suggestions = viewModel.suggestions,
        topOffset = viewModel.searchBarOffset,
        onTopOffsetChange = { viewModel.searchBarOffset = it },
        state = searchBarState,
        onStateChange = { newState ->
            val wasSearching = searchBarState == HitomiSearchBarState.SEARCH
            searchBarState = newState

            // Collapsing commits the edited query, as the reference does.
            if (wasSearching && newState == HitomiSearchBarState.NORMAL) viewModel.submitQuery()
        },
        actions = {
            SortModeMenu(
                sortMode = viewModel.sortMode,
                onSortModeChange = viewModel::onSortModeChange,
            )
        },
    ) {
        Column(modifier = modifier.fillMaxSize()) {
            Box(modifier = Modifier.weight(1f)) {
                val exception = viewModel.exception

                when {
                    exception != null -> ErrorState(
                        modifier = Modifier.align(Alignment.Center),
                        throwable = exception,
                        onRetry = viewModel::search,
                    )

                    viewModel.loading && viewModel.searchResults.isEmpty() ->
                        CircularProgressIndicator(Modifier.align(Alignment.Center))

                    viewModel.searchResults.isEmpty() -> ErrorMessage(
                        modifier = Modifier.align(Alignment.Center),
                        kaomoji = "(ﾟoﾟ;;",
                    ) {
                        Text("No result")
                    }

                    else -> LazyColumn(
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
                        items(viewModel.searchResults, key = { it.id }) { galleryBlock ->
                            GalleryBlockCard(
                                galleryBlock = galleryBlock,
                                onClick = { onGalleryClick(galleryBlock.id) },
                            )
                        }
                    }
                }
            }

            if (viewModel.maxPage > 1) {
                PageControls(
                    currentPage = viewModel.currentPage,
                    maxPage = viewModel.maxPage,
                    totalItems = viewModel.totalItems,
                    prevAvailable = viewModel.prevPageAvailable,
                    nextAvailable = viewModel.nextPageAvailable,
                    onPageChange = viewModel::goToPage,
                )
            }
        }
    }
}

@Composable
fun SortModeMenu(sortMode: SortMode, onSortModeChange: (SortMode) -> Unit) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.sort_variant), contentDescription = "Sort")
        }

        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            sortModeLabels.forEachIndexed { index, (mode, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    trailingIcon = {
                        RadioButton(
                            selected = sortMode == mode,
                            onClick = {
                                expanded = false
                                onSortModeChange(mode)
                            },
                        )
                    },
                    onClick = {
                        expanded = false
                        onSortModeChange(mode)
                    },
                )
                if (index != sortModeLabels.lastIndex) HorizontalDivider()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GalleryBlockCard(galleryBlock: GalleryBlock, onClick: () -> Unit) {
    Card(modifier = Modifier
        .fillMaxWidth()
        .clickable(onClick = onClick)) {
        Row(modifier = Modifier.padding(8.dp)) {
            RemoteImage(
                url = galleryBlock.thumbnails.firstOrNull(),
                modifier = Modifier
                    .width(100.dp)
                    .aspectRatio(0.7f)
                    .clip(RoundedCornerShape(4.dp)),
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = galleryBlock.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                if (galleryBlock.artists.isNotEmpty()) {
                    Text(
                        text = galleryBlock.artists.joinToString(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Text(
                    text = buildString {
                        append(galleryBlock.type)
                        if (galleryBlock.language.isNotEmpty()) {
                            append(" · ")
                            append(galleryBlock.language)
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (galleryBlock.relatedTags.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        galleryBlock.relatedTags.take(5).forEach { tag ->
                            AssistChip(
                                onClick = { },
                                label = {
                                    Text(
                                        text = tag.substringAfter(':'),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                },
                                colors = AssistChipDefaults.assistChipColors(),
                                modifier = Modifier.height(28.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PageControls(
    currentPage: Int,
    maxPage: Int,
    totalItems: Int,
    prevAvailable: Boolean,
    nextAvailable: Boolean,
    onPageChange: (Int) -> Unit,
) {
    HorizontalDivider()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        IconButton(
            onClick = { onPageChange(currentPage - 1) },
            enabled = prevAvailable,
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Previous page")
        }

        Text(
            text = "$currentPage / $maxPage  ($totalItems)",
            style = MaterialTheme.typography.labelLarge,
        )

        IconButton(
            onClick = { onPageChange(currentPage + 1) },
            enabled = nextAvailable,
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next page")
        }
    }
}

@Composable
private fun ErrorState(modifier: Modifier, throwable: Throwable, onRetry: () -> Unit) {
    var showDetail by remember { mutableStateOf(false) }

    ErrorMessage(modifier = modifier, kaomoji = "(×_×)⌒☆") {
        Text("An Error occurred")
        Row {
            TextButton(onClick = { showDetail = true }) { Text("Detail") }
            TextButton(onClick = onRetry) { Text("Retry") }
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
                    ) { Text("OK") }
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
