@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package blbl.cat3399.feature.player

import android.content.Intent
import android.text.InputType
import android.util.TypedValue
import android.view.View
import androidx.lifecycle.lifecycleScope
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import androidx.recyclerview.widget.RecyclerView
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import blbl.cat3399.R
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.prefs.AppPrefs
import blbl.cat3399.core.prefs.PlayerPlaybackModes
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.feature.player.danmaku.DanmakuFontWeight
import blbl.cat3399.feature.player.danmaku.DanmakuLaneDensity
import blbl.cat3399.feature.player.danmaku.DanmakuLocalRules
import blbl.cat3399.feature.player.danmaku.DanmakuSessionSettings
import blbl.cat3399.feature.player.danmaku.DanmakuSubtitleProtection
import blbl.cat3399.feature.player.engine.BlblPlayerEngine
import blbl.cat3399.feature.player.engine.ExoPlayerEngine
import blbl.cat3399.feature.player.engine.IjkPlayerPluginUi
import blbl.cat3399.feature.player.engine.PlayerEngineKind
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import java.util.Locale

internal object PlayerSettingKeys {
    const val PLAYER_ENGINE = "player_engine"
    const val RESOLUTION = "resolution"
    const val AUDIO_TRACK = "audio_track"
    const val CODEC = "codec"
    const val PLAYBACK_SPEED = "playback_speed"
    const val VIDEO_RESIZE_MODE = "video_resize_mode"
    const val AUDIO_BALANCE = "audio_balance"
    const val AUDIO_ONLY = "audio_only"
    const val AI_SUMMARY = "ai_summary"
    const val SLEEP_TIMER = "sleep_timer"
    const val AB_LOOP = "ab_loop"
    const val PLAYBACK_MODE = "playback_mode"
    const val CHAPTERS = "chapters"
    const val JUMP_TO = "jump_to"
    const val BOOKMARKS = "bookmarks"
    const val PROGRESS_QR = "progress_qr"
    const val PHONE_REMOTE = "phone_remote"
    const val HIGHLIGHTS = "highlights"
    const val SUBTITLE_MENU = "subtitle_menu"
    const val SUBTITLE_ENABLED = "subtitle_enabled"
    const val SUBTITLE_LANG = "subtitle_lang"
    const val SUBTITLE_LIST = "subtitle_list"
    const val SUBTITLE_TEXT_SIZE = "subtitle_text_size"
    const val SUBTITLE_BOTTOM_PADDING = "subtitle_bottom_padding"
    const val SUBTITLE_BACKGROUND_OPACITY = "subtitle_background_opacity"
    const val SUBTITLE_TEXT_COLOR = "subtitle_text_color"
    const val SUBTITLE_EDGE_TYPE = "subtitle_edge_type"
    const val DANMAKU_MENU = "danmaku_menu"
    const val DANMAKU_ENABLED = "danmaku_enabled"
    const val DANMAKU_LIST = "danmaku_list"
    const val DANMAKU_SPEED = "danmaku_speed"
    const val DANMAKU_OPACITY = "danmaku_opacity"
    const val DANMAKU_TEXT_SIZE = "danmaku_text_size"
    const val DANMAKU_AREA = "danmaku_area"
    const val DANMAKU_STROKE_WIDTH = "danmaku_stroke_width"
    const val DANMAKU_FONT_WEIGHT = "danmaku_font_weight"
    const val DANMAKU_LANE_DENSITY = "danmaku_lane_density"
    const val DANMAKU_LOCAL_KEYWORDS = "danmaku_local_keywords"
    const val DANMAKU_MAX_VISIBLE = "danmaku_max_visible"
    const val DANMAKU_SUBTITLE_PROTECTION = "danmaku_subtitle_protection"
    const val DANMAKU_SAVE_DISPLAY = "danmaku_save_display"
    const val DANMAKU_FOLLOW_BILI_SHIELD = "danmaku_follow_bili_shield"
    const val DANMAKU_SHOW_HIGH_LIKE_ICON = "danmaku_show_high_like_icon"
    const val DANMAKU_AI_SHIELD_ENABLED = "danmaku_ai_shield_enabled"
    const val DANMAKU_AI_SHIELD_LEVEL = "danmaku_ai_shield_level"
    const val DANMAKU_ALLOW_SCROLL = "danmaku_allow_scroll"
    const val DANMAKU_ALLOW_TOP = "danmaku_allow_top"
    const val DANMAKU_ALLOW_BOTTOM = "danmaku_allow_bottom"
    const val DANMAKU_ALLOW_COLOR = "danmaku_allow_color"
    const val DANMAKU_ALLOW_SPECIAL = "danmaku_allow_special"
    const val DEBUG_INFO = "debug_info"
    const val PERSISTENT_BOTTOM_PROGRESS = "persistent_bottom_progress"
    const val PERSISTENT_CLOCK = "persistent_clock"
    const val PERSISTENT_ONLINE_COUNT = "persistent_online_count"
}

internal enum class PlayerSettingsMenu {
    ROOT,
    SUBTITLE,
    DANMAKU,
}

private fun settingItem(
    key: String,
    title: String,
    subtitle: String? = null,
): PlayerSettingsAdapter.SettingItem = PlayerSettingsAdapter.SettingItem(key = key, title = title, subtitle = subtitle)

private fun Boolean.switchText(): String = if (this) "开" else "关"

private fun PlayerActivity.shouldPersistPlayerSettingsToGlobal(): Boolean = BiliClient.prefs.playerSettingsApplyToGlobal

internal fun <T> PlayerActivity.applySessionSettingValue(
    value: T,
    updateSession: PlayerSessionSettings.(T) -> PlayerSessionSettings,
    syncToGlobal: AppPrefs.(T) -> Unit = {},
    afterApplied: PlayerActivity.(T) -> Unit = {},
    refreshSettingsPanel: Boolean = true,
) {
    session = session.updateSession(value)
    if (shouldPersistPlayerSettingsToGlobal()) {
        BiliClient.prefs.syncToGlobal(value)
    }
    afterApplied(value)
    if (refreshSettingsPanel) {
        refreshSettingsPanel()
    }
}

internal fun <T> PlayerActivity.applyDanmakuSettingValue(
    value: T,
    updateDanmaku: DanmakuSessionSettings.(T) -> DanmakuSessionSettings,
    syncToGlobal: AppPrefs.(T) -> Unit = {},
    afterApplied: PlayerActivity.(T) -> Unit = {},
    refreshSettingsPanel: Boolean = true,
) {
    applySessionSettingValue(
        value = value,
        updateSession = { nextValue -> copy(danmaku = danmaku.updateDanmaku(nextValue)) },
        syncToGlobal = syncToGlobal,
        afterApplied = afterApplied,
        refreshSettingsPanel = refreshSettingsPanel,
    )
}

internal fun PlayerActivity.toggleSessionSettingFlag(
    current: Boolean,
    updateSession: PlayerSessionSettings.(Boolean) -> PlayerSessionSettings,
    syncToGlobal: AppPrefs.(Boolean) -> Unit = {},
    afterApplied: PlayerActivity.(Boolean) -> Unit = {},
    refreshSettingsPanel: Boolean = true,
) {
    applySessionSettingValue(
        value = !current,
        updateSession = updateSession,
        syncToGlobal = syncToGlobal,
        afterApplied = afterApplied,
        refreshSettingsPanel = refreshSettingsPanel,
    )
}

internal fun PlayerActivity.toggleDanmakuReloadSettingFlag(
    current: Boolean,
    updateDanmaku: DanmakuSessionSettings.(Boolean) -> DanmakuSessionSettings,
    syncToGlobal: AppPrefs.(Boolean) -> Unit = {},
) {
    applyDanmakuSettingValue(
        value = !current,
        updateDanmaku = updateDanmaku,
        syncToGlobal = syncToGlobal,
        afterApplied = { reloadDanmakuForCurrentSession() },
    )
}

private fun PlayerActivity.persistResolutionPreference(prefs: AppPrefs, qn: Int) {
    if (isPgcLikePlayback()) {
        prefs.playerPreferredQnPgc = qn
        return
    }
    when (currentVideoIsPortrait) {
        true -> prefs.playerPreferredQnPortrait = qn
        false -> prefs.playerPreferredQn = qn
        null -> Unit
    }
}

internal fun PlayerActivity.defaultSubtitleLangCode(): String {
    return BiliClient.prefs.subtitlePreferredLang
        .trim()
        .ifBlank { "auto" }
}

internal fun PlayerActivity.selectedResolutionQn(): Int {
    return session.actualQn.takeIf { it > 0 }
        ?: session.targetQn.takeIf { it > 0 }
        ?: session.preferredQn
}

internal fun PlayerActivity.selectedAudioTrackId(): Int {
    return session.actualAudioId.takeIf { it > 0 }
        ?: session.targetAudioId.takeIf { it > 0 }
        ?: session.preferAudioId
}

internal fun PlayerActivity.resolvedSubtitleLangCode(): String {
    return (session.subtitleLangOverride ?: defaultSubtitleLangCode())
        .trim()
        .ifBlank { "auto" }
}

