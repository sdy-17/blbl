package blbl.cat3399.feature.player.engine

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.BaseActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal object IjkPlayerPluginUi {
    private var checkJob: Job? = null

    fun ensureInstalled(activity: BaseActivity, onInstalled: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed || checkJob?.isActive == true) return
        checkJob = activity.lifecycleScope.launch {
            val abi = IjkPlayerPlugin.verifyBundledKernel(activity.applicationContext)
            if (activity.isFinishing || activity.isDestroyed ||
                !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) return@launch
            if (abi != null) {
                onInstalled()
            } else {
                AppToast.showLong(activity, "当前设备无法加载内置 IjkPlayer，请使用 ExoPlayer")
            }
        }
    }
}
