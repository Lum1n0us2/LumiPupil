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
import xyz.quaver.pupil.hitomi.SearchQuery
import xyz.quaver.pupil.hitomi.doSearch
import xyz.quaver.pupil.hitomi.evaluate
import xyz.quaver.pupil.util.DefaultQuery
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

    /** Structured query supporting AND / OR / NOT grouping. */
    var query by mutableStateOf<SearchQuery?>(null)
        private set

    /** Driven by the result list's nested scroll to slide the search bar away. */
    var searchBarOffset by mutableIntStateOf(0)

    var sortMode by mutableStateOf(SortMode.DATE_ADDED)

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
    private var cachedIDs: IntArray? = null

    private var cachedQuery: SearchQuery? = null
    private var cachedSortMode: SortMode? = null

    private var searchJob: Job? = null

    fun goToPage(page: Int) {
        if (page == currentPage || page < 1) return
        currentPage = page
        // Master slides the search bar back into view on every page turn.
        searchBarOffset = 0
        search()
    }

    fun onQueryChange(newQuery: SearchQuery?) {
        if (newQuery == query) return
        query = newQuery
        currentPage = 1
        search()
    }

    fun onDefaultQueryChange() {
        currentPage = 1
        search()
    }

    fun onSortModeChange(newSortMode: SortMode) {
        if (newSortMode == sortMode) return
        sortMode = newSortMode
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

                    val currentQuery = DefaultQuery.apply(query)

                    if (cachedIDs == null || cachedQuery != currentQuery || cachedSortMode != sortMode) {
                        yield()

                        // A null query means "everything", which doSearch expresses
                        // as an empty string; anything else goes through the tree.
                        val ids = currentQuery?.evaluate(sortMode)
                            ?: doSearch("", sortMode)

                        cachedIDs = ids
                        cachedQuery = currentQuery
                        cachedSortMode = sortMode

                        withContext(Dispatchers.Main) {
                            totalItems = ids.size
                            maxPage = ceil(ids.size / itemsPerPage.toDouble()).toInt()
                        }
                    }

                    val ids = cachedIDs ?: IntArray(0)
                    val from = max((currentPage - 1) * itemsPerPage, 0)
                    val to = min(currentPage * itemsPerPage, ids.size)

                    if (from >= to) return@runCatching

                    // Fetch the page's blocks concurrently, but append in order so
                    // the list doesn't shuffle as responses land.
                    ids.copyOfRange(from, to)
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