internal fun PlayerActivity.confirmResolutionSetting(qn: Int) {
    if (pendingResolutionSuccessHintQn != qn || qn <= 0) return
    pendingResolutionSuccessHintQn = null
    if (shouldPersistPlayerSettingsToGlobal()) {
        persistResolutionPreference(BiliClient.prefs, qn)
        session = session.copy(preferredQn = qn, targetQn = 0)
    }
    showSeekHint("已切换到 ${qnLabel(qn)}", hold = false)
}

internal fun PlayerActivity.applyResolutionSetting(qn: Int) {
    val engine = player
    session = session.copy(targetQn = if (qn == session.preferredQn) 0 else qn)
    pendingResolutionSuccessHintQn = qn
    AppLog.i(
        "QualitySwitch",
        "request qn=$qn actual=${session.actualQn} target=${session.targetQn} preferred=${session.preferredQn} " +
            "engine=${engine?.kind?.prefValue ?: "null"} seamlessSource=${engine?.isSeamlessQualitySource == true} " +
            "prefEnabled=${session.seamlessQualitySwitchEnabled} runtimeDisabled=$seamlessQualitySwitchDisabledForPlayback " +
            "pos=${engine?.currentPosition ?: -1L} buffered=${engine?.bufferedPosition ?: -1L}",
    )
    val accepted = !initialSourcePending && !streamReload.isRunning && engine?.selectVideoQuality(qn) == true
    AppLog.i("QualitySwitch", "selection result qn=$qn accepted=$accepted seamlessSource=${engine?.isSeamlessQualitySource == true}")
    if (accepted) {
        if (session.actualQn == qn) confirmResolutionSetting(qn)
    } else {
        // A timed-out index or an unsupported codec can still be playable after re-selection.
        reloadStream(keepPosition = true, reason = "quality_select_rejected_qn_$qn")
    }
    refreshSettingsPanel()
}

internal fun PlayerActivity.applyAudioTrackSetting(id: Int) {
    session =
        if (shouldPersistPlayerSettingsToGlobal()) {
            session.copy(preferAudioId = id, targetAudioId = 0)
        } else if (id == session.preferAudioId) {
            session.copy(targetAudioId = 0)
        } else {
            session.copy(targetAudioId = id)
        }
    if (shouldPersistPlayerSettingsToGlobal()) {
        BiliClient.prefs.playerPreferredAudioId = id
    }
    reloadStream(keepPosition = true)
    refreshSettingsPanel()
}

internal fun PlayerActivity.applyPlaybackModeSetting(
    pickedCode: String,
    engine: BlblPlayerEngine,
) {
    val normalized = PlayerPlaybackModes.normalize(pickedCode)
    val defaultCode =
        if (shouldPersistPlayerSettingsToGlobal() && !isPgcLikePlayback()) {
            normalized
        } else {
            defaultPlaybackModeCode()
        }
    session =
        if (normalized == defaultCode) {
            session.copy(playbackModeOverride = null)
        } else {
            session.copy(playbackModeOverride = normalized)
        }
    if (shouldPersistPlayerSettingsToGlobal()) {
        BiliClient.prefs.playerPlaybackMode = normalized
    }
    applyPlaybackMode(engine)
    updatePlaylistControls()
    refreshSettingsPanel()
}

private fun PlayerActivity.applyPlayerEngineSetting(picked: PlayerEngineKind) {
    applySessionSettingValue(
        value = picked,
        updateSession = { copy(engineKind = it) },
        syncToGlobal = { playerEngineKind = it.prefValue },
        afterApplied = { restartForEngineSwitch(it) },
        refreshSettingsPanel = false,
    )
}

internal fun PlayerActivity.applySubtitleEnabledSetting(
    enabled: Boolean,
    exo: ExoPlayer,
) {
    applySessionSettingValue(
        value = enabled,
        updateSession = { copy(subtitleEnabled = it) },
        syncToGlobal = { subtitleEnabledDefault = it },
        afterApplied = {
            applySubtitleEnabled(exo)
            updateSubtitleButton()
            binding.danmakuView.invalidate()
        },
    )
}

internal fun PlayerActivity.applySubtitleLanguageSetting(
    pickedCode: String,
    exo: ExoPlayer,
) {
    val normalized = pickedCode.trim().ifBlank { "auto" }
    val detail = currentVideoDetail ?: return
    val request = subtitleRequest()
    val picked = selectSubtitle(subtitleItems, normalized) ?: return
    fun saveLanguage() {
        val persist = shouldPersistPlayerSettingsToGlobal()
        val useDefault = persist || normalized.equals(defaultSubtitleLangCode(), ignoreCase = true)
        session = session.copy(subtitleLangOverride = if (useDefault) null else normalized)
        if (persist) BiliClient.prefs.subtitlePreferredLang = normalized
    }
    if (initialSourcePending) {
        AppToast.show(this, "正在加载视频，请稍后再试")
        return
    }
    subtitleLoadJob?.cancel()
    if (!session.subtitleEnabled || subtitleConfig?.language.equals(picked.lan, ignoreCase = true)) {
        if (!subtitleConfig?.language.equals(picked.lan, ignoreCase = true)) {
            // Enabling later must attach the newly selected track, not unmute the old one.
            subtitleAvailabilityKnown = false
            subtitleAvailable = false
            subtitleConfig = null
            updateSubtitleButton()
        }
        saveLanguage()
        refreshSettingsPanel()
        return
    }
    subtitleLoadJob = lifecycleScope.launch {
        val prepared = prepareSubtitleConfig(
            detail, request.media.bvid, request.media.cid, currentAid, trace, request, language = normalized,
        )
        if (!session.subtitleEnabled || !request.isCurrent(this@applySubtitleLanguageSetting) ||
            (player as? ExoPlayerEngine)?.exoPlayer !== exo
        ) return@launch
        if (prepared.config == null || prepared.config.language != picked.lan) {
            AppToast.show(this@applySubtitleLanguageSetting, "字幕加载失败")
            return@launch
        }
        if (!applyPreparedSubtitles(prepared)) return@launch
        saveLanguage()
        applySubtitleEnabled(exo)
        updateSubtitleButton()
        refreshSettingsPanel()
        reloadStream(keepPosition = true, resetConstraints = false, reason = "subtitle_language")
    }
}

internal fun PlayerActivity.applyDanmakuEnabledSetting(enabled: Boolean) {
    applyDanmakuSettingValue(
        value = enabled,
        updateDanmaku = { copy(enabled = it) },
        syncToGlobal = { danmakuEnabled = it },
        afterApplied = { nextEnabled ->
            binding.danmakuView.invalidate()
            updateDanmakuButton()
            if (nextEnabled) {
                val positionMs = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
                requestDanmakuSegmentsForPosition(positionMs, immediate = true)
            }
        },
    )
}

internal fun PlayerActivity.showSleepTimerDialog() {
    showSettingsChoiceDialog(
        title = "定时暂停",
        options = SleepOption.entries,
        checkedIndex = sleepTimer.option.ordinal,
        label = { it.label },
    ) { configureSleepTimer(it) }
}

