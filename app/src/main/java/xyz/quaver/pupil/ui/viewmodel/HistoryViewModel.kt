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
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import xyz.quaver.pupil.histories
import xyz.quaver.pupil.hitomi.SearchQuery
import xyz.quaver.pupil.hitomi.SortMode
import xyz.quaver.pupil.hitomi.evaluate
import xyz.quaver.pupil.hitomi.hitomiClient

/**
 * Backs [xyz.quaver.pupil.ui.compose.HistoryScreen].
 *
 * [histories] keeps the most recently opened gallery last, so the list is its
 * reverse. A query narrows that list instead of replacing it: the search runs
 * against hitomi and only decides which history entries survive.
 *
 * Reading a gallery adds to [histories] from a service, so the list follows the
 * store rather than being told when to re-read.
 */
class HistoryViewModel(application: Application) : GalleryListViewModel(application) {

    /** IDs matching the active query, sorted for [IntArray.binarySearch]. */
    private var cachedMatches: IntArray? = null

    private var cachedQuery: SearchQuery? = null

    init {
        load()

        viewModelScope.launch {
            snapshotFlow { histories.items }.drop(1).collect { load() }
        }
    }

    override suspend fun galleryIDs(): IntArray {
        val ids = histories.items.asReversed()

        val currentQuery = query ?: return ids.toIntArray()

        val matches = cachedMatches?.takeIf { cachedQuery == currentQuery }
            ?: hitomiClient.evaluate(currentQuery, SortMode.DATE_ADDED).also {
                it.sort()
                cachedMatches = it
                cachedQuery = currentQuery
            }

        return ids.filter { matches.binarySearch(it) >= 0 }.toIntArray()
    }
}
