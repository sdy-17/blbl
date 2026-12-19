@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package blbl.cat3399.feature.player

import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.feature.player.engine.ExoPlayerEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * VOD "listen-only" audio mode with an OLED-safe pure-black drifting screen overlay.
 */
internal class PlayerAudioOnlyController(
    private val host: PlayerActivity,
) {
    var enabled: Boolean = false
        private set

    var screenBlanked: Boolean = false
        private set

    private var overlayView: FrameLayout? = null
    private var statusView: TextView? = null
    private var driftJob: Job? = null
    private var driftStep: Int = 0

    fun statusLabel(): String =
        when {
            !enabled -> "关"
            screenBlanked -> "开 · 黑屏省电"
            else -> "开 · 仅音频"
        }

    fun showDialog() {
        val exo = (host.player as? ExoPlayerEngine)?.exoPlayer
        if (exo == null) {
            AppToast.show(host, "「听视频」纯音频模式仅支持 ExoPlayer 内核")
            return
        }
        val options = listOf("关闭（正常看画面）", "开启纯音频", "开启纯音频并黑屏省电")
        val checked =
            when {
                !enabled -> 0
                screenBlanked -> 2
                else -> 1
            }
        AppPopup.singleChoice(
            context = host,
            title = "听视频（纯音频）",
            items = options,
            checkedIndex = checked,
        ) { which, _ ->
            when (which) {
                0 -> applyMode(audioOnly = false, blankScreen = false)
                1 -> applyMode(audioOnly = true, blankScreen = false)
                2 -> applyMode(audioOnly = true, blankScreen = true)
            }
        }
    }

    fun applyMode(audioOnly: Boolean, blankScreen: Boolean) {
        val exo = (host.player as? ExoPlayerEngine)?.exoPlayer
        if (audioOnly && exo == null) {
            AppToast.show(host, "「听视频」纯音频模式仅支持 ExoPlayer 内核")
            return
        }
        enabled = audioOnly
        exo?.let { player ->
            val currentDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO)
            if (currentDisabled != audioOnly) {
                player.trackSelectionParameters =
                    player.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly)
                        .build()
            }
        }
        if (audioOnly && blankScreen) {
            host.hideSettingsPanel()
            host.setControlsVisible(false)
            showBlankOverlay()
        } else {
            hideBlankOverlay()
        }
        host.updatePersistentOnlineCountUi()
        refreshSettingsItem()
        if (!audioOnly) {
            AppToast.show(host, "已恢复视频画面")
        } else if (!blankScreen) {
            AppToast.show(host, "已开启纯音频听视频")
        }
    }

    fun updateTitle() {
        val tv = statusView ?: return
        val title = host.binding.tvTitle.text?.toString().orEmpty().ifBlank { "听视频模式" }
        tv.text = "$title\n\n纯音频黑屏省电中 · 按任意键亮屏"
    }

    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!screenBlanked) return false
        val keyCode = event.keyCode
        if (
            keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_MUTE ||
            keyCode == KeyEvent.KEYCODE_POWER
        ) {
            return false
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            hideBlankOverlay()
            host.setControlsVisible(true)
            refreshSettingsItem()
            AppToast.show(host, "已亮屏（仍在纯音频模式）")
        }
        return true
    }

    fun onDestroy() {
        driftJob?.cancel()
        driftJob = null
        overlayView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
        }
        overlayView = null
        statusView = null
        screenBlanked = false
    }

    private fun showBlankOverlay() {
        val root = host.binding.root as? ViewGroup ?: return
        val container =
            overlayView ?: FrameLayout(host).apply {
                setBackgroundColor(Color.BLACK)
                isClickable = true
                isFocusable = false
                setOnClickListener {
                    hideBlankOverlay()
                    host.setControlsVisible(true)
                    refreshSettingsItem()
                }
                val tv =
                    TextView(host).apply {
                        setTextColor(0x55FFFFFF)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                        gravity = Gravity.CENTER
                        maxLines = 4
                    }
                statusView = tv
                addView(
                    tv,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    ).apply {
                        val margin = (host.resources.displayMetrics.density * 48f).toInt()
                        setMargins(margin, margin, margin, margin)
                    },
                )
                root.addView(
                    this,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
        overlayView = container
        screenBlanked = true
        updateTitle()
        container.visibility = View.VISIBLE
        container.bringToFront()
        startBurnInDrift()
    }

    private fun hideBlankOverlay() {
        screenBlanked = false
        driftJob?.cancel()
        driftJob = null
        overlayView?.visibility = View.GONE
        host.updatePersistentOnlineCountUi()
    }

    private fun startBurnInDrift() {
        driftJob?.cancel()
        driftJob =
            host.lifecycleScope.launch {
                val offsetsDp =
                    listOf(
                        0f to 0f,
                        -36f to -24f,
                        36f to -20f,
                        -28f to 26f,
                        32f to 22f,
                    )
                val density = host.resources.displayMetrics.density
                while (isActive && screenBlanked) {
                    val (dx, dy) = offsetsDp[driftStep % offsetsDp.size]
                    driftStep++
                    statusView?.apply {
                        translationX = dx * density
                        translationY = dy * density
                    }
                    updateTitle()
                    delay(30_000L)
                }
            }
    }

    private fun refreshSettingsItem() {
        (host.binding.recyclerSettings.adapter as? PlayerSettingsAdapter)?.let { adapter ->
            host.refreshSettings(adapter)
        }
    }
}