internal fun PlayerActivity.handleSettingsItemClick(item: PlayerSettingsAdapter.SettingItem) {
    when (item.key) {
        PlayerSettingKeys.PLAYER_ENGINE -> showPlayerEngineDialog()
        PlayerSettingKeys.RESOLUTION -> showResolutionDialog()
        PlayerSettingKeys.AUDIO_TRACK -> showAudioDialog()
        PlayerSettingKeys.CODEC -> showCodecDialog()
        PlayerSettingKeys.PLAYBACK_SPEED -> showSpeedDialog()
        PlayerSettingKeys.AUDIO_BALANCE -> showAudioBalanceDialog()
        PlayerSettingKeys.AUDIO_ONLY -> audioOnlyController.showDialog()
        PlayerSettingKeys.AI_SUMMARY -> showAiSummaryDialog()
        PlayerSettingKeys.SLEEP_TIMER -> showSleepTimerDialog()
        PlayerSettingKeys.PLAYBACK_MODE -> showPlaybackModeDialog()
        PlayerSettingKeys.AB_LOOP -> showPlaybackLoopDialog()
        PlayerSettingKeys.HIGHLIGHTS -> showHighlightsDialog()
        PlayerSettingKeys.CHAPTERS -> showChaptersDialog()
        PlayerSettingKeys.JUMP_TO -> showTimeJump()
        PlayerSettingKeys.BOOKMARKS -> showTimeBookmarks()
        PlayerSettingKeys.PROGRESS_QR -> showProgressQr()
        PlayerSettingKeys.PHONE_REMOTE -> showPhoneRemote()
        PlayerSettingKeys.SUBTITLE_LIST -> subtitleBrowser.show(this) {
            restoreSettingsPanelFocusByKey(PlayerSettingKeys.SUBTITLE_LIST)
        }
        PlayerSettingKeys.SUBTITLE_MENU -> showSubtitleSettingsMenu()
        PlayerSettingKeys.SUBTITLE_ENABLED -> {
            val exo = (player as? ExoPlayerEngine)?.exoPlayer
            if (exo == null) {
                AppToast.show(this, "当前播放器内核不支持字幕")
                return
            }
            toggleSubtitles(exo)
        }

        PlayerSettingKeys.SUBTITLE_LANG -> showSubtitleLangDialog()
        PlayerSettingKeys.SUBTITLE_TEXT_SIZE -> showSubtitleTextSizeDialog()
        PlayerSettingKeys.SUBTITLE_BOTTOM_PADDING -> showSubtitleBottomPaddingDialog()
        PlayerSettingKeys.SUBTITLE_BACKGROUND_OPACITY -> showSubtitleBackgroundOpacityDialog()
        PlayerSettingKeys.SUBTITLE_TEXT_COLOR -> showSubtitleTextColorDialog()
        PlayerSettingKeys.SUBTITLE_EDGE_TYPE -> showSubtitleEdgeTypeDialog()
        PlayerSettingKeys.DANMAKU_MENU -> showDanmakuSettingsMenu()
        PlayerSettingKeys.DANMAKU_ENABLED -> setDanmakuEnabled(!session.danmaku.enabled)
        PlayerSettingKeys.DANMAKU_LIST -> subtitleBrowser.show(this, danmaku = true) {
            restoreSettingsPanelFocusByKey(PlayerSettingKeys.DANMAKU_LIST)
        }
        PlayerSettingKeys.DANMAKU_LOCAL_KEYWORDS -> showDanmakuKeywords()
        PlayerSettingKeys.DANMAKU_MAX_VISIBLE -> showDanmakuLimit()
        PlayerSettingKeys.DANMAKU_SUBTITLE_PROTECTION -> showDanmakuSubtitleProtection()
        PlayerSettingKeys.DANMAKU_SAVE_DISPLAY -> {
            val rules = session.danmaku.localRules
            BiliClient.prefs.danmakuMaxVisible = rules.maxVisible
            BiliClient.prefs.danmakuSubtitleProtection = rules.subtitleProtection.key
            AppToast.show(this, getString(R.string.vod_dm_saved))
        }

        PlayerSettingKeys.DANMAKU_SPEED -> showDanmakuSpeedDialog()
        PlayerSettingKeys.DANMAKU_OPACITY -> showDanmakuOpacityDialog()
        PlayerSettingKeys.DANMAKU_TEXT_SIZE -> showDanmakuTextSizeDialog()
        PlayerSettingKeys.DANMAKU_AREA -> showDanmakuAreaDialog()
        PlayerSettingKeys.DANMAKU_STROKE_WIDTH -> showDanmakuStrokeWidthDialog()
        PlayerSettingKeys.DANMAKU_FONT_WEIGHT -> showDanmakuFontWeightDialog()
        PlayerSettingKeys.DANMAKU_LANE_DENSITY -> showDanmakuLaneDensityDialog()
        PlayerSettingKeys.DANMAKU_FOLLOW_BILI_SHIELD ->
            toggleDanmakuReloadSettingFlag(
                current = session.danmaku.followBiliShield,
                updateDanmaku = { copy(followBiliShield = it) },
                syncToGlobal = { danmakuFollowBiliShield = it },
            )
        PlayerSettingKeys.DANMAKU_SHOW_HIGH_LIKE_ICON ->
            applyDanmakuSettingValue(
                value = !session.danmaku.showHighLikeIcon,
                updateDanmaku = { copy(showHighLikeIcon = it) },
                syncToGlobal = { danmakuShowHighLikeIcon = it },
                afterApplied = { binding.danmakuView.invalidate() },
            )
        PlayerSettingKeys.DANMAKU_AI_SHIELD_ENABLED ->
            toggleDanmakuReloadSettingFlag(
                current = session.danmaku.aiShieldEnabled,
                updateDanmaku = { copy(aiShieldEnabled = it) },
                syncToGlobal = { danmakuAiShieldEnabled = it },
            )
        PlayerSettingKeys.DANMAKU_AI_SHIELD_LEVEL -> showDanmakuAiShieldLevelDialog()
        PlayerSettingKeys.DANMAKU_ALLOW_SCROLL ->
            toggleDanmakuReloadSettingFlag(
                current = session.danmaku.allowScroll,
                updateDanmaku = { copy(allowScroll = it) },
                syncToGlobal = { danmakuAllowScroll = it },
            )
        PlayerSettingKeys.DANMAKU_ALLOW_TOP ->
            toggleDanmakuReloadSettingFlag(
                current = session.danmaku.allowTop,
                updateDanmaku = { copy(allowTop = it) },
                syncToGlobal = { danmakuAllowTop = it },
            )
        PlayerSettingKeys.DANMAKU_ALLOW_BOTTOM ->
            toggleDanmakuReloadSettingFlag(
                current = session.danmaku.allowBottom,
                updateDanmaku = { copy(allowBottom = it) },
                syncToGlobal = { danmakuAllowBottom = it },
            )
        PlayerSettingKeys.DANMAKU_ALLOW_COLOR ->
            toggleDanmakuReloadSettingFlag(
                current = session.danmaku.allowColor,
                updateDanmaku = { copy(allowColor = it) },
                syncToGlobal = { danmakuAllowColor = it },
            )
        PlayerSettingKeys.DANMAKU_ALLOW_SPECIAL ->
            toggleDanmakuReloadSettingFlag(
                current = session.danmaku.allowSpecial,
                updateDanmaku = { copy(allowSpecial = it) },
                syncToGlobal = { danmakuAllowSpecial = it },
            )
        PlayerSettingKeys.DEBUG_INFO ->
            toggleSessionSettingFlag(
                current = session.debugEnabled,
                updateSession = { copy(debugEnabled = it) },
                syncToGlobal = { playerDebugEnabled = it },
                afterApplied = { updateDebugOverlay() },
            )
        PlayerSettingKeys.PERSISTENT_BOTTOM_PROGRESS ->
            toggleSessionSettingFlag(
                current = session.persistentBottomProgressEnabled,
                updateSession = { copy(persistentBottomProgressEnabled = it) },
                syncToGlobal = { playerPersistentBottomProgressEnabled = it },
                afterApplied = { updatePersistentBottomProgressBarVisibility() },
            )

        PlayerSettingKeys.PERSISTENT_CLOCK -> {
            val appPrefs = BiliClient.prefs
            appPrefs.playerPersistentClockEnabled = !appPrefs.playerPersistentClockEnabled
            updateClockVisibility()
            refreshSettingsPanel()
        }

        PlayerSettingKeys.PERSISTENT_ONLINE_COUNT -> {
            val appPrefs = BiliClient.prefs
            appPrefs.playerPersistentOnlineCountEnabled = !appPrefs.playerPersistentOnlineCountEnabled
            updatePersistentOnlineCountUi()
            refreshSettingsPanel()
        }

        PlayerSettingKeys.VIDEO_RESIZE_MODE -> showVideoResizeModeDialog()

        else -> AppToast.show(this, "暂未实现：${item.title}")
    }
}

internal fun PlayerActivity.showSettingsRoot(focusKey: String? = null) {
    settingsPanelMenu = PlayerSettingsMenu.ROOT
    (binding.recyclerSettings.adapter as? PlayerSettingsAdapter)?.let { refreshSettings(it, focusKey) }
}

internal fun PlayerActivity.showSubtitleSettingsMenu() {
    settingsPanelMenu = PlayerSettingsMenu.SUBTITLE
    (binding.recyclerSettings.adapter as? PlayerSettingsAdapter)?.let {
        refreshSettings(it, PlayerSettingKeys.SUBTITLE_ENABLED)
    }
}

internal fun PlayerActivity.showDanmakuSettingsMenu() {
    settingsPanelMenu = PlayerSettingsMenu.DANMAKU
    (binding.recyclerSettings.adapter as? PlayerSettingsAdapter)?.let {
        refreshSettings(it, PlayerSettingKeys.DANMAKU_ENABLED)
    }
}

internal fun PlayerActivity.backFromSettingsSubmenu(): Boolean {
    return when (settingsPanelMenu) {
        PlayerSettingsMenu.SUBTITLE -> {
            showSettingsRoot(PlayerSettingKeys.SUBTITLE_MENU)
            true
        }

        PlayerSettingsMenu.DANMAKU -> {
            showSettingsRoot(PlayerSettingKeys.DANMAKU_MENU)
            true
        }

        PlayerSettingsMenu.ROOT -> false
    }
}

internal fun PlayerActivity.refreshSettings(
    adapter: PlayerSettingsAdapter,
    preferredFocusKey: String? = null,
) {
    val subtitleSupported = player?.capabilities?.subtitlesSupported == true
    val menu =
        when (settingsPanelMenu) {
            PlayerSettingsMenu.SUBTITLE -> {
                if (subtitleSupported) {
                    PlayerSettingsMenu.SUBTITLE
                } else {
                    settingsPanelMenu = PlayerSettingsMenu.ROOT
                    PlayerSettingsMenu.ROOT
                }
            }

            PlayerSettingsMenu.DANMAKU -> PlayerSettingsMenu.DANMAKU
            PlayerSettingsMenu.ROOT -> PlayerSettingsMenu.ROOT
        }
    val restoreFocusKey = preferredFocusKey ?: currentSettingsFocusKey()
    val items =
        when (menu) {
            PlayerSettingsMenu.ROOT -> buildRootSettingsItems(subtitleSupported = subtitleSupported)
            PlayerSettingsMenu.SUBTITLE -> buildSubtitleSettingsItems()
            PlayerSettingsMenu.DANMAKU -> buildDanmakuSettingsItems()
        }
    adapter.submit(
        items,
        onCommitted = {
            if (restoreFocusKey != null && restoreSettingsPanelFocusByKey(restoreFocusKey)) {
                return@submit
            }
            if (restoreFocusKey != null && isSettingsPanelVisible()) {
                focusSettingsPanel()
            }
        },
    )
}

