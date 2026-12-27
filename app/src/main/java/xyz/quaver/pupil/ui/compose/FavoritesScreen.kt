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

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import xyz.quaver.pupil.R
import xyz.quaver.pupil.favorites
import xyz.quaver.pupil.ui.viewmodel.FavoritesViewModel

/** Galleries from [favorites], most recently favourited first. */
@Composable
fun FavoritesScreen(
    onBrowse: () -> Unit,
    modifier: Modifier = Modifier,
    onGalleryClick: (Int) -> Unit = {},
    onShowDetail: (Int) -> Unit = {},
    viewModel: FavoritesViewModel = viewModel(),
) {
    GalleryList(
        title = stringResource(R.string.main_drawer_favorite),
        viewModel = viewModel,
        modifier = modifier,
        onGalleryClick = onGalleryClick,
        onShowDetail = onShowDetail,
        onBrowse = onBrowse.takeIf { viewModel.folder == null },
        emptyMessage = stringResource(when (viewModel.folder) {
            null -> R.string.favorites_empty
            "" -> R.string.folder_unfiled_empty
            else -> R.string.folder_empty
        }),
        noMatchMessage = stringResource(R.string.favorites_no_match),
        leadingContent = { FavoriteFolderBar(viewModel) },
    )
}
