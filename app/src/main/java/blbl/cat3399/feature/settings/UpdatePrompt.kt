package blbl.cat3399.feature.settings

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import blbl.cat3399.core.ui.popup.PopupHost
import blbl.cat3399.core.update.ApkUpdateFlow
import blbl.cat3399.core.update.ApkUpdater

internal fun isUpdateCheckFresh(checkedAtMs: Long, nowMs: Long): Boolean =
    checkedAtMs >= 0 && nowMs >= checkedAtMs && nowMs - checkedAtMs < SettingsConstants.UPDATE_CHECK_TTL_MS

internal fun SettingsState.invalidateUpdate(update: ApkUpdater.RemoteUpdate, message: String): Boolean {
    if ((testUpdateCheckState as? TestUpdateCheckState.UpdateAvailable)?.update !== update) return false
    testUpdateCheckedAtMs = -1L
    testUpdateCheckState = TestUpdateCheckState.Unavailable(message)
    return true
}

/** Only an explicit confirmation of a fresh result may start a download. */
internal fun ComponentActivity.offerCheckedUpdate(
    update: ApkUpdater.RemoteUpdate,
    checkedAtMs: Long,
    samePage: () -> Boolean,
    recheck: () -> Unit,
    download: (ApkUpdater.RemoteUpdate) -> Unit,
) {
    fun foreground() = !isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        hasWindowFocus() && samePage()
    fun canPrompt() = foreground() && PopupHost.peek(this)?.hasModalView() != true
    fun fresh() = isUpdateCheckFresh(checkedAtMs, SystemClock.elapsedRealtime())

    if (!canPrompt()) return
    if (!fresh()) {
        recheck()
        return
    }
    var expired = false
    ApkUpdateFlow.showUpdatePrompt(
        activity = this,
        update = update,
        onDismiss = {
            // PopupHost removes the old overlay after this callback returns.
            if (expired) window.decorView.post { if (canPrompt()) recheck() }
        },
    ) { selected ->
        if (foreground()) {
            if (fresh()) download(selected) else expired = true
        }
    }
}