private fun PlayerActivity.buildRootSettingsItems(
    subtitleSupported: Boolean,
): List<PlayerSettingsAdapter.SettingItem> {
    return listOfNotNull(
        settingItem(PlayerSettingKeys.RESOLUTION, "画质", resolutionSubtitle()),
        settingItem(PlayerSettingKeys.AUDIO_TRACK, "音质", audioSubtitle()),
        settingItem(PlayerSettingKeys.CODEC, "视频编码", session.preferCodec),
        settingItem(PlayerSettingKeys.PLAYBACK_SPEED, "播放速度", String.format(Locale.US, "%.2fx", session.playbackSpeed)),
        settingItem(
            PlayerSettingKeys.VIDEO_RESIZE_MODE,
            "画面比例",
            PlayerVideoResizeMode.fromPrefValue(BiliClient.prefs.playerVideoResizeMode).label,
        ),
        settingItem(PlayerSettingKeys.PLAYBACK_MODE, "播放模式", playbackModeSubtitle()),
        settingItem(PlayerSettingKeys.AB_LOOP, "A-B 片段循环", timeline.loop.status()),
        settingItem(PlayerSettingKeys.JUMP_TO, "跳到指定时间", "时 · 分 · 秒"),
        timeline.chapters.size.takeIf { it > 0 }?.let {
            settingItem(PlayerSettingKeys.CHAPTERS, "视频章节", if (timeline.chaptersFromDescription) "简介 · ${it} 章" else "${it} 章")
        },
        currentHighlightPositions().size.takeIf { it > 0 }?.let { settingItem(PlayerSettingKeys.HIGHLIGHTS, "精彩时刻", "${it} 处") },
        subtitleSupported.takeIf { it }?.let { settingItem(PlayerSettingKeys.SUBTITLE_MENU, "字幕设置", ">") },
        if (!subtitleSupported) subtitleListItem() else null,
        settingItem(PlayerSettingKeys.DANMAKU_MENU, "弹幕设置", ">"),
        settingItem(PlayerSettingKeys.AUDIO_BALANCE, "音量均衡", session.audioBalanceLevel.label),
        settingItem(PlayerSettingKeys.AUDIO_ONLY, "听视频（纯音频）", audioOnlyController.statusLabel()),
        settingItem(PlayerSettingKeys.AI_SUMMARY, "AI 视频总结", "要点 · 选中空降"),
        settingItem(PlayerSettingKeys.BOOKMARKS, "时间书签", "保存 · 备注 · 跳转"),
        settingItem(PlayerSettingKeys.PROGRESS_QR, "手机扫码打开", "带播放时间"),
        settingItem(PlayerSettingKeys.PHONE_REMOTE, "手机遥控", if (phoneRemote.connected) "已连接 · 断开" else "扫码配对"),
        settingItem(PlayerSettingKeys.SLEEP_TIMER, "定时暂停", sleepTimer.status(android.os.SystemClock.elapsedRealtime())),
        settingItem(
            PlayerSettingKeys.PERSISTENT_BOTTOM_PROGRESS,
            "底部常驻进度条",
            session.persistentBottomProgressEnabled.switchText(),
        ),
        settingItem(
            PlayerSettingKeys.PERSISTENT_CLOCK,
            "常驻时间显示",
            BiliClient.prefs.playerPersistentClockEnabled.switchText(),
        ),
        settingItem(
            PlayerSettingKeys.PERSISTENT_ONLINE_COUNT,
            "常驻观看人数",
            BiliClient.prefs.playerPersistentOnlineCountEnabled.switchText(),
        ),
        settingItem(PlayerSettingKeys.PLAYER_ENGINE, "播放器内核", playerEngineSubtitle()),
        settingItem(PlayerSettingKeys.DEBUG_INFO, "调试信息", session.debugEnabled.switchText()),
    )
}

private fun subtitleListItem() = settingItem(PlayerSettingKeys.SUBTITLE_LIST, "字幕列表", "搜索并跳转")

private fun PlayerActivity.buildSubtitleSettingsItems(): List<PlayerSettingsAdapter.SettingItem> {
    return listOf(
        settingItem(PlayerSettingKeys.SUBTITLE_ENABLED, "字幕开关", session.subtitleEnabled.switchText()),
        settingItem(PlayerSettingKeys.SUBTITLE_LANG, "字幕语言", subtitleLangSubtitle()),
        subtitleListItem(),
        settingItem(PlayerSettingKeys.SUBTITLE_TEXT_SIZE, "字幕字体大小", session.subtitleTextSizeSp.toInt().toString()),
        settingItem(
            PlayerSettingKeys.SUBTITLE_BOTTOM_PADDING,
            "字幕底部间距",
            subtitleBottomPaddingText(session.subtitleBottomPaddingFraction),
        ),
        settingItem(
            PlayerSettingKeys.SUBTITLE_BACKGROUND_OPACITY,
            "字幕背景不透明度",
            subtitleBackgroundOpacityText(session.subtitleBackgroundOpacity),
        ),
        settingItem(
            PlayerSettingKeys.SUBTITLE_TEXT_COLOR,
            "字幕文字颜色",
            subtitleTextColorLabel(session.subtitleTextColor),
        ),
        settingItem(
            PlayerSettingKeys.SUBTITLE_EDGE_TYPE,
            "字幕边框样式",
            subtitleEdgeTypeLabel(session.subtitleEdgeType),
        ),
    )
}

private fun PlayerActivity.buildDanmakuSettingsItems(): List<PlayerSettingsAdapter.SettingItem> {
    val rules = session.danmaku.localRules
    return listOfNotNull(
        settingItem(PlayerSettingKeys.DANMAKU_ENABLED, "弹幕开关", session.danmaku.enabled.switchText()),
        settingItem(PlayerSettingKeys.DANMAKU_LIST, getString(R.string.vod_dm_list), getString(R.string.vod_dm_list_hint)),
        settingItem(PlayerSettingKeys.DANMAKU_LOCAL_KEYWORDS, getString(R.string.vod_dm_keywords),
            getString(R.string.vod_dm_keyword_count, rules.keywords.size)),
        settingItem(PlayerSettingKeys.DANMAKU_MAX_VISIBLE, getString(R.string.vod_dm_limit), danmakuLimitText(rules.maxVisible)),
        settingItem(PlayerSettingKeys.DANMAKU_SUBTITLE_PROTECTION, getString(R.string.vod_dm_subtitle),
            danmakuProtectionText(rules.subtitleProtection)),
        if (!shouldPersistPlayerSettingsToGlobal()) {
            settingItem(PlayerSettingKeys.DANMAKU_SAVE_DISPLAY, getString(R.string.vod_dm_save), getString(R.string.vod_dm_save_hint))
        } else null,
        settingItem(PlayerSettingKeys.DANMAKU_SPEED, "弹幕速度", session.danmaku.speedLevel.toString()),
        settingItem(PlayerSettingKeys.DANMAKU_OPACITY, "弹幕不透明度", opacityText(session.danmaku.opacity)),
        settingItem(PlayerSettingKeys.DANMAKU_TEXT_SIZE, "弹幕字体大小", session.danmaku.textSizeSp.toInt().toString()),
        settingItem(PlayerSettingKeys.DANMAKU_AREA, "弹幕占屏比", areaText(session.danmaku.area)),
        settingItem(PlayerSettingKeys.DANMAKU_STROKE_WIDTH, "弹幕文字描边粗细", session.danmaku.strokeWidthPx.toString()),
        settingItem(PlayerSettingKeys.DANMAKU_FONT_WEIGHT, "字体粗细", danmakuFontWeightText(session.danmaku.fontWeight)),
        settingItem(PlayerSettingKeys.DANMAKU_LANE_DENSITY, "轨道密度", danmakuLaneDensityText(session.danmaku.laneDensity)),
        settingItem(PlayerSettingKeys.DANMAKU_FOLLOW_BILI_SHIELD, "跟随B站弹幕屏蔽", session.danmaku.followBiliShield.switchText()),
        settingItem(PlayerSettingKeys.DANMAKU_SHOW_HIGH_LIKE_ICON, "显示高赞弹幕图标", session.danmaku.showHighLikeIcon.switchText()),
        settingItem(PlayerSettingKeys.DANMAKU_AI_SHIELD_ENABLED, "智能云屏蔽", session.danmaku.aiShieldEnabled.switchText()),
        settingItem(PlayerSettingKeys.DANMAKU_AI_SHIELD_LEVEL, "智能云屏蔽等级", aiLevelText(session.danmaku.aiShieldLevel)),
        settingItem(PlayerSettingKeys.DANMAKU_ALLOW_SCROLL, "允许滚动弹幕", session.danmaku.allowScroll.switchText()),
        settingItem(PlayerSettingKeys.DANMAKU_ALLOW_TOP, "允许顶部悬停弹幕", session.danmaku.allowTop.switchText()),
        settingItem(PlayerSettingKeys.DANMAKU_ALLOW_BOTTOM, "允许底部悬停弹幕", session.danmaku.allowBottom.switchText()),
        settingItem(PlayerSettingKeys.DANMAKU_ALLOW_COLOR, "允许彩色弹幕", session.danmaku.allowColor.switchText()),
        settingItem(PlayerSettingKeys.DANMAKU_ALLOW_SPECIAL, "允许特殊弹幕", session.danmaku.allowSpecial.switchText()),
    )
}

