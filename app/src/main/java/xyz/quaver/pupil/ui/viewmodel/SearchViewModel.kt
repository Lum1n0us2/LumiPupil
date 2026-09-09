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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import xyz.quaver.pupil.hitomi.SearchQuery
import xyz.quaver.pupil.hitomi.SortMode
import xyz.quaver.pupil.hitomi.doSearch
import xyz.quaver.pupil.hitomi.evaluate
import xyz.quaver.pupil.hitomi.hitomiClient
import xyz.quaver.pupil.util.DefaultQuery
import xyz.quaver.pupil.util.Preferences

private const val STATE_PREFERENCE_KEY = "search_state"

/** Scrolling moves the bar every frame, so a burst settles before it is written. */
private const val STATE_WRITE_DEBOUNCE_MS = 500L

/** Every field defaults, so a partial or unreadable state degrades field by field. */
private val stateJson = Json { ignoreUnknownKeys = true }

/** Where the search screen was left, kept across process death. */
@Serializable
internal data class SearchState(
    val query: SearchQuery? = null,
    val sortMode: SortMode = SortMode.DATE_ADDED,
    val page: Int = 1,
    val searchBarOffset: Int = 0,
)

/**
 * Backs [xyz.quaver.pupil.ui.compose.SearchScreen].
 *
 * Deliberately sits on the existing [doSearch] stack rather than a new
 * networking layer, so this change is UI-only.
 */
class SearchViewModel(application: Application) : GalleryListViewModel(application) {

    var sortMode by mutableStateOf(SortMode.DATE_ADDED)
        private set

    /** Gallery IDs for the active query, reused across page turns. */
    private var cachedIDs: IntArray? = null

    private var cachedQuery: SearchQuery? = null
    private var cachedSortMode: SortMode? = null

    init {
        storedState().let {
            sortMode = it.sortMode
            searchBarOffset = it.searchBarOffset
            restore(storedQuery = it.query, storedPage = it.page)
        }

        // Watching the state beats writing from each setter: the page also moves
        // when a load clamps it, which no caller goes through.
        viewModelScope.launch {
            snapshotFlow {
                SearchState(
                    query = query,
                    sortMode = sortMode,
                    page = currentPage,
                    searchBarOffset = searchBarOffset,
                )
            }
                .drop(1)
                .debounce(STATE_WRITE_DEBOUNCE_MS)
                .collect { store(it) }
        }
    }

    override suspend fun galleryIDs(): IntArray {
        val currentQuery = DefaultQuery.apply(query)

        cachedIDs?.let {
            if (cachedQuery == currentQuery && cachedSortMode == sortMode) return it
        }

        // A null query means "everything", which doSearch expresses as an empty
        // string; anything else goes through the tree.
        val ids = currentQuery?.let { hitomiClient.evaluate(it, sortMode) }
            ?: hitomiClient.doSearch("", sortMode)

        cachedIDs = ids
        cachedQuery = currentQuery
        cachedSortMode = sortMode

        return ids
    }

    override fun invalidateQueryCache() {
        cachedIDs = null
    }

    private fun storedState(): SearchState =
        Preferences.get<String>(STATE_PREFERENCE_KEY)
            .takeIf { it.isNotEmpty() }
            ?.let { runCatching { stateJson.decodeFromString<SearchState>(it) }.getOrNull() }
            ?: SearchState()

    private fun store(state: SearchState) {
        Preferences[STATE_PREFERENCE_KEY] = stateJson.encodeToString(state)
    }

    fun onDefaultQueryChange() {
        goToFirstPage()
    }

    fun onSortModeChange(newSortMode: SortMode) {
        if (newSortMode == sortMode) return
        sortMode = newSortMode
        goToFirstPage()
    }
}
