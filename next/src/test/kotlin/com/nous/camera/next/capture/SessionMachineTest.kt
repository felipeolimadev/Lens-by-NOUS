package com.nous.camera.next.capture

import org.junit.Assert.*
import org.junit.Test

class SessionMachineTest {
    private val m = SessionMachine(100)
    private fun preview(): SessionState {
        var s = m.reduce(SessionState(), SessionEvent.Open("0"), 0).state
        s = m.reduce(s, SessionEvent.Opened(s.generation), 1).state
        return m.reduce(s, SessionEvent.Configured(s.generation), 2).state
    }
    @Test fun openConfigureCaptureClose() {
        var s = preview()
        assertEquals(Phase.PREVIEW, s.phase)
        val t = m.reduce(s, SessionEvent.Shutter, 3)
        s = t.state
        assertEquals(Phase.CAPTURING, s.phase)
        assertEquals(1L, s.captureSequence)
        assertEquals(s, m.reduce(s, SessionEvent.Shutter, 4).state)
        s = m.reduce(s, SessionEvent.CaptureFinished(s.generation, 1), 5).state
        assertEquals(Phase.PREVIEW, s.phase)
        s = m.reduce(s, SessionEvent.Close, 6).state
        assertEquals(Phase.CLOSING, s.phase)
        assertEquals(Phase.CLOSED, m.reduce(s, SessionEvent.Closed(s.generation), 7).state.phase)
    }
    @Test fun switchWaitsForCloseAndRejectsStaleCallback() {
        val old = preview()
        val closing = m.reduce(old, SessionEvent.Open("1"), 3).state
        assertEquals(Phase.CLOSING, closing.phase)
        assertEquals("1", closing.pendingCameraId)
        val next = m.reduce(closing, SessionEvent.Closed(old.generation), 4).state
        assertEquals(old.generation + 1, next.generation)
        assertEquals("1", next.cameraId)
        val stale = m.reduce(next, SessionEvent.Opened(old.generation), 5)
        assertEquals(next, stale.state)
        assertEquals(listOf(SessionEffect.DiscardCallback(old.generation)), stale.effects)
    }
    @Test fun oldTimeoutCannotAbortNewPhase() {
        val opening = m.reduce(SessionState(), SessionEvent.Open("0"), 0).state
        val configuring = m.reduce(opening, SessionEvent.Opened(opening.generation), 5).state
        assertEquals(configuring, m.reduce(configuring, SessionEvent.Timeout(opening.generation, 100), 100).state)
        val closing = m.reduce(configuring, SessionEvent.Timeout(opening.generation, 105), 105).state
        assertEquals(Phase.CLOSING, closing.phase)
        val failed = m.reduce(closing, SessionEvent.Timeout(opening.generation, 205), 205).state
        assertEquals(Phase.FAILED, failed.phase)
        assertEquals(failed, m.reduce(failed, SessionEvent.Open("1"), 206).state)
    }
    @Test fun staleCaptureCompletionDoesNotCompleteNextShot() {
        var s = preview()
        s = m.reduce(s, SessionEvent.Shutter, 3).state
        s = m.reduce(s, SessionEvent.CaptureFinished(s.generation, 1), 4).state
        s = m.reduce(s, SessionEvent.Shutter, 5).state
        val stale = m.reduce(s, SessionEvent.CaptureFinished(s.generation, 1), 6)
        assertEquals(s, stale.state)
        assertEquals(Phase.CAPTURING, stale.state.phase)
    }
    @Test fun closeCancelsPendingSwitch() {
        val s = preview()
        val switching = m.reduce(s, SessionEvent.Open("1"), 3).state
        val closing = m.reduce(switching, SessionEvent.Close, 4).state
        assertEquals(Phase.CLOSED, m.reduce(closing, SessionEvent.Closed(s.generation), 5).state.phase)
    }
}