private fun PlayerActivity.playerEngineSubtitle(): String {
    val kind = player?.kind ?: session.engineKind
    return when (kind) {
        PlayerEngineKind.IjkPlayer -> "IjkPlayer"
        PlayerEngineKind.ExoPlayer -> "ExoPlayer"
    }
}

internal fun PlayerActivity.restartForEngineSwitch(picked: PlayerEngineKind) {
    if (player == null || isFinishing || isDestroyed) return
    val restart = Intent(this, PlayerActivity::class.java).putExtras(capturePlaybackState(picked))
    startActivity(restart)
    transferringPlaylist = true
    finish()
}

internal fun PlayerActivity.showPlayerEngineDialog() {
    val currentKind = player?.kind ?: session.engineKind
    val items = listOf("ExoPlayer", "IjkPlayer")
    val checked = if (currentKind == PlayerEngineKind.IjkPlayer) 1 else 0
    showSettingsSingleChoiceDialog(
        title = "播放器内核",
        items = items,
        checkedIndex = checked,
    ) { which, _ ->
        val picked = if (which == 1) PlayerEngineKind.IjkPlayer else PlayerEngineKind.ExoPlayer
        if (picked == currentKind) return@showSettingsSingleChoiceDialog
        if (picked == PlayerEngineKind.IjkPlayer) {
            IjkPlayerPluginUi.ensureInstalled(this) {
                applyPlayerEngineSetting(picked)
            }
        } else {
            applyPlayerEngineSetting(picked)
        }
    }
}

private fun PlayerActivity.currentSettingsFocusKey(): String? {
    if (!isSettingsPanelVisible()) return null
    val focused = currentFocus ?: return null
    val holder = binding.recyclerSettings.findContainingViewHolder(focused) ?: return null
    val pos = holder.bindingAdapterPosition
    if (pos == RecyclerView.NO_POSITION) return null
    val adapter = binding.recyclerSettings.adapter as? PlayerSettingsAdapter ?: return null
    return adapter.currentList.getOrNull(pos)?.key
}

private fun PlayerActivity.restoreSettingsPanelFocusByKey(key: String): Boolean {
    if (!isSettingsPanelVisible()) return false
    val rv = binding.recyclerSettings
    val adapter = rv.adapter as? PlayerSettingsAdapter ?: return false
    val targetPos = adapter.currentList.indexOfFirst { it.key == key }
    if (targetPos !in 0 until adapter.itemCount) return false

    fun requestFocus(view: View?): Boolean {
        val v = view ?: return false
        if (!v.isAttachedToWindow || !v.isShown || !v.isEnabled || !v.isFocusable) return false
        return v.requestFocus()
    }

    val direct = rv.findViewHolderForAdapterPosition(targetPos)?.itemView
    if (requestFocus(direct)) return true

    rv.scrollToPosition(targetPos)
    rv.post {
        requestFocus(rv.findViewHolderForAdapterPosition(targetPos)?.itemView)
    }
    return true
}

private inline fun PlayerActivity.showSettingsSingleChoiceDialog(
    title: CharSequence,
    items: List<String>,
    checkedIndex: Int,
    crossinline onPicked: (index: Int, label: String) -> Unit,
) {
    val restoreFocusKey = currentSettingsFocusKey()
    AppPopup.singleChoice(
        context = this,
        title = title,
        items = items,
        checkedIndex = checkedIndex,
        onRestoreFocus = {
            val key = restoreFocusKey ?: return@singleChoice false
            restoreSettingsPanelFocusByKey(key)
        },
    ) { which, label ->
        onPicked(which, label)
    }
}

private inline fun <T> PlayerActivity.showSettingsChoiceDialog(
    title: CharSequence,
    options: List<T>,
    checkedIndex: Int,
    crossinline label: (T) -> String = { it.toString() },
    crossinline onPicked: (T) -> Unit,
) {
    showSettingsSingleChoiceDialog(
        title = title,
        items = options.map(label),
        checkedIndex = checkedIndex,
    ) { which, _ ->
        options.getOrNull(which)?.let(onPicked)
    }
}

private fun PlayerActivity.refreshSettingsPanel() {
    (binding.recyclerSettings.adapter as? PlayerSettingsAdapter)?.let { refreshSettings(it) }
}

private fun PlayerActivity.currentHighlightPositions(): List<Long> {
    if (!BiliClient.prefs.playerAutoSkipSegmentsEnabled) return emptyList()
    val duration = player?.duration?.takeIf { it > 0 } ?: currentViewDurationMs?.takeIf { it > 0 }
    return highlightPositionsMs(autoSkipSegments, duration)
}

internal fun PlayerActivity.showPlaybackLoopDialog() {
    val engine = player ?: return
    val snapshot = timeline
    val duration = engine.duration.takeIf { it > 0L } ?: currentViewDurationMs ?: 0L
    if (currentCid <= 0L || initialSourcePending || duration <= 0L || engine.playbackState == Player.STATE_IDLE) {
        AppToast.show(this, "请等待播放准备好后再标记")
        return
    }
    // Freeze the displayed point while the user chooses, even if video keeps playing behind the menu.
    val position = engine.currentPosition.coerceIn(0L, duration)
    val now = formatHms(position)
    val loop = snapshot.loop
    val actions = buildList<Pair<String, () -> Unit>> {
        fun mark(label: String, action: LoopAction) {
            add(label to { applyLoopAction(action, position, duration) })
        }
        if (loop.startMs != null) {
            mark(if (loop.active) "重新标记 B 点　$now" else "标记 B 点并循环　$now", LoopAction.END)
        }
        mark(if (loop.startMs == null) "标记 A 点　$now" else "重新标记 A 点　$now", LoopAction.START)
        if (loop.active) mark("清除 B 点，保留 A 点", LoopAction.CHANGE_END)
        if (loop.startMs != null) mark("清除当前标记", LoopAction.CLEAR)
        SavedLoopMenu(this@showPlaybackLoopDialog).addActions(this)
    }
    showSettingsChoiceDialog(
        title = if (loop.startMs == null) "A-B 片段循环" else "A-B 循环 · ${loop.status()}",
        options = actions,
        checkedIndex = 0,
        label = { it.first },
    ) { action ->
        if (snapshot !== timeline || engine !== player || isFinishing || isDestroyed) return@showSettingsChoiceDialog
        action.second()
    }
}

internal fun PlayerActivity.showChaptersDialog() {
    val engine = player ?: return
    val currentTimeline = timeline
    if (currentTimeline.chapters.isEmpty()) return
    showSettingsChoiceDialog(
        title = if (currentTimeline.chaptersFromDescription) "跳到章节 · 来自视频简介" else "跳到章节",
        options = currentTimeline.chapters,
        checkedIndex = ChapterNavigation.indexAt(currentTimeline.chapters, engine.currentPosition).coerceAtLeast(0),
        label = { "${formatHms(it.startMs)}  ${it.title}" },
    ) { chapter ->
        if (timeline !== currentTimeline || engine !== player) return@showSettingsChoiceDialog
        seekToNamedPoint(chapter.startMs, chapter.title)
    }
}

private fun PlayerActivity.showHighlightsDialog() {
    val engine = player ?: return
    val highlights = currentHighlightPositions()
    if (highlights.isEmpty()) return
    val token = autoSkipToken
    showSettingsChoiceDialog(
        title = "跳到精彩时刻",
        options = highlights,
        checkedIndex = highlights.indexOfFirst { it >= engine.currentPosition }.takeIf { it >= 0 } ?: highlights.lastIndex,
        label = { formatHms(it) },
    ) { positionMs ->
        if (autoSkipToken != token || player !== engine || positionMs !in currentHighlightPositions()) return@showSettingsChoiceDialog
        seekToNamedPoint(positionMs, "已跳到精彩时刻 " + formatHms(positionMs))
    }
}

internal fun PlayerActivity.showResolutionDialog() {
    // Follow docs: qn list for resolution/framerate.
    // Keep the full list so user can force-pick even if the server later falls back.
    val docQns = PlaybackSettingChoices.resolutionQns
    val available = lastAvailableQns.toSet()
    val currentQn = selectedResolutionQn()
    val currentIndex = docQns.indexOfFirst { it == currentQn }.takeIf { it >= 0 } ?: 0
    showSettingsChoiceDialog(
        title = "画质",
        options = docQns,
        checkedIndex = currentIndex,
        label = { qn ->
            val text = qnLabel(qn)
            if (available.contains(qn)) "${text}（可用）" else text
        },
    ) { qn -> applyResolutionSetting(qn) }
}

