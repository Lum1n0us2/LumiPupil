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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.R
import xyz.quaver.pupil.favoriteTags
import xyz.quaver.pupil.favorites
import xyz.quaver.pupil.hitomi.GalleryBlock
import xyz.quaver.pupil.hitomi.SortMode
import xyz.quaver.pupil.hitomi.getGalleryInfo
import xyz.quaver.pupil.types.Tag
import xyz.quaver.pupil.ui.viewmodel.SearchViewModel
import xyz.quaver.pupil.util.translations
import xyz.quaver.pupil.util.wordCapitalize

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
    // The bar is 64dp tall including its margin. The status bar inset is already
    // applied (and consumed) by the Scaffold, so it must not be added again here.
    val searchBarSpace = 64.dp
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
        query = viewModel.query,
        onQueryChange = viewModel::onQueryChange,
        topOffset = viewModel.searchBarOffset,
        onTopOffsetChange = { viewModel.searchBarOffset = it },
        state = searchBarState,
        onStateChange = { searchBarState = it },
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

/** Master caps the chip group and hides the rest behind a "..." chip. */
private const val MAX_CHIPS = 10

/** Language code -> display name, straight from the `languages` string-array. */
@Composable
private fun rememberLanguageNames(): Map<String, String> {
    val languages = stringArrayResource(R.array.languages)

    return remember(languages) {
        languages.mapNotNull {
            it.split('|', limit = 2).takeIf { split -> split.size == 2 }
        }.associate { (code, name) -> code to name }
    }
}

/**
 * Ported from `galleryblock_item.xml` / [xyz.quaver.pupil.adapters.GalleryBlockAdapter]:
 * a 150dp thumbnail stretched to the height of the detail column, then a divider
 * and a footer holding the gallery ID, page count and favourite toggle.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GalleryBlockCard(galleryBlock: GalleryBlock, onClick: () -> Unit) {
    val languageNames = rememberLanguageNames()

    var isFavorite by remember(galleryBlock.id) {
        mutableStateOf(favorites.contains(galleryBlock.id))
    }

    // Not part of GalleryBlock, so master shows "-" until the info request lands.
    val pageCount by produceState<Int?>(null, galleryBlock.id) {
        value = withContext(Dispatchers.IO) {
            runCatching { getGalleryInfo(galleryBlock.id).files.size }.getOrNull()
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(4.dp),
    ) {
        Row {
            // Keeps its own aspect ratio and sits centred beside the details,
            // the way adjustViewBounds leaves it in the ConstraintLayout.
            RemoteImage(
                url = galleryBlock.thumbnails.firstOrNull(),
                modifier = Modifier
                    .align(Alignment.CenterVertically)
                    .width(150.dp)
                    .heightIn(min = 200.dp),
                contentScale = ContentScale.Fit,
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 8.dp, end = 8.dp, top = 8.dp),
            ) {
                Text(
                    text = galleryBlock.title,
                    style = MaterialTheme.typography.headlineSmall,
                )

                if (galleryBlock.artists.isNotEmpty()) {
                    val artists = galleryBlock.artists.joinToString { it.wordCapitalize() }

                    Text(
                        text = if (galleryBlock.groups.isEmpty())
                            artists
                        else
                            stringResource(
                                R.string.galleryblock_artist_with_group,
                                artists,
                                galleryBlock.groups.joinToString { it.wordCapitalize() },
                            ),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }

                if (galleryBlock.series.isNotEmpty()) {
                    Text(
                        stringResource(
                            R.string.galleryblock_series,
                            galleryBlock.series.joinToString { it.wordCapitalize() },
                        )
                    )
                }

                Text(
                    stringResource(R.string.galleryblock_type, galleryBlock.type).wordCapitalize()
                )

                if (galleryBlock.language.isNotEmpty()) {
                    Text(
                        stringResource(
                            R.string.galleryblock_language,
                            languageNames[galleryBlock.language] ?: galleryBlock.language,
                        )
                    )
                }

                if (galleryBlock.relatedTags.isEmpty()) {
                    Spacer(Modifier.height(8.dp))
                } else {
                    // Favourites first, then female / male / everything else.
                    val tags = remember(galleryBlock.id) {
                        galleryBlock.relatedTags.sortedBy { tag ->
                            val parsed = Tag.parse(tag)

                            when {
                                favoriteTags.contains(parsed) -> -1
                                parsed.area == "female" -> 0
                                parsed.area == "male" -> 1
                                else -> 2
                            }
                        }
                    }

                    var expanded by remember(galleryBlock.id) { mutableStateOf(false) }

                    FlowRow(
                        modifier = Modifier.padding(vertical = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val shown = if (expanded) tags else tags.take(MAX_CHIPS)

                        shown.forEach { tag ->
                            // Disabled so the tap falls through to the card.
                            TagChip(
                                tag = tag,
                                isFavorite = favoriteTags.contains(Tag.parse(tag)),
                                enabled = false,
                                content = { _, label ->
                                    Text((translations[label] ?: label).wordCapitalize())
                                },
                            )
                        }

                        if (shown.size != tags.size)
                            TagChip(tag = "\u2026", onClick = { expanded = true })
                    }
                }
            }
        }

        HorizontalDivider(Modifier.padding(8.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = galleryBlock.id.toString(),
                modifier = Modifier.align(Alignment.CenterStart),
            )

            Text(
                text = pageCount
                    ?.let { stringResource(R.string.galleryblock_pagecount, it) }
                    ?: "-",
            )

            Icon(
                painter = painterResource(
                    if (isFavorite) R.drawable.ic_star_filled else R.drawable.ic_star_empty
                ),
                contentDescription = null,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(32.dp)
                    .clickable {
                        if (isFavorite) favorites.remove(galleryBlock.id)
                        else favorites.add(galleryBlock.id)

                        isFavorite = !isFavorite
                    },
            )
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
