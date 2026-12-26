/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2026  tom5079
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
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.quaver.pupil.hitomi.GalleryInfo
import xyz.quaver.pupil.readProgress
import xyz.quaver.pupil.util.downloader.Cache
import xyz.quaver.pupil.util.downloader.DownloadState
import xyz.quaver.pupil.util.downloader.Downloads
import xyz.quaver.pupil.util.openingPage

private const val GALLERY_INFO_POLL_INTERVAL = 1000L
private const val READER_PAGE = "reader.lastDisplayedPage"
private const val READER_FURTHEST = "reader.furthestPage"

/**
 * Backs [xyz.quaver.pupil.ui.compose.reader.ReaderScreen].
 *
 * [startPage] is the one-based page requested by Home, 0 for a normal open
 * or null when Android is restoring this particular reading session.
 */
class ReaderViewModel(
    application: Application,
    val galleryID: Int,
    startPage: Int?,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {

    val cache: Cache = Cache.getInstance(application, galleryID)

    var galleryInfo by mutableStateOf<GalleryInfo?>(null)
        private set

    val pageCount: Int
        get() = galleryInfo?.files?.size ?: 0

    var visiblePages by mutableStateOf(0..0)
        private set

    /** One-based; the downloader fetches the images nearest it first. */
    val currentPage: Int get() = visiblePages.first

    private val restoring = startPage == null
    private var initialPage = startPage ?: savedState.get<Int>(READER_PAGE) ?: 0
    private var furthestPage = if (restoring) savedState.get<Int>(READER_FURTHEST) ?: 0 else 0
    private var lastDisplayedPage = 0

    var cameraEnabled by mutableStateOf(false)

    /** Seconds per page, while the pages turn on a timer. */
    var pageTurnInterval by mutableStateOf<Int?>(null)

    private var opened = false

    init {
        // An explicit page can be restored even if the first image is still loading.
        if (initialPage > 0) savedState[READER_PAGE] = initialPage

        viewModelScope.launch {
            while (galleryInfo == null) {
                delay(GALLERY_INFO_POLL_INTERVAL)

                val state = Downloads.state(galleryID)

                // Nothing is coming for a gallery hitomi does not have; the
                // snackbar says so, and there is no metadata to wait for.
                if (state is DownloadState.NotFound) return@launch

                if (state == null || state is DownloadState.Preparing) continue

                galleryInfo = withContext(Dispatchers.IO) { cache.metadata.galleryInfo }
            }
        }
    }

    /**
     * The page to bring on screen when the pages are laid out again: where the
     * reader asked to start the first time, and where it is after that.
     */
    fun pageToShow(): Int {
        if (opened) return currentPage.takeIf { it > 0 } ?: initialPage

        opened = true
        initialPage = readProgress[galleryID].openingPage(pageCount, initialPage, restoring)
        savedState[READER_PAGE] = initialPage
        return initialPage
    }

    /** The first page on screen and the last one fully shown, both one-based. */
    fun onPagesShown(first: Int, last: Int) {
        if (first != currentPage) Downloads.focus(galleryID, first - 1)
        visiblePages = first..last
    }

    fun onSpreadDisplayed(first: Int, last: Int) {
        // Keep the activity checkpoint independent of the asynchronous onPause
        // write. Only a displayed spread counts, never a pending page turn.
        if (last > furthestPage) {
            furthestPage = last
            savedState[READER_FURTHEST] = last
        }
        if (lastDisplayedPage !in visiblePages || first < lastDisplayedPage) {
            lastDisplayedPage = first
            savedState[READER_PAGE] = first
        }
    }

    fun recordProgress() {
        if (lastDisplayedPage > 0 && pageCount > 0)
            readProgress.record(galleryID, furthestPage, pageCount, lastDisplayedPage)
    }

    /** Where the downloader should start, including before the gallery info says how many pages there are. */
    fun focusPage(): Int? = when {
        opened && currentPage > 0 -> currentPage - 1
        initialPage > 0 -> initialPage - 1
        else -> readProgress[galleryID]?.let { it.openingPage(it.pageCount, 0, restoring) - 1 }
    }
}