internal fun PlayerActivity.showAudioDialog() {
    val docIds = PlaybackSettingChoices.audioTrackIds
    val available = lastAvailableAudioIds.toSet()
    val currentId = selectedAudioTrackId()
    val currentIndex = docIds.indexOfFirst { it == currentId }.takeIf { it >= 0 } ?: 0

    showSettingsChoiceDialog(
        title = "音质",
        options = docIds,
        checkedIndex = currentIndex,
        label = { id ->
            val text = audioLabel(id)
            if (available.contains(id)) "${text}（可用）" else text
        },
    ) { id -> applyAudioTrackSetting(id) }
}

internal fun PlayerActivity.showCodecDialog() {
    val options = arrayOf("AVC", "HEVC", "AV1")
    val current = options.indexOf(session.preferCodec).coerceAtLeast(0)
    showSettingsChoiceDialog(
        title = "视频编码",
        options = options.toList(),
        checkedIndex = current,
    ) { selected ->
        applySessionSettingValue(
            value = selected,
            updateSession = { copy(preferCodec = it) },
            syncToGlobal = { playerPreferredCodec = it },
            afterApplied = { reloadStream(keepPosition = true) },
        )
    }
}

internal fun PlayerActivity.showSpeedDialog() {
    val options = PlaybackSettingChoices.playbackSpeeds
    val current = options.indexOf(session.playbackSpeed).takeIf { it >= 0 } ?: 2
    showSettingsChoiceDialog(
        title = "播放速度",
        options = options,
        checkedIndex = current,
        label = { String.format(Locale.US, "%.2fx", it) },
    ) { v ->
        applySessionSettingValue(
            value = v.coerceIn(0.25f, 4.0f),
            updateSession = { copy(playbackSpeed = it) },
            syncToGlobal = { playerSpeed = it },
            afterApplied = { player?.setPlaybackSpeed(it) },
        )
    }
}

internal fun PlayerActivity.showVideoResizeModeDialog() {
    val options = PlayerVideoResizeMode.entries
    val current = PlayerVideoResizeMode.fromPrefValue(BiliClient.prefs.playerVideoResizeMode)
    val checked = options.indexOf(current).coerceAtLeast(0)
    showSettingsChoiceDialog(
        title = "画面比例",
        options = options,
        checkedIndex = checked,
        label = { it.label },
    ) { chosen ->
        BiliClient.prefs.playerVideoResizeMode = chosen.prefValue
        applyVideoDisplayLayout()
        refreshSettingsPanel()
    }
}

internal fun PlayerActivity.showAudioBalanceDialog() {
    val engine = player
    if (engine == null) {
        AppToast.show(this, "播放器尚未就绪")
        return
    }
    val options = AudioBalanceLevel.ordered
    val current = session.audioBalanceLevel
    val checked = options.indexOf(current).takeIf { it >= 0 } ?: 0

    showSettingsChoiceDialog(
        title = "音量均衡",
        options = options,
        checkedIndex = checked,
        label = AudioBalanceLevel::label,
    ) { picked ->
        applySessionSettingValue(
            value = picked,
            updateSession = { copy(audioBalanceLevel = it) },
            syncToGlobal = { playerAudioBalanceLevel = it.prefValue },
            afterApplied = { nextLevel ->
                player?.setAudioBalanceLevel(nextLevel)
            },
        )
    }
}

internal fun PlayerActivity.isPgcLikePlayback(): Boolean {
    val epId = currentEpId
    if (epId != null && epId > 0L) return true
    val src = pageListSource?.trim().orEmpty()
    return src.startsWith("Bangumi:") && playingIndexIn(pageListItems) >= 0
}

private fun PlayerActivity.defaultPlaybackModeCode(): String {
    val raw =
        if (isPgcLikePlayback()) {
            // PGC (番剧/影视) 默认按“播放合集/分P”处理，不受全局默认播放模式影响。
            AppPrefs.PLAYER_PLAYBACK_MODE_PARTS_LIST
        } else if (pageListSource == blbl.cat3399.feature.video.HomePicks.SOURCE && playingIndexIn(pageListItems) >= 0) {
            // An explicit queue should play in selection order without changing the user's global default.
            AppPrefs.PLAYER_PLAYBACK_MODE_PAGE_LIST
        } else {
            BiliClient.prefs.playerPlaybackMode
        }
    return PlayerPlaybackModes.normalize(raw)
}

internal fun PlayerActivity.resolvedPlaybackMode(): String {
    val override = session.playbackModeOverride
    return PlayerPlaybackModes.normalize(override ?: defaultPlaybackModeCode())
}

internal fun PlayerActivity.playbackModeLabel(code: String): String = PlayerPlaybackModes.label(code)

internal fun PlayerActivity.playbackModeSubtitle(): String {
    return playbackModeLabel(resolvedPlaybackMode())
}

internal fun PlayerActivity.applyPlaybackMode(engine: BlblPlayerEngine) {
    engine.repeatMode =
        if (!timeline.loop.active && !sleepTimer.overridesRepeat && resolvedPlaybackMode() == AppPrefs.PLAYER_PLAYBACK_MODE_LOOP_ONE) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_OFF
        }
    clearAutoNextState(reason = "mode_change", resetUserCancellation = true)
    maybeWarmUpAutoNextTarget()
}

internal fun PlayerActivity.showPlaybackModeDialog() {
    val engine = player ?: return
    val modeCodes = PlayerPlaybackModes.ordered
    val checked = modeCodes.indexOf(resolvedPlaybackMode()).takeIf { it >= 0 } ?: 0
    showSettingsChoiceDialog(
        title = "播放模式",
        options = modeCodes,
        checkedIndex = checked,
        label = PlayerPlaybackModes::label,
    ) { pickedCode -> applyPlaybackModeSetting(pickedCode, engine) }
}

internal fun PlayerActivity.subtitleLangSubtitle(): String {
    if (subtitleItems.isEmpty()) return "无/未加载"
    return resolveSubtitleLang(resolvedSubtitleLangCode())
}

internal fun PlayerActivity.resolveSubtitleLang(code: String): String {
    if (subtitleItems.isEmpty()) return "无"
    if (code == "auto" || code.isBlank()) {
        val first = subtitleItems.first()
        return "自动：${first.lanDoc}"
    }
    val found = subtitleItems.firstOrNull { it.lan.equals(code, ignoreCase = true) } ?: subtitleItems.first()
    return "${found.lanDoc}"
}

internal fun PlayerActivity.showSubtitleLangDialog() {
    val exo = (player as? ExoPlayerEngine)?.exoPlayer
    if (exo == null) {
        AppToast.show(this, "当前播放器内核不支持字幕")
        return
    }
    val available = subtitleItems
    if (available.isEmpty()) {
        val message = when {
            subtitleLoadJob?.isActive == true -> "字幕加载中"
            !subtitleAvailabilityKnown -> "请先打开字幕列表或开启字幕"
            else -> "该视频暂无字幕"
        }
        AppToast.show(this, message)
        return
    }
    val request = subtitleRequest()
    val effective = resolvedSubtitleLangCode().ifBlank { "auto" }
    val codes = listOf("auto") + available.map { it.lan }
    val checked = codes.indexOfFirst { it.equals(effective, ignoreCase = true) }.takeIf { it >= 0 } ?: 1
    showSettingsSingleChoiceDialog(
        title = "字幕语言",
        items = listOf("自动（取第一个）") + available.map { it.lanDoc },
        checkedIndex = checked,
    ) { which, _ ->
        if (!request.isCurrent(this) || subtitleItems !== available || (player as? ExoPlayerEngine)?.exoPlayer !== exo) {
            return@showSettingsSingleChoiceDialog
        }
        val pickedCode = codes.getOrNull(which) ?: return@showSettingsSingleChoiceDialog
        applySubtitleLanguageSetting(pickedCode, exo)
    }
}

internal fun PlayerActivity.showSubtitleTextSizeDialog() {
    val options = PlaybackSettingChoices.subtitleTextSizes
    val current =
        options.indices.minByOrNull { abs(options[it].toFloat() - session.subtitleTextSizeSp) }
            ?: options.indexOf(26).takeIf { it >= 0 }
            ?: 0
    showSettingsChoiceDialog(
        title = "字幕字体大小",
        options = options,
        checkedIndex = current,
    ) { picked ->
        applySessionSettingValue(
            value = picked.toFloat().coerceIn(10f, 60f),
            updateSession = { copy(subtitleTextSizeSp = it) },
            syncToGlobal = { subtitleTextSizeSp = it },
            afterApplied = { applySubtitleTextSize() },
        )
    }
}

