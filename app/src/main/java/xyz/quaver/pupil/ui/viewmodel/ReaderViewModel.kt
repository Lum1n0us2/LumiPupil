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
import xyz.quaver.pupil.util.ReaderLayout
import xyz.quaver.pupil.util.ReaderOrientation
import xyz.quaver.pupil.util.ReadProgress
import xyz.quaver.pupil.util.Settings
import xyz.quaver.pupil.util.downloader.Cache
import xyz.quaver.pupil.util.downloader.DownloadState
import xyz.quaver.pupil.util.downloader.Downloads
import xyz.quaver.pupil.util.openingPage
import xyz.quaver.pupil.util.readerOverrides

private const val GALLERY_INFO_POLL_INTERVAL = 1000L
private const val READER_PAGE = "reader.lastDisplayedPage"
private const val READER_FURTHEST = "reader.furthestPage"
private const val READER_OFFSET = "reader.verticalOffset"

// Classic webtoon can temporarily show a horizontal pager. AUTO can also
// present a two-page spread while the device is sideways.
internal val Settings.usesWebtoonPosition: Boolean
    get() = readerOrientation == ReaderOrientation.VERTICAL && !readerPadding && readerLayout != ReaderLayout.DOUBLE

internal data class ReaderPosition(val page: Int, val offset: Double? = null) {
    fun opening(
        progress: ReadProgress?, pageCount: Int, restoring: Boolean, webtoon: Boolean, directJump: Boolean,
    ): ReaderPosition {
        val target = progress.openingPage(pageCount, page, restoring, webtoon)
        val fraction = when {
            directJump -> null
            restoring && target == page -> offset
            webtoon && progress?.lastPage == target -> progress.verticalOffset
            else -> null
        }
        return ReaderPosition(target, fraction)
    }

    // Null means this layout has no vertical measurement. Zero is a real
    // position at the top of the image and must replace a previous fraction.
    fun inSpread(first: Int, last: Int, measured: Double?): ReaderPosition =
        if (measured == null && offset != null && page in first..last) this
        else ReaderPosition(first, measured)
}

/**
 * Backs [xyz.quaver.pupil.ui.compose.reader.ReaderScreen].
 *
 * [startPage] is a one-based page requested by Home or the grid, 0 for a normal open
 * or null when Android is restoring this particular reading session.
 */
class ReaderViewModel(
    application: Application,
    val galleryID: Int,
    startPage: Int?,
    private val savedState: SavedStateHandle,
    continueReading: Boolean = false,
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
    private val directJump = startPage != null && startPage > 0 && !continueReading
    private var visibleOffset: Double? = null
    private var position = ReaderPosition(
        startPage ?: savedState.get<Int>(READER_PAGE) ?: 0,
        if (restoring) savedState.get<Double>(READER_OFFSET) else null,
    )
    private var furthestPage = if (restoring) savedState.get<Int>(READER_FURTHEST) ?: 0 else 0
    private var lastDisplayedPage = 0

    var cameraEnabled by mutableStateOf(false)

    /** Seconds per page, while the pages turn on a timer. */
    var pageTurnInterval by mutableStateOf<Int?>(null)

    private var opened = false

    init {
        // An explicit page can be restored even if the first image is still loading.
        if (position.page > 0 && !restoring) {
            val home = readProgress[galleryID]?.takeIf { continueReading && it.lastPage == position.page }
            checkpoint(ReaderPosition(position.page, home?.verticalOffset))
        }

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
    fun pageToShow(webtoon: Boolean = false): Int {
        if (!opened) {
            opened = true
            checkpoint(position.opening(readProgress[galleryID], pageCount, restoring, webtoon, directJump))
            return position.page
        }
        if (currentPage == 0) return position.page
        return position.inSpread(currentPage, visiblePages.last, visibleOffset).page
    }

    fun verticalOffsetFor(page: Int): Double? = position.offset.takeIf { page == position.page }

    private fun checkpoint(next: ReaderPosition) {
        position = next
        savedState[READER_PAGE] = next.page
        if (next.offset == null) savedState.remove<Double>(READER_OFFSET)
        else savedState[READER_OFFSET] = next.offset
    }

    /** The first page on screen and the last one fully shown, both one-based. */
    fun onPagesShown(first: Int, last: Int, verticalOffset: Double? = null) {
        if (first != currentPage) Downloads.focus(galleryID, first - 1)
        visiblePages = first..last
        visibleOffset = verticalOffset
        // Scrolling inside a tall page need not trigger another image callback.
        if (first == lastDisplayedPage) {
            val next = position.inSpread(first, last, verticalOffset)
            if (next != position) checkpoint(next)
        }
    }

    fun onSpreadDisplayed(first: Int, last: Int) {
        // Keep the activity checkpoint independent of the asynchronous onPause
        // write. Only a displayed spread counts, never a pending page turn.
        if (last > furthestPage) {
            furthestPage = last
            savedState[READER_FURTHEST] = last
        }
        if (lastDisplayedPage !in visiblePages || first < lastDisplayedPage) {
            val displayed = if (visibleOffset != null && first != currentPage) ReaderPosition(first)
                else position.inSpread(first, last, visibleOffset)
            lastDisplayedPage = displayed.page
            if (displayed != position) checkpoint(displayed)
        }
    }

    fun recordProgress() {
        if (lastDisplayedPage > 0 && pageCount > 0)
            readProgress.record(
                galleryID, furthestPage, pageCount, lastDisplayedPage, verticalOffsetFor(lastDisplayedPage),
            )
    }

    /** Where the downloader should start, including before the gallery info says how many pages there are. */
    fun focusPage(): Int? = when {
        opened && currentPage > 0 -> currentPage - 1
        position.page > 0 -> position.page - 1
        else -> readProgress[galleryID]?.let {
            it.openingPage(it.pageCount, 0, restoring, readerOverrides.effective(galleryID).usesWebtoonPosition) - 1
        }
    }
}
