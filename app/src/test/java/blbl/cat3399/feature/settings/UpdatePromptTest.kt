package blbl.cat3399.feature.settings

import blbl.cat3399.core.update.ApkUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePromptTest {
    @Test fun confirmationExpiresEvenIfThePromptWasOpenedInTime() {
        val checked = 1234L
        val expires = checked + SettingsConstants.UPDATE_CHECK_TTL_MS
        assertTrue(isUpdateCheckFresh(checked, expires - 1))
        assertFalse(isUpdateCheckFresh(checked, expires))
        assertFalse(isUpdateCheckFresh(checked, expires + 1))
        assertFalse(isUpdateCheckFresh(-1, 1))
        assertFalse(isUpdateCheckFresh(checked, checked - 1))
    }

    @Test fun invalidPackageRequiresANewManualCheck() {
        val update = ApkUpdater.RemoteUpdate("1.0.1", "", versionCode = 1000001)
        val state = SettingsState().apply {
            testUpdateCheckedAtMs = 1234L
            testUpdateCheckState = TestUpdateCheckState.UpdateAvailable(update)
        }
        assertTrue(state.invalidateUpdate(update, "校验失败"))
        assertEquals(-1L, state.testUpdateCheckedAtMs)
        assertEquals(TestUpdateCheckState.Unavailable("校验失败"), state.testUpdateCheckState)
        assertFalse(state.invalidateUpdate(update, "重复通知"))
    }

    @Test fun lateFailureCannotInvalidateANewerCheckOfTheSameVersion() {
        val previous = ApkUpdater.RemoteUpdate("1.0.1", "", versionCode = 1000001)
        val latest = TestUpdateCheckState.UpdateAvailable(previous.copy())
        val state = SettingsState().apply {
            testUpdateCheckedAtMs = 9000L
            testUpdateCheckState = latest
        }
        assertFalse(state.invalidateUpdate(previous, "旧请求失败"))
        assertSame(latest, state.testUpdateCheckState)
        assertEquals(9000L, state.testUpdateCheckedAtMs)
    }
}