internal fun PlayerActivity.showSubtitleBottomPaddingDialog() {
    val options = PlaybackSettingChoices.subtitleBottomPaddingPercents
    val current =
        options.indices.minByOrNull { abs(options[it] / 100f - session.subtitleBottomPaddingFraction) }
            ?: options.indexOf(16).takeIf { it >= 0 }
            ?: 0
    showSettingsChoiceDialog(
        title = "字幕底部间距",
        options = options,
        checkedIndex = current,
        label = { "${it}%" },
    ) { percent ->
        applySessionSettingValue(
            value = (percent / 100f).coerceIn(0f, 0.30f),
            updateSession = { copy(subtitleBottomPaddingFraction = it) },
            syncToGlobal = { subtitleBottomPaddingFraction = it },
            afterApplied = { applySubtitleStyle() },
        )
    }
}

internal fun PlayerActivity.showSubtitleBackgroundOpacityDialog() {
    val ordered = PlaybackSettingChoices.subtitleBackgroundOpacities
    val current = ordered.indices.minByOrNull { abs(ordered[it] - session.subtitleBackgroundOpacity) } ?: 0
    showSettingsChoiceDialog(
        title = "字幕背景不透明度",
        options = ordered,
        checkedIndex = current,
        label = ::opacityText,
    ) { picked ->
        applySessionSettingValue(
            value = picked.coerceIn(0f, 1.0f),
            updateSession = { copy(subtitleBackgroundOpacity = it) },
            syncToGlobal = { subtitleBackgroundOpacity = it },
            afterApplied = { applySubtitleStyle() },
        )
    }
}

internal fun PlayerActivity.configureSubtitleView() {
    val subtitleView = binding.playerView.findViewById<SubtitleView>(androidx.media3.ui.R.id.exo_subtitles) ?: return
    applySubtitleStyle(subtitleView)
    applySubtitleTextSize()
}

internal fun PlayerActivity.applySubtitleStyle() {
    val subtitleView = binding.playerView.findViewById<SubtitleView>(androidx.media3.ui.R.id.exo_subtitles) ?: return
    applySubtitleStyle(subtitleView)
}

private fun PlayerActivity.applySubtitleStyle(subtitleView: SubtitleView) {
    val bottomPaddingFraction =
        session.subtitleBottomPaddingFraction
            .let { if (it.isFinite()) it else 0.16f }
            .coerceIn(0f, 0.30f)
    // Prefer padding-based positioning to work consistently across different cue defaults.
    // Keep SubtitleView's own bottomPaddingFraction at 0 to avoid double-applying spacing.
    subtitleView.setBottomPaddingFraction(0f)
    applySubtitlePaddingFraction(subtitleView, bottomPaddingFraction)
    binding.danmakuView.invalidate()

    val bgOpacity =
        session.subtitleBackgroundOpacity
            .let { if (it.isFinite()) it else (34f / 255f) }
            .coerceIn(0f, 1.0f)
    val alpha = (bgOpacity * 255f).roundToInt().coerceIn(0, 255)
    val backgroundColor = (alpha shl 24)

    // Make background more transparent while keeping readability.
    subtitleView.setStyle(
        CaptionStyleCompat(
            /* foregroundColor= */ subtitleTextColorArgb(session.subtitleTextColor),
            /* backgroundColor= */ backgroundColor,
            /* windowColor= */ 0x00000000,
            /* edgeType= */ subtitleCaptionEdgeType(session.subtitleEdgeType),
            /* edgeColor= */ 0xCC000000.toInt(),
            /* typeface= */ null,
        ),
    )
}

internal fun subtitleTextColorLabel(key: String): String =
    when (AppPrefs.normalizeSubtitleTextColor(key)) {
        AppPrefs.SUBTITLE_TEXT_COLOR_YELLOW -> "柔和黄"
        AppPrefs.SUBTITLE_TEXT_COLOR_CYAN -> "青色"
        AppPrefs.SUBTITLE_TEXT_COLOR_GREEN -> "浅绿"
        else -> "白色"
    }

internal fun subtitleTextColorArgb(key: String): Int =
    when (AppPrefs.normalizeSubtitleTextColor(key)) {
        AppPrefs.SUBTITLE_TEXT_COLOR_YELLOW -> 0xFFFFEB85.toInt()
        AppPrefs.SUBTITLE_TEXT_COLOR_CYAN -> 0xFF80F0FF.toInt()
        AppPrefs.SUBTITLE_TEXT_COLOR_GREEN -> 0xFF98F5A6.toInt()
        else -> 0xFFFFFFFF.toInt()
    }

internal fun subtitleEdgeTypeLabel(key: String): String =
    when (AppPrefs.normalizeSubtitleEdgeType(key)) {
        AppPrefs.SUBTITLE_EDGE_DROP_SHADOW -> "投影"
        AppPrefs.SUBTITLE_EDGE_NONE -> "无边框"
        else -> "黑色描边"
    }

internal fun subtitleCaptionEdgeType(key: String): Int =
    when (AppPrefs.normalizeSubtitleEdgeType(key)) {
        AppPrefs.SUBTITLE_EDGE_DROP_SHADOW -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
        AppPrefs.SUBTITLE_EDGE_NONE -> CaptionStyleCompat.EDGE_TYPE_NONE
        else -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
    }

private fun PlayerActivity.showSubtitleTextColorDialog() {
    val options =
        listOf(
            AppPrefs.SUBTITLE_TEXT_COLOR_WHITE,
            AppPrefs.SUBTITLE_TEXT_COLOR_YELLOW,
            AppPrefs.SUBTITLE_TEXT_COLOR_CYAN,
            AppPrefs.SUBTITLE_TEXT_COLOR_GREEN,
        )
    val current = AppPrefs.normalizeSubtitleTextColor(session.subtitleTextColor)
    val checked = options.indexOf(current).coerceAtLeast(0)
    showSettingsChoiceDialog(
        title = "字幕文字颜色",
        options = options,
        checkedIndex = checked,
        label = ::subtitleTextColorLabel,
    ) { picked ->
        applySessionSettingValue(
            value = picked,
            updateSession = { copy(subtitleTextColor = it) },
            syncToGlobal = { subtitleTextColor = it },
            afterApplied = { applySubtitleStyle() },
        )
    }
}

private fun PlayerActivity.showSubtitleEdgeTypeDialog() {
    val options =
        listOf(
            AppPrefs.SUBTITLE_EDGE_OUTLINE,
            AppPrefs.SUBTITLE_EDGE_DROP_SHADOW,
            AppPrefs.SUBTITLE_EDGE_NONE,
        )
    val current = AppPrefs.normalizeSubtitleEdgeType(session.subtitleEdgeType)
    val checked = options.indexOf(current).coerceAtLeast(0)
    showSettingsChoiceDialog(
        title = "字幕边框样式",
        options = options,
        checkedIndex = checked,
        label = ::subtitleEdgeTypeLabel,
    ) { picked ->
        applySessionSettingValue(
            value = picked,
            updateSession = { copy(subtitleEdgeType = it) },
            syncToGlobal = { subtitleEdgeType = it },
            afterApplied = { applySubtitleStyle() },
        )
    }
}

private fun PlayerActivity.applySubtitlePaddingFraction(subtitleView: SubtitleView, fraction: Float) {
    val basePadding =
        (subtitleView.getTag(blbl.cat3399.R.id.tag_player_subtitle_base_padding) as? IntArray)
            ?.takeIf { it.size == 4 }
            ?: intArrayOf(
                subtitleView.paddingLeft,
                subtitleView.paddingTop,
                subtitleView.paddingRight,
                subtitleView.paddingBottom,
            ).also { subtitleView.setTag(blbl.cat3399.R.id.tag_player_subtitle_base_padding, it) }

    val h = binding.playerView.height.takeIf { it > 0 } ?: subtitleView.height
    if (h <= 0) {
        subtitleView.post { applySubtitlePaddingFraction(subtitleView, fraction) }
        return
    }
    val extraBottomPx = (h * fraction.coerceIn(0f, 0.30f)).roundToInt().coerceAtLeast(0)
    subtitleView.setPadding(
        /* left= */ basePadding[0],
        /* top= */ basePadding[1],
        /* right= */ basePadding[2],
        /* bottom= */ basePadding[3] + extraBottomPx,
    )
}

internal fun PlayerActivity.applySubtitleTextSize() {
    val subtitleView = binding.playerView.findViewById<SubtitleView>(androidx.media3.ui.R.id.exo_subtitles) ?: return
    val sizeSp =
        session.subtitleTextSizeSp
            .let { if (it.isFinite()) it else 26f }
            .coerceIn(10f, 60f)
    subtitleView.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    binding.danmakuView.invalidate()
}

private fun PlayerActivity.danmakuLimitText(limit: Int): String =
    if (limit == 0) getString(R.string.vod_dm_unlimited) else getString(R.string.vod_dm_limit_value, limit)

private fun PlayerActivity.showDanmakuLimit() {
    val limits = DanmakuLocalRules.visibleLimits
    showSettingsChoiceDialog(
        title = getString(R.string.vod_dm_limit),
        options = limits,
        checkedIndex = limits.indexOf(session.danmaku.localRules.maxVisible),
        label = { danmakuLimitText(it) },
    ) { limit ->
        applyDanmakuSettingValue(
            value = limit,
            updateDanmaku = { copy(localRules = localRules.copy(maxVisible = it)) },
            syncToGlobal = { danmakuMaxVisible = it },
            afterApplied = { binding.danmakuView.invalidate() },
        )
    }
}

