package blbl.cat3399.feature.player

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.widget.ImageView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import blbl.cat3399.R
import blbl.cat3399.core.image.makeQr
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.net.LanForm
import blbl.cat3399.core.net.LanFormServer
import blbl.cat3399.core.net.randomLanKey
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.popup.PopupAction
import blbl.cat3399.core.ui.popup.PopupActionRole
import blbl.cat3399.core.ui.popup.PopupHandle
import blbl.cat3399.core.ui.popup.PopupHost
import blbl.cat3399.feature.following.UpDetailActivity
import blbl.cat3399.feature.live.LivePlayerActivity
import blbl.cat3399.feature.my.BangumiDetailActivity
import blbl.cat3399.feature.search.SharedMedia
import java.net.SocketTimeoutException
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun PlayerActivity.showPhoneRemote() {
    if (phoneRemote.connected) {
        phoneRemote.disconnect()
        AppToast.show(this, "已断开手机遥控")
    } else {
        phoneRemote.start()
    }
}

/** One foreground-only connection per player. No background service or saved device credentials. */
internal class PhoneRemote(private val host: PlayerActivity) {
    private var endpoint: LanFormServer? = null
    private var pairing: RemotePairing? = null
    private var job: Job? = null
    private var popup: PopupHandle? = null
    val connected get() = pairing?.connected == true

    private fun refreshSettings() {
        if (!host.isFinishing && !host.isDestroyed && host.isSettingsPanelVisible()) {
            (host.binding.recyclerSettings.adapter as? PlayerSettingsAdapter)?.let { host.refreshSettings(it) }
        }
    }

    fun disconnect() {
        val previous = endpoint ?: return
        endpoint = null
        pairing = null
        previous.close()
        job?.cancel()
        job = null
        val oldPopup = popup
        popup = null
        oldPopup?.dismiss()
        refreshSettings()
    }

    private fun isCurrent(server: LanFormServer, owner: String) =
        endpoint === server && host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            !host.isFinishing && !host.isDestroyed && owner == BiliClient.profileKey()

    fun start() {
        if (endpoint != null) return
        val owner = BiliClient.profileKey()
        val server = LanFormServer()
        endpoint = server
        job = host.lifecycleScope.launch {
            try {
                val (bitmap, challenge, template) = withContext(Dispatchers.IO) {
                    val code = SecureRandom().nextInt(10_000).toString().padStart(4, '0')
                    val html = host.resources.openRawResource(R.raw.phone_remote).bufferedReader().use { it.readText() }
                    Triple(makeQr(server.start(), 480, margin = 4), code, html)
                }
                if (!isCurrent(server, owner) || !host.isSettingsPanelVisible()) return@launch
                val state = RemotePairing(challenge, SystemClock::elapsedRealtime)
                pairing = state
                var scanning = true
                popup = AppPopup.custom(
                    host, "手机遥控 · 同一可信局域网扫码，2 分钟有效",
                    actions = listOf(PopupAction(PopupActionRole.NEGATIVE, "取消")),
                    onDismiss = { if (scanning && endpoint === server) disconnect() },
                ) { context ->
                    ImageView(context).apply {
                        adjustViewBounds = true
                        maxHeight = (resources.displayMetrics.heightPixels * .45f).toInt()
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        contentDescription = "扫码发起遥控配对"
                        setImageBitmap(bitmap)
                    }
                } ?: return@launch
                withContext(Dispatchers.IO) {
                    server.serve { _, request, peer ->
                        when (request) {
                            LanForm.Show -> {
                                val nonce = randomLanKey()
                                val html = template.replace("__NONCE__", nonce).replace("__KEY__", randomLanKey())
                                remoteReply(html, nonce)
                            }
                            is LanForm.Submit -> {
                                val result = withContext(Dispatchers.Main.immediate) dispatch@{
                                    if (!isCurrent(server, owner)) return@dispatch "end"
                                    state.handle(
                                        peer.hostAddress ?: return@dispatch "denied", request.text,
                                        requestApproval = { code ->
                                            scanning = false
                                            askForApproval(code, server, owner, state)
                                        },
                                        snapshot = host::remoteSnapshot,
                                        apply = host::applyRemote,
                                    )
                                }
                                remoteReply(result, finish = result == "end")
                            }
                            else -> remoteReply("denied")
                        }
                    }
                }
                if (isCurrent(server, owner)) AppToast.show(host, "手机遥控已结束")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SocketTimeoutException) {
                if (isCurrent(server, owner)) AppToast.show(host, if (connected) "遥控已到期" else "配对码已过期")
            } catch (_: Exception) {
                if (isCurrent(server, owner)) AppToast.show(host, "无法连接手机，请检查局域网后重试")
            } finally {
                if (endpoint === server) disconnect() else server.close()
            }
        }
    }

