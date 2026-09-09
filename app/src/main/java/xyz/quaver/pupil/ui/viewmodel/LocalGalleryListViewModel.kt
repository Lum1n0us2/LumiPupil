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
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import xyz.quaver.pupil.hitomi.SearchQuery
import xyz.quaver.pupil.hitomi.SortMode
import xyz.quaver.pupil.hitomi.evaluate
import xyz.quaver.pupil.hitomi.hitomiClient

/**
 * A list of gallery IDs the app keeps for itself -- history, favourites,
 * downloads -- rather than one hitomi answers with.
 *
 * A query narrows such a list instead of replacing it, the way
 * `MainActivity`'s non-search modes did: the search runs against hitomi and
 * only decides which of [localIDs] survive.
 *
 * The list follows [source] rather than being told when to re-read, since what
 * it shows changes from the reader, a service or the settings screen while it
 * is on screen.
 */
abstract class LocalGalleryListViewModel(application: Application) :
    GalleryListViewModel(application) {

    /** IDs matching the active query, sorted for [IntArray.binarySearch]. */
    private var cachedMatches: IntArray? = null

    private var cachedQuery: SearchQuery? = null

    /** The IDs to show when no query narrows them, newest first. */
    protected abstract fun localIDs(): List<Int>

    /** Emits whenever [localIDs] would answer differently. */
    protected abstract fun source(): Flow<*>

    init {
        load()

        viewModelScope.launch { source().drop(1).collect { load() } }
    }

    override fun invalidateQueryCache() {
        cachedMatches = null
    }

    final override suspend fun galleryIDs(): IntArray {
        val ids = localIDs()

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
