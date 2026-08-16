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

package xyz.quaver.pupil.ui.viewmodel

import android.app.Application
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import xyz.quaver.pupil.hitomi.GalleryBlock
import xyz.quaver.pupil.hitomi.SortMode
import xyz.quaver.pupil.hitomi.doSearch
import xyz.quaver.pupil.hitomi.getSuggestionsForQuery
import xyz.quaver.pupil.favoriteTags
import xyz.quaver.pupil.types.Tag
import xyz.quaver.pupil.util.Preferences
import xyz.quaver.pupil.util.downloader.Cache
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Backs [xyz.quaver.pupil.ui.compose.SearchScreen].
 *
 * Deliberately sits on the existing [doSearch] / [Cache] stack rather than a new
 * networking layer, so this change is UI-only.
 */
class SearchViewModel(application: Application) : AndroidViewModel(application) {

    val searchResults = mutableStateListOf<GalleryBlock>()

    /** Query as a tag list, e.g. `["female:loli", "language:korean"]`. */
    val tags = mutableStateListOf<String>()

    /** Tags pinned via the search bar, persisted in the `default_query` preference. */
    val defaultTags = mutableStateListOf<String>()

    /** Mirror of the global [favoriteTags] set, so Compose can observe it. */
    val favoriteTagSet = mutableStateListOf<String>()

    var sortMode by mutableStateOf(SortMode.DATE_ADDED)

    /** Text currently typed into the expanded search bar. */
    var searchText by mutableStateOf("")
        private set

    val suggestions = mutableStateListOf<String>()

    /** Driven by the result list's nested scroll to slide the search bar away. */
    var searchBarOffset by mutableIntStateOf(0)

    var currentPage by mutableIntStateOf(1)
        private set
    var totalItems by mutableIntStateOf(0)
        private set
    var maxPage by mutableIntStateOf(0)
        private set

    var loading by mutableStateOf(false)
        private set
    var exception by mutableStateOf<Throwable?>(null)
        private set

    val prevPageAvailable by derivedStateOf { currentPage > 1 }
    val nextPageAvailable by derivedStateOf { currentPage < maxPage }

    private val itemsPerPage: Int
        get() = Preferences.get<String>("per_page").toIntOrNull()?.coerceAtLeast(1) ?: 25

    /** Gallery IDs for the active query, reused across page turns. */
    private var cachedIDs: List<Int>? = null
    private var cachedQuery: String? = null
    private var cachedSortMode: SortMode? = null

    private var searchJob: Job? = null

    fun goToPage(page: Int) {
        if (page == currentPage) return
        currentPage = page
        search()
    }

    init {
        defaultTags.addAll(Preferences["default_query", ""].splitTags())
        favoriteTagSet.addAll(favoriteTags.map { it.toString() })
    }

    fun onTagsChange(newTags: List<String>) {
        val distinct = newTags.map { it.lowercase() }.distinct().filter { it !in defaultTags }
        tags.clear()
        tags.addAll(distinct)
    }

    fun onDefaultTagsChange(newDefaultTags: List<String>) {
        val distinct = newDefaultTags.map { it.lowercase() }.distinct()

        defaultTags.clear()
        defaultTags.addAll(distinct)
        onTagsChange(tags.filter { it !in distinct })

        Preferences["default_query"] = distinct.joinTags()
    }

    fun onFavoriteToggle(tag: String) {
        val parsed = Tag.parse(tag)

        if (tag in favoriteTagSet) {
            favoriteTags.remove(parsed)
            favoriteTagSet.remove(tag)
        } else {
            favoriteTags.add(parsed)
            favoriteTagSet.add(tag)
        }
    }

    private var suggestionJob: Job? = null

    fun onSearchTextChange(text: String) {
        searchText = text

        suggestionJob?.cancel()
        suggestionJob = viewModelScope.launch {
            // Favourites match locally and instantly; the remote lookup tops it up.
            val local = favoriteTagSet.filter { it.contains(text, ignoreCase = true) }

            suggestions.clear()
            suggestions.addAll(local)

            if (text.isBlank()) return@launch

            delay(200) // debounce keystrokes

            val remote = withContext(Dispatchers.IO) {
                runCatching {
                    getSuggestionsForQuery(text).map { "${it.n}:${it.s}" }
                }.getOrDefault(emptyList())
            }

            suggestions.clear()
            suggestions.addAll((local + remote).distinct())
        }
    }

    fun onSortModeChange(newSortMode: SortMode) {
        if (newSortMode == sortMode) return
        sortMode = newSortMode
        currentPage = 1
        search()
    }

    fun submitQuery() {
        currentPage = 1
        search()
    }

    fun search() {
        viewModelScope.launch {
            searchJob?.cancelAndJoin()

            searchResults.clear()
            loading = true
            exception = null

            // The hitomi layer blocks internally (OkHttp executes synchronously),
            // so all of this has to stay off the main thread. State writes hop
            // back to Main.
            searchJob = launch(Dispatchers.IO) {
                runCatching {
                    val effectiveQuery = (defaultTags + tags).joinTags()

                    if (cachedIDs == null || cachedQuery != effectiveQuery || cachedSortMode != sortMode) {
                        yield()

                        val ids = doSearch(effectiveQuery, sortMode)

                        cachedIDs = ids
                        cachedQuery = effectiveQuery
                        cachedSortMode = sortMode

                        withContext(Dispatchers.Main) {
                            totalItems = ids.size
                            maxPage = ceil(ids.size / itemsPerPage.toDouble()).toInt()
                        }
                    }

                    val ids = cachedIDs.orEmpty()
                    val from = max((currentPage - 1) * itemsPerPage, 0)
                    val to = min(currentPage * itemsPerPage, ids.size)

                    if (from >= to) return@runCatching

                    // Fetch the page's blocks concurrently, but append in order so
                    // the list doesn't shuffle as responses land.
                    ids.subList(from, to)
                        .map { galleryID ->
                            async {
                                runCatching {
                                    Cache.getInstance(getApplication(), galleryID).getGalleryBlock()
                                }.getOrNull()
                            }
                        }
                        .forEach { deferred ->
                            yield()
                            val block = deferred.await() ?: return@forEach
                            withContext(Dispatchers.Main) { searchResults.add(block) }
                        }
                }.onFailure {
                    if (it is CancellationException) throw it
                    withContext(Dispatchers.Main) { exception = it }
                }

                withContext(Dispatchers.Main) { loading = false }
            }
        }
    }
}

/** `"female:big breasts"` <-> the space-separated, underscore-escaped query form. */
internal fun String.splitTags(): List<String> =
    split(' ').map { it.replace('_', ' ') }.filter { it.isNotEmpty() }

internal fun List<String>.joinTags(): String =
    joinToString(" ") { it.replace(' ', '_') }
