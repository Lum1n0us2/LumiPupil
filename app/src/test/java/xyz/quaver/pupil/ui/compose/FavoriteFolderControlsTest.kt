package xyz.quaver.pupil.ui.compose

import androidx.compose.ui.state.ToggleableState
import org.junit.Assert.assertEquals
import org.junit.Test

class FavoriteFolderControlsTest {
    @Test fun thirdTapReturnsToMixedMembership() {
        val mixed = ToggleableState.Indeterminate
        val all = mixed.nextFolderState(mixed)
        val none = all.nextFolderState(mixed)
        assertEquals(ToggleableState.On, all)
        assertEquals(ToggleableState.Off, none)
        assertEquals(mixed, none.nextFolderState(mixed))
    }

    @Test fun wholeFoldersRemainTwoState() {
        for (original in listOf(ToggleableState.On, ToggleableState.Off)) {
            val changed = original.nextFolderState(original)
            assertEquals(ToggleableState(original != ToggleableState.On), changed)
            assertEquals(original, changed.nextFolderState(original))
        }
    }
}
