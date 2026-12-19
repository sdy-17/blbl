@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package blbl.cat3399.feature.live

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.MarginLayoutParams
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.ui.AspectRatioFrameLayout
import blbl.cat3399.BuildConfig
import blbl.cat3399.R
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.model.LiveSuperChat
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.prefs.AppPrefs
import blbl.cat3399.core.prefs.PerformanceProfile
import blbl.cat3399.core.prefs.PlayerCustomShortcutAction
import blbl.cat3399.core.prefs.PlaybackTool
import blbl.cat3399.core.prefs.PlayerCustomShortcutTrigger
import blbl.cat3399.core.prefs.PlayerCustomShortcutsStore
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.BaseActivity
import blbl.cat3399.core.ui.DoubleBackToExitHandler
import blbl.cat3399.core.ui.FocusReturn
import blbl.cat3399.core.ui.Immersive
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.popup.PopupHost
import blbl.cat3399.databinding.ActivityPlayerBinding
import blbl.cat3399.databinding.ViewLiveSuperChatOverlayBinding
import blbl.cat3399.feature.player.AudioBalanceLevel
import blbl.cat3399.feature.player.PlayerBufferingOverlayController
import blbl.cat3399.feature.player.PlayerCustomShortcutBindings
import blbl.cat3399.feature.player.PlayerCustomShortcutDispatchResult
import blbl.cat3399.feature.player.PlayerCustomShortcutInputPolicy
import blbl.cat3399.feature.player.PlayerCustomShortcutPressController
import blbl.cat3399.feature.player.PlayerDefaultShortPressDispatcher
import blbl.cat3399.feature.player.PlayerDebugMetrics
import blbl.cat3399.feature.player.PlayerOsdSizing
import blbl.cat3399.feature.player.PlayerSettingsAdapter
import blbl.cat3399.feature.player.PlayerTouchController
import blbl.cat3399.feature.player.PlayerTouchGestureHost
import blbl.cat3399.feature.player.PlayerUpQuickCardController
import blbl.cat3399.feature.player.PlayerUiMode
import blbl.cat3399.feature.player.SleepOption
import blbl.cat3399.feature.player.opacityText
import blbl.cat3399.feature.player.areaText
import blbl.cat3399.feature.player.danmaku.DanmakuSessionSettings
import blbl.cat3399.feature.player.danmaku.DanmakuFontWeight
import blbl.cat3399.feature.player.danmaku.DanmakuLaneDensity
import blbl.cat3399.feature.player.engine.BlblPlayerEngine
import blbl.cat3399.feature.player.engine.ExoPlayerEngine
import blbl.cat3399.feature.player.engine.IjkPlayerPlugin
import blbl.cat3399.feature.player.engine.IjkPlayerPluginUi
import blbl.cat3399.feature.player.engine.IjkPlayerEngine
import blbl.cat3399.feature.player.engine.LiveHlsDebugInfo
import blbl.cat3399.feature.player.engine.PlayerEngineKind
import blbl.cat3399.feature.player.engine.PlaybackSource
import blbl.cat3399.feature.player.requirePlayerTouchOverlayBinding
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToInt

private object LivePlayerSettingKeys {
    const val SAVED = "saved"
    const val FOLLOWING = "following"
    const val AUDIO_ONLY = "audio_only"
    const val SLEEP_TIMER = "sleep_timer"
    const val QUALITY = "quality"
    const val LINE = "line"
    const val RECONNECT = "reconnect"
    const val HIGH_BITRATE = "high_bitrate"
    const val VIDEO_RESIZE_MODE = "video_resize_mode"
    const val PERSISTENT_ONLINE_COUNT = "persistent_online_count"
    const val AUDIO_BALANCE = "audio_balance"
    const val PLAYER_ENGINE = "player_engine"
    const val DEBUG_INFO = "debug_info"
}

class LivePlayerActivity : BaseActivity() {
    override fun shouldRecreateOnUiScaleChange(): Boolean = true

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var upQuickCard: PlayerUpQuickCardController
    private lateinit var superChatOverlay: LiveSuperChatOverlayController

    private var player: BlblPlayerEngine? = null
    private var ijkRenderView: View? = null
    private var ijkTextureSurface: Surface? = null
    private val settingsPanelReturnFocus = FocusReturn()
    private val osdFocusReturn = FocusReturn()
    private var autoHideJob: Job? = null
    private var seekHintJob: Job? = null
    private var superChatLoadJob: Job? = null
    private var touchController: PlayerTouchController? = null
    private val shortcutPrevDanmakuOpacityByKey = HashMap<Int, Float>()
    private val shortcutPrevDanmakuTextSizeByKey = HashMap<Int, Float>()
    private val shortcutPrevDanmakuSpeedLevelByKey = HashMap<Int, Int>()
    private val shortcutPrevDanmakuAreaByKey = HashMap<Int, Float>()
    private val shortcutPressController by lazy {
        PlayerCustomShortcutPressController<PlayerCustomShortcutAction, KeyEvent>(
            scope = lifecycleScope,
            longPressTimeoutMillis = ViewConfiguration.getLongPressTimeout().toLong(),
            isEligibleKey = { keyCode ->
                keyCode > 0 &&
                    keyCode != KeyEvent.KEYCODE_UNKNOWN &&
                    !PlayerCustomShortcutsStore.isForbiddenKeyCode(keyCode)
            },
            bindingsForKey = { keyCode ->
                val bindings = BiliClient.prefs.shortcutsForKey(keyCode)
                PlayerCustomShortcutBindings(
                    shortAction =
                        bindings.firstOrNull { it.trigger == PlayerCustomShortcutTrigger.SHORT_PRESS }
                            ?.action
                            ?.takeIf(::isLiveCustomShortcutActionSupported),
                    longAction =
                        bindings.firstOrNull { it.trigger == PlayerCustomShortcutTrigger.LONG_PRESS }
                            ?.action
                            ?.takeIf(::isLiveCustomShortcutActionSupported),
                )
            },
            canDispatch = ::canDispatchLiveCustomShortcut,
            copyEventToken = { source -> KeyEvent(source) },
            executeAction = { keyCode, trigger, action ->
                applyLiveCustomShortcut(
                    keyCode = shortcutMemoryKey(keyCode, trigger),
                    action = action,
                )
            },
        )
    }
    private var debugJob: Job? = null
    private val playbackRequests = LivePlaybackRequests()
    private val playback = LivePlaybackControls()
    private val wantsPlayback get() = playback.wantsPlayback
    private var sleepTimerJob: Job? = null
    private val audioOnly get() = playback.audioOnly
    private var audioOnlyHint: TextView? = null
    private var foreground = false
    private var sourceReady = false
    private var applyingSource = false
    private val following: LiveFollowingPicker = LiveFollowingPicker(this, { currentRoomId }) { room ->
        switchRoom(SavedLiveRoom.from(room), room.uid, room.faceUrl)
    }
    private lateinit var roomStore: LiveRoomStore
    private var savedRooms = SavedLiveRooms.EMPTY
    private var liveEntryReportedRoomId: Long = 0L
    private var liveHeartbeatJob: Job? = null
    private var liveOnlineRefreshJob: Job? = null
    private var currentLiveOnlineCount: Long = 0L
    private var currentLiveVideoWidth: Int = 0
    private var currentLiveVideoHeight: Int = 0
    private var finishOnBackKeyUp: Boolean = false
    private var controlsVisible: Boolean = false
    private var lastInteractionAtMs: Long = 0L
    private val retryBudget = LiveRetryBudget()
    private var bufferingTimeoutJob: Job? = null
    private var canRetryNow = false
    private lateinit var connectionHint: TextView
    private var behindLiveWindowWindowStartAtMs: Long = 0L
    private var behindLiveWindowRecoverCount: Int = 0
    private var behindLiveWindowLastRecoverAtMs: Long = 0L
    private var exitRequested: Boolean = false
    private val bufferingOverlayController: PlayerBufferingOverlayController by lazy {
        PlayerBufferingOverlayController(
            context = this,
            bindingProvider = { if (::binding.isInitialized) binding else null },
            scope = lifecycleScope,
            playbackStateProvider = { player?.playbackState },
        )
    }

    private val doubleBackToExit by lazy {
        DoubleBackToExitHandler(context = this, windowMs = BACK_DOUBLE_PRESS_WINDOW_MS) {
            if (controlsVisible) setControlsVisible(false)
        }
    }

    private var roomId: Long = 0L
    private var realRoomId: Long = 0L
    private val currentRoomId get() = realRoomId.takeIf { it > 0 } ?: roomId
    private var roomUid: Long = 0L
    private var roomTitle: String = ""
    private var roomUname: String = ""
    private var roomFace: String? = null

    private var session: LiveSession = LiveSession()
    private val debug = PlayerDebugMetrics()
    @Volatile private var liveHlsDebugInfo: LiveHlsDebugInfo? = null

    private var catalog: LiveLineCatalog? = null
    private val lastPlay get() = catalog?.play
    private var appliedStream: LiveSession? = null
    private var roomInfoAtMs: Long? = null
    private var lastLiveStatus: Int = 0
    private var transientPlaybackResumeRequested: Boolean? = null

    private var messageClient: LiveMessageClient? = null
    private var messageJob: Job? = null
    private var messageGeneration = 0L
    private var liveDanmakuBaseUptimeMs: Long = 0L
    private var liveDanmakuLastAppendMs: Int = Int.MIN_VALUE
    private var temporarySuperChatPreviewStarted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PlayerOsdSizing.applyTheme(this)
        val prefs = BiliClient.prefs
        val playerInflater = PlayerOsdSizing.cloneInflater(this, layoutInflater)
        val root =
            playerInflater.inflate(
                if (prefs.playerRenderViewType == AppPrefs.PLAYER_RENDER_VIEW_TEXTURE_VIEW) blbl.cat3399.R.layout.activity_player_texture else blbl.cat3399.R.layout.activity_player,
                null,
            )
        binding = ActivityPlayerBinding.bind(root)
        connectionHint = playerInflater.inflate(R.layout.view_live_recovery, binding.root, false) as TextView
        binding.root.addView(connectionHint, binding.root.indexOfChild(binding.bufferingOverlay))
        connectionHint.setOnClickListener {
            if (canRetryNow && !isTouchLocked() && binding.settingsPanel.visibility != View.VISIBLE) reconnect()
        }
        upQuickCard =
            PlayerUpQuickCardController(
                activity = this,
                binding = binding,
                isCardVisible = { controlsVisible },
                keepControlsVisible = { setControlsVisible(true) },
                beforeOpenUpDetail = { prepareTransientPlaybackExit() },
            )
        setContentView(binding.root)
        Immersive.apply(this, prefs.fullscreenEnabled)
        PlayerUiMode.applyLive(this, binding)
        resetBufferingOverlayState()

        val state = savedInstanceState?.getBundle(EXTRA_CONTROLS) ?: intent.getBundleExtra(EXTRA_CONTROLS)
        roomId = state?.getLong(EXTRA_ROOM_ID) ?: intent.getLongExtra(EXTRA_ROOM_ID, 0L)
        roomTitle = state?.getString(EXTRA_TITLE) ?: intent.getStringExtra(EXTRA_TITLE).orEmpty()
        roomUname = state?.getString(EXTRA_UNAME) ?: intent.getStringExtra(EXTRA_UNAME).orEmpty()
        if (roomId <= 0L) {
            AppToast.show(this, "缺少 room_id")
            finish()
            return
        }

        if (state != null) {
            playback.restore(
                play = state.getBoolean(STATE_PLAY, true),
                minutes = state.getInt(STATE_TIMER_MINUTES),
                deadlineMs = state.getLong(STATE_TIMER_DEADLINE),
            )
        }
        updateRoomTitle()
        val sessionOverrideJson =
            (state?.getString(EXTRA_ENGINE_SWITCH_SESSION_JSON) ?: intent.getStringExtra(EXTRA_ENGINE_SWITCH_SESSION_JSON))
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        session =
            LiveSession(
                engineKind = PlayerEngineKind.fromPrefValue(prefs.playerEngineKind),
                highBitrateEnabled = prefs.liveHighBitrateEnabled,
                danmaku = DanmakuSessionSettings(
                    enabled = prefs.danmakuEnabled,
                    opacity = prefs.danmakuOpacity,
                    textSizeSp = prefs.danmakuTextSizeSp,
                    fontWeight = DanmakuFontWeight.fromPrefValue(prefs.danmakuFontWeight),
                    strokeWidthPx = prefs.danmakuStrokeWidthPx,
                    speedLevel = prefs.danmakuSpeed,
                    area = prefs.danmakuArea,
                    laneDensity = DanmakuLaneDensity.fromPrefValue(prefs.danmakuLaneDensity),
                ),
                debugEnabled = prefs.playerDebugEnabled,
            )
        if (sessionOverrideJson != null) {
            session = session.restoreFromEngineSwitchJsonString(sessionOverrideJson)
        }
        superChatOverlay =
            LiveSuperChatOverlayController(
                binding = ViewLiveSuperChatOverlayBinding.bind(binding.liveSuperChatStub.inflate()),
                scope = lifecycleScope,
            ).also {
                it.setEnabled(session.danmaku.enabled)
            }

        // Live: no seek bar.
        binding.seekProgress.visibility = View.GONE
        binding.tvTime.visibility = View.GONE
        binding.btnSubtitle.visibility = View.GONE
        binding.tvSeekHint.visibility = View.GONE
        binding.btnPrev.visibility = View.GONE
        binding.btnNext.visibility = View.GONE
        binding.tvOnline.visibility = View.VISIBLE
        binding.tvOnline.text = getString(blbl.cat3399.R.string.player_online_count, "-")
        binding.llViewMeta.visibility = View.GONE
        binding.tvPubdate.visibility = View.GONE
        binding.tvPortraitTag.visibility = View.GONE
        binding.llTitleMeta.visibility = View.VISIBLE
        binding.btnUp.visibility = View.GONE
        binding.btnLike.visibility = View.GONE
        binding.btnCoin.visibility = View.GONE
        binding.btnFav.visibility = View.VISIBLE
        binding.btnFav.setOnClickListener { showSavedRooms() }
        binding.btnListPanel.visibility = View.VISIBLE
        binding.btnListPanel.contentDescription = "关注换台"
        binding.btnListPanel.setOnClickListener { following.open() }
        binding.btnClosePlayer.visibility = View.GONE
        binding.btnComments.visibility = View.GONE

        setupUpQuickCard()
        binding.btnBack.setOnClickListener { finish() }

