package xyz.quaver.pupil.ui

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.View
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import xyz.quaver.pupil.R

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "ko-rKR-w320dp-h640dp-xhdpi")
class LockAccessibilityTest {
    @Test fun lockMethodsHaveDistinctLabelsAndNonOverlappingTouchTargets() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.AppTheme)
        val density = context.resources.displayMetrics.density
        fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec((dp * density).roundToInt(), View.MeasureSpec.EXACTLY)
        val root = View.inflate(context, R.layout.lock_activity, null)
        root.measure(exact(320), exact(640))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        val ids = listOf(R.id.fingerprint_btn, R.id.pattern_btn, R.id.pin_btn, R.id.password_btn)
        val buttons = ids.map { requireNotNull(root.findViewById<View>(it)) }
        assertEquals(listOf("생체 인식으로 잠금 해제", "패턴 사용", "PIN 사용", "비밀번호 사용"),
            buttons.map { it.contentDescription.toString() })
        assertEquals(ids.drop(1), buttons.dropLast(1).map { it.nextFocusForwardId })
        val target = (48 * density).roundToInt()
        buttons.forEach {
            assertTrue(it.width >= target && it.height >= target)
        }
        assertTrue(buttons.drop(1).zipWithNext().all { (left, right) -> left.right <= right.left })
        assertFalse(buttons.first().isEnabled)
        assertFalse(buttons.last().isEnabled)
    }
}
