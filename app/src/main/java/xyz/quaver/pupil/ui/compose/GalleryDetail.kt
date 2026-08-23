/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2020  tom5079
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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.R
import xyz.quaver.pupil.favoriteTags
import xyz.quaver.pupil.hitomi.Gallery
import xyz.quaver.pupil.hitomi.GalleryBlock
import xyz.quaver.pupil.hitomi.SearchQuery
import xyz.quaver.pupil.hitomi.getGallery
import xyz.quaver.pupil.hitomi.getGalleryBlock
import xyz.quaver.pupil.hitomi.hitomiClient
import xyz.quaver.pupil.types.Tag
import xyz.quaver.pupil.util.translations
import xyz.quaver.pupil.util.wordCapitalize

/**
 * Full-screen port of the View `GalleryDialog`: the cover, the gallery's tags as
 * chips that search for themselves, the thumbnail pager and the related
 * galleries, over a button into the reader.
 */
@Composable
fun GalleryDetailDialog(
    galleryID: Int,
    onDismiss: () -> Unit,
    onOpen: (Int) -> Unit,
    onTagClick: (SearchQuery.Tag) -> Unit,
    onRelatedLongClick: (Int) -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val gallery by produceState<Result<Gallery>?>(null, galleryID) {
            value = withContext(Dispatchers.IO) {
                runCatching { hitomiClient.getGallery(galleryID) }
            }
        }

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            floatingActionButton = {
                FloatingActionButton(onClick = { onOpen(galleryID) }) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = stringResource(R.string.gallery_open),
                    )
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                when (val result = gallery) {
                    null -> CircularProgressIndicator(Modifier.align(Alignment.Center))

                    else -> result.fold(
                        onSuccess = { galleryDetail ->
                            GalleryDetail(
                                gallery = galleryDetail,
                                onOpen = onOpen,
                                onTagClick = onTagClick,
                                onRelatedLongClick = onRelatedLongClick,
                            )
                        },
                        onFailure = {
                            ErrorMessage(
                                modifier = Modifier.align(Alignment.Center),
                                kaomoji = "(×_×)⌒☆",
                            ) { Text(stringResource(R.string.unable_to_connect)) }
                        },
                    )
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.TopEnd),
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = stringResource(R.string.gallery_close),
                    )
                }
            }
        }
    }
}

@Composable
private fun GalleryDetail(
    gallery: Gallery,
    onOpen: (Int) -> Unit,
    onTagClick: (SearchQuery.Tag) -> Unit,
    onRelatedLongClick: (Int) -> Unit,
) {
    val languageNames = rememberLanguageNames()

    val related by produceState(emptyList<GalleryBlock>(), gallery.related) {
        value = withContext(Dispatchers.IO) {
            coroutineScope {
                gallery.related
                    .map { async { runCatching { hitomiClient.getGalleryBlock(it) }.getOrNull() } }
                    .awaitAll()
                    .filterNotNull()
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        // Clear of the reader button.
        contentPadding = PaddingValues(bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            RemoteImage(
                url = gallery.cover,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp),
                contentScale = ContentScale.Fit,
            )
        }

        item { Header(gallery, languageNames, onTagClick) }

        item { SectionTitle(stringResource(R.string.gallery_details)) }

        items(gallery.detailRows()) { (labelRes, tags) ->
            TagRow(stringResource(labelRes), tags, languageNames, onTagClick)
        }

        if (gallery.thumbnails.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.gallery_thumbnails)) }
            item { ThumbnailPager(gallery.thumbnails) }
        }

        if (gallery.related.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.gallery_related)) }

            if (related.isEmpty()) item {
                CircularProgressIndicator(Modifier.padding(horizontal = 16.dp))
            }

            items(related, key = { it.id }) { block ->
                Box(Modifier.padding(horizontal = 16.dp)) {
                    GalleryBlockCard(
                        galleryBlock = block,
                        onClick = { onOpen(block.id) },
                        onLongClick = { onRelatedLongClick(block.id) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(
    gallery: Gallery,
    languageNames: Map<String, String>,
    onTagClick: (SearchQuery.Tag) -> Unit,
) {
    Column(
        modifier = Modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(gallery.title, style = MaterialTheme.typography.headlineSmall)

        if (gallery.artists.isNotEmpty())
            Text(
                text = gallery.artists.joinToString { it.wordCapitalize() },
                style = MaterialTheme.typography.titleMedium,
            )

        if (gallery.type.isNotEmpty()) {
            val type = gallery.typeTag()

            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TagChip(
                    tag = type.toString(),
                    onClick = { onTagClick(SearchQuery.Tag(type.area, type.tag)) },
                    content = { _, label -> Text(label.wordCapitalize()) },
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagRow(
    label: String,
    tags: List<Tag>,
    languageNames: Map<String, String>,
    onTagClick: (SearchQuery.Tag) -> Unit,
) {
    Column(
        modifier = Modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tags.forEach { tag ->
                FavoritableTagChip(
                    tag = tag.toString(),
                    onClick = { onTagClick(SearchQuery.Tag(tag.area, tag.tag)) },
                    content = { area, tagPart ->
                        Text(
                            if (area == "language") languageNames[tagPart] ?: tagPart
                            else (translations[tagPart] ?: tagPart).wordCapitalize()
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun ThumbnailPager(thumbnails: List<String>) {
    val pagerState = rememberPagerState { thumbnails.size }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .height(320.dp),
            pageSpacing = 8.dp,
        ) { page ->
            RemoteImage(
                url = thumbnails[page],
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(thumbnails.size) { page ->
                val selected = page == pagerState.currentPage

                Box(
                    Modifier
                        .size(if (selected) 8.dp else 6.dp)
                        .clip(CircleShape)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                )
            }
        }
    }
}

/** Hitomi searches these two by a name that is not the one it displays. */
private fun Gallery.typeTag() = Tag(
    "type",
    when (type) {
        "artist CG" -> "artistcg"
        "game CG" -> "gamecg"
        else -> type
    },
)

/** The label -> chips rows of the details section, in the View dialog's order. */
private fun Gallery.detailRows(): List<Pair<Int, List<Tag>>> = listOf(
    R.string.gallery_artists to artists.map { Tag("artist", it) },
    R.string.gallery_groups to groups.map { Tag("group", it) },
    R.string.gallery_language to listOfNotNull(language.takeIf { it.isNotEmpty() })
        .map { Tag("language", it) },
    R.string.gallery_series to series.map { Tag("series", it) },
    R.string.gallery_characters to characters.map { Tag("character", it) },
    R.string.gallery_tags to tags
        .map { Tag.parseNamespaced(it) }
        .sortedBy { tag ->
            when {
                favoriteTags.contains(tag) -> -1
                tag.area == "female" -> 0
                tag.area == "male" -> 1
                else -> 2
            }
        },
).filter { (_, tags) -> tags.isNotEmpty() }
