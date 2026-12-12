package com.johnw.emberfin.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionPlayPolicyTest {
    @Test fun `play and pause pass through normally`() {
        assertEquals(SessionPlayAction.PLAY, SessionPlayPolicy.decide(play = true, holdingForDisplay = false, handledByScreen = false))
        assertEquals(SessionPlayAction.PAUSE, SessionPlayPolicy.decide(play = false, holdingForDisplay = false, handledByScreen = false))
    }

    @Test fun `play during the refresh-rate switch doesn't start playback early`() {
        assertEquals(SessionPlayAction.KEEP_WAITING, SessionPlayPolicy.decide(play = true, holdingForDisplay = true, handledByScreen = false))
    }

    @Test fun `pause during the refresh-rate switch cancels the wait`() {
        assertEquals(SessionPlayAction.CANCEL_HOLD, SessionPlayPolicy.decide(play = false, holdingForDisplay = true, handledByScreen = false))
    }

    @Test fun `the screen's answer wins (still watching)`() {
        assertEquals(SessionPlayAction.HANDLED, SessionPlayPolicy.decide(play = true, holdingForDisplay = false, handledByScreen = true))
        assertEquals(SessionPlayAction.HANDLED, SessionPlayPolicy.decide(play = true, holdingForDisplay = true, handledByScreen = true))
    }
}
