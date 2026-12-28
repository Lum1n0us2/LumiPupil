package xyz.quaver.pupil.ui.compose.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import xyz.quaver.pupil.R
import xyz.quaver.pupil.util.WEBTOON_SPEED_RANGE
import xyz.quaver.pupil.util.defaultWebtoonSeconds
import xyz.quaver.pupil.util.readerOverrides
import kotlin.math.roundToInt

private val FASTEST = WEBTOON_SPEED_RANGE.first
private val SLOWEST = WEBTOON_SPEED_RANGE.last

// Playback belongs to the current vertical reading session. Only its speed persists.
internal class WebtoonScroll(initialSeconds: Int = defaultWebtoonSeconds, private val galleryID: Int? = null) {
    var playing by mutableStateOf(false)
    var editing by mutableStateOf(false)
    var touching by mutableStateOf(false)
    private var globalSeconds by mutableIntStateOf(initialSeconds.coerceIn(WEBTOON_SPEED_RANGE))
    val seconds: Int get() = galleryID?.let { readerOverrides[it]?.scrollSeconds } ?: globalSeconds

    fun canRun(resumed: Boolean, overlayOpen: Boolean, turning: Boolean, slider: ReaderPageSlider) =
        playing && resumed && !overlayOpen && !turning && !touching && !slider.active

    fun setSpeed(value: Int) {
        if (galleryID != null && readerOverrides[galleryID] != null) {
            readerOverrides.setSpeed(galleryID, value)
        } else {
            globalSeconds = value.coerceIn(WEBTOON_SPEED_RANGE)
            defaultWebtoonSeconds = globalSeconds
        }
    }
}

// Limit a late frame to 50 ms. Time spent waiting for a page must not be
// repaid by jumping down the image on the next rendered frame.
internal fun webtoonStep(viewportPx: Int, seconds: Int, elapsedNanos: Long): Float =
    viewportPx * (elapsedNanos.coerceIn(0L, 50_000_000L) / 1_000_000_000f) / seconds

// Include partially visible pages. A prefetched neighbour may not be
// composed until its first pixel comes into view.
internal fun LazyListState.webtoonPagesReady(pageReady: (Int) -> Boolean): Boolean {
    val items = layoutInfo.visibleItemsInfo
    return items.isNotEmpty() && (!canScrollForward || items.all { pageReady(it.index) })
}

internal suspend fun LazyListState.scrollWebtoon(seconds: Int, pageReady: (Int) -> Boolean) {
    fun ready() = !isScrollInProgress && webtoonPagesReady(pageReady)

    while (true) {
        snapshotFlow { ready() }.first { it }
        if (!canScrollForward) return
        var previous = withFrameNanos { it }
        while (ready() && canScrollForward) {
            val now = withFrameNanos { it }
            if (!ready()) break
            // Release the list between frames so a drag, fling or jump always wins.
            scrollBy(webtoonStep(layoutInfo.viewportSize.height, seconds, now - previous))
            previous = now
        }
    }
}

// Observe from the parent without consuming taps, pinch gestures or list drags.
internal fun Modifier.pauseOnTouch(scroll: WebtoonScroll?): Modifier =
    if (scroll == null) this else pointerInput(scroll) {
        val tapTimeout = viewConfiguration.doubleTapTimeoutMillis
        coroutineScope {
            var release: Job? = null
            try {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    release?.cancel()
                    scroll.touching = scroll.playing
                    if (!scroll.touching) return@awaitEachGesture
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        if (event.changes.count { it.pressed } > 1) scroll.playing = false
                    } while (event.changes.any { it.pressed })

                    // Zoomable images defer the single-tap callback while waiting
                    // for a second tap. Hold the position throughout that window.
                    release = launch {
                        delay(tapTimeout)
                        scroll.touching = false
                    }
                }
            } finally {
                scroll.touching = false
            }
        }
    }

@Composable
internal fun ScrollPlaybackButton(playing: Boolean, canStart: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = playing || canStart) {
        Icon(
            if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
            stringResource(if (playing) R.string.webtoon_scroll_pause else R.string.webtoon_scroll_play),
        )
    }
}

@Composable
internal fun WebtoonSpeedDialog(initial: Int, canStart: Boolean, onDismiss: () -> Unit, onApply: (Int) -> Unit) {
    var seconds by rememberSaveable { mutableIntStateOf(initial) }
    val time = pluralStringResource(R.plurals.webtoon_scroll_seconds, seconds, seconds)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.webtoon_scroll)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(time, style = MaterialTheme.typography.titleMedium)
                Slider(
                    modifier = Modifier.semantics { stateDescription = time },
                    value = (SLOWEST - seconds).toFloat(),
                    onValueChange = { seconds = SLOWEST - it.roundToInt() },
                    valueRange = 0f..(SLOWEST - FASTEST).toFloat(),
                    steps = SLOWEST - FASTEST - 1,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.webtoon_scroll_slow))
                    Text(stringResource(R.string.webtoon_scroll_fast))
                }
                Text(stringResource(R.string.webtoon_scroll_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(seconds) }) {
                Text(stringResource(if (canStart) R.string.webtoon_scroll_start else android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}