    private fun askForApproval(code: String, server: LanFormServer, owner: String, state: RemotePairing) {
        popup = AppPopup.confirm(
            host, "手机配对码   $code",
            "请核对手机上的四位数字。允许后可控制点播、切集并查看进度，最长 60 分钟。局域网通信未加密，仅在可信网络使用。",
            positiveText = "允许", negativeText = "拒绝", preferCancel = true,
            onPositive = {
                if (isCurrent(server, owner) && state.approve() && server.scheduleClose(RemotePairing.SESSION_MS)) {
                    host.hideSettingsPanel()
                    AppToast.show(host, "手机已连接，点播设置中可随时断开")
                } else if (endpoint === server) {
                    disconnect()
                }
            },
            onDismiss = {
                if (endpoint === server) {
                    popup = null
                    if (!state.connected) disconnect()
                }
            },
        )
        if (popup == null) disconnect()
    }
}

private fun PlayerActivity.remoteSnapshot(): RemoteSnapshot {
    val engine = player
    return RemoteSnapshot(
        revision = autoResumeToken, positionMs = engine?.currentPosition ?: 0L,
        durationMs = engine?.duration ?: 0L, playing = engine != null && showsPauseAction(engine),
        speed = engine?.playbackSpeed ?: 1f, danmaku = session.danmaku.enabled,
        ready = engine != null && !initialSourcePending && currentCid > 0L && !scrubbing && holdSeekJob == null &&
            engine.playbackState != Player.STATE_IDLE && !isTouchLocked() && touchController?.isGestureActive() != true &&
            !isOverlayPanelVisible() &&
            !PopupHost.from(this).hasModalView() && hasWindowFocus(),
    )
}

private fun PlayerActivity.applyRemote(action: RemoteAction) {
    val engine = player ?: return
    val duration = engine.duration.takeIf { it > 0L }
    fun seek(time: Long) {
        val target = time.coerceIn(0, duration ?: Long.MAX_VALUE)
        seekToNamedPoint(target, formatHms(target))
    }
    when (action) {
        RemoteAction.Button.PLAY -> if (!showsPauseAction(engine)) togglePlayPauseFromUser(showHint = true)
        RemoteAction.Button.PAUSE -> if (showsPauseAction(engine)) togglePlayPauseFromUser(showHint = true)
        RemoteAction.Button.PREV -> playPrevByPlaybackMode(userInitiated = true)
        RemoteAction.Button.NEXT -> playNextByPlaybackMode(userInitiated = true)
        RemoteAction.Button.BACK10 -> seek(engine.currentPosition - 10_000)
        RemoteAction.Button.FORWARD10 -> seek(engine.currentPosition + 10_000)
        RemoteAction.Button.FORWARD30 -> seek(engine.currentPosition + 30_000)
        RemoteAction.Button.REPLAY -> {
            seek(0L)
            engine.play()
        }
        is RemoteAction.Seek -> if (duration != null) seek((duration * (action.permille / 1000.0)).toLong())
        is RemoteAction.Rate -> {
            val rate = action.percent / 100f
            session = session.copy(playbackSpeed = rate)
            engine.setPlaybackSpeed(rate)
            showSeekHint("播放速度 ${rate}×", hold = false)
        }
        RemoteAction.Button.DANMAKU -> {
            val enabled = !session.danmaku.enabled
            session = session.copy(danmaku = session.danmaku.copy(enabled = enabled))
            binding.danmakuView.invalidate()
            updateDanmakuButton()
            if (enabled) requestDanmakuSegmentsForPosition(engine.currentPosition.coerceAtLeast(0), immediate = true)
            showSeekHint(if (enabled) "弹幕已开启" else "弹幕已关闭", hold = false)
        }
        RemoteAction.Button.VOL_UP -> adjustMediaVolumeFromRemote(AudioManager.ADJUST_RAISE)
        RemoteAction.Button.VOL_DOWN -> adjustMediaVolumeFromRemote(AudioManager.ADJUST_LOWER)
        RemoteAction.Button.MUTE -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                adjustMediaVolumeFromRemote(AudioManager.ADJUST_TOGGLE_MUTE)
            } else {
                adjustMediaVolumeFromRemote(AudioManager.ADJUST_LOWER)
            }
        }
        is RemoteAction.PushMedia -> handleRemotePushMedia(action.rawText)
    }
}