private fun PlayerActivity.danmakuProtectionText(mode: DanmakuSubtitleProtection): String =
    getString(when (mode) {
        DanmakuSubtitleProtection.OFF -> R.string.vod_dm_subtitle_off
        DanmakuSubtitleProtection.AUTO -> R.string.vod_dm_subtitle_auto
        DanmakuSubtitleProtection.ALWAYS -> R.string.vod_dm_subtitle_always
    })

private fun PlayerActivity.showDanmakuSubtitleProtection() {
    showSettingsChoiceDialog(
        title = getString(R.string.vod_dm_subtitle),
        options = DanmakuSubtitleProtection.entries,
        checkedIndex = session.danmaku.localRules.subtitleProtection.ordinal,
        label = { danmakuProtectionText(it) },
    ) { mode ->
        applyDanmakuSettingValue(
            value = mode,
            updateDanmaku = { copy(localRules = localRules.copy(subtitleProtection = it)) },
            syncToGlobal = { danmakuSubtitleProtection = it.key },
            afterApplied = { binding.danmakuView.invalidate() },
        )
    }
}

private fun PlayerActivity.showDanmakuKeywords() {
    val owner = BiliClient.profileKey()
    val rules = DanmakuLocalRules.fromPrefs(BiliClient.prefs)
    fun valid() = !isFinishing && !isDestroyed && owner == BiliClient.profileKey()
    fun save(words: List<String>) {
        if (!valid()) return
        BiliClient.prefs.danmakuBlockedKeywords = words
        applyDanmakuSettingValue(
            value = words,
            updateDanmaku = { copy(localRules = localRules.copy(keywords = it)) },
            afterApplied = { binding.danmakuView.invalidate() },
        )
    }

    fun edit(index: Int?) {
        val existing = index?.let { rules.keywords.getOrNull(it) }
        AppPopup.input(
            context = this,
            title = getString(if (existing == null) R.string.vod_dm_keyword_add else R.string.vod_dm_keyword_edit),
            initial = existing.orEmpty(),
            hint = getString(R.string.vod_dm_keyword_hint),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            neutralText = if (existing == null) null else getString(R.string.vod_dm_keyword_remove),
            onNeutral = { rules.editKeywords(index, "")?.let(::save) },
            validate = { text ->
                val ok = rules.editKeywords(index, text) != null
                if (!ok) AppToast.show(this, getString(R.string.vod_dm_keyword_invalid,
                    DanmakuLocalRules.MAX_KEYWORDS, DanmakuLocalRules.MAX_KEYWORD_LENGTH))
                ok
            },
            onPositive = { text -> rules.editKeywords(index, text)?.let(::save) },
            onDismiss = { if (valid()) restoreSettingsPanelFocusByKey(PlayerSettingKeys.DANMAKU_LOCAL_KEYWORDS) },
        )
    }

    if (rules.keywords.isEmpty()) return edit(null)
    val choices = listOf(getString(R.string.vod_dm_keyword_add)) + rules.keywords + getString(R.string.vod_dm_keyword_clear)
    showSettingsSingleChoiceDialog(getString(R.string.vod_dm_keywords), choices, 0) { position, _ ->
        if (!valid()) return@showSettingsSingleChoiceDialog
        when (position) {
            0 -> edit(null)
            choices.lastIndex -> AppPopup.confirm(
                context = this, title = getString(R.string.vod_dm_keyword_clear),
                message = getString(R.string.vod_dm_keyword_confirm), preferCancel = true,
                onPositive = { save(emptyList()) },
            )
            else -> edit(position - 1)
        }
    }
}

internal fun PlayerActivity.showDanmakuOpacityDialog() {
    val options = PlaybackSettingChoices.danmakuOpacities
    val current = options.indices.minByOrNull { kotlin.math.abs(options[it] - session.danmaku.opacity) } ?: 0
    showSettingsChoiceDialog(
        title = "弹幕不透明度",
        options = options,
        checkedIndex = current,
        label = ::opacityText,
    ) { picked ->
        applyDanmakuSettingValue(
            value = picked.coerceIn(0.05f, 1.0f),
            updateDanmaku = { copy(opacity = it) },
            syncToGlobal = { danmakuOpacity = it },
            afterApplied = { binding.danmakuView.invalidate() },
        )
    }
}

internal fun PlayerActivity.showDanmakuTextSizeDialog() {
    val options = PlaybackSettingChoices.danmakuTextSizes
    val current =
        options.indices.minByOrNull { kotlin.math.abs(options[it].toFloat() - session.danmaku.textSizeSp) }
            ?: options.indexOf(18).takeIf { it >= 0 }
            ?: 0
    showSettingsChoiceDialog(
        title = "弹幕字体大小",
        options = options,
        checkedIndex = current,
    ) { picked ->
        applyDanmakuSettingValue(
            value = picked.toFloat().coerceIn(10f, 60f),
            updateDanmaku = { copy(textSizeSp = it) },
            syncToGlobal = { danmakuTextSizeSp = it },
            afterApplied = { binding.danmakuView.invalidate() },
        )
    }
}

internal fun PlayerActivity.showDanmakuSpeedDialog() {
    val options = PlaybackSettingChoices.danmakuSpeeds
    val current = options.indexOf(session.danmaku.speedLevel).takeIf { it >= 0 } ?: 3
    showSettingsChoiceDialog(
        title = "弹幕速度(1~10)",
        options = options,
        checkedIndex = current,
    ) { picked ->
        applyDanmakuSettingValue(
            value = picked.coerceIn(1, 10),
            updateDanmaku = { copy(speedLevel = it) },
            syncToGlobal = { danmakuSpeed = it },
            afterApplied = { binding.danmakuView.invalidate() },
        )
    }
}

internal fun PlayerActivity.showDanmakuAreaDialog() {
    val options = PlaybackSettingChoices.danmakuAreas
    val current =
        options.indices.minByOrNull { kotlin.math.abs(options[it].first - session.danmaku.area) }
            ?: options.lastIndex
    showSettingsChoiceDialog(
        title = "弹幕占屏比",
        options = options,
        checkedIndex = current,
        label = { it.second },
    ) { picked ->
        applyDanmakuSettingValue(
            value = AppPrefs.normalizeDanmakuArea(picked.first),
            updateDanmaku = { copy(area = it) },
            syncToGlobal = { danmakuArea = it },
            afterApplied = { binding.danmakuView.invalidate() },
        )
    }
}

internal fun PlayerActivity.showDanmakuStrokeWidthDialog() {
    val options = PlaybackSettingChoices.danmakuStrokeWidths
    val current = options.indexOf(session.danmaku.strokeWidthPx).takeIf { it >= 0 } ?: options.indexOf(4)
    showSettingsChoiceDialog(
        title = "弹幕文字描边粗细",
        options = options,
        checkedIndex = current.coerceAtLeast(0),
    ) { picked ->
        applyDanmakuSettingValue(
            value = picked,
            updateDanmaku = { copy(strokeWidthPx = it) },
            syncToGlobal = { danmakuStrokeWidthPx = it },
            afterApplied = { binding.danmakuView.invalidate() },
        )
    }
}

internal fun PlayerActivity.showDanmakuFontWeightDialog() {
    val options = PlaybackSettingChoices.danmakuFontWeights
    val current = options.indexOf(session.danmaku.fontWeight).takeIf { it >= 0 } ?: 1
    showSettingsChoiceDialog(
        title = "字体粗细",
        options = options,
        checkedIndex = current,
        label = ::danmakuFontWeightText,
    ) { picked ->
        applyDanmakuSettingValue(
            value = picked,
            updateDanmaku = { copy(fontWeight = it) },
            syncToGlobal = { danmakuFontWeight = it.prefValue },
            afterApplied = { binding.danmakuView.invalidate() },
        )
    }
}

internal fun PlayerActivity.showDanmakuLaneDensityDialog() {
    val options = PlaybackSettingChoices.danmakuLaneDensities
    val current = options.indexOf(session.danmaku.laneDensity).takeIf { it >= 0 } ?: 1
    showSettingsChoiceDialog(
        title = "轨道密度",
        options = options,
        checkedIndex = current,
        label = ::danmakuLaneDensityText,
    ) { picked ->
        applyDanmakuSettingValue(
            value = picked,
            updateDanmaku = { copy(laneDensity = it) },
            syncToGlobal = { danmakuLaneDensity = it.prefValue },
            afterApplied = { binding.danmakuView.invalidate() },
        )
    }
}

internal fun PlayerActivity.showDanmakuAiShieldLevelDialog() {
    val options = PlaybackSettingChoices.aiShieldLevels
    val current = options.indexOf(session.danmaku.aiShieldLevel.coerceIn(1, 10)).takeIf { it >= 0 } ?: 2
    showSettingsChoiceDialog(
        title = "智能云屏蔽等级",
        options = options,
        checkedIndex = current,
    ) { picked ->
        applyDanmakuSettingValue(
            value = picked.coerceIn(1, 10),
            updateDanmaku = { copy(aiShieldLevel = it) },
            syncToGlobal = { danmakuAiShieldLevel = it },
            afterApplied = { reloadDanmakuForCurrentSession() },
        )
    }
}
