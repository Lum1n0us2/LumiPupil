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
import kotlinx.coroutines.flow.Flow
import xyz.quaver.pupil.favorites
import xyz.quaver.pupil.favoritesState

/**
 * Backs [xyz.quaver.pupil.ui.compose.FavoritesScreen].
 *
 * [favorites] keeps the most recently favourited gallery last, so the list is
 * its reverse.
 *
 * A gallery unfavourited from its own card keeps its place until the list is
 * built again after a batch removal, refresh or restart. The star
 * empties where it was tapped, which is the answer the tap was after; taking
 * the card away as well moves everything below it up under the finger, and
 * leaves nothing to tap again when the star was a mistake.
 *
 * Newly favourited galleries still arrive as they are added.
 */
class FavoritesViewModel(application: Application) :
    LocalGalleryListViewModel(application, "Favorites", favoritesState) {

    // The superclass can start the first IO load during construction.
    @Volatile private var shown: FavoriteRows? = null

    private fun rows(): FavoriteRows {
        // A load racing a removal must never mark the pre-removal list as current.
        val batch = favorites.removalBatch
        return (shown ?: FavoriteRows()).update(favorites.items, batch)
    }

    override fun localIDs(): List<Int> = rows().also { shown = it }.ids

    // Observe the same rows the loader will use. If an optimistic removal
    // fails, DataStore restoring the IDs must trigger a second load.
    override fun source(): Flow<*> = snapshotFlow { rows() }

    override fun refresh() {
        shown = null
        super.refresh()
    }
}

internal data class FavoriteRows(val ids: List<Int> = emptyList(), val batch: Long = 0L) {
    fun update(stored: List<Int>, removalBatch: Long): FavoriteRows {
        // A bulk action ends the per-card undo window, even if it came from
        // Search or History. Rebuild in the store's newest-first order.
        if (batch != removalBatch || ids.isEmpty()) return FavoriteRows(stored.reversed(), removalBatch)

        val visible = ids.toHashSet()
        val arrivals = stored.asReversed().filterNot(visible::contains)
        if (arrivals.isEmpty()) return this

        // A rolled-back batch may reinsert items in the middle of a page.
        // Keep the old order only while there are still unstarred cards.
        return if (stored.size == visible.size + arrivals.size) FavoriteRows(stored.reversed(), batch)
            else FavoriteRows(arrivals + ids, batch)
    }
}