private fun PlayerActivity.adjustMediaVolumeFromRemote(direction: Int) {
    val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
    runCatching {
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
    }
}

private fun PlayerActivity.handleRemotePushMedia(rawText: String) {
    val parsed = SharedMedia.parse(rawText) ?: return
    lifecycleScope.launch {
        val resolved =
            when (parsed) {
                is SharedMedia.ShortLink -> {
                    AppToast.show(this@handleRemotePushMedia, "正在解析手机推送的短链…")
                    runCatching {
                        withContext(Dispatchers.IO) { SharedMedia.expand(parsed) }
                    }.getOrNull()
                }
                else -> parsed
            }
        if (isFinishing || isDestroyed) return@launch
        when (resolved) {
            is SharedMedia.Video -> {
                val intent =
                    Intent(this@handleRemotePushMedia, PlayerActivity::class.java).apply {
                        if (resolved.bvid.isNotBlank()) putExtra(PlayerActivity.EXTRA_BVID, resolved.bvid)
                        resolved.aid?.takeIf { it > 0L }?.let { putExtra(PlayerActivity.EXTRA_AID, it) }
                        resolved.startSec?.takeIf { it > 0L }?.let { putExtra(PlayerActivity.EXTRA_START_POSITION_MS, it * 1000L) }
                    }
                AppToast.show(this@handleRemotePushMedia, "正在播放手机推送的视频")
                startActivity(intent)
            }
            is SharedMedia.Live -> {
                AppToast.show(this@handleRemotePushMedia, "正在打开手机推送的直播间")
                startActivity(
                    Intent(this@handleRemotePushMedia, LivePlayerActivity::class.java)
                        .putExtra(LivePlayerActivity.EXTRA_ROOM_ID, resolved.id),
                )
            }
            is SharedMedia.Season -> {
                AppToast.show(this@handleRemotePushMedia, "正在打开手机推送的番剧")
                startActivity(
                    Intent(this@handleRemotePushMedia, BangumiDetailActivity::class.java).apply {
                        if (resolved.episode) {
                            putExtra(BangumiDetailActivity.EXTRA_EP_ID, resolved.id)
                        } else {
                            putExtra(BangumiDetailActivity.EXTRA_SEASON_ID, resolved.id)
                        }
                    },
                )
            }
            is SharedMedia.Author -> {
                AppToast.show(this@handleRemotePushMedia, "正在打开手机推送的 UP 主页")
                startActivity(
                    Intent(this@handleRemotePushMedia, UpDetailActivity::class.java)
                        .putExtra(UpDetailActivity.EXTRA_MID, resolved.mid),
                )
            }
            else -> AppToast.show(this@handleRemotePushMedia, "未能识别推送的 B站链接")
        }
    }
}
