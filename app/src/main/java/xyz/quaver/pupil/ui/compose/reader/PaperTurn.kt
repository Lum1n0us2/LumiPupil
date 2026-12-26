package xyz.quaver.pupil.ui.compose.reader

import android.graphics.Matrix
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// Travel and velocity are measured in viewport widths and widths per second.
internal class PaperMotion(paired: Boolean, distance: Float, velocity: Float) : Easing {
    private val speed = velocity.coerceAtLeast(0f)
    private val rest = (if (paired) 420f else 360f) * sqrt(distance)
    val duration = (if (speed > 0f) minOf(rest, 2000f * distance / speed) else rest)
        .roundToInt().coerceAtLeast(64)
    private val slope = if (distance > 0f) (speed * duration / (1000f * distance)).coerceAtMost(3f) else 0f

    override fun transform(fraction: Float): Float {
        val remaining = 1f - fraction
        return fraction * fraction * (3f - 2f * fraction) + slope * fraction * remaining * remaining
    }
}

internal fun paperProgress(travel: Float, gap: Float, minimumGrip: Float): Float {
    val grip = maxOf(minimumGrip, gap * 0.6f).coerceAtMost(0.25f)
    val t = (travel / grip).coerceIn(0f, 1f)
    return (travel + gap * t * t * (3f - 2f * t)).coerceIn(0f, 1f)
}

internal fun commitsTurn(travel: Float, speed: Float, width: Float, slop: Float, density: Float): Boolean {
    val fling = 650f * density
    return travel > slop && speed > -fling &&
        (travel >= width * 0.3f || (travel >= 24f * density && speed >= fling))
}

// A section of the sheet at t = 0 is the free edge. At t = 1 it meets the binding.
internal class PaperFold(width: Float, progress: Float, fromLeft: Boolean, paired: Boolean) {
    private val pages = if (paired) 2 else 1
    val direction = if (fromLeft) -1f else 1f
    val pageWidth = width / pages
    val edge = width * (if (fromLeft) progress else 1f - progress)
    private val origin = if (fromLeft) 0f else width
    private val bend = (progress * pages).let { distance ->
        when {
            distance < 0.17f -> distance
            distance > 0.33f -> 0.25f
            else -> 0.25f - (0.33f - distance) * (0.33f - distance) / 0.32f
        }
    }
    private val span = direction * pageWidth * (1f - progress) / (1f - bend / pages)
    val lift = sin(PI * progress).toFloat().let { it * (2f - it) }

    fun source(t: Float) = origin - span * t
    fun position(t: Float) = edge - span * t * (1f - bend * t * t * t)
}

private const val STRIPS = 32

private fun FloatArray.column(offset: Int, x: Float, height: Float, lift: Float) {
    this[offset] = x
    this[offset + 1] = if (offset == 0) -lift else height + lift
    this[offset + 2] = x
    this[offset + 3] = if (offset == 0) height + lift else -lift
}

// Replay one display list in narrow slices. Zoomable pages can keep hardware-backed images.
@Composable
internal fun PaperSheet(
    modifier: Modifier,
    paired: Boolean,
    fromLeft: Boolean,
    progress: () -> Float,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .fillMaxSize()
            .drawWithCache {
                val layer = obtainGraphicsLayer()
                val transform = Matrix()
                val source = FloatArray(8)
                val destination = FloatArray(8)
                val shade = Brush.horizontalGradient(
                    0f to Color.Black, 0.4f to Color.Black.copy(alpha = 0.4f), 1f to Color.Transparent,
                    endX = 1f,
                )
                val shine = Brush.horizontalGradient(listOf(Color.White, Color.White.copy(alpha = 0f)), endX = 1f)
                val width = size.width
                val height = size.height
                val maxRise = minOf(height * 0.052f, 20.dp.toPx())
                val maxShadow = 56.dp.toPx()
                onDrawWithContent {
                    val travel = progress()
                    if (travel <= 0f) return@onDrawWithContent drawContent()
                    if (travel >= 1f || width == 0f || height == 0f) return@onDrawWithContent
                    layer.record { this@onDrawWithContent.drawContent() }
                    val fold = PaperFold(width, travel, fromLeft, paired)
                    if (paired) {
                        val left = if (fromLeft) maxOf(fold.pageWidth, fold.edge) else 0f
                        val right = if (fromLeft) width else minOf(fold.pageWidth, fold.edge)
                        clipRect(left = left, right = right) { drawLayer(layer) }
                    }

                    val rise = maxRise * fold.lift
                    for (i in 0 until STRIPS) {
                        val t0 = i.toFloat() / STRIPS
                        val t1 = (i + 1f) / STRIPS
                        val x0 = fold.position(t0)
                        val x1 = fold.position(t1)
                        source.column(0, fold.source(t0), height, 0f)
                        source.column(4, fold.source(t1), height, 0f)
                        destination.column(0, x0, height, rise * 4f * t0 * (1f - t0))
                        destination.column(4, x1, height, rise * 4f * t1 * (1f - t1))
                        if (!transform.setPolyToPoly(source, 0, destination, 0, 4)) continue
                        clipRect(left = minOf(x0, x1), right = maxOf(x0, x1)) {
                            drawContext.canvas.nativeCanvas.concat(transform)
                            drawLayer(layer)
                        }
                    }

                    fun gradient(brush: Brush, x: Float, extent: Float, opacity: Float) {
                        withTransform({
                            translate(x)
                            scale(extent, 1f, Offset.Zero)
                        }) {
                            drawRect(brush, size = size.copy(width = 1f), alpha = opacity * fold.lift)
                        }
                    }

                    val shadow = fold.direction * minOf(fold.pageWidth * 0.12f, maxShadow) * (0.55f + 0.45f * fold.lift)
                    gradient(shade, fold.edge, shadow, 0.38f)
                    gradient(shine, fold.edge, -shadow * 0.16f, 0.13f)
                    gradient(shade, fold.position(1f), shadow * 0.24f, 0.15f)
                    if (paired) gradient(shade, fold.position(1f), -shadow * 0.3f, 0.17f)
                }
            }
            .background(MaterialTheme.colorScheme.background),
    ) { content() }
}
