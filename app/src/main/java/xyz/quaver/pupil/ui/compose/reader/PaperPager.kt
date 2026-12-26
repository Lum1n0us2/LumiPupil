package xyz.quaver.pupil.ui.compose.reader

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.scrollToIndex
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
internal fun rememberPaperPager(
    spreads: List<List<Int>>,
    onShown: (Int, Int) -> Unit,
) = key(spreads) {
    val scope = rememberCoroutineScope()
    remember { PaperPagerState(spreads, scope, onShown) }
}

internal class PaperPagerState(
    private val spreads: List<List<Int>>,
    private val scope: CoroutineScope,
    private val onShown: (Int, Int) -> Unit,
) {
    var current by mutableIntStateOf(-1)
        private set
    var target by mutableIntStateOf(-1)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    val lastIndex get() = spreads.lastIndex
    val paired get() = current >= 0 && target >= 0 && spreads[current].size == 2 && spreads[target].size == 2
    private val effectsEnabled get() = scope.coroutineContext[MotionDurationScale]?.scaleFactor != 0f
    private var animation: Job? = null
    private var landing = -1

    fun jump(index: Int): Boolean {
        if (index !in spreads.indices) return false
        animation?.cancel()
        animation = null
        target = -1
        progress = 0f
        if (index != current) {
            current = index
            val pages = spreads[index]
            onShown(pages.first() + 1, pages.last() + 1)
        }
        return true
    }

    fun begin(delta: Int): Boolean {
        if (animation != null) jump(landing)
        if (current < 0 || target >= 0 || current + delta !in spreads.indices) return false
        target = current + delta
        return true
    }

    fun turn(delta: Int): Boolean {
        if (!begin(delta)) return false
        settle(true, 0f)
        return true
    }

    fun beginDrag(change: PointerInputChange, dx: Float, reversed: Boolean): Int {
        // An outward drag at either end must cancel the tap at the finger's release position.
        change.consume()
        val side = if (dx > 0f) 1 else -1
        return if (begin(if (reversed) -side else side)) side else 0
    }

    fun drag(fraction: Float) {
        if (effectsEnabled) progress = fraction
    }

    fun cancelDrag() {
        if (target >= 0 && animation == null) jump(current)
    }

    fun settle(commit: Boolean, velocity: Float) {
        if (target < 0) return
        landing = if (commit) target else current
        val end = if (commit) 1f else 0f
        val distance = abs(end - progress)
        if (distance < 0.01f || !effectsEnabled) {
            jump(landing)
            return
        }
        val motion = PaperMotion(paired, distance, velocity)
        animation = scope.launch {
            animate(progress, end, animationSpec = tween(motion.duration, easing = motion)) { value, _ ->
                progress = value
            }
            jump(landing)
        }
    }
}

private fun Modifier.paperGestures(state: PaperPagerState, reversed: Boolean) = pointerInput(state, reversed) {
    val tracker = VelocityTracker()
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val width = size.width.toFloat()
        if (width == 0f) return@awaitEachGesture
        tracker.resetTracking()
        tracker.addPosition(down.uptimeMillis, down.position)
        var side = 0
        try {
            while (true) {
                val change = awaitPointerEvent().changes.singleOrNull() ?: break
                if (change.id != down.id || change.isConsumed) break
                tracker.addPosition(change.uptimeMillis, change.position)
                val dx = down.position.x - change.position.x
                if (side == 0) {
                    val dy = abs(change.position.y - down.position.y)
                    if (!change.pressed || dy > slop && dy > abs(dx)) break
                    if (abs(dx) <= slop || abs(dx) <= dy * 1.5f) continue
                    side = state.beginDrag(change, dx, reversed)
                    if (side == 0) break
                } else {
                    change.consume()
                }

                val gap = if (side > 0) width - down.position.x else down.position.x
                val travel = side * dx
                state.drag(paperProgress(travel / width, gap / width, 40.dp.toPx() / width))
                if (!change.pressed) {
                    val speed = -side * tracker.calculateVelocity().x
                    val commit = commitsTurn(travel, speed, width, slop, density)
                    state.settle(commit, (if (commit) speed else -speed) / width)
                    break
                }
            }
        } finally {
            state.cancelDrag()
        }
    }
}

@Composable
internal fun PaperPager(
    state: PaperPagerState,
    reversed: Boolean,
    page: @Composable (Int) -> Unit,
) {
    val current = state.current
    if (current < 0) return
    val target = state.target
    val unfold = !state.paired && target in 0 until current
    val sheet = if (unfold) target else current
    val fromLeft = reversed != (state.paired && target < current)
    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .paperGestures(state, reversed)
            .semantics {
                horizontalScrollAxisRange = ScrollAxisRange(
                    value = { state.current.toFloat() },
                    maxValue = { state.lastIndex.toFloat() },
                    reverseScrolling = reversed,
                )
                scrollBy { x, _ -> x != 0f && state.turn(if (x > 0f) 1 else -1) }
                scrollToIndex { state.jump(it) }
            }
    ) {
        // Keep adjacent images decoded, without drawing them or exposing their touch targets.
        for (index in maxOf(0, current - 1)..minOf(state.lastIndex, current + 1)) {
            key(index) {
                val visible = index == current || index == target
                PaperSheet(
                    modifier = Modifier
                        .zIndex(if (index == sheet) 1f else 0f)
                        .layout { measurable, constraints ->
                            val child = measurable.measure(constraints)
                            layout(child.width, child.height) {
                                if (visible) child.place(0, 0)
                            }
                        },
                    paired = state.paired,
                    fromLeft = fromLeft,
                    progress = {
                        when {
                            target < 0 || index != sheet -> 0f
                            unfold -> 1f - state.progress
                            else -> state.progress
                        }
                    },
                ) { page(index) }
            }
        }
    }
}
