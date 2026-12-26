package xyz.quaver.pupil.ui.compose.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.delay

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

// One countdown per displayed spread. Leaving this effect cancels any pending
// turn, so closing a dialog always gives the reader the full interval.
@Composable
internal fun ReaderTurnTimer(
    seconds: Int,
    current: Int,
    ready: Boolean,
    atEnd: Boolean,
    onTimeout: () -> Unit,
) {
    if (!ready) return
    val timeout by rememberUpdatedState(onTimeout)
    LaunchedEffect(seconds, current, atEnd) {
        delay(seconds * 1000L)
        timeout()
    }
}
