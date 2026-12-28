package xyz.quaver.pupil.ui.compose.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.delay
import xyz.quaver.pupil.util.downloader.DownloadState

private const val LOADING_SCREEN_GRACE_MS = 5_000L

// A failure elsewhere in the gallery must not interrupt playback of readable pages.
internal fun playbackCanKeepScreenOn(interrupted: Boolean, ready: Boolean, download: DownloadState?): Boolean =
    !interrupted && (ready || (download !is DownloadState.Failed && download != DownloadState.NotFound &&
        download != DownloadState.Paused))

@Composable
internal fun ReaderPlaybackScreen(interrupted: Boolean, ready: Boolean, download: DownloadState?) {
    if (!playbackCanKeepScreenOn(interrupted, ready, download)) return
    if (!ready) {
        // Progress updates and redraws must not extend a single continuous wait.
        var expired by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            delay(LOADING_SCREEN_GRACE_MS)
            expired = true
        }
        if (expired) return
    }

    val view = LocalView.current
    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
}

// The list can show several spreads at once. A preloaded neighbor is not evidence
// that the current spread has decoded and reached the screen.
internal fun visibleSpreadsReady(
    spreads: List<List<Int>>,
    current: Int,
    visible: IntRange,
    displayed: Set<List<Int>>,
): Boolean {
    val first = spreads.getOrNull(current) ?: return false
    if (first.first() + 1 != visible.first || visible.isEmpty()) return false
    for (index in current..spreads.lastIndex) {
        val spread = spreads[index]
        if (spread !in displayed) return false
        if (spread.last() + 1 >= visible.last) return true
    }
    return false
}

internal fun spreadDownloaded(spread: List<Int>?, downloaded: List<Boolean>): Boolean =
    spread != null && spread.isNotEmpty() && spread.all { downloaded.getOrNull(it) == true }

// A tap can begin and end between frames without changing the rounded page.
// Its revision still invalidates the old countdown, even before recomposition.
internal class ReaderPageSlider {
    private var pressed by mutableStateOf(false)
    var preview by mutableStateOf<Float?>(null)
        private set
    var revision by mutableIntStateOf(0)
        private set
    val active get() = pressed || preview != null

    fun press() {
        revision++
        pressed = true
    }

    fun change(value: Float) {
        if (!active) revision++ // Keyboard or accessibility adjustment.
        preview = value
    }

    fun finishChange() {
        preview = null
    }

    fun release() {
        pressed = false
        preview = null
    }

    fun allowsTurn(startRevision: Int) = !active && revision == startRevision
}

// One countdown per displayed spread. Leaving this effect cancels any pending
// turn, so closing a dialog always gives the reader the full interval.
@Composable
internal fun ReaderTurnTimer(
    seconds: Int,
    current: Int,
    ready: Boolean,
    atEnd: Boolean,
    slider: ReaderPageSlider = remember { ReaderPageSlider() },
    onTimeout: () -> Unit,
) {
    if (!ready || slider.active) return
    val revision = slider.revision
    val timeout by rememberUpdatedState(onTimeout)
    LaunchedEffect(seconds, current, atEnd, slider, revision) {
        delay(seconds * 1000L)
        if (slider.allowsTurn(revision)) timeout()
    }
}
