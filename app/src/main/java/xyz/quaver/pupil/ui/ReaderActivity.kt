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

package xyz.quaver.pupil.ui

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import xyz.quaver.pupil.histories
import xyz.quaver.pupil.services.DownloadService
import xyz.quaver.pupil.ui.compose.LocalVolumePageTurn
import xyz.quaver.pupil.ui.compose.PupilTheme
import xyz.quaver.pupil.ui.compose.ScreenDirection
import xyz.quaver.pupil.ui.compose.VolumePageTurnDispatcher
import xyz.quaver.pupil.ui.compose.reader.ReaderScreen
import xyz.quaver.pupil.ui.viewmodel.ReaderViewModel
import xyz.quaver.pupil.util.Crashlytics
import xyz.quaver.pupil.util.downloader.DownloadManager
import xyz.quaver.pupil.util.downloader.DownloadState
import xyz.quaver.pupil.util.downloader.Downloads

private val galleryIDInLink = Regex("""(\d+)(?:\.html)?$""")

class ReaderActivity : BaseActivity() {

    companion object {
        internal const val CONTINUE_READING = "continueReading"
        private var readingOwner: Any? = null
    }

    private val owner = Any()

    private val volumePageTurn = VolumePageTurnDispatcher()

    private val turningKeys = mutableSetOf<Int>()

    private val galleryID by lazy {
        if (intent.action == Intent.ACTION_VIEW)
            intent.data?.lastPathSegment
                ?.let { galleryIDInLink.find(it) }
                ?.groupValues?.get(1)?.toIntOrNull() ?: 0
        else
            intent.getIntExtra("galleryID", 0)
    }

    // A restored activity must not reuse the original intent after the reader moved.
    private var startPage: Int? = null

    private val model: ReaderViewModel by viewModels {
        viewModelFactory {
            initializer {
                ReaderViewModel(
                    application, galleryID, startPage, createSavedStateHandle(),
                    continueReading = intent.getBooleanExtra(CONTINUE_READING, false),
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        if (galleryID == 0) {
            finish()
            return
        }

        if (savedInstanceState == null) startPage = intent.getIntExtra("page", 0)

        setContent {
            PupilTheme {
                CompositionLocalProvider(LocalVolumePageTurn provides volumePageTurn) {
                    ReaderScreen(model)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()

        if (galleryID == 0) return

        // Opening a second reader can replace the first without recreating it.
        readingOwner = owner
        Downloads.reading = galleryID
        Downloads.priority = 0
        Crashlytics.setCustomKey("GalleryID", galleryID)

        // Every resume, not just the first: coming back to this gallery from
        // another one is the read that history is meant to be ordered by.
        histories.add(galleryID)

        model.focusPage()?.let { Downloads.focus(galleryID, it) }

        // ReaderScreen requests unknown galleries. Already-known ZIPs need
        // extraction, and a stopped check needs a local scan, never a retry.
        val state = Downloads.state(galleryID)
        val stoppedCheck = (state is DownloadState.Failed || state == DownloadState.Paused) &&
            DownloadManager.getInstance(this).queue.items[galleryID]?.verifying == true
        if (model.cache.downloadArchive != null || stoppedCheck)
            DownloadService.download(this, galleryID, true)
    }

    override fun onPause() {
        super.onPause()

        if (galleryID == 0) return

        model.recordProgress()

        if (readingOwner === owner) Downloads.priority = galleryID
    }

    override fun onDestroy() {
        super.onDestroy()

        if (galleryID == 0) return

        // The next reader may already have resumed, even for the same gallery.
        if (readingOwner !== owner && Downloads.reading == galleryID) return

        // Only the fill this reader commanded is cancelled: a gallery the reader
        // asked to keep is the user's, however far its download has got.
        if (isFinishing && !DownloadManager.getInstance(this).isSaved(galleryID))
            DownloadService.cancel(this, galleryID)

        if (readingOwner === owner) {
            readingOwner = null
            Downloads.reading = 0
        }

        Downloads.unfocus(galleryID)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!volumePageTurnEnabled) return super.onKeyDown(keyCode, event)

        val delta = when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> -1
            KeyEvent.KEYCODE_VOLUME_DOWN -> 1
            else -> return super.onKeyDown(keyCode, event)
        }

        if (!volumePageTurn.turn(delta)) return super.onKeyDown(keyCode, event)

        showVolumePageTurnNotice(findViewById(android.R.id.content))

        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val handled = when (event.action) {
            KeyEvent.ACTION_DOWN -> turnPage(event).also { if (it) turningKeys += event.keyCode }
            KeyEvent.ACTION_UP -> turningKeys.remove(event.keyCode)
            else -> false
        }

        return handled || super.dispatchKeyEvent(event)
    }

    private fun turnPage(event: KeyEvent): Boolean = when (event.keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> volumePageTurn.turnToward(ScreenDirection.LEFT)
        KeyEvent.KEYCODE_DPAD_RIGHT -> volumePageTurn.turnToward(ScreenDirection.RIGHT)
        KeyEvent.KEYCODE_DPAD_UP -> volumePageTurn.turnToward(ScreenDirection.UP)
        KeyEvent.KEYCODE_DPAD_DOWN -> volumePageTurn.turnToward(ScreenDirection.DOWN)
        KeyEvent.KEYCODE_PAGE_UP -> volumePageTurn.turn(-1)
        KeyEvent.KEYCODE_PAGE_DOWN -> volumePageTurn.turn(1)
        KeyEvent.KEYCODE_SPACE -> volumePageTurn.turn(if (event.isShiftPressed) -1 else 1)
        else -> false
    }
}
