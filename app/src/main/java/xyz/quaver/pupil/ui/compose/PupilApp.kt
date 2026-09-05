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

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import xyz.quaver.pupil.ui.viewmodel.SearchViewModel

@Composable
fun PupilTheme(
    useDarkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (useDarkTheme) darkColorScheme() else lightColorScheme(),
        content = content,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PupilApp(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
    onGalleryClick: (Int) -> Unit = {},
    onSettingsClick: () -> Unit = {},
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    // Held here, and not in SearchScreen, so the detail page covers the
    // navigation bar the way the dialog it replaced did.
    val searchViewModel: SearchViewModel = viewModel()
    val detailStack = rememberSaveable(saver = detailStackSaver) { mutableStateListOf<Int>() }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            modifier = modifier.fillMaxSize(),
            // Screens draw behind the transparent status bar and keep the inset off
            // themselves; the bottom bar still gets its own from innerPadding.
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                NavigationBar {
                    Destination.entries.forEach { destination ->
                        NavigationBarItem(
                            selected = currentRoute == destination.route,
                            onClick = {
                                if (destination == Destination.Settings) {
                                    onSettingsClick()
                                    return@NavigationBarItem
                                }

                                if (currentRoute == destination.route) return@NavigationBarItem

                                navController.navigate(destination.route) {
                                    popUpTo(Destination.Home.route) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = {
                                Icon(
                                    painter = painterResource(destination.iconRes),
                                    contentDescription = null,
                                )
                            },
                            label = { Text(stringResource(destination.labelRes)) },
                        )
                    }
                }
            },
        ) { innerPadding ->
            NavHost(
                navController = navController,
                startDestination = Destination.Home.route,
                // Consume as well as apply: otherwise imePadding() further in would
                // add insets Scaffold has already accounted for, stacking the bottom
                // bar's height on top of the keyboard inset.
                modifier = Modifier
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding),
            ) {
                composable(Destination.Home.route) {
                    SearchScreen(
                        onGalleryClick = onGalleryClick,
                        onShowDetail = { detailStack.add(it) },
                        viewModel = searchViewModel,
                    )
                }

                composable(Destination.History.route) {
                    HistoryScreen(
                        onGalleryClick = onGalleryClick,
                        onShowDetail = { detailStack.add(it) },
                    )
                }

                composable(Destination.Favorites.route) {
                    FavoritesScreen(
                        onGalleryClick = onGalleryClick,
                        onShowDetail = { detailStack.add(it) },
                    )
                }

                composable(Destination.Downloads.route) {
                    DownloadsScreen(
                        onGalleryClick = onGalleryClick,
                        onShowDetail = { detailStack.add(it) },
                    )
                }

                // Not ported yet -- each renders the shared placeholder.
                val routed = setOf(
                    Destination.Home,
                    Destination.History,
                    Destination.Favorites,
                    Destination.Downloads,
                    Destination.Settings,
                )

                Destination.entries
                    .filterNot { it in routed }
                    .forEach { destination ->
                        composable(destination.route) {
                            NotImplementedScreen(label = stringResource(destination.labelRes))
                        }
                    }
            }
        }

        // Keyed, so a detail opened from a detail starts at its own top instead
        // of inheriting the scroll position of the one underneath it.
        detailStack.lastOrNull()?.let { galleryID ->
            key(galleryID) {
                GalleryDetailPage(
                    galleryID = galleryID,
                    onDismiss = { detailStack.removeAt(detailStack.lastIndex) },
                    onOpen = onGalleryClick,
                    onTagClick = { tag ->
                        searchViewModel.onQueryChange(tag)
                        detailStack.clear()
                        // The detail can be reached from history too, where the
                        // query it sets would land on a screen nobody is looking at.
                        if (currentRoute != Destination.Home.route)
                            navController.navigate(Destination.Home.route) {
                                popUpTo(Destination.Home.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                    },
                    onRelatedLongClick = { detailStack.add(it) },
                )
            }
        }
    }
}

private val detailStackSaver = listSaver<SnapshotStateList<Int>, Int>(
    save = { it.toList() },
    restore = { it.toMutableStateList() },
)
