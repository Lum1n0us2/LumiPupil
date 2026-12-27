package xyz.quaver.pupil.ui.compose

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.quaver.pupil.ui.compose.DownloadPermission.*

class DownloadPermissionTest {
    @Test fun firstTapRequestsPermissionBeforeOfferingSettings() {
        assertEquals(REQUEST, IDLE.next(granted = false, rationale = false))
        assertEquals(GRANTED, IDLE.next(granted = true, rationale = false))
    }

    @Test fun denialWaitsForNextTapAndConfirmationRequestsAgain() {
        assertEquals(IDLE, REQUEST.next(granted = false, rationale = true))
        assertEquals(EXPLAIN, IDLE.next(granted = false, rationale = true))
        assertEquals(REQUEST, EXPLAIN.next(granted = false, rationale = true))
        assertEquals(GRANTED, REQUEST.next(granted = true, rationale = false))
    }

    @Test fun fixedDenialOffersSettingsAndDoesNotLoopOnReturn() {
        assertEquals(OFFER_SETTINGS, REQUEST.next(granted = false, rationale = false))
        assertEquals(SETTINGS, OFFER_SETTINGS.next(granted = false, rationale = false))
        assertEquals(IDLE, SETTINGS.next(granted = false, rationale = false))
        assertEquals(IDLE, SETTINGS.next(granted = false, rationale = true))
        assertEquals(GRANTED, SETTINGS.next(granted = true, rationale = false))
    }

    @Test fun permissionEnabledWhilePromptIsOpenSkipsTheSystemRequest() {
        assertEquals(GRANTED, EXPLAIN.next(granted = true, rationale = false))
        assertEquals(GRANTED, OFFER_SETTINGS.next(granted = true, rationale = false))
    }
}
