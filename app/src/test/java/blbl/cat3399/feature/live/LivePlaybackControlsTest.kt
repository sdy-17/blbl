package blbl.cat3399.feature.live

import blbl.cat3399.feature.player.SleepOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePlaybackControlsTest {
    private val controls = LivePlaybackControls()

    @Test fun audioRequiresASelectedTrackAndCanRevertAfterLoadingANewRoom() {
        val disabled = mutableListOf<Boolean>()
        assertFalse(controls.changeAudioOnly(true, false) { disabled.add(it) })
        assertFalse(controls.audioOnly)
        assertTrue(disabled.isEmpty())
        assertTrue(controls.changeAudioOnly(true, null) { disabled.add(it) })
        assertTrue(controls.audioOnly)
        assertTrue(controls.changeAudioOnly(false, false) { disabled.add(it) })
        assertFalse(controls.audioOnly)
        assertEquals(listOf(true, false), disabled)
    }

    @Test fun engineFailureLeavesTheLastAppliedModeIntact() {
        for (enabled in listOf(true, false)) {
            val failed = runCatching {
                controls.changeAudioOnly(enabled, true) { error("track update rejected") }
            }
            assertTrue(failed.isFailure)
            assertEquals(!enabled, controls.audioOnly)
            assertTrue(controls.changeAudioOnly(enabled, true) {})
            assertEquals(enabled, controls.audioOnly)
        }
    }

    @Test fun repeatedMediaKeysAreIdempotentAndAudioChangesNeverResumePlayback() {
        repeat(2) {
            assertEquals(LivePlaybackAction.PAUSE, controls.handle(LivePlaybackCommand.PAUSE, false, true, it == 0))
        }
        controls.changeAudioOnly(true, true) {}
        controls.changeAudioOnly(false, true) {}
        assertFalse(controls.wantsPlayback)
        assertEquals(LivePlaybackAction.RESUME, controls.handle(LivePlaybackCommand.PLAY, false, true, false))
        assertEquals(LivePlaybackAction.NONE, controls.handle(LivePlaybackCommand.PLAY, false, true, true))
        assertTrue(controls.wantsPlayback)
    }

    @Test fun toggleCancelsALoadAndRetriesAFailedOrStoppedSource() {
        assertEquals(LivePlaybackAction.NONE, controls.handle(LivePlaybackCommand.PLAY, true, false, false))
        assertEquals(LivePlaybackAction.PAUSE, controls.handle(LivePlaybackCommand.TOGGLE, true, false, false))
        assertFalse(controls.wantsPlayback)
        repeat(2) {
            assertEquals(LivePlaybackAction.RELOAD, controls.handle(LivePlaybackCommand.TOGGLE, false, false, false))
        }
        assertTrue(controls.wantsPlayback)
    }

    @Test fun timerUsesOriginalDeadlineAcrossEngineSwitchAndBackgroundStop() {
        assertEquals(listOf(0, 15, 30, 60, 90), LivePlaybackControls.sleepOptions.map { it.minutes })
        val now = 123L
        controls.timer.set(SleepOption.MIN_15, now)
        val switchedAt = now + 42_000
        val deadline = switchedAt + controls.timer.remainingMs(switchedAt)
        val afterSwitch = LivePlaybackControls()
        afterSwitch.restore(controls.wantsPlayback, controls.timer.option.minutes, deadline)
        assertFalse(afterSwitch.expireIfDue(now + 899_999))
        assertTrue(afterSwitch.expireIfDue(now + 900_000))
        assertFalse(afterSwitch.wantsPlayback)
        assertFalse(afterSwitch.expireIfDue(now + 901_000))
        assertEquals(SleepOption.OFF, afterSwitch.timer.option)
        assertEquals(LivePlaybackAction.RELOAD, afterSwitch.handle(LivePlaybackCommand.PLAY, false, false, false))
        assertTrue(afterSwitch.wantsPlayback)
    }

    @Test fun invalidOrCanceledTimerDoesNotResumeManualPause() {
        controls.restore(play = false, minutes = 10, deadlineMs = 123)
        assertEquals(SleepOption.OFF, controls.timer.option)
        assertFalse(controls.wantsPlayback)
        controls.timer.set(SleepOption.MIN_30, 100)
        controls.timer.set(SleepOption.OFF, 101)
        assertFalse(controls.expireIfDue(2_000_000))
        assertFalse(controls.wantsPlayback)
    }
}
