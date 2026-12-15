package com.babatts.overlay

import com.babatts.overlay.ui.MainActivity
import com.babatts.overlay.ui.MainActivity.Companion.OverlayToggleAction
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayToggleActionTest {

    @Test
    fun headerAndMainToggleStopStartOrIgnoreWhileStartIsPending() {
        assertEquals(OverlayToggleAction.STOP, MainActivity.overlayToggleAction(running = true, startPending = false))
        assertEquals(OverlayToggleAction.START, MainActivity.overlayToggleAction(running = false, startPending = false))
        assertEquals(OverlayToggleAction.IGNORE, MainActivity.overlayToggleAction(running = false, startPending = true))
        assertEquals(OverlayToggleAction.STOP, MainActivity.overlayToggleAction(running = true, startPending = true))
    }
}