        val desiredEngineKind = session.engineKind
        val engineKind =
            if (desiredEngineKind == PlayerEngineKind.IjkPlayer && !IjkPlayerPlugin.isInstalled(this)) {
                AppToast.showLong(this, "内置 IjkPlayer 不可用，已临时使用 ExoPlayer")
                PlayerEngineKind.ExoPlayer
            } else {
                desiredEngineKind
            }
        if (session.engineKind != engineKind) {
            session = session.copy(engineKind = engineKind)
        }
        val engine: BlblPlayerEngine =
            when (engineKind) {
                PlayerEngineKind.IjkPlayer -> {
                    IjkPlayerEngine(
                        context = this,
                        audioBalanceLevel = AudioBalanceLevel.fromPrefValue(prefs.playerAudioBalanceLevel),
                    )
                }
                PlayerEngineKind.ExoPlayer ->
                    ExoPlayerEngine(
                        context = this,
                        onTransferHost = { _, host ->
                            debug.videoTransferHost = host
                        },
                        onBytesTransferred = { _, bytes ->
                            recordBufferingTransferBytes(bytes)
                        },
                        onLiveHlsDebugInfo = { info ->
                            liveHlsDebugInfo = info
                        },
                        audioBalanceLevel = AudioBalanceLevel.fromPrefValue(prefs.playerAudioBalanceLevel),
                        lowLatencyLive = true,
                    )
            }
        player = engine
        applyRenderForEngine(engine, prefs)
        if (engine is ExoPlayerEngine) {
            engine.exoPlayer.addListener(
                object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        if (events.contains(Player.EVENT_TRACKS_CHANGED) || events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                            checkAudioSelection(player)
                        }
                    }
                },
            )
        }
        (engine as? ExoPlayerEngine)?.exoPlayer?.addAnalyticsListener(
            object : AnalyticsListener {
                override fun onVideoDecoderInitialized(
                    eventTime: EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    debug.videoDecoderName = decoderName
                }

                override fun onVideoInputFormatChanged(eventTime: EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
                    debug.videoInputWidth = format.width.takeIf { it > 0 }
                    debug.videoInputHeight = format.height.takeIf { it > 0 }
                    debug.videoInputFps = format.frameRate.takeIf { it > 0f }
                }

                override fun onDroppedVideoFrames(eventTime: EventTime, droppedFrames: Int, elapsedMs: Long) {
                    debug.droppedFramesTotal += droppedFrames.toLong().coerceAtLeast(0L)
                }

                override fun onVideoFrameProcessingOffset(eventTime: EventTime, totalProcessingOffsetUs: Long, frameCount: Int) {
                    val now = eventTime.realtimeMs
                    val last = debug.renderFpsLastAtMs
                    debug.renderFpsLastAtMs = now
                    if (last == null) return
                    val deltaMs = now - last
                    if (deltaMs <= 0L || deltaMs > 60_000L) return
                    val frames = frameCount.coerceAtLeast(0)
                    if (frames == 0) return
                    debug.renderFps = (frames * 1000f) / deltaMs.toFloat()
                }
            },
        )
        liveDanmakuBaseUptimeMs = SystemClock.elapsedRealtime()
        liveDanmakuLastAppendMs = Int.MIN_VALUE
        binding.danmakuView.setPositionProvider { liveDanmakuPositionMs() }
        binding.danmakuView.setIsPlayingProvider { player?.isPlaying == true }
        binding.danmakuView.setPlaybackSpeedProvider { player?.playbackSpeed ?: 1.0f }
        binding.danmakuView.setConfigProvider { session.danmaku.toConfig() }

        engine.addListener(
            object : BlblPlayerEngine.Listener {
                override fun onPlayerError(error: Throwable) {
                    if (shouldSuppressPlayerError(error)) {
                        resetBufferingOverlayState()
                        return
                    }
                    if (applyingSource) playbackRequests.cancel()
                    AppLog.e("LivePlayer", "onPlayerError", error)
                    val playbackException = error as? PlaybackException
                    if (playbackException != null && tryRecoverBehindLiveWindow(playbackException)) {
                        return
                    }
                    val network = playbackException?.let(::shouldAutoFailoverOnError) == true
                    // The Ijk plugin reports a generic native error without a typed HTTP status.
                    val nativeStreamError = engine is IjkPlayerEngine && error !is IjkPlayerEngine.IjkPluginNotInstalledException
                    if ((network || nativeStreamError) && scheduleReconnect(rotateLine = true)) return
                    sourceReady = false
                    disconnectMessages()
                    resetBufferingOverlayState()
                    if (audioOnly && playbackException != null && !network &&
                        setAudioOnly(false)
                    ) {
                        // Retry once with video enabled. The normal error path handles a second failure.
                        AppToast.show(this@LivePlayerActivity, "纯音频播放失败，正在恢复视频")
                        requestPlayback()
                        return
                    }
                    val reason = when {
                        network || nativeStreamError -> "直播连接中断"
                        playbackException != null -> "播放失败 · ${playbackException.errorCodeName}"
                        else -> "播放失败"
                    }
                    showConnectionFailure(reason)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    retryBudget.onPlayingChanged(isPlaying, SystemClock.elapsedRealtime())
                    updatePlayPauseIcon(isPlaying)
                    binding.danmakuView.invalidate()
                    if (isPlaying) startLiveWatchHeartbeatLoop() else stopLiveWatchHeartbeatLoop()
                    if (foreground) noteUserInteraction()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_BUFFERING && debug.lastPlaybackState != Player.STATE_BUFFERING && engine.playWhenReady) {
                        debug.rebufferCount++
                    }
                    when (playbackState) {
                        Player.STATE_BUFFERING -> if (foreground && wantsPlayback && !canRetryNow) {
                            showBufferingOverlay(
                                resetSpeedSample = debug.lastPlaybackState != Player.STATE_BUFFERING,
                            )
                        }
                        Player.STATE_READY,
                        Player.STATE_IDLE,
                        Player.STATE_ENDED -> resetBufferingOverlayState()
                    }
                    debug.lastPlaybackState = playbackState
                    watchBuffering(playbackState)
                    updateAudioOnlyHint()
                    if (playbackState == Player.STATE_ENDED && foreground && wantsPlayback && sourceReady &&
                        !playbackRequests.loading && !isPlayerTeardownInProgress()
                    ) {
                        disconnectMessages()
                        showConnectionFailure("直播流已结束")
                    }
                }

                override fun onVideoSizeChanged(width: Int, height: Int) {
                    if (width <= 0 || height <= 0) return
                    currentLiveVideoWidth = width
                    currentLiveVideoHeight = height
                    debug.videoInputWidth = width
                    debug.videoInputHeight = height
                    applyLiveVideoDisplayLayout()
                }
            },
        )

        binding.btnPlayPause.setOnClickListener {
            togglePlayback()
            setControlsVisible(true)
        }
        binding.btnAdvanced.setOnClickListener {
            val willShow = binding.settingsPanel.visibility != View.VISIBLE
            setControlsVisible(true)
            if (willShow) {
                settingsPanelReturnFocus.capture(currentFocus)
                binding.settingsPanel.visibility = View.VISIBLE
                onTouchOverlayStateChanged()
                focusSettingsPanel()
            } else {
                // Restore focus before hiding the panel to avoid a visible focus "double jump".
                settingsPanelReturnFocus.restoreAndClear(fallback = binding.btnAdvanced, postOnFail = false)
                binding.settingsPanel.visibility = View.GONE
                onTouchOverlayStateChanged()
            }
        }
        binding.btnDanmaku.setOnClickListener {
            toggleLiveDanmaku()
            setControlsVisible(true)
        }

        binding.playerView.setOnClickListener {
            if (binding.settingsPanel.visibility == View.VISIBLE) {
                setControlsVisible(true)
                settingsPanelReturnFocus.restoreAndClear(fallback = binding.btnAdvanced, postOnFail = false)
                binding.settingsPanel.visibility = View.GONE
                onTouchOverlayStateChanged()
                return@setOnClickListener
            }
            toggleControls()
        }
        initTouchGestures()

        binding.root.isFocusableInTouchMode = true
        binding.root.requestFocus()

        setupSettingsPanel()
        if (engine is ExoPlayerEngine && state?.getBoolean(STATE_AUDIO_ONLY) == true) setAudioOnly(true)
        // Live default: keep OSD hidden. User brings it up via D-pad / OK / Menu keys.
        binding.settingsPanel.visibility = View.GONE
        setControlsVisible(false)
        updatePlayPauseIcon(false)
        updateDanmakuButton()
    }

    private fun controlState(engineKind: PlayerEngineKind = session.engineKind): Bundle {
        val now = SystemClock.elapsedRealtime()
        return Bundle().apply {
            putLong(EXTRA_ROOM_ID, currentRoomId)
            putString(EXTRA_TITLE, roomTitle)
            putString(EXTRA_UNAME, roomUname)
            putString(EXTRA_ENGINE_SWITCH_SESSION_JSON, session.copy(engineKind = engineKind).toEngineSwitchJsonString())
            putBoolean(STATE_PLAY, wantsPlayback)
            putBoolean(STATE_AUDIO_ONLY, audioOnly && engineKind == PlayerEngineKind.ExoPlayer)
            putInt(STATE_TIMER_MINUTES, playback.timer.option.minutes)
            putLong(STATE_TIMER_DEADLINE, now + playback.timer.remainingMs(now))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (roomId > 0) outState.putBundle(EXTRA_CONTROLS, controlState())
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        if (isPlayerTeardownInProgress() || player == null) return
        foreground = true
        if (!::roomStore.isInitialized || !roomStore.active()) {
            if (::roomStore.isInitialized) PopupHost.peek(this)?.dismissModal()
            roomStore = LiveRoomStore.from(this)
        }
        savedRooms = roomStore.read()
        updateRoomTitle()
        updateDebugOverlay()
        scheduleSleepTimer()
        binding.playerView.keepScreenOn = wantsPlayback
        if (wantsPlayback) requestPlayback()
    }

    private fun togglePlayback(): Boolean = controlPlayback(LivePlaybackCommand.TOGGLE)

    private fun controlPlayback(command: LivePlaybackCommand): Boolean {
        val engine = player ?: return false
        if (!foreground || isPlayerTeardownInProgress()) return false
        if (canRetryNow && command != LivePlaybackCommand.PAUSE) {
            reconnect()
            return wantsPlayback
        }
        val action = playback.handle(
            command = command,
            loading = playbackRequests.loading,
            canResume = sourceReady && engine.playbackState != Player.STATE_IDLE && engine.playbackState != Player.STATE_ENDED,
            playWhenReady = engine.playWhenReady,
        )
        binding.playerView.keepScreenOn = wantsPlayback
        when (action) {
            LivePlaybackAction.NONE -> Unit
            LivePlaybackAction.PAUSE -> pausePlayback(discardSource = playbackRequests.loading)
            LivePlaybackAction.RELOAD -> requestPlayback()
            LivePlaybackAction.RESUME -> {
                engine.play()
                if (engine.playbackState == Player.STATE_BUFFERING) showBufferingOverlay()
                watchBuffering(engine.playbackState)
                syncLiveMessages()
            }
        }
        updateAudioOnlyHint()
        return wantsPlayback
    }

    private fun pausePlayback(discardSource: Boolean = false) {
        playbackRequests.cancel()
        retryBudget.reset()
        bufferingTimeoutJob?.cancel()
        showConnectionStatus(null)
        transientPlaybackResumeRequested = null
        player?.pause()
        if (discardSource) {
            sourceReady = false
            player?.stop()
        }
        binding.playerView.keepScreenOn = false
        resetBufferingOverlayState()
        disconnectMessages()
        updatePlayPauseIcon(false)
        updateAudioOnlyHint()
    }

    private fun localRoom() = SavedLiveRoom(currentRoomId, roomUname, roomTitle)

    private fun updateRoomTitle() {
        binding.tvTitle.text = listOf(roomTitle, roomUname).filter { it.isNotBlank() }
            .joinToString(" · ").ifBlank { "直播间 $currentRoomId" }
        val saved = currentRoomId in savedRooms.ids
        binding.btnFav.contentDescription = if (saved) "已在本机收藏，打开收藏换台" else "本机收藏与换台"
        binding.btnFav.imageTintList = ContextCompat.getColorStateList(
            this, if (saved) R.color.blbl_blue else R.color.player_button_tint,
        )
    }

    private fun showSavedRooms() {
        if (!foreground || isPlayerTeardownInProgress() || isTouchLocked()) return
        following.cancelPending()
        LiveSavedPicker(
            activity = this,
            store = roomStore,
            alive = { foreground && !isPlayerTeardownInProgress() },
            changed = {
                savedRooms = roomStore.read()
                updateRoomTitle()
                refreshSettings()
            },
            current = ::localRoom,
            canonicalId = { if (it == roomId) currentRoomId else it },
            restoreAfterSwitch = { binding.root.requestFocus() },
            select = { switchRoom(it) },
        ).open()
    }

    private fun switchRoom(room: SavedLiveRoom, uid: Long = 0L, face: String? = null) {
        if (!foreground || isPlayerTeardownInProgress() || room.id <= 0L || room.id == currentRoomId) return
        following.cancelPending()
        resetPlaybackRecoveryState()
        disconnectMessages()
        sourceReady = false
        player?.stop()
        roomId = room.id
        realRoomId = 0
        roomTitle = room.title
        roomUname = room.name
        roomUid = uid
        roomFace = face
        intent.putExtra(EXTRA_ROOM_ID, roomId).putExtra(EXTRA_TITLE, roomTitle).putExtra(EXTRA_UNAME, roomUname)
        catalog = null
        appliedStream = null
        roomInfoAtMs = null
        lastLiveStatus = 0
        session = session.copy(lineOrder = 1, originFailCount = 0)
        upQuickCard.setOwner(roomUid, roomUname, roomFace)
        updateRoomTitle()
        binding.settingsPanel.visibility = View.GONE
        setControlsVisible(false)
        binding.root.requestFocus()
        refreshSettings()
        val channel = roomUname.ifBlank { roomTitle }.ifBlank { "房间 $roomId" }
        showSeekHint(if (wantsPlayback) "换台 · $channel" else "已暂停 · $channel")
        if (wantsPlayback) requestPlayback()
    }

    private fun prepareTransientPlaybackExit() {
        val engine = player ?: return
        val shouldResume = engine.isPlaying || engine.playWhenReady
        transientPlaybackResumeRequested = shouldResume
        engine.pause()
    }

    private fun consumeTransientPlaybackResumeIfNeeded() {
        val shouldResume = transientPlaybackResumeRequested ?: return
        transientPlaybackResumeRequested = null
        if (exitRequested || isFinishing || isDestroyed || isChangingConfigurations) return
        val engine = player ?: return
        if (shouldResume && sourceReady && wantsPlayback) {
            engine.playWhenReady = true
        }
    }

    override fun onResume() {
        super.onResume()
        PlayerOsdSizing.applyTheme(this)
        PlayerUiMode.applyLive(this, binding)
        initTouchGestures()
        consumeTransientPlaybackResumeIfNeeded()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) clearLiveCustomShortcutPending()
        if (hasFocus) Immersive.apply(this, BiliClient.prefs.fullscreenEnabled)
    }

    private fun setupUpQuickCard() {
        binding.btnUpQuickProfile.nextFocusDownId = R.id.btn_play_pause
        binding.btnUpQuickFollow.nextFocusDownId = R.id.btn_play_pause
        listOf(
            binding.btnPlayPause,
            binding.btnDanmaku,
            binding.btnFav,
            binding.btnListPanel,
            binding.btnAdvanced,
        ).forEach { it.nextFocusUpId = R.id.btn_up_quick_profile }
        upQuickCard.setupActions()
        upQuickCard.setOwner(mid = roomUid, name = roomUname, avatar = roomFace)
        upQuickCard.refreshFollowStateIfNeeded(force = false)
    }

    private fun updateLiveUpQuickCardOwner(info: BiliApi.LiveRoomInfo) {
        roomUid = info.uid.takeIf { it > 0L } ?: roomUid
        roomUname =
            info.uname
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: roomUname
        roomFace =
            info.faceUrl
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: roomFace
        upQuickCard.setOwner(mid = roomUid, name = roomUname, avatar = roomFace)
        upQuickCard.refreshFollowStateIfNeeded(force = false)
    }

    override fun onStop() {
        foreground = false
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        stopLiveWatchHeartbeatLoop()
        resetPlaybackRecoveryState()
        following.stop()
        pausePlayback(discardSource = true)
        debugJob?.cancel()
        binding.danmakuView.setDebugEnabled(false)
        autoHideJob?.cancel()
        touchController?.onStop()
        clearLiveCustomShortcutPending()
        super.onStop()
    }

    override fun onDestroy() {
        val t0 = SystemClock.elapsedRealtime()
        AppLog.i("LivePlayer", "activity:onDestroy:start")
        transientPlaybackResumeRequested = null
        disconnectMessages()
        if (::superChatOverlay.isInitialized) superChatOverlay.release()
        releaseTouchGestures()
        seekHintJob?.cancel()
        stopLiveWatchHeartbeatLoop()
        debugJob?.cancel()
        playbackRequests.cancel()
        bufferingTimeoutJob?.cancel()
        autoHideJob?.cancel()
        upQuickCard.release()
        resetBufferingOverlayState()
        binding.playerView.player = null
        player?.setVideoSurface(null)
        ijkTextureSurface?.release()
        ijkTextureSurface = null
        val releaseStart = SystemClock.elapsedRealtime()
        player?.release()
        val releaseCostMs = SystemClock.elapsedRealtime() - releaseStart
        AppLog.i("LivePlayer", "player:release:done cost=${releaseCostMs}ms")
        player = null
        val totalCostMs = SystemClock.elapsedRealtime() - t0
        AppLog.i("LivePlayer", "activity:onDestroy:beforeSuper cost=${totalCostMs}ms")
        super.onDestroy()
    }

    override fun finish() {
        exitRequested = true
        transientPlaybackResumeRequested = null
        playbackRequests.cancel()
        bufferingTimeoutJob?.cancel()
        runCatching { player?.pause() }
        if (::binding.isInitialized) {
            binding.playerView.player = null
        }
        super.finish()
        applyCloseTransitionNoAnim()
    }

    private fun applyRenderForEngine(engine: BlblPlayerEngine, prefs: AppPrefs) {
        // Reset any previous IJK render state.
        binding.ijkAspect.visibility = View.GONE
        binding.ijkContainer.removeAllViews()
        ijkRenderView = null
        ijkTextureSurface?.release()
        ijkTextureSurface = null
        engine.setVideoSurface(null)

        val resizeMode = blbl.cat3399.feature.player.PlayerVideoResizeMode.fromPrefValue(prefs.playerVideoResizeMode)
        val exo = (engine as? ExoPlayerEngine)?.exoPlayer
        if (engine.kind == PlayerEngineKind.ExoPlayer) {
            binding.playerView.resizeMode = resizeMode.aspectResizeMode
            binding.playerView.player = exo
            return
        }

        // IJK mode: render via our own Surface/Texture.
        binding.playerView.player = null
        binding.ijkAspect.visibility = View.VISIBLE
        binding.ijkAspect.setResizeMode(resizeMode.aspectResizeMode)
        binding.ijkAspect.setAspectRatio(0f)

        val renderView: View =
            if (prefs.playerRenderViewType == AppPrefs.PLAYER_RENDER_VIEW_TEXTURE_VIEW) {
                TextureView(this).apply {
                    isFocusable = false
                    isFocusableInTouchMode = false
                    isClickable = false
                    isLongClickable = false
                }
            } else {
                SurfaceView(this).apply {
                    isFocusable = false
                    isFocusableInTouchMode = false
                    isClickable = false
                    isLongClickable = false
                }
            }

        binding.ijkContainer.addView(
            renderView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        ijkRenderView = renderView

        when (renderView) {
            is SurfaceView -> {
                val callback =
                    object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            engine.setVideoSurface(holder.surface)
                        }

                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                            engine.setVideoSurface(holder.surface)
                        }

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            engine.setVideoSurface(null)
                        }
                    }
                renderView.holder.addCallback(callback)
            }

            is TextureView -> {
                fun setSurface(surfaceTexture: SurfaceTexture?) {
                    ijkTextureSurface?.release()
                    ijkTextureSurface = null
                    if (surfaceTexture == null) {
                        engine.setVideoSurface(null)
                        return
                    }
                    val surface = Surface(surfaceTexture)
                    ijkTextureSurface = surface
                    engine.setVideoSurface(surface)
                }

                renderView.surfaceTextureListener =
                    object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                            setSurface(surface)
                        }

                        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}

                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                            setSurface(null)
                            return true
                        }

                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
                    }
                if (renderView.isAvailable) {
                    setSurface(renderView.surfaceTexture)
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (shortcutPressController.consumeHandledKey(
                keyCode,
                isUp = event.action == KeyEvent.ACTION_UP,
                isRepeat = event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0,
                canceled = event.isCanceled,
            )
        ) return true

        // LivePlayerActivity uses global exit shortcuts (BACK/ESC/B).
        // When a modal popup is showing, bypass these shortcuts and let the popup consume keys first.
        val popupHost = PopupHost.peek(this)
        if (popupHost != null) {
            if (popupHost.consumeBackLikeKeyEventIfNeeded(event)) {
                finishOnBackKeyUp = false
                return true
            }
            if (popupHost.hasModalView()) {
                return super.dispatchKeyEvent(event)
            }
        }

        if (event.action == KeyEvent.ACTION_DOWN && isInteractionKey(keyCode)) noteUserInteraction()

        when (val shortcutResult = dispatchLiveCustomShortcutIfNeeded(event)) {
            PlayerCustomShortcutDispatchResult.NotHandled -> Unit
            PlayerCustomShortcutDispatchResult.Consumed -> return true
            is PlayerCustomShortcutDispatchResult.RunDefaultShortPress -> {
                return dispatchDefaultLiveShortPress(
                    downEvent = shortcutResult.downEvent,
                    upEvent = shortcutResult.upEvent,
                )
            }
        }

        return dispatchLiveKeyEventWithoutCustomShortcut(event)
    }

    private fun dispatchDefaultLiveShortPress(downEvent: KeyEvent, upEvent: KeyEvent): Boolean {
        return PlayerDefaultShortPressDispatcher.dispatchAndConsume(
            context = this,
            downEvent = downEvent,
            upEvent = upEvent,
            dispatchDefaultEvent = ::dispatchLiveKeyEventWithoutCustomShortcut,
        )
    }

    private fun dispatchLiveKeyEventWithoutCustomShortcut(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) {
            if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN) return true
            if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY ||
                keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE
            ) return true
            if (isExitKey(keyCode)) {
                if (finishOnBackKeyUp) {
                    finishOnBackKeyUp = false
                    finish()
                }
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)

        when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (event.repeatCount == 0 && foreground && !isTouchLocked()) {
                    val step = if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP) 1 else -1
                    if (BiliClient.cookies.hasSessData()) following.open(step = step)
                    else roomStore.read().adjacent(currentRoomId, step)?.let { switchRoom(it) } ?: showSavedRooms()
                }
                return true
            }
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SETTINGS,
            KeyEvent.KEYCODE_INFO,
            KeyEvent.KEYCODE_GUIDE,
            -> {
                if (binding.settingsPanel.visibility == View.VISIBLE) return true
                setControlsVisible(true)
                focusLastOsdControlOrFirst()
                return true
            }

            KeyEvent.KEYCODE_BACK -> {
                // handled below (shared exit logic)
            }
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_BUTTON_B,
            -> {
                // handled below (shared exit logic)
            }

            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            -> {
                if (binding.settingsPanel.visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
                setControlsVisible(true)
                if (!hasControlsFocus()) {
                    focusLastOsdControlOrFirst()
                    return true
                }
            }

            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            -> {
                if (canRetryNow && !hasControlsFocus() && !isTouchLocked()) {
                    if (event.repeatCount == 0) reconnect()
                    return true
                }
                if (binding.settingsPanel.visibility != View.VISIBLE && !hasControlsFocus()) {
                    setControlsVisible(true)
                    focusLastOsdControlOrFirst()
                    return true
                }
                if (!controlsVisible && binding.settingsPanel.visibility != View.VISIBLE) {
                    setControlsVisible(true)
                    focusLastOsdControlOrFirst()
                    return true
                }
            }

            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            -> {
                if (event.repeatCount == 0) {
                    val command = when (keyCode) {
                        KeyEvent.KEYCODE_MEDIA_PLAY -> LivePlaybackCommand.PLAY
                        KeyEvent.KEYCODE_MEDIA_PAUSE -> LivePlaybackCommand.PAUSE
                        else -> LivePlaybackCommand.TOGGLE
                    }
                    controlPlayback(command)
                    setControlsVisible(true)
                }
                return true
            }

            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            -> {
                if (binding.settingsPanel.visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
                if (!controlsVisible) {
                    setControlsVisible(true)
                    // Align with UP/DOWN/CENTER behavior: show OSD and move focus to controls in one press.
                    focusLastOsdControlOrFirst()
                    return true
                }
                if (!hasControlsFocus()) {
                    focusLastOsdControlOrFirst()
                    return true
                }
            }
        }
        if (isExitKey(keyCode)) {
            finishOnBackKeyUp = false
            if (binding.settingsPanel.visibility == View.VISIBLE) {
                setControlsVisible(true)
                settingsPanelReturnFocus.restoreAndClear(fallback = binding.btnAdvanced, postOnFail = false)
                binding.settingsPanel.visibility = View.GONE
                onTouchOverlayStateChanged()
                return true
            }
            if (controlsVisible) {
                setControlsVisible(false)
                return true
            }
            finishOnBackKeyUp = doubleBackToExit.shouldExit(enabled = BiliClient.prefs.playerDoubleBackToExit)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun dispatchLiveCustomShortcutIfNeeded(
        event: KeyEvent,
    ): PlayerCustomShortcutDispatchResult<KeyEvent> {
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> shortcutPressController.onKeyDown(event.keyCode, event.repeatCount, event)
            KeyEvent.ACTION_UP -> shortcutPressController.onKeyUp(event.keyCode, event)
            else -> PlayerCustomShortcutDispatchResult.NotHandled
        }
    }

    private fun canDispatchLiveCustomShortcut(): Boolean =
        foreground && hasWindowFocus() && PopupHost.peek(this)?.hasModalView() != true &&
        touchController?.isGestureActive() != true && !isTouchLocked() &&
        PlayerCustomShortcutInputPolicy.canDispatchInLive(
            hasInteractiveOsd = controlsVisible,
            hasSettingsPanel = binding.settingsPanel.visibility == View.VISIBLE,
        )

    private fun clearLiveCustomShortcutPending() {
        shortcutPressController.clear()
    }

    private fun shortcutMemoryKey(keyCode: Int, trigger: PlayerCustomShortcutTrigger): Int =
        if (trigger == PlayerCustomShortcutTrigger.SHORT_PRESS) keyCode else keyCode xor Int.MIN_VALUE

    private fun isLiveCustomShortcutActionSupported(action: PlayerCustomShortcutAction): Boolean =
        when (action) {
            is PlayerCustomShortcutAction.Tool -> action.tool.liveOnly || action.tool == PlaybackTool.TIMER
            PlayerCustomShortcutAction.ShowOsd,
            PlayerCustomShortcutAction.OpenSettings,
            PlayerCustomShortcutAction.TogglePlayPause,
            PlayerCustomShortcutAction.ToggleDanmaku,
            is PlayerCustomShortcutAction.SetDanmakuOpacity,
            is PlayerCustomShortcutAction.SetDanmakuTextSize,
            is PlayerCustomShortcutAction.SetDanmakuSpeed,
            is PlayerCustomShortcutAction.SetDanmakuArea,
            PlayerCustomShortcutAction.ToggleDebugOverlay,
            -> true

            else -> false
        }

    private fun applyLiveCustomShortcut(keyCode: Int, action: PlayerCustomShortcutAction): Boolean {
        when (action) {
            is PlayerCustomShortcutAction.Tool -> {
                noteUserInteraction()
                when (action.tool) {
                    PlaybackTool.LIVE_ROOMS -> showSavedRooms()
                    PlaybackTool.LIVE_AUDIO -> toggleAudioOnly()
                    PlaybackTool.LIVE_RECONNECT -> reconnect()
                    PlaybackTool.TIMER -> showSleepTimerDialog()
                    else -> return false
                }
                return true
            }

            PlayerCustomShortcutAction.ShowOsd -> {
                noteUserInteraction()
                setControlsVisible(true)
                focusLastOsdControlOrFirst()
                return true
            }

            PlayerCustomShortcutAction.OpenSettings -> {
                noteUserInteraction()
                setControlsVisible(true)
                if (this.binding.settingsPanel.visibility != View.VISIBLE) {
                    settingsPanelReturnFocus.capture(currentFocus)
                    this.binding.settingsPanel.visibility = View.VISIBLE
                    onTouchOverlayStateChanged()
                }
                focusSettingsPanel()
                return true
            }

            PlayerCustomShortcutAction.TogglePlayPause -> {
                noteUserInteraction()
                val willPlay = togglePlayback()
                showSeekHint(if (willPlay) "播放" else "暂停")
                return true
            }

            PlayerCustomShortcutAction.ToggleDanmaku -> {
                noteUserInteraction()
                if (!toggleLiveDanmaku()) return true
                val state = if (session.danmaku.enabled) "开" else "关"
                showShortcutHint("弹幕：$state")
                return true
            }

            is PlayerCustomShortcutAction.SetDanmakuOpacity -> {
                noteUserInteraction()
                val target = action.opacity.takeIf { it.isFinite() }?.coerceIn(0.05f, 1.0f) ?: session.danmaku.opacity
                val current = session.danmaku.opacity
                val next =
                    if (sameFloat(current, target)) {
                        shortcutPrevDanmakuOpacityByKey[keyCode] ?: target
                    } else {
                        shortcutPrevDanmakuOpacityByKey[keyCode] = current
                        target
                    }
                session = session.copy(danmaku = session.danmaku.copy(opacity = next))
                this.binding.danmakuView.invalidate()
                showShortcutHint("弹幕不透明度：${opacityText(next)}")
                return true
            }

            is PlayerCustomShortcutAction.SetDanmakuTextSize -> {
                noteUserInteraction()
                val target = action.textSizeSp.takeIf { it.isFinite() }?.coerceIn(10f, 60f) ?: session.danmaku.textSizeSp
                val current = session.danmaku.textSizeSp
                val next =
                    if (sameFloat(current, target)) {
                        shortcutPrevDanmakuTextSizeByKey[keyCode] ?: target
                    } else {
                        shortcutPrevDanmakuTextSizeByKey[keyCode] = current
                        target
                    }
                session = session.copy(danmaku = session.danmaku.copy(textSizeSp = next))
                this.binding.danmakuView.invalidate()
                showShortcutHint("弹幕大小：${next.toInt()}")
                return true
            }

            is PlayerCustomShortcutAction.SetDanmakuSpeed -> {
                noteUserInteraction()
                val target = action.speedLevel.coerceIn(1, 10)
                val current = session.danmaku.speedLevel
                val next =
                    if (current == target) {
                        shortcutPrevDanmakuSpeedLevelByKey[keyCode] ?: target
                    } else {
                        shortcutPrevDanmakuSpeedLevelByKey[keyCode] = current
                        target
                    }
                session = session.copy(danmaku = session.danmaku.copy(speedLevel = next))
                this.binding.danmakuView.invalidate()
                showShortcutHint("弹幕速度：$next")
                return true
            }

            is PlayerCustomShortcutAction.SetDanmakuArea -> {
                noteUserInteraction()
                val target = action.area.takeIf { it.isFinite() }?.let(AppPrefs::normalizeLegacyDanmakuAreaCompat) ?: session.danmaku.area
                val current = session.danmaku.area
                val next =
                    if (sameFloat(current, target)) {
                        shortcutPrevDanmakuAreaByKey[keyCode] ?: target
                    } else {
                        shortcutPrevDanmakuAreaByKey[keyCode] = current
                        target
                    }
                session = session.copy(danmaku = session.danmaku.copy(area = next))
                this.binding.danmakuView.invalidate()
                showShortcutHint("弹幕区域：${areaText(next)}")
                return true
            }

            PlayerCustomShortcutAction.ToggleDebugOverlay -> {
                noteUserInteraction()
                session = session.copy(debugEnabled = !session.debugEnabled)
                updateDebugOverlay()
                refreshSettings()
                val state = if (session.debugEnabled) "开" else "关"
                showShortcutHint("调试信息：$state")
                return true
            }

            else -> return false
        }
    }

    private fun showShortcutHint(text: String) {
        if (!controlsVisible) setControlsVisible(true)
        showSeekHint(text, hold = false)
    }

    private fun showSeekHint(text: String, hold: Boolean = false) {
        binding.tvSeekHint.text = text
        binding.tvSeekHint.visibility = View.VISIBLE
        seekHintJob?.cancel()
        if (!hold) scheduleHideSeekHint()
    }

    private fun scheduleHideSeekHint() {
        seekHintJob?.cancel()
        seekHintJob =
            lifecycleScope.launch {
                delay(SEEK_HINT_HIDE_DELAY_MS)
                binding.tvSeekHint.visibility = View.GONE
            }
    }

    private fun sameFloat(a: Float, b: Float): Boolean {
        if (!a.isFinite() || !b.isFinite()) return false
        return kotlin.math.abs(a - b) < 0.0001f
    }

    private fun setupSettingsPanel() {
        val settingsAdapter =
            PlayerSettingsAdapter { item ->
                when (item.key) {
                    LivePlayerSettingKeys.SAVED -> showSavedRooms()
                    LivePlayerSettingKeys.FOLLOWING -> following.open()
                    LivePlayerSettingKeys.AUDIO_ONLY -> toggleAudioOnly()
                    LivePlayerSettingKeys.SLEEP_TIMER -> showSleepTimerDialog()
                    LivePlayerSettingKeys.QUALITY -> showQualityDialog()
                    LivePlayerSettingKeys.LINE -> showLineDialog()
                    LivePlayerSettingKeys.RECONNECT -> reconnect()
                    LivePlayerSettingKeys.HIGH_BITRATE -> toggleLiveHighBitrate()
                    LivePlayerSettingKeys.VIDEO_RESIZE_MODE -> showLiveVideoResizeModeDialog()
                    LivePlayerSettingKeys.PERSISTENT_ONLINE_COUNT -> {
                        val p = BiliClient.prefs
                        p.playerPersistentOnlineCountEnabled = !p.playerPersistentOnlineCountEnabled
                        updateLivePersistentOnlineCountUi()
                        refreshSettings()
                    }
                    LivePlayerSettingKeys.AUDIO_BALANCE -> showAudioBalanceDialog()
                    LivePlayerSettingKeys.PLAYER_ENGINE -> showPlayerEngineDialog()
                    LivePlayerSettingKeys.DEBUG_INFO -> {
                        session = session.copy(debugEnabled = !session.debugEnabled)
                        updateDebugOverlay()
                        refreshSettings()
                    }

                    else -> AppToast.show(this, "暂未实现：${item.title}")
                }
            }
        binding.recyclerSettings.adapter = settingsAdapter
        binding.recyclerSettings.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
        binding.recyclerSettings.itemAnimator = null
        binding.recyclerSettings.addOnChildAttachStateChangeListener(
            object : androidx.recyclerview.widget.RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) {
                    view.setOnKeyListener { v, keyCode, event ->
                        if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                        val holder = binding.recyclerSettings.findContainingViewHolder(v) ?: return@setOnKeyListener false
                        val pos =
                            holder.bindingAdapterPosition.takeIf { it != androidx.recyclerview.widget.RecyclerView.NO_POSITION }
                                ?: return@setOnKeyListener false

                        when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_UP -> {
                                if (pos == 0 && !binding.recyclerSettings.canScrollVertically(-1)) return@setOnKeyListener true
                                false
                            }

                            KeyEvent.KEYCODE_DPAD_DOWN -> {
                                val last = (binding.recyclerSettings.adapter?.itemCount ?: 0) - 1
                                if (pos == last && !binding.recyclerSettings.canScrollVertically(1)) return@setOnKeyListener true
                                false
                            }

                            else -> false
                        }
                    }
                }

                override fun onChildViewDetachedFromWindow(view: View) {
                    view.setOnKeyListener(null)
                }
            },
        )
        refreshSettings()
        updateDebugOverlay()
    }

    private fun toggleLiveDanmaku(): Boolean {
        if (audioOnly) {
            AppToast.show(this, "纯音频模式下不显示弹幕，恢复画面后可用")
            return false
        }
        session = session.copy(danmaku = session.danmaku.copy(enabled = !session.danmaku.enabled))
        binding.danmakuView.invalidate()
        syncLiveMessages()
        updateDanmakuButton()
        return true
    }

    private fun toggleAudioOnly() {
        if (player !is ExoPlayerEngine) {
            AppToast.show(this, "请先将播放器内核切换为 ExoPlayer")
            return
        }
        if (!setAudioOnly(!audioOnly)) return
        if (audioOnly) {
            AppToast.showLong(this, "已关闭视频解码和弹幕，音画合并的直播流仍会下载视频数据")
        } else {
            AppToast.show(this, "已恢复视频")
        }
    }

    private fun setAudioOnly(enabled: Boolean): Boolean {
        val exo = (player as? ExoPlayerEngine)?.exoPlayer ?: return false
        val selected = if (sourceReady && exo.playbackState == Player.STATE_READY) {
            exo.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
        } else null
        try {
            val applied = playback.changeAudioOnly(enabled, selected) { disable ->
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, disable)
                    .build()
            }
            if (!applied) {
                AppToast.show(this, "当前线路没有可播放的音轨")
                return false
            }
        } catch (error: RuntimeException) {
            AppLog.w("LivePlayer", "video track selection failed", error)
            AppToast.show(this, "无法切换纯音频，请重新进入直播间")
            return false
        }
        binding.danmakuView.visibility = if (enabled) View.GONE else View.VISIBLE
        updateAudioOnlyHint()
        updateDanmakuButton()
        syncLiveMessages()
        refreshSettings()
        return true
    }

    private fun checkAudioSelection(exo: Player) {
        if (!audioOnly || !foreground || !sourceReady || isPlayerTeardownInProgress()) return
        val ended = exo.playbackState == Player.STATE_ENDED
        if (!ended && exo.playbackState != Player.STATE_READY) return
        // Empty groups are normal while replacing a source. Check again once tracks are known.
        if (exo.currentTracks.groups.isEmpty() || exo.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) return
        if (!setAudioOnly(false)) return
        AppToast.show(this, "当前线路不支持纯音频，已恢复视频")
        if (ended && wantsPlayback && !playbackRequests.loading) requestPlayback()
    }

    private fun updateAudioOnlyHint() {
        // A listening session can last hours. Keep static text off the TV once the controls hide.
        if (!audioOnly || (!controlsVisible && wantsPlayback) || player?.playbackState == Player.STATE_BUFFERING ||
            connectionHint.visibility == View.VISIBLE
        ) {
            audioOnlyHint?.visibility = View.GONE
            return
        }
        val host = binding.playerView.overlayFrameLayout ?: return
        val hint = audioOnlyHint ?: TextView(host.context).also {
            it.gravity = Gravity.CENTER
            it.setTextColor(0xAACCCCCCu.toInt())
            it.setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.player_setting_item_title_text_size))
            host.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            audioOnlyHint = it
        }
        hint.text = if (wantsPlayback) "纯音频 · 在播放设置中恢复画面" else "纯音频 · 已暂停"
        hint.visibility = View.VISIBLE
    }

    private fun showSleepTimerDialog() {
        val options = LivePlaybackControls.sleepOptions
        AppPopup.singleChoice(
            context = this,
            title = "定时暂停",
            items = options.map { it.label },
            checkedIndex = options.indexOf(playback.timer.option).coerceAtLeast(0),
        ) { which, _ ->
            val option = options.getOrNull(which) ?: return@singleChoice
            playback.timer.set(option, SystemClock.elapsedRealtime())
            scheduleSleepTimer()
            AppToast.show(this, if (option == SleepOption.OFF) "已取消定时暂停" else option.label)
        }
    }

    private fun scheduleSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        stopLiveWatchHeartbeatLoop()
        if (!foreground || pauseIfTimerExpired()) return
        refreshSettings()
        if (playback.timer.option == SleepOption.OFF) return
        sleepTimerJob = lifecycleScope.launch {
            while (isActive && foreground && !isPlayerTeardownInProgress()) {
                val remaining = playback.timer.remainingMs(SystemClock.elapsedRealtime())
                delay(minOf(remaining, 60_000L))
                if (pauseIfTimerExpired()) break
                refreshSettings()
            }
        }
    }

    private fun pauseIfTimerExpired(): Boolean {
        if (!playback.expireIfDue(SystemClock.elapsedRealtime())) return false
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        stopLiveWatchHeartbeatLoop()
        pausePlayback(discardSource = true)
        refreshSettings()
        AppToast.show(this, "定时结束，已暂停直播")
        return true
    }

    private fun showAudioBalanceDialog() {
        val prefs = BiliClient.prefs
        val options = AudioBalanceLevel.ordered
        val labels = options.map { it.label }
        val current = AudioBalanceLevel.fromPrefValue(prefs.playerAudioBalanceLevel)
        val checked = options.indexOf(current).takeIf { it >= 0 } ?: 0

        AppPopup.singleChoice(
            context = this,
            title = "音量均衡",
            items = labels,
            checkedIndex = checked,
        ) { which, _ ->
            val picked = options.getOrNull(which) ?: AudioBalanceLevel.Off
            prefs.playerAudioBalanceLevel = picked.prefValue
            player?.setAudioBalanceLevel(picked)
            if (player !is ExoPlayerEngine && picked != AudioBalanceLevel.Off) {
                AppToast.show(this, "已保存设置；直播实时音量均衡需使用 ExoPlayer 内核")
            }
            refreshSettings()
        }
    }

    private fun refreshSettings() {
        val prefs = BiliClient.prefs
        val p = lastPlay
        val qn = if (sourceReady && p != null) p.currentQn else session.targetQn.takeIf { it > 0 } ?: LIVE_QN_ORIGINAL
        val qLabel = liveQnLabel(qn, p)
        val lineLabel =
            p?.lines
                ?.getOrNull((session.lineOrder - 1).coerceAtLeast(0))
                ?.let { "线路 ${it.order}" }
                ?: "自动"
        val engineLabel =
            when (player?.kind ?: session.engineKind) {
                PlayerEngineKind.IjkPlayer -> "IjkPlayer"
                PlayerEngineKind.ExoPlayer -> "ExoPlayer"
            }
        val balanceLabel = AudioBalanceLevel.fromPrefValue(prefs.playerAudioBalanceLevel).label
        val list =
            listOf(
                PlayerSettingsAdapter.SettingItem(
                    key = LivePlayerSettingKeys.SAVED,
                    title = "本机收藏",
                    subtitle = if (currentRoomId in savedRooms.ids) "已收藏 · 换台" else "添加或换台",
                ),
                PlayerSettingsAdapter.SettingItem(key = LivePlayerSettingKeys.FOLLOWING, title = "关注换台", subtitle = "正在直播"),
                PlayerSettingsAdapter.SettingItem(
                    key = LivePlayerSettingKeys.AUDIO_ONLY,
                    title = "纯音频",
                    subtitle = if (player !is ExoPlayerEngine) "需 ExoPlayer" else if (audioOnly) "开" else "关",
                ),
                PlayerSettingsAdapter.SettingItem(
                    key = LivePlayerSettingKeys.SLEEP_TIMER,
                    title = "定时暂停",
                    subtitle = playback.timer.status(SystemClock.elapsedRealtime()),
                ),
                PlayerSettingsAdapter.SettingItem(key = LivePlayerSettingKeys.QUALITY, title = "画质", subtitle = qLabel),
                PlayerSettingsAdapter.SettingItem(key = LivePlayerSettingKeys.LINE, title = "线路选择", subtitle = lineLabel),
                PlayerSettingsAdapter.SettingItem(key = LivePlayerSettingKeys.RECONNECT, title = "重新连接", subtitle = "刷新直播地址"),
                PlayerSettingsAdapter.SettingItem(
                    key = LivePlayerSettingKeys.HIGH_BITRATE,
                    title = "提高直播码率",
                    subtitle = if (session.highBitrateEnabled) "开" else "关",
                ),
                PlayerSettingsAdapter.SettingItem(
                    key = LivePlayerSettingKeys.VIDEO_RESIZE_MODE,
                    title = "画面比例",
                    subtitle = blbl.cat3399.feature.player.PlayerVideoResizeMode.fromPrefValue(prefs.playerVideoResizeMode).label,
                ),
                PlayerSettingsAdapter.SettingItem(
                    key = LivePlayerSettingKeys.PERSISTENT_ONLINE_COUNT,
                    title = "常驻观看人数",
                    subtitle = if (prefs.playerPersistentOnlineCountEnabled) "开" else "关",
                ),
                PlayerSettingsAdapter.SettingItem(key = LivePlayerSettingKeys.AUDIO_BALANCE, title = "音量均衡", subtitle = balanceLabel),
                PlayerSettingsAdapter.SettingItem(key = LivePlayerSettingKeys.PLAYER_ENGINE, title = "播放器内核", subtitle = engineLabel),
                PlayerSettingsAdapter.SettingItem(key = LivePlayerSettingKeys.DEBUG_INFO, title = "调试信息", subtitle = if (session.debugEnabled) "开" else "关"),
            )
        (binding.recyclerSettings.adapter as? PlayerSettingsAdapter)?.submit(list)
    }

    private fun toggleLiveHighBitrate() {
        val enabled = !session.highBitrateEnabled
        session = session.copy(highBitrateEnabled = enabled, lineOrder = 1, originFailCount = 0)
        resetPlaybackRecoveryState()
        refreshSettings()
        requestPlayback(reuseRoom = true)
    }

    private fun resetPlaybackRecoveryState() {
        playbackRequests.cancel()
        retryBudget.reset()
        bufferingTimeoutJob?.cancel()
        showConnectionStatus(null)
        behindLiveWindowWindowStartAtMs = 0L
        behindLiveWindowRecoverCount = 0
        behindLiveWindowLastRecoverAtMs = 0L
    }

    private fun showPlayerEngineDialog() {
        val currentKind = player?.kind ?: session.engineKind
        val items = listOf("ExoPlayer", "IjkPlayer")
        val checked = if (currentKind == PlayerEngineKind.IjkPlayer) 1 else 0
        AppPopup.singleChoice(
            context = this,
            title = "播放器内核",
            items = items,
            checkedIndex = checked,
        ) { which, _ ->
            val picked = if (which == 1) PlayerEngineKind.IjkPlayer else PlayerEngineKind.ExoPlayer
            if (picked == currentKind) return@singleChoice
            fun doSwitch() {
                val restart =
                    Intent(this, LivePlayerActivity::class.java).apply {
                        putExtra(EXTRA_CONTROLS, controlState(picked))
                    }
                startActivity(restart)
                finish()
            }

            if (picked == PlayerEngineKind.IjkPlayer) {
                IjkPlayerPluginUi.ensureInstalled(this) {
                    doSwitch()
                }
            } else {
                doSwitch()
            }
        }
    }

    private fun toggleControls() {
        if (isTouchLocked()) return
        val willShow = !controlsVisible
        if (!willShow) binding.settingsPanel.visibility = View.GONE
        setControlsVisible(willShow)
    }

    private fun setControlsVisible(visible: Boolean) {
        val hadControlsFocus = hasControlsFocus()
        val nextControlsVisible = visible && !isTouchLocked()
        val show = nextControlsVisible || binding.settingsPanel.visibility == View.VISIBLE
        if (!show && controlsVisible) rememberOsdFocusBeforeHide()
        controlsVisible = nextControlsVisible
        updateAudioOnlyHint()
        binding.topBar.visibility = if (show) View.VISIBLE else View.GONE
        binding.bottomBar.visibility = if (show) View.VISIBLE else View.GONE
        updateLivePersistentOnlineCountUi()
        upQuickCard.updateUi()
        if (!show && hadControlsFocus) binding.root.requestFocus()

        onTouchOverlayStateChanged()
    }

    private fun restartAutoHideTimer() {
        autoHideJob?.cancel()
        if (isTouchLocked()) return
        if (!controlsVisible) return
        if (binding.settingsPanel.visibility == View.VISIBLE) return
        val token = lastInteractionAtMs
        autoHideJob =
            lifecycleScope.launch {
                delay(AUTO_HIDE_MS)
                while (PopupHost.peek(this@LivePlayerActivity)?.hasModalView() == true) delay(AUTO_HIDE_MS)
                if (token != lastInteractionAtMs) return@launch
                if (binding.settingsPanel.visibility == View.VISIBLE) return@launch
                if (controlsVisible) setControlsVisible(false)
            }
    }

    private fun rememberOsdFocusBeforeHide() {
        val focused = currentFocus ?: return
        val focusIsInOsd =
            binding.topBar.hasFocus() ||
                binding.cardUpQuick.hasFocus() ||
                binding.bottomBar.hasFocus()
        if (focusIsInOsd) osdFocusReturn.capture(focused)
    }

    private fun focusLastOsdControlOrFirst() {
        binding.root.post {
            if (!osdFocusReturn.restoreAndClear(postOnFail = false)) focusFirstControl()
        }
    }

    private fun focusFirstControl(): Boolean {
        return requestFocusControlNow(binding.btnPlayPause) || requestFocusControlNow(binding.btnBack)
    }

    private fun requestFocusControlNow(view: View?): Boolean {
        val target = view ?: return false
        if (!target.isShown) return false
        if (!target.isEnabled) return false
        if (!target.isFocusable) return false
        return target.requestFocus()
    }

    private fun focusAdvancedControl(): Boolean {
        return binding.btnAdvanced.requestFocus()
    }

    private fun focusSettingsPanel() {
        binding.recyclerSettings.post {
            val child = binding.recyclerSettings.getChildAt(0)
            if (child != null) {
                child.requestFocus()
                return@post
            }

            binding.recyclerSettings.scrollToPosition(0)
            binding.recyclerSettings.post {
                val first = binding.recyclerSettings.getChildAt(0)
                (first ?: binding.recyclerSettings).requestFocus()
            }
        }
    }

    private fun hasControlsFocus(): Boolean {
        if (binding.settingsPanel.visibility == View.VISIBLE) return true
        return binding.topBar.hasFocus() ||
            binding.cardUpQuick.hasFocus() ||
            binding.bottomBar.hasFocus()
    }

    private fun initTouchGestures() {
        if (!BiliClient.prefs.playerTouchGesturesEnabled) {
            releaseTouchGestures()
            return
        }
        if (touchController != null) return
        touchController =
            PlayerTouchController(createLiveTouchHost(), requirePlayerTouchOverlayBinding(binding)).also { controller ->
                controller.install()
            }
    }

    private fun releaseTouchGestures() {
        touchController?.release()
        touchController = null
    }

    private fun isTouchLocked(): Boolean = touchController?.isTouchLocked() == true

    private fun onTouchOverlayStateChanged() {
        touchController?.onControlsStateChanged()
        restartAutoHideTimer()
    }

    private fun createLiveTouchHost(): PlayerTouchGestureHost {
        return object : PlayerTouchGestureHost {
            override val activity: android.app.Activity
                get() = this@LivePlayerActivity
            override val binding: ActivityPlayerBinding
                get() = this@LivePlayerActivity.binding
            override val lifecycleScope: LifecycleCoroutineScope
                get() = this@LivePlayerActivity.lifecycleScope
            override val player: BlblPlayerEngine?
                get() = this@LivePlayerActivity.player
            override val controlsVisibleForTouch: Boolean
                get() = controlsVisible
            override val isSidePanelVisible: Boolean
                get() = this@LivePlayerActivity.binding.settingsPanel.visibility == View.VISIBLE
            override val isBottomCardPanelVisible: Boolean = false
            override val isCommentImageViewerVisible: Boolean = false

            override fun setControlsVisibleFromTouch(visible: Boolean) {
                setControlsVisible(visible)
            }

            override fun closeSidePanelFromTouch(): Boolean {
                if (this@LivePlayerActivity.binding.settingsPanel.visibility != View.VISIBLE) return false
                setControlsVisible(true)
                settingsPanelReturnFocus.restoreAndClear(fallback = this@LivePlayerActivity.binding.btnAdvanced, postOnFail = false)
                this@LivePlayerActivity.binding.settingsPanel.visibility = View.GONE
                onTouchOverlayStateChanged()
                return true
            }

            override fun togglePlayPauseFromTouch() {
                val willPlay = togglePlayback()
                showSeekHint(if (willPlay) "播放" else "暂停", hold = false)
            }

            override fun noteUserInteractionFromTouch() {
                noteUserInteraction()
            }

            override fun showTouchHint(text: String, hold: Boolean) {
                showSeekHint(text, hold)
            }

            override fun scheduleHideTouchHint() {
                scheduleHideSeekHint()
            }
        }
    }

    private fun noteUserInteraction() {
        lastInteractionAtMs = SystemClock.uptimeMillis()
        restartAutoHideTimer()
    }

    private fun isInteractionKey(keyCode: Int): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_SPACE,
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SETTINGS,
            KeyEvent.KEYCODE_INFO,
            KeyEvent.KEYCODE_GUIDE,
            -> true
            else -> false
        }
    }

    private fun isExitKey(keyCode: Int): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_ESCAPE, // some TV remotes map “Exit” to ESC
            KeyEvent.KEYCODE_BUTTON_B, // gamepad B
            -> true
            else -> false
        }
    }

    private fun isPlayerTeardownInProgress(): Boolean {
        return exitRequested || isFinishing || isDestroyed
    }

    private fun shouldSuppressPlayerError(error: Throwable): Boolean {
        if (!foreground || !wantsPlayback || canRetryNow || (!applyingSource && (playbackRequests.loading || !sourceReady))) return true
        if (!isPlayerTeardownInProgress()) return false
        val playbackException = error as? PlaybackException
        val errorLabel = playbackException?.errorCodeName ?: (error.message ?: error::class.java.simpleName)
        AppLog.i(
            "LivePlayer",
            "ignorePlayerError teardown=1 finishing=${if (isFinishing) 1 else 0} destroyed=${if (isDestroyed) 1 else 0} " +
                "exitRequested=${if (exitRequested) 1 else 0} type=$errorLabel",
        )
        return true
    }

    private fun shouldAutoFailoverOnError(error: PlaybackException): Boolean {
        // Limit to errors where switching CDN host (or resetting live edge) is likely to help.
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            -> true
            else -> false
        }
    }

    private fun tryRecoverBehindLiveWindow(error: PlaybackException): Boolean {
        if (error.errorCode != PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) return false
        if (isFinishing || isDestroyed) return false
        if (playbackRequests.loading && !applyingSource) return false

        // BehindLiveWindowException is a timeline/window issue (not necessarily a bad url).
        // Prefer self-heal by jumping back to the default live position before we start switching lines.
        val engine = (player as? ExoPlayerEngine) ?: return false
        val exo = engine.exoPlayer

        val nowMs = SystemClock.elapsedRealtime()
        if (behindLiveWindowWindowStartAtMs <= 0L || nowMs - behindLiveWindowWindowStartAtMs > BEHIND_LIVE_WINDOW_RECOVER_WINDOW_MS) {
            behindLiveWindowWindowStartAtMs = nowMs
            behindLiveWindowRecoverCount = 0
        }
        if (nowMs - behindLiveWindowLastRecoverAtMs < BEHIND_LIVE_WINDOW_RECOVER_MIN_INTERVAL_MS) return false
        if (behindLiveWindowRecoverCount >= BEHIND_LIVE_WINDOW_MAX_RECOVERS) return false

        behindLiveWindowRecoverCount += 1
        behindLiveWindowLastRecoverAtMs = nowMs
        val recoverCount = behindLiveWindowRecoverCount
        AppLog.w("LivePlayer", "behindLiveWindow recover #$recoverCount")

        if (recoverCount <= 1) {
            runCatching { exo.seekToDefaultPosition() }
            exo.prepare()
            exo.playWhenReady = true
            return true
        }

        val currentIndex = (session.lineOrder - 1).coerceAtLeast(0)
        val url =
            lastPlay?.lines?.getOrNull(currentIndex)?.url
                ?: exo.currentMediaItem?.localConfiguration?.uri?.toString()
        if (url.isNullOrBlank()) return false

        runCatching { exo.stop() }
        runCatching { engine.setSource(PlaybackSource.Live(url = url)) }
        exo.prepare()
        exo.playWhenReady = true
        return true
    }

    private fun isSignedLiveUrl(url: String): Boolean {
        val u = url.trim()
        // Signed urls always carry query params like expires/sign/trid...
        // Origin urls are normalized to a clean path (no query).
        return u.contains('?')
    }

    private fun showConnectionStatus(message: String?, retry: Boolean = false) {
        canRetryNow = retry
        connectionHint.text = message
        connectionHint.isClickable = retry
        connectionHint.visibility = if (message == null) View.GONE else View.VISIBLE
        updateAudioOnlyHint()
    }

    private fun showConnectionFailure(reason: String) {
        bufferingTimeoutJob?.cancel()
        binding.playerView.keepScreenOn = false
        resetBufferingOverlayState()
        updatePlayPauseIcon(false)
        val tip = if (lastPlay?.lines.orEmpty().size > 1) {
            "按确定键重试，也可以在设置中切换线路"
        } else {
            "按确定键重试，或按菜单键从本机收藏换台"
        }
        showConnectionStatus("$reason\n$tip", retry = true)
    }

    private fun reconnect() {
        if (!foreground || isPlayerTeardownInProgress() || pauseIfTimerExpired()) return
        resetPlaybackRecoveryState()
        if (!wantsPlayback) {
            // Explicit pause (including sleep timer) wins over changing any playback setting.
            pausePlayback(discardSource = true)
            AppToast.show(this, "直播已暂停，下次播放将重新连接")
            return
        }
        requestPlayback()
    }

    private fun watchBuffering(state: Int) {
        bufferingTimeoutJob?.cancel()
        if (state != Player.STATE_BUFFERING || !foreground || !wantsPlayback) return
        bufferingTimeoutJob = lifecycleScope.launch {
            delay(20_000L)
            val engine = player ?: return@launch
            if (!foreground || !wantsPlayback || !sourceReady || playbackRequests.loading ||
                engine.playbackState != Player.STATE_BUFFERING || !engine.playWhenReady ||
                isPlayerTeardownInProgress() || pauseIfTimerExpired()
            ) return@launch
            if (!scheduleReconnect(rotateLine = true)) {
                sourceReady = false
                engine.stop()
                disconnectMessages()
                showConnectionFailure("直播缓冲超时")
            }
        }
    }

    private fun scheduleReconnect(rotateLine: Boolean): Boolean {
        if (!foreground || !wantsPlayback || isPlayerTeardownInProgress()) return false
        val seconds = retryBudget.nextDelaySeconds(SystemClock.elapsedRealtime()) ?: return false
        val lines = lastPlay?.lines.orEmpty()
        val current = session.lineOrder - 1
        val next = if (rotateLine) {
            nextLiveLineIndex(lines, current, preferSigned = session.originFailCount + 1 >= ORIGIN_FAIL_BEFORE_SIGNED)
        } else null
        if (next != null) {
            session = session.copy(
                lineOrder = lines[next].order,
                originFailCount = if (isSignedLiveUrl(lines[next].url)) ORIGIN_FAIL_BEFORE_SIGNED else session.originFailCount + 1,
            )
        }
        val action = if (next != null) "切到线路 ${lines[next].order}" else "重新连接"
        AppLog.w("LivePlayer", "reconnect delay=${seconds}s line=${session.lineOrder}")
        sourceReady = false
        bufferingTimeoutJob?.cancel()
        disconnectMessages()
        resetBufferingOverlayState()
        refreshSettings()
        // Reuse the same cancellation owner for the countdown and the request. Pause, Home,
        // changing rooms and a manual retry all invalidate the old work synchronously.
        playbackRequests.retryAfter(
            scope = lifecycleScope,
            seconds = seconds,
            allowed = { foreground && wantsPlayback && !isPlayerTeardownInProgress() },
            onTick = { remaining ->
                showConnectionStatus("连接中断 · ${remaining} 秒后$action\n按确定键立即重试", retry = true)
            },
        ) {
            // Refresh expired addresses when wrapping around the list or retrying a single line.
            requestPlayback(reuseLines = next != null && next > current)
        }
        player?.stop()
        updatePlayPauseIcon(false)
        return true
    }

    private fun requestPlayback(reuseLines: Boolean = false, reuseRoom: Boolean = false) {
        if (!foreground || isPlayerTeardownInProgress() || pauseIfTimerExpired()) return
        if (!wantsPlayback) {
            pausePlayback(discardSource = true)
            refreshSettings()
            return
        }
        binding.playerView.keepScreenOn = true
        val now = SystemClock.elapsedRealtime()
        val cached = catalog?.takeIf {
            reuseLines && it.canReuse(realRoomId, session.targetQn, session.highBitrateEnabled, now)
        }
        val skipRoomInfo = reuseRoom && realRoomId > 0 && roomInfoAtMs?.let { now - it in 0L until 60_000L } == true
        showConnectionStatus(if (cached != null) null else if (sourceReady) "正在切换直播流…" else "正在连接直播…")
        playbackRequests.launchLatest(lifecycleScope) { isCurrent ->
            loadAndPlay(cached, skipRoomInfo, isCurrent)
        }
    }

    private suspend fun loadAndPlay(cached: LiveLineCatalog?, skipRoomInfo: Boolean, isCurrent: () -> Boolean) {
        val engine = player ?: return
        try {
            if (cached == null && !skipRoomInfo) {
                val info = BiliApi.liveRoomInfo(roomId)
                if (!isCurrent()) return
                roomInfoAtMs = SystemClock.elapsedRealtime()
                realRoomId = info.roomId
                lastLiveStatus = info.liveStatus
                currentLiveOnlineCount = info.online
                updateLiveOnlineCountUi()
                startLiveOnlineRefreshLoop()
                updateLiveUpQuickCardOwner(info)
                roomTitle = info.title.ifBlank { roomTitle }
                if (roomId in savedRooms.ids || realRoomId in savedRooms.ids) {
                    roomStore.edit { it.resolve(roomId, localRoom()) }
                    savedRooms = roomStore.read()
                    refreshSettings()
                }
                updateRoomTitle()
            }

            val qn = session.targetQn.takeIf { it > 0 } ?: LIVE_QN_ORIGINAL
            val play = cached?.play ?: BiliApi.livePlayUrl(realRoomId, qn, highBitrateEnabled = session.highBitrateEnabled)
            if (!isCurrent() || pauseIfTimerExpired()) return
            if (play.lines.isEmpty()) throw NoLiveLines()
            val order = session.lineOrder.takeIf { it in 1..play.lines.size } ?: 1
            val firstSigned = play.lines.indexOfFirst { isSignedLiveUrl(it.url) }
            val preferSigned = session.originFailCount >= ORIGIN_FAIL_BEFORE_SIGNED
            val index = if (preferSigned && firstSigned >= order) firstSigned else order - 1
            val orderedLines =
                if (order == 1 && !preferSigned && play.lines.size > 1) {
                    blbl.cat3399.feature.player.CdnHostPreference.prioritize(
                        items = play.lines,
                        hostOf = { line -> runCatching { Uri.parse(line.url).host }.getOrNull() },
                    )
                } else {
                    play.lines
                }
            val pickedLine = orderedLines[index]
            session = session.copy(lineOrder = pickedLine.order)
            catalog = cached ?: LiveLineCatalog(realRoomId, qn, session.highBitrateEnabled, SystemClock.elapsedRealtime(), play)
            showConnectionStatus(null)
            debug.reset()
            debug.cdnHost = runCatching { Uri.parse(pickedLine.url).host?.lowercase(Locale.US) }.getOrNull()
            liveHlsDebugInfo = null
            sourceReady = false
            applyingSource = true
            try {
                engine.setSource(PlaybackSource.Live(url = pickedLine.url))
                if (!isCurrent()) return // Ijk can report failures synchronously.
                engine.prepare()
                if (!isCurrent()) return
                sourceReady = true
                engine.playWhenReady = wantsPlayback && transientPlaybackResumeRequested == null
                if (!isCurrent()) return
            } finally {
                applyingSource = false
            }
            appliedStream = session
            watchBuffering(engine.playbackState)
            refreshSettings()
            reportLiveRoomEntry(realRoomId)
            syncLiveMessages()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            if (!isCurrent()) return
            AppLog.e("LivePlayer", "loadAndPlay failed", t)
            val previous = appliedStream
            if (previous != null && sourceReady &&
                (engine.playbackState == Player.STATE_READY || engine.playbackState == Player.STATE_BUFFERING)
            ) {
                // The old source is still intact if the replacement API request failed.
                session = session.copy(
                    targetQn = previous.targetQn,
                    highBitrateEnabled = previous.highBitrateEnabled,
                    lineOrder = previous.lineOrder,
                    originFailCount = previous.originFailCount,
                )
                showConnectionStatus(null)
                watchBuffering(engine.playbackState)
                refreshSettings()
                AppToast.show(this, "切换失败，已保留当前画质和线路")
                return
            }
            sourceReady = false
            disconnectMessages()
            if (isTransientLiveRequestFailure(t) && scheduleReconnect(rotateLine = false)) return
            engine.stop()
            val message = when (t) {
                is BiliApiException -> "B 站返回：${t.apiCode} / ${t.apiMessage.take(60)}"
                is IOException -> "无法连接直播服务"
                is NoLiveLines -> if (lastLiveStatus == 1) "未找到可用的直播线路" else "直播间暂未开播"
                else -> "直播加载失败"
            }
            showConnectionFailure(message)
        }
    }

    private class NoLiveLines : IllegalStateException("No playable live stream")

    private fun recordBufferingTransferBytes(bytes: Long) {
        bufferingOverlayController.recordTransferBytes(bytes)
    }

    private fun resetBufferingOverlayState() {
        bufferingOverlayController.reset()
    }

    private fun showBufferingOverlay(resetSpeedSample: Boolean = true) {
        bufferingOverlayController.onBufferingStarted(resetSpeedSample = resetSpeedSample)
    }

    private fun disconnectMessages() {
        messageGeneration++
        messageJob?.cancel()
        messageJob = null
        superChatLoadJob?.cancel()
        superChatLoadJob = null
        if (::superChatOverlay.isInitialized) superChatOverlay.setEnabled(false)
        if (messageClient != null && ::binding.isInitialized && binding.danmakuView.isAttachedToWindow) {
            binding.danmakuView.setDanmakus(emptyList())
        }
        messageClient?.close()
        messageClient = null
    }

    private fun syncLiveMessages() {
        if (audioOnly || !session.danmaku.enabled || !foreground || !wantsPlayback || !sourceReady ||
            player?.playbackState == Player.STATE_ENDED || isPlayerTeardownInProgress()
        ) {
            disconnectMessages()
            return
        }
        if (messageClient != null) return
        val rid = realRoomId.takeIf { it > 0 } ?: return
        val generation = ++messageGeneration
        val profile = PerformanceProfile.current(this)
        val batches = LiveDanmakuBatches(profile.liveBatchMs, BiliClient.prefs.danmakuMergeEnabled)
        superChatOverlay.setEnabled(true)
        startTemporarySuperChatPreview()
        loadInitialSuperChats(rid)
        AppLog.i("LiveDanmaku", "connect room=$rid")

        val client =
            LiveMessageClient(
                roomId = rid,
                onDanmaku = batches::offer,
                onSuperChat = { ev ->
                    runOnUiThread { if (generation == messageGeneration) superChatOverlay.submit(ev) }
                },
                onSuperChatDelete = { ids ->
                    runOnUiThread { if (generation == messageGeneration) superChatOverlay.delete(ids) }
                },
                onStatus = { msg -> AppLog.d("LiveWs", msg) },
            )
        messageClient = client
        messageJob = lifecycleScope.launch {
            try {
                client.connect()
                batches.consume(::liveDanmakuAppendTimeMs) { items ->
                    if (generation == messageGeneration && player?.isPlaying == true) {
                        binding.danmakuView.appendDanmakus(items, maxItems = profile.liveHistory, alreadySorted = true)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (messageClient === client) messageClient = null
                client.close()
                AppLog.w("LiveWs", "connect failed", error)
            }
        }
    }

    private fun liveDanmakuPositionMs(): Long {
        val base = liveDanmakuBaseUptimeMs
        if (base <= 0L) return 0L
        val posMs = SystemClock.elapsedRealtime() - base
        return posMs.coerceIn(0L, Int.MAX_VALUE.toLong())
    }

    private fun liveDanmakuAppendTimeMs(): Int {
        val nowMs = liveDanmakuPositionMs().toInt()
        val lastMs = liveDanmakuLastAppendMs
        val safeMs = if (lastMs == Int.MIN_VALUE) nowMs else nowMs.coerceAtLeast(lastMs)
        liveDanmakuLastAppendMs = safeMs
        return safeMs
    }

    private fun loadInitialSuperChats(roomId: Long) {
        val generation = messageGeneration
        superChatLoadJob?.cancel()
        superChatLoadJob =
            lifecycleScope.launch {
                try {
                    val items =
                        BiliApi.liveSuperChats(roomId)
                            .sortedBy { it.startTimeSeconds ?: Long.MAX_VALUE }
                    if (generation != messageGeneration) return@launch
                    items.forEach(superChatOverlay::submit)
                    AppLog.i("LiveSuperChat", "initial room=$roomId count=${items.size}")
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    AppLog.w("LiveSuperChat", "initial fetch failed room=$roomId", t)
                }
            }
    }

    private fun startTemporarySuperChatPreview() {
        if (!BuildConfig.DEBUG || !TEMPORARY_SUPER_CHAT_PREVIEW_ENABLED) return
        if (temporarySuperChatPreviewStarted) return
        temporarySuperChatPreviewStarted = true

        val nowSeconds = System.currentTimeMillis() / 1_000L
        temporarySuperChatPreviewItems(nowSeconds).forEach(superChatOverlay::submit)
        AppLog.i(
            "LiveSuperChat",
            "temporary preview queued count=5 danmakuEnabled=${session.danmaku.enabled}",
        )
    }

    private fun temporarySuperChatPreviewItems(nowSeconds: Long): List<LiveSuperChat> {
        fun preview(
            id: Long,
            user: String,
            price: Long,
            message: String,
            headerColor: String,
            bodyColor: String,
            priceColor: String,
            messageColor: String = "#FFFFFF",
        ) = LiveSuperChat(
            id = id,
            uid = 0L,
            userName = user,
            userFaceUrl = roomFace,
            userNameColor = "#4A4A4A",
            price = price,
            message = message,
            backgroundImageUrl = null,
            backgroundColor = headerColor,
            backgroundBottomColor = bodyColor,
            backgroundPriceColor = priceColor,
            messageFontColor = messageColor,
            startTimeSeconds = nowSeconds,
            endTimeSeconds = nowSeconds + TEMPORARY_SUPER_CHAT_EXPIRY_SECONDS,
            durationSeconds = TEMPORARY_SUPER_CHAT_DURATION_SECONDS,
        )

        return listOf(
            preview(
                id = -1L,
                user = "SC 预览 · 1/5",
                price = 30L,
                message = "第一条：短文本与基础蓝色样式。",
                headerColor = "#EDF5FF",
                bodyColor = "#2A60B2",
                priceColor = "#7497CD",
            ),
            preview(
                id = -2L,
                user = "SC 预览 · 2/5",
                price = 50L,
                message = "第二条：稍长一些的醒目留言，用来观察两行正文的间距和换行效果。",
                headerColor = "#E1F7FF",
                bodyColor = "#287D9B",
                priceColor = "#5B9CB5",
            ),
            preview(
                id = -3L,
                user = "SC 预览 · 3/5",
                price = 100L,
                message = "第三条：测试暖黄色价格档位，以及浅色头部中的昵称、金额对比度。",
                headerColor = "#FFF4D6",
                bodyColor = "#C88A1A",
                priceColor = "#B97B12",
            ),
            preview(
                id = -4L,
                user = "SC 预览 · 4/5",
                price = 500L,
                message = "第四条：这是更长的橙色 SC。它会继续走正式队列，验证卡片切换、正文最多四行以及底部 OSD 出现时的避让位置。",
                headerColor = "#FFE8D5",
                bodyColor = "#D75A24",
                priceColor = "#C65324",
            ),
            preview(
                id = -5L,
                user = "SC 预览 · 5/5",
                price = 1_000L,
                message = "第五条：高金额红色样式，预览结束后会自动淡出。",
                headerColor = "#FFE1E6",
                bodyColor = "#A9233D",
                priceColor = "#C54C63",
            ),
        )
    }

    private fun showQualityDialog() {
        val play = lastPlay ?: run {
            AppToast.show(this, "暂无可用画质")
            return
        }
        val available = (play.acceptQn.ifEmpty { play.qnDesc.keys.toList() } + play.currentQn).filter { it > 0 }.distinct()
        if (available.isEmpty()) {
            AppToast.show(this, "暂无可用画质")
            return
        }
        val optionsAvailable = available.sortedWith(compareBy({ it != LIVE_QN_ORIGINAL }, { -it }))
        val options = optionsAvailable.map { q -> liveQnLabel(q, play) }
        val current = if (sourceReady) play.currentQn else session.targetQn
        val checked =
            optionsAvailable.indexOf(current).takeIf { it >= 0 }
                ?: optionsAvailable.indexOf(LIVE_QN_ORIGINAL).takeIf { it >= 0 }
                ?: 0
        AppPopup.singleChoice(
            context = this,
            title = "画质",
            items = options,
            checkedIndex = checked,
        ) { which, _ ->
            val picked = optionsAvailable.getOrNull(which) ?: return@singleChoice
            if (lastPlay !== play) {
                AppToast.show(this, "直播线路已更新，请重新选择画质")
                return@singleChoice
            }
            if (sourceReady && !playbackRequests.loading && !canRetryNow &&
                picked == play.currentQn && picked == session.targetQn
            ) return@singleChoice
            session = session.copy(targetQn = picked, lineOrder = 1, originFailCount = 0)
            resetPlaybackRecoveryState()
            refreshSettings()
            requestPlayback(reuseRoom = true)
        }
    }

    private fun showLineDialog() {
        val play = lastPlay ?: run {
            AppToast.show(this, "暂无可用线路")
            return
        }
        val lines = play.lines
        if (lines.isEmpty()) {
            AppToast.show(this, "暂无可用线路")
            return
        }
        val options = lines.map {
            val format = when (it.url.substringBefore('?').substringAfterLast('.').lowercase(Locale.US)) {
                "m3u8" -> " · HLS"
                "flv" -> " · FLV"
                else -> ""
            }
            "线路 ${it.order}$format"
        }
        val checked = (session.lineOrder - 1).coerceIn(0, lines.size - 1)
        AppPopup.singleChoice(
            context = this,
            title = "线路",
            items = options,
            checkedIndex = checked,
        ) { which, _ ->
            val picked = lines.getOrNull(which) ?: return@singleChoice
            if (lastPlay !== play) {
                AppToast.show(this, "直播线路已更新，请重新选择")
                return@singleChoice
            }
            if (sourceReady && !playbackRequests.loading && !canRetryNow && picked.order == session.lineOrder) {
                return@singleChoice
            }
            session =
                if (isSignedLiveUrl(picked.url)) {
                    session.copy(lineOrder = picked.order)
                } else {
                    // User explicitly chooses an origin line: allow retrying origin mode.
                    session.copy(lineOrder = picked.order, originFailCount = 0)
                }
            resetPlaybackRecoveryState()
            refreshSettings()
            requestPlayback(reuseLines = true, reuseRoom = true)
        }
    }

    private fun updatePlayPauseIcon(isPlaying: Boolean) {
        val icon = if (isPlaying) blbl.cat3399.R.drawable.ic_player_pause else blbl.cat3399.R.drawable.ic_player_play
        binding.btnPlayPause.setImageResource(icon)
    }

    private fun updateDanmakuButton() {
        binding.btnDanmaku.imageTintList = null
        binding.btnDanmaku.isSelected = !audioOnly && session.danmaku.enabled
        binding.btnDanmaku.alpha = if (audioOnly) 0.5f else 1f
    }

    private fun updateDebugOverlay() {
        val enabled = session.debugEnabled
        binding.tvDebug.visibility = if (enabled) View.VISIBLE else View.GONE
        binding.danmakuView.setDebugEnabled(enabled)
        debugJob?.cancel()
        if (!enabled) return
        val engine = player ?: return
        debugJob =
            lifecycleScope.launch {
                while (isActive) {
                    binding.tvDebug.text =
                        when (engine) {
                            is ExoPlayerEngine -> buildExoDebugText(engine.exoPlayer)
                            is IjkPlayerEngine -> buildIjkDebugText(engine)
                            else -> "-"
                        }
                    delay(500)
                }
            }
    }

    private fun buildExoDebugText(exo: ExoPlayer): String {
        updateDebugVideoStatsFromCounters(exo)
        val trackFormat = pickSelectedVideoFormat(exo)
        val trackBitrate =
            trackFormat
                ?.let { format ->
                    format.averageBitrate.takeIf { it > 0 }
                        ?: format.bitrate.takeIf { it > 0 }
                        ?: format.peakBitrate.takeIf { it > 0 }
                }?.toLong()
        val brBps = liveHlsDebugInfo?.recentBitrateBps?.takeIf { it > 0L } ?: trackBitrate
        val state =
            when (exo.playbackState) {
                Player.STATE_IDLE -> "IDLE"
                Player.STATE_BUFFERING -> "BUFFERING"
                Player.STATE_READY -> "READY"
                Player.STATE_ENDED -> "ENDED"
                else -> exo.playbackState.toString()
            }
        return buildString {
            appendLiveDebugHeader(this, state = state, isPlaying = exo.isPlaying, playWhenReady = exo.playWhenReady)
            append("pos=").append(exo.currentPosition).append("ms")
            append(" buf=").append(exo.bufferedPosition).append("ms")
            append(" spd=").append(String.format(Locale.US, "%.2f", exo.playbackParameters.speed))
            append('\n')

            if (audioOnly) {
                append("audioOnly audio=").append(exo.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
                append(" video=").append(exo.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO))
            } else {
                append("res=").append(buildDebugResolutionText(exo, trackFormat))
                append(" fps=").append(formatDebugFps(debug.renderFps) ?: formatDebugFps(debug.videoInputFps ?: trackFormat?.frameRate) ?: "-")
            }
            append(" br=").append(formatBitrateKbps(brBps))
            appendCdnHostLine(this)

            buildDebugDisplayText()?.let { disp ->
                append("disp=").append(disp)
                append('\n')
            }

            if (!audioOnly) {
                append("decoder=").append(shortenDebugValue(debug.videoDecoderName ?: "-", maxChars = 64))
                append(" drop=").append(debug.droppedFramesTotal).append(' ')
            }
            append("rebuffer=").append(debug.rebufferCount)
            append('\n')

            appendLiveHlsDebug(this)
            appendDanmakuDebug(this)
        }
    }

    private fun buildIjkDebugText(engine: IjkPlayerEngine): String {
        val snap = engine.debugSnapshot()
        val state =
            when (snap.playbackState) {
                Player.STATE_IDLE -> "IDLE"
                Player.STATE_BUFFERING -> "BUFFERING"
                Player.STATE_READY -> "READY"
                Player.STATE_ENDED -> "ENDED"
                else -> snap.playbackState.toString()
            }
        val resolution =
            if ((snap.videoWidth ?: 0) > 0 && (snap.videoHeight ?: 0) > 0) {
                "${snap.videoWidth}x${snap.videoHeight}"
            } else {
                "-"
            }
        val decoder =
            when (snap.videoDecoder) {
                tv.danmaku.ijk.media.player.IjkMediaPlayer.FFP_PROPV_DECODER_MEDIACODEC -> "MediaCodec"
                tv.danmaku.ijk.media.player.IjkMediaPlayer.FFP_PROPV_DECODER_AVCODEC -> "avcodec"
                else -> "-"
            }
        return buildString {
            appendLiveDebugHeader(this, state = state, isPlaying = snap.isPlaying, playWhenReady = snap.playWhenReady)
            append("pos=").append(snap.positionMs).append("ms")
            append(" buf=").append(snap.bufferedPositionMs).append("ms")
            append(" spd=").append(String.format(Locale.US, "%.2f", snap.playbackSpeed))
            append('\n')

            append("res=").append(resolution)
            append(" fps=").append(formatDebugFps(snap.fpsOutput ?: snap.fpsDecode) ?: "-")
            append(" br=").append(formatBitrateKbps(snap.bitRate.takeIf { it > 0L }))
            appendCdnHostLine(this)

            buildDebugDisplayText()?.let { disp ->
                append("disp=").append(disp)
                append('\n')
            }

            append("decoder=").append(decoder)
            if (snap.tcpSpeed > 0L) {
                append(" net=").append(String.format(Locale.US, "%.2f", snap.tcpSpeed * 8.0 / 1_000_000.0)).append("Mbps")
            }
            append(" vCache=").append(snap.videoCachedDurationMs.coerceAtLeast(0L)).append("ms")
            append(" aCache=").append(snap.audioCachedDurationMs.coerceAtLeast(0L)).append("ms")
            append('\n')

            appendDanmakuDebug(this)
        }
    }

    private fun appendLiveDebugHeader(sb: StringBuilder, state: String, isPlaying: Boolean, playWhenReady: Boolean) {
        val play = lastPlay
        sb.append("room=").append(realRoomId)
        sb.append(" qn=").append(play?.currentQn ?: 0)
        sb.append(" line=").append(session.lineOrder)
        sb.append(" state=").append(state)
        sb.append(" playing=").append(isPlaying)
        sb.append(" pwr=").append(playWhenReady)
        sb.append('\n')
    }

    private fun appendCdnHostLine(sb: StringBuilder) {
        val cdnHost = debug.videoTransferHost?.trim().takeIf { !it.isNullOrBlank() } ?: debug.cdnHost?.trim().takeIf { !it.isNullOrBlank() } ?: "-"
        if (cdnHost.length <= 42) {
            sb.append(" cdn=").append(cdnHost)
            sb.append('\n')
        } else {
            sb.append('\n')
            sb.append("cdn=").append(cdnHost)
            sb.append('\n')
        }
    }

    private fun appendLiveHlsDebug(sb: StringBuilder) {
        val info = liveHlsDebugInfo ?: return
        sb.append("hls=")
        var hasField = false
        info.lastSegmentSequence?.let {
            sb.append("seq=").append(it)
            hasField = true
        } ?: info.mediaSequence?.let {
            sb.append("seq=").append(it)
            hasField = true
        }
        info.targetDurationSec?.let {
            if (hasField) sb.append(' ')
            sb.append("td=").append(formatDebugSeconds(it)).append('s')
            hasField = true
        }
        info.lastSegmentUri?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let {
            if (hasField) sb.append(' ')
            sb.append("seg=").append(shortenDebugValue(it, maxChars = 24))
            hasField = true
        }
        if (info.segmentCount > 0) {
            if (hasField) sb.append(' ')
            sb.append("win=").append(info.segmentCount)
            hasField = true
        }
        if (!hasField) sb.append('-')
        sb.append('\n')

        if (!info.lastAuxRaw.isNullOrBlank()) {
            sb.append("aux=").append(shortenDebugValue(info.lastAuxRaw, maxChars = 48)).append('\n')
        }
        if (!info.mapUri.isNullOrBlank()) {
            sb.append("map=").append(shortenDebugValue(info.mapUri.substringAfterLast('/'), maxChars = 32)).append('\n')
        }
    }

    private fun appendDanmakuDebug(sb: StringBuilder) {
        runCatching { binding.danmakuView.getDebugStats() }.getOrNull()?.let { dm ->
            sb.append("dm=").append(if (dm.configEnabled) "on" else "off")
            sb.append(" fps=").append(String.format(Locale.US, "%.1f", dm.drawFps))
            sb.append(" act=").append(dm.lastFrameActive)
            sb.append(" pend=").append(dm.lastFramePending)
            sb.append(" hit=").append(dm.lastFrameCachedDrawn).append('/').append(dm.lastFrameActive)
            sb.append(" fb=").append(dm.lastFrameFallbackDrawn)
            sb.append(" q=").append(dm.queueDepth)
            if (dm.invalidateFull) {
                sb.append(" inv=full")
            } else {
                sb.append(" inv=").append(dm.invalidateTopPx).append('-').append(dm.invalidateBottomPx)
            }
        }
    }

    private fun startLiveWatchHeartbeatLoop() {
        if (BiliClient.prefs.privateViewing || lastLiveStatus != 1 || realRoomId <= 0L) return
        if (liveHeartbeatJob?.isActive == true) return
        val targetRoomId = realRoomId
        liveHeartbeatJob =
            lifecycleScope.launch {
                while (isActive && foreground && player?.isPlaying == true && realRoomId == targetRoomId && !BiliClient.prefs.privateViewing) {
                    delay(60_000L)
                    if (!isActive || !foreground || player?.isPlaying != true || realRoomId != targetRoomId || BiliClient.prefs.privateViewing) {
                        break
                    }
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        blbl.cat3399.core.api.BiliExtrasApi.liveRoomEntryAndHeartbeat(roomId = targetRoomId, isEntry = false)
                    }
                }
            }
    }

    private fun stopLiveWatchHeartbeatLoop() {
        liveHeartbeatJob?.cancel()
        liveHeartbeatJob = null
        liveOnlineRefreshJob?.cancel()
        liveOnlineRefreshJob = null
    }

    private fun startLiveOnlineRefreshLoop() {
        val targetRoomId = realRoomId.takeIf { it > 0L } ?: roomId
        if (targetRoomId <= 0L) return
        liveOnlineRefreshJob?.cancel()
        liveOnlineRefreshJob =
            lifecycleScope.launch {
                while (isActive && foreground && !isPlayerTeardownInProgress()) {
                    delay(30_000L)
                    if (!isActive || !foreground || isPlayerTeardownInProgress()) break
                    val activeRoom = realRoomId.takeIf { it > 0L } ?: roomId
                    if (activeRoom != targetRoomId) break
                    val info =
                        runCatching {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                BiliApi.liveRoomInfo(activeRoom)
                            }
                        }.getOrNull() ?: continue
                    if (activeRoom == (realRoomId.takeIf { it > 0L } ?: roomId)) {
                        currentLiveOnlineCount = info.online
                        updateLiveOnlineCountUi()
                    }
                }
            }
    }

    private fun updateLiveOnlineCountUi() {
        if (!::binding.isInitialized) return
        val countText =
            if (currentLiveOnlineCount > 0L) {
                blbl.cat3399.core.util.Format.count(currentLiveOnlineCount)
            } else {
                "-"
            }
        binding.tvOnline.text = getString(blbl.cat3399.R.string.player_online_count, countText)
        updateLivePersistentOnlineCountUi()
    }

    private fun updateLivePersistentOnlineCountUi() {
        if (!::binding.isInitialized) return
        val showOverlay = controlsVisible || binding.settingsPanel.visibility == View.VISIBLE || PopupHost.peek(this)?.hasModalView() == true
        val show =
            BiliClient.prefs.playerPersistentOnlineCountEnabled &&
                currentLiveOnlineCount > 0L &&
                !showOverlay
        binding.tvPersistentOnline.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        val countText = blbl.cat3399.core.util.Format.count(currentLiveOnlineCount)
        binding.tvPersistentOnline.text = getString(blbl.cat3399.R.string.player_online_count, countText)
    }

    private fun applyLiveVideoDisplayLayout() {
        if (!::binding.isInitialized) return
        val resizeMode = blbl.cat3399.feature.player.PlayerVideoResizeMode.fromPrefValue(BiliClient.prefs.playerVideoResizeMode)
        binding.playerView.resizeMode = resizeMode.aspectResizeMode
        binding.ijkAspect.setResizeMode(resizeMode.aspectResizeMode)
        val ratio = blbl.cat3399.feature.player.computeDisplayAspectRatio(currentLiveVideoWidth, currentLiveVideoHeight)
        if (ratio <= 0f) return
        if (player?.kind == PlayerEngineKind.IjkPlayer) {
            binding.ijkAspect.setAspectRatio(ratio)
            binding.ijkAspect.requestLayout()
        } else {
            val contentFrame = binding.playerView.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
            if (contentFrame != null) {
                contentFrame.setResizeMode(resizeMode.aspectResizeMode)
                contentFrame.setAspectRatio(ratio)
                contentFrame.requestLayout()
            }
        }
    }

    private fun showLiveVideoResizeModeDialog() {
        val options = blbl.cat3399.feature.player.PlayerVideoResizeMode.entries
        val current = blbl.cat3399.feature.player.PlayerVideoResizeMode.fromPrefValue(BiliClient.prefs.playerVideoResizeMode)
        val checked = options.indexOf(current).coerceAtLeast(0)
        AppPopup.singleChoice(
            context = this,
            title = "画面比例",
            items = options.map { it.label },
            checkedIndex = checked,
        ) { which, _ ->
            val picked = options.getOrNull(which) ?: blbl.cat3399.feature.player.PlayerVideoResizeMode.FIT
            BiliClient.prefs.playerVideoResizeMode = picked.prefValue
            applyLiveVideoDisplayLayout()
            refreshSettings()
        }
    }

    private fun reportLiveRoomEntry(roomId: Long) {
        if (BiliClient.prefs.privateViewing) return
        if (roomId <= 0L || lastLiveStatus != 1) return
        if (liveEntryReportedRoomId == roomId) return
        liveEntryReportedRoomId = roomId
        lifecycleScope.launch {
            runCatching { BiliApi.liveRoomEntryAction(roomId) }
                .onSuccess { AppLog.d("LiveReport", "entry ok room=$roomId") }
                .onFailure { t ->
                    if (t is CancellationException) throw t
                    if (liveEntryReportedRoomId == roomId) liveEntryReportedRoomId = 0L
                    AppLog.w("LiveReport", "entry failed room=$roomId", t)
                }
        }
    }

    private fun updateDebugVideoStatsFromCounters(exo: ExoPlayer) {
        val nowMs = SystemClock.elapsedRealtime()
        val counters = exo.videoDecoderCounters ?: return
        counters.ensureUpdated()
        debug.droppedFramesTotal = maxOf(debug.droppedFramesTotal, counters.droppedBufferCount.toLong())

        val count = counters.renderedOutputBufferCount
        val lastCount = debug.renderedFramesLastCount
        val lastAt = debug.renderedFramesLastAtMs
        debug.renderedFramesLastCount = count
        debug.renderedFramesLastAtMs = nowMs

        if (lastCount == null || lastAt == null) return
        val deltaMs = nowMs - lastAt
        val deltaFrames = count - lastCount
        if (deltaMs <= 0L || deltaMs > 10_000L) return
        if (deltaFrames <= 0) return
        val instantFps = (deltaFrames * 1000f) / deltaMs.toFloat()
        debug.renderFps = debug.renderFps?.let { it * 0.7f + instantFps * 0.3f } ?: instantFps
    }

    private fun buildDebugResolutionText(exo: ExoPlayer, trackFormat: Format?): String {
        val videoSize = exo.videoSize
        val width = videoSize.width.takeIf { it > 0 } ?: debug.videoInputWidth ?: 0
        val height = videoSize.height.takeIf { it > 0 } ?: debug.videoInputHeight ?: 0
        if (width > 0 && height > 0) return "${width}x${height}"
        val trackWidth = trackFormat?.width?.takeIf { it > 0 } ?: 0
        val trackHeight = trackFormat?.height?.takeIf { it > 0 } ?: 0
        return if (trackWidth > 0 && trackHeight > 0) "${trackWidth}x${trackHeight}" else "-"
    }

    private fun pickSelectedVideoFormat(exo: ExoPlayer): Format? {
        val tracks = exo.currentTracks
        for (group in tracks.groups) {
            if (!group.isSelected) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSelected(i)) continue
                val format = group.getTrackFormat(i)
                val mime = format.sampleMimeType ?: ""
                if (mime.startsWith("video/")) return format
            }
        }
        return null
    }

    private fun formatDebugFps(fps: Float?): String? {
        val value = fps?.takeIf { it > 0f } ?: return null
        val rounded = value.roundToInt().toFloat()
        return if (abs(value - rounded) < 0.05f) rounded.toInt().toString() else String.format(Locale.US, "%.1f", value)
    }

    private fun formatDebugSeconds(seconds: Double): String {
        val rounded = seconds.roundToInt().toDouble()
        return if (abs(seconds - rounded) < 0.01) rounded.toInt().toString() else String.format(Locale.US, "%.2f", seconds)
    }

    private fun formatBitrateKbps(bps: Long?): String {
        val value = bps?.takeIf { it > 0L } ?: return "-"
        return String.format(Locale.US, "%.1fkbps", value / 1000.0)
    }

    private fun shortenDebugValue(value: String, maxChars: Int): String {
        val text = value.trim()
        if (text.length <= maxChars) return text
        return text.take(maxChars - 1) + "…"
    }

    private fun buildDebugDisplayText(): String? {
        val display = binding.root.display ?: return null
        val hz = display.refreshRate.takeIf { it > 0f }
        if (Build.VERSION.SDK_INT < 23) {
            return hz?.let { String.format(Locale.US, "%.0fHz", it) } ?: "-"
        }
        val mode = display.mode
        val w = mode.physicalWidth.takeIf { it > 0 } ?: 0
        val h = mode.physicalHeight.takeIf { it > 0 } ?: 0
        val mhz = mode.refreshRate.takeIf { it > 0f } ?: hz
        val hzText = mhz?.let { String.format(Locale.US, "%.0fHz", it) } ?: "-"
        if (w <= 0 || h <= 0) return hzText
        return "${w}x${h}@${hzText}"
    }

    private fun liveQnLabel(qn: Int, play: BiliApi.LivePlayUrl?): String {
        val fromApi = play?.qnDesc?.get(qn)?.takeIf { it.isNotBlank() }
        if (fromApi != null) return fromApi
        return when (qn) {
            30000 -> "杜比"
            20000 -> "4K"
            10000 -> "原画"
            400 -> "蓝光"
            250 -> "超清"
            150 -> "高清"
            80 -> "流畅"
            else -> qn.toString()
        }
    }

    private fun LiveSession.toEngineSwitchJsonString(): String {
        return JSONObject().apply {
            put("v", 1)
            put("engineKind", engineKind.prefValue)
            put("targetQn", targetQn)
            put("lineOrder", lineOrder)
            put("originFailCount", originFailCount)
            put("highBitrateEnabled", highBitrateEnabled)
            put("danmakuEnabled", danmaku.enabled)
            put("danmakuOpacity", danmaku.opacity.toDouble())
            put("danmakuTextSizeSp", danmaku.textSizeSp.toDouble())
            put("danmakuFontWeight", danmaku.fontWeight.prefValue)
            put("danmakuStrokeWidthPx", danmaku.strokeWidthPx)
            put("danmakuSpeedLevel", danmaku.speedLevel)
            put("danmakuArea", danmaku.area.toDouble())
            put("danmakuLaneDensity", danmaku.laneDensity.prefValue)
            put("debugEnabled", debugEnabled)
        }.toString()
    }

    private fun LiveSession.restoreFromEngineSwitchJsonString(raw: String): LiveSession {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return this

        fun optFloat(key: String, fallback: Float): Float {
            val value = obj.optDouble(key, fallback.toDouble()).toFloat()
            if (!value.isFinite()) return fallback
            return value
        }

        fun optInt(key: String, fallback: Int): Int {
            return obj.optInt(key, fallback)
        }

        fun normalizeDanmakuStrokeWidthPx(value: Int): Int {
            return when {
                value <= 1 -> 0
                value <= 3 -> 2
                value <= 5 -> 4
                else -> 6
            }
        }

        val restoredEngineKind = PlayerEngineKind.fromPrefValue(obj.optString("engineKind", engineKind.prefValue))
        val restoredTargetQn = optInt("targetQn", targetQn).takeIf { it > 0 } ?: targetQn
        val restoredLineOrder = optInt("lineOrder", lineOrder).takeIf { it > 0 } ?: lineOrder
        val restoredOriginFailCount = optInt("originFailCount", originFailCount).coerceAtLeast(0)
        val restoredHighBitrateEnabled = obj.optBoolean("highBitrateEnabled", highBitrateEnabled)
        val restoredDanmakuEnabled = obj.optBoolean("danmakuEnabled", danmaku.enabled)
        val restoredDanmakuOpacity = optFloat("danmakuOpacity", danmaku.opacity).coerceIn(0.05f, 1.0f)
        val restoredDanmakuTextSizeSp = optFloat("danmakuTextSizeSp", danmaku.textSizeSp).coerceIn(10f, 60f)
        val restoredDanmakuFontWeight = DanmakuFontWeight.fromPrefValue(obj.optString("danmakuFontWeight", danmaku.fontWeight.prefValue))
        val restoredDanmakuStrokeWidthPx = normalizeDanmakuStrokeWidthPx(optInt("danmakuStrokeWidthPx", danmaku.strokeWidthPx))
        val restoredDanmakuSpeedLevel = optInt("danmakuSpeedLevel", danmaku.speedLevel).coerceIn(1, 10)
        val restoredDanmakuArea = AppPrefs.normalizeLegacyDanmakuAreaCompat(optFloat("danmakuArea", danmaku.area))
        val restoredDanmakuLaneDensity = DanmakuLaneDensity.fromPrefValue(obj.optString("danmakuLaneDensity", danmaku.laneDensity.prefValue))
        val restoredDebugEnabled = obj.optBoolean("debugEnabled", debugEnabled)

        return copy(
            engineKind = restoredEngineKind,
            targetQn = restoredTargetQn,
            lineOrder = restoredLineOrder,
            originFailCount = restoredOriginFailCount,
            highBitrateEnabled = restoredHighBitrateEnabled,
            danmaku =
                danmaku.copy(
                    enabled = restoredDanmakuEnabled,
                    opacity = restoredDanmakuOpacity,
                    textSizeSp = restoredDanmakuTextSizeSp,
                    fontWeight = restoredDanmakuFontWeight,
                    strokeWidthPx = restoredDanmakuStrokeWidthPx,
                    speedLevel = restoredDanmakuSpeedLevel,
                    area = restoredDanmakuArea,
                    laneDensity = restoredDanmakuLaneDensity,
                ),
            debugEnabled = restoredDebugEnabled,
        )
    }

    private data class LiveSession(
        val engineKind: PlayerEngineKind = PlayerEngineKind.fromPrefValue(BiliClient.prefs.playerEngineKind),
        val targetQn: Int = LIVE_QN_ORIGINAL,
        val lineOrder: Int = 1,
        val originFailCount: Int = 0,
        val highBitrateEnabled: Boolean = BiliClient.prefs.liveHighBitrateEnabled,
        val danmaku: DanmakuSessionSettings =
            DanmakuSessionSettings(
                enabled = BiliClient.prefs.danmakuEnabled,
                opacity = BiliClient.prefs.danmakuOpacity,
                textSizeSp = BiliClient.prefs.danmakuTextSizeSp,
                fontWeight = DanmakuFontWeight.fromPrefValue(BiliClient.prefs.danmakuFontWeight),
                strokeWidthPx = BiliClient.prefs.danmakuStrokeWidthPx,
                speedLevel = BiliClient.prefs.danmakuSpeed,
                area = BiliClient.prefs.danmakuArea,
                laneDensity = DanmakuLaneDensity.fromPrefValue(BiliClient.prefs.danmakuLaneDensity),
            ),
        val debugEnabled: Boolean = BiliClient.prefs.playerDebugEnabled,
    )

    companion object {
        const val EXTRA_ROOM_ID = "room_id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_UNAME = "uname"

        private const val EXTRA_ENGINE_SWITCH_SESSION_JSON = "engine_switch_session_json"
        private const val EXTRA_CONTROLS = "live_controls"
        private const val STATE_PLAY = "play"
        private const val STATE_AUDIO_ONLY = "audio_only"
        private const val STATE_TIMER_MINUTES = "timer_minutes"
        private const val STATE_TIMER_DEADLINE = "timer_deadline"
        private const val LIVE_QN_ORIGINAL = 10_000

        private const val AUTO_HIDE_MS = 4_000L
        private const val SEEK_HINT_HIDE_DELAY_MS = 900L
        // Temporary visual review hook. Remove after the SuperChat design is approved.
        private const val TEMPORARY_SUPER_CHAT_PREVIEW_ENABLED = false
        private const val TEMPORARY_SUPER_CHAT_DURATION_SECONDS = 5L
        private const val TEMPORARY_SUPER_CHAT_EXPIRY_SECONDS = 5 * 60L
        private const val BACK_DOUBLE_PRESS_WINDOW_MS = 2_500L
        private const val ORIGIN_FAIL_BEFORE_SIGNED = 2
        private const val BEHIND_LIVE_WINDOW_RECOVER_WINDOW_MS = 15_000L
        private const val BEHIND_LIVE_WINDOW_RECOVER_MIN_INTERVAL_MS = 1_200L
        private const val BEHIND_LIVE_WINDOW_MAX_RECOVERS = 2
    }
}
