package blbl.cat3399.feature.settings

import android.os.Build
import android.view.KeyEvent
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.BuildConfig
import blbl.cat3399.R
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.update.ApkUpdater
import blbl.cat3399.core.prefs.AppPrefs
import blbl.cat3399.core.ui.FocusTreeUtils
import blbl.cat3399.core.ui.popup.PopupHost
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.databinding.ActivitySettingsBinding
import blbl.cat3399.feature.player.AudioBalanceLevel
import blbl.cat3399.feature.player.engine.IjkPlayerPlugin

class SettingsRenderer(
    private val activity: SettingsActivity,
    private val binding: ActivitySettingsBinding,
    private val state: SettingsState,
    private val sections: List<String>,
    private val leftAdapter: SettingsLeftAdapter,
    private val rightAdapter: SettingsEntryAdapter,
    private val onSectionShown: (String) -> Unit,
) {
    private var focusListener: android.view.ViewTreeObserver.OnGlobalFocusChangeListener? = null
    private val deviceCodecSupportValue: String by lazy { SettingsText.hardDecoderSupportText() }
    private val finder by lazy {
        SettingsFinder(
            sections.flatMapIndexed { index, section ->
                buildEntriesForSection(section, titlesOnly = true).map { entry ->
                    SettingsTarget(index, section, entry.id, entry.title)
                }
            },
        )
    }

    fun showFinder() {
        if (PopupHost.peek(activity)?.hasModalView() == true) return
        finder.show(activity) { target ->
            showSection(target.sectionIndex, keepScroll = false, focusId = target.id)
        }
    }

    fun openSection(index: Int): Boolean {
        if (index !in sections.indices) return true
        if (index == state.currentSectionIndex) return focusActiveSectionContent()
        showSection(index, keepScroll = false)
        return focusActiveSectionContent()
    }

    private fun updatePosition(position: Int = RecyclerView.NO_POSITION) {
        val count = rightAdapter.itemCount
        val label =
            if (position in 0 until count) activity.getString(R.string.settings_position, position + 1, count)
            else activity.getString(R.string.settings_count, count)
        if (binding.tvPosition.text != label) binding.tvPosition.text = label
    }

    fun installFocusListener() {
        if (focusListener != null) return
        focusListener =
            android.view.ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
                if (newFocus == null) return@OnGlobalFocusChangeListener
                when {
                    newFocus == binding.btnBack || newFocus == binding.btnFind -> {
                        updatePosition()
                        state.focusRequestToken++
                        state.pendingRestoreRightId = null
                        state.pendingRestoreBack = false
                    }

                    FocusTreeUtils.isDescendantOf(newFocus, binding.recyclerLeft) -> {
                        updatePosition()
                        state.focusRequestToken++
                        state.pendingRestoreRightId = null
                        val holder = binding.recyclerLeft.findContainingViewHolder(newFocus) ?: return@OnGlobalFocusChangeListener
                        val pos =
                            holder.bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }
                                ?: return@OnGlobalFocusChangeListener
                        state.lastFocusedLeftIndex = pos
                        if (state.pendingRestoreLeftIndex == pos) state.pendingRestoreLeftIndex = null
                    }

                    FocusTreeUtils.isDescendantOf(newFocus, binding.recyclerRight) -> {
                        val itemView = binding.recyclerRight.findContainingItemView(newFocus) ?: newFocus
                        val id = itemView.tag as? SettingId
                        val position = id?.let(rightAdapter::indexOfId) ?: RecyclerView.NO_POSITION
                        if (id != null && position != RecyclerView.NO_POSITION) {
                            updatePosition(position)
                            state.focusRequestToken++
                            state.rememberFocusedRightId(id)
                            state.pendingRestoreRightId = null
                        }
                    }
                }
            }.also { binding.root.viewTreeObserver.addOnGlobalFocusChangeListener(it) }
    }

    fun uninstallFocusListener() {
        focusListener?.let { binding.root.viewTreeObserver.removeOnGlobalFocusChangeListener(it) }
        focusListener = null
    }

    fun showSection(index: Int, keepScroll: Boolean = index == state.currentSectionIndex, focusId: SettingId? = null) {
        val sectionName = sections.getOrNull(index) ?: return
        val sectionChanged = index != state.currentSectionIndex
        val entries = buildEntriesForSection(sectionName)
        val lm = binding.recyclerRight.layoutManager as? LinearLayoutManager
        val scrollAnchor =
            if (keepScroll && lm != null) {
                val firstVisible = lm.findFirstVisibleItemPosition()
                if (firstVisible != RecyclerView.NO_POSITION) {
                    val anchorView = lm.findViewByPosition(firstVisible) ?: binding.recyclerRight.getChildAt(0)
                    if (anchorView != null) {
                        val anchorPos =
                            binding.recyclerRight.getChildAdapterPosition(anchorView).takeIf { it != RecyclerView.NO_POSITION }
                                ?: firstVisible
                        val anchorOffset = lm.getDecoratedTop(anchorView) - binding.recyclerRight.paddingTop
                        anchorPos to anchorOffset
                    } else {
                        null
                    }
                } else {
                    null
                }
            } else {
                null
            }

        val changed = rightAdapter.submit(entries)
        if (sectionChanged) {
            state.currentSectionIndex = index
            state.lastFocusedLeftIndex = index
            leftAdapter.setSelected(index)
            binding.tvSection.text = sectionName
            updatePosition()
            onSectionShown(sectionName)
        }
        if (!changed && focusId == null) return
        if (sectionChanged || focusId != null) {
            state.focusRequestToken++
            state.pendingRestoreRightId = focusId
        }
        val token = ++state.sectionRenderToken
        binding.recyclerRight.post {
            if (token != state.sectionRenderToken) return@post
            if (changed && keepScroll && lm != null) {
                scrollAnchor?.let { (position, offset) ->
                    lm.scrollToPositionWithOffset(position, offset)
                }
            }
            restorePendingFocus()
        }
    }

    fun refreshSection(focusId: SettingId? = null) {
        showSection(state.currentSectionIndex, focusId = focusId)
    }

    fun refreshAboutSectionKeepPosition() {
        if (sections.getOrNull(state.currentSectionIndex) != "关于应用") return
        showSection(
            state.currentSectionIndex,
            keepScroll = true,
            focusId = state.lastFocusedRightIdForCurrentSection().takeIf { binding.recyclerRight.hasFocus() },
        )
    }

    fun ensureInitialFocus() {
        if (activity.currentFocus != null || PopupHost.peek(activity)?.hasModalView() == true) return
        if (restorePendingFocus()) return
        focusLeftAt(state.lastFocusedLeftIndex.coerceAtLeast(0))
    }

    fun restorePendingFocus(): Boolean {
        // PopupHost removes its overlay after onRestoreFocus. Let it restore its captured view.
        if (PopupHost.peek(activity)?.hasModalView() == true) return false
        if (state.pendingRestoreBack) {
            state.pendingRestoreBack = false
            binding.btnBack.requestFocus()
            return true
        }

        state.pendingRestoreRightId?.let { pendingRightId ->
            if (focusRightById(pendingRightId)) return true
            state.pendingRestoreRightId = null
        }

        val currentFocus = activity.currentFocus
        if (currentFocus?.isAttachedToWindow == true) {
            when {
                currentFocus == binding.btnBack || currentFocus == binding.btnFind -> return true
                FocusTreeUtils.isDescendantOf(currentFocus, binding.recyclerLeft) -> return true
                FocusTreeUtils.isDescendantOf(currentFocus, binding.recyclerRight) -> return true
            }
        }

        val rightId = state.lastFocusedRightIdForCurrentSection()
        if (rightId != null) {
            if (focusRightById(rightId)) return true
        }

        val leftIndex = state.pendingRestoreLeftIndex ?: state.lastFocusedLeftIndex
        if (focusLeftAt(leftIndex)) {
            return true
        }

        binding.btnBack.requestFocus()
        return true
    }

    fun focusActiveSectionTab(): Boolean {
        val count = leftAdapter.itemCount
        if (count <= 0) return false
        val safeIndex =
            state.currentSectionIndex.takeIf { it in 0 until count }
                ?: state.lastFocusedLeftIndex.takeIf { it in 0 until count }
                ?: 0
        return focusLeftAt(safeIndex)
    }

    fun focusLastSectionTab(): Boolean {
        val count = leftAdapter.itemCount
        if (count <= 0) return false
        val safeIndex =
            state.lastFocusedLeftIndex.takeIf { it in 0 until count }
                ?: state.currentSectionIndex.takeIf { it in 0 until count }
                ?: 0
        return focusLeftAt(safeIndex)
    }

    fun focusActiveSectionContent(): Boolean {
        if (state.currentSectionIndex !in 0 until leftAdapter.itemCount) return false
        if (rightAdapter.itemCount <= 0) return false

        val rememberedId = state.lastFocusedRightIdForCurrentSection()
        val targetPosition =
            rememberedId
                ?.let(rightAdapter::indexOfId)
                ?.takeIf { it != RecyclerView.NO_POSITION }
                ?: 0
        val targetId = rightAdapter.idAt(targetPosition) ?: return false
        state.pendingRestoreRightId = targetId
        return focusRightById(targetId)
    }

    fun isNavKey(keyCode: Int): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_TAB,
            -> true

            else -> false
        }
    }

    private fun buildEntriesForSection(sectionName: String, titlesOnly: Boolean = false): List<SettingEntry> {
        val prefs = BiliClient.prefs
        return when (sectionName) {
            "通用设置" ->
                listOf(
                    SettingEntry(SettingId.PerformanceMode, "性能模式", blbl.cat3399.core.prefs.PerformanceProfile.current(activity).label, null),
                    SettingEntry(SettingId.RecommendationRules, "推荐内容过滤", "管理", "按 UP 主、关键词、时长和播放量筛选"),
                    SettingEntry(SettingId.PrivateViewing, "暂停记录搜索和点播进度", prefs.privateViewing, "仅当前账号生效，仍使用登录状态访问内容"),
                    SettingEntry(SettingId.ImageQuality, "图片质量", when (prefs.imageQuality) {
                        "small" -> "小图"
                        "large" -> "大图"
                        else -> "中图"
                    }, "影响列表封面和缩略图，独立于播放画质"),
                    SettingEntry(SettingId.CoverCache, "缓存公共封面", prefs.coverCacheEnabled,
                        "本机共享，最多 64 MB。暂停记录时不使用，关闭会清除已存的封面。"),
                    SettingEntry(SettingId.ThemePreset, "主题", SettingsText.themePresetText(prefs.themePreset), null),
                    SettingEntry(SettingId.ApiSource, "接口类别", SettingsText.apiSourceText(prefs.apiSource), null),
                    SettingEntry(SettingId.UserAgent, "User-Agent", prefs.userAgent.take(60), null),
                    SettingEntry(SettingId.Ipv4OnlyEnabled, "仅使用 IPv4", prefs.ipv4OnlyEnabled, null),
                    SettingEntry(SettingId.GaiaVgate, "风控验证", if (titlesOnly) "" else gaiaVgateStatusText(), "播放被拦截后可在此手动完成人机验证"),
                    SettingEntry(SettingId.ClearCache, "清理缓存", cacheSizeText(), null),
                    SettingEntry(SettingId.ConfigTransfer, "导入/导出配置", "打开", null),
                    SettingEntry(SettingId.ClearLogin, "清除登录", if (titlesOnly) "" else loginStatusText(), null),
                )

            "页面设置" ->
                listOf(
                    SettingEntry(SettingId.StartupPage, "启动页面", SettingsText.startupPageText(activity, prefs.startupPage), null),
                    SettingEntry(SettingId.GridSpanCount, "每行卡片数量", SettingsText.gridSpanText(prefs.gridSpanCount), null),
                    SettingEntry(
                        SettingId.DynamicGridSpanCount,
                        "动态页每行卡片数量",
                        SettingsText.gridSpanText(prefs.dynamicGridSpanCount),
                        null,
                    ),
                    SettingEntry(SettingId.PgcGridSpanCount, "番剧/电视剧每行卡片数量", SettingsText.gridSpanText(prefs.pgcGridSpanCount), null),
                    SettingEntry(SettingId.UiScaleFactor, "界面大小", SettingsText.uiScaleFactorText(prefs.uiScaleFactor), null),
                    SettingEntry(SettingId.FullscreenEnabled, "全屏显示", prefs.fullscreenEnabled, null),
                    SettingEntry(SettingId.AvoidDisplayCutout, "避开挖孔/圆角区域", prefs.avoidDisplayCutout, null),
                    SettingEntry(SettingId.TabSwitchFollowsFocus, "标签页随焦点切换", prefs.tabSwitchFollowsFocus, null),
                    SettingEntry(
                        SettingId.MainAutoHideSidebarOnEnterContent,
                        "进入内容区后关闭侧边栏",
                        prefs.mainAutoHideSidebarOnEnterContent,
                        null,
                    ),
                    SettingEntry(
                        SettingId.MainBackFocusScheme,
                        "返回键焦点策略",
                        SettingsText.mainBackFocusSchemeText(prefs.mainBackFocusScheme),
                        null,
                    ),
                    SettingEntry(
                        SettingId.VideoCardLongPressAction,
                        "长按视频卡片",
                        SettingsText.videoCardLongPressActionText(prefs.videoCardLongPressAction),
                        null,
                    ),
                    SettingEntry(SettingId.CustomPageEnabled, "自定义页", prefs.customPageConfig.enabled, null),
                    SettingEntry(
                        SettingId.CustomPageContent,
                        "自定义页内容",
                        SettingsText.customPageContentText(prefs.customPageConfig),
                        null,
                    ),
                    SettingEntry(
                        SettingId.DynamicFollowingRecentUpdateDotEnabled,
                        "动态页小红点",
                        prefs.dynamicFollowingRecentUpdateDotEnabled,
                        null,
                    ),
                    SettingEntry(
                        SettingId.FollowingListOrder,
                        "关注列表排序",
                        SettingsText.followingListOrderText(prefs.followingListOrder),
                        null,
                    ),
                    SettingEntry(
                        SettingId.MainHomeVisibleTabs,
                        "主页顶部标签设置",
                        SettingsText.mainHomeVisibleTabsText(activity, prefs.mainHomeVisibleTabs),
                        "开关显隐并调整顺序；在主页顶部标签栏长按确定键也可快捷打开",
                    ),
                    SettingEntry(
                        SettingId.MainCategoryVisibleTabs,
                        "分类页显示页面",
                        SettingsText.mainCategoryVisibleTabsText(prefs.mainCategoryVisibleTabs),
                        "支持开关显隐与调整顺序",
                    ),
                    SettingEntry(
                        SettingId.MainLiveVisibleTabs,
                        "直播页显示页面",
                        SettingsText.mainLiveVisibleTabsText(prefs.mainLiveVisibleTabs),
                        "支持开关显隐与调整顺序",
                    ),
                    SettingEntry(
                        SettingId.MainMyVisibleTabs,
                        "我的页显示页面",
                        SettingsText.mainMyVisibleTabsText(activity, prefs.mainMyVisibleTabs),
                        "支持开关显隐与调整顺序",
                    ),
                )

            "播放设置" ->
                listOf(
                    SettingEntry(SettingId.PlayerPreferredQn, "默认画质", SettingsText.qnText(prefs.playerPreferredQn), null),
                    SettingEntry(
                        SettingId.PlayerPreferredQnPortrait,
                        "默认画质（竖屏）",
                        SettingsText.qnText(prefs.playerPreferredQnPortrait),
                        null,
                    ),
                    SettingEntry(
                        SettingId.PlayerPreferredQnPgc,
                        "番剧/影视默认画质",
                        SettingsText.qnText(prefs.playerPreferredQnPgc),
                        null,
                    ),
                    SettingEntry(SettingId.PlayerPreferredAudioId, "默认音质", SettingsText.audioText(prefs.playerPreferredAudioId), null),
                    SettingEntry(
                        SettingId.PlayerSeamlessQualitySwitchEnabled,
                        "无缝切换画质",
                        prefs.playerSeamlessQualitySwitchEnabled,
                        null,
                    ),
                    SettingEntry(SettingId.PlayerSpeed, "默认播放速度", String.format(java.util.Locale.US, "%.2fx", prefs.playerSpeed), null),
                    SettingEntry(
                        SettingId.PlayerShortSeekStepSeconds,
                        "点按快进秒数",
                        SettingsText.seekStepSecondsText(prefs.playerShortSeekStepSeconds),
                        null,
                    ),
                    SettingEntry(
                        SettingId.PlayerHoldSeekSpeed,
                        "长按快进倍率",
                        String.format(java.util.Locale.US, "%.2fx", prefs.playerHoldSeekSpeed),
                        null,
                    ),
                    SettingEntry(SettingId.PlayerHoldSeekMode, "长按快进模式", SettingsText.holdSeekModeText(prefs.playerHoldSeekMode), null),
                    SettingEntry(
                        SettingId.PlayerHoldScrubTraverseSeconds,
                        "拖完整个视频所需时间",
                        SettingsText.seekStepSecondsText(prefs.playerHoldScrubTraverseSeconds),
                        null,
                    ),
                    SettingEntry(
                        SettingId.PlayerHoldScrubFixedStepSeconds,
                        "固定时间拖动进度条间隔",
                        SettingsText.seekStepSecondsText(prefs.playerHoldScrubFixedStepSeconds),
                        null,
                    ),
                    SettingEntry(SettingId.PlayerAutoResumeEnabled, "自动跳到上次播放位置", prefs.playerAutoResumeEnabled, null),
                    SettingEntry(
                        SettingId.PlayerAutoSkipSegmentsEnabled,
                        "自动跳过片段（空降助手）",
                        prefs.playerAutoSkipSegmentsEnabled,
                        null,
                    ),
                    SettingEntry(
                        SettingId.PlayerAutoSkipSegmentCategories,
                        "自动跳过片段类型",
                        SettingsText.playerAutoSkipSegmentCategoriesText(prefs.playerAutoSkipSegmentCategories),
                        null,
                    ),
                    SettingEntry(
                        SettingId.PlayerAutoSkipServerBaseUrl,
                        "空降助手服务器地址",
                        activity.getString(
                            if (prefs.playerAutoSkipServerBaseUrl == AppPrefs.DEFAULT_PLAYER_AUTO_SKIP_SERVER_BASE_URL) {
                                R.string.settings_server_default
                            } else {
                                R.string.settings_server_custom
                            },
                        ),
                        null,
                    ),
                    SettingEntry(SettingId.PlayerOpenDetailBeforePlay, "播放前打开详情页", prefs.playerOpenDetailBeforePlay, null),
                    SettingEntry(SettingId.PlayerPlaybackMode, "播放模式", SettingsText.playbackModeText(prefs.playerPlaybackMode), null),
                    SettingEntry(
                        SettingId.PlayerSettingsApplyToGlobal,
                        "播放器设置应用到全局",
                        prefs.playerSettingsApplyToGlobal,
                        null,
                    ),
                    SettingEntry(SettingId.SubtitlePreferredLang, "字幕语言", SettingsText.subtitleLangText(prefs.subtitlePreferredLang), null),
                    SettingEntry(SettingId.SubtitleTextSizeSp, "字幕字体大小", prefs.subtitleTextSizeSp.toInt().toString(), null),
                    SettingEntry(
                        SettingId.SubtitleBottomPaddingFraction,
                        "字幕底部间距",
                        SettingsText.subtitleBottomPaddingText(prefs.subtitleBottomPaddingFraction),
                        null,
                    ),
                    SettingEntry(
                        SettingId.SubtitleBackgroundOpacity,
                        "字幕背景不透明度",
                        SettingsText.subtitleBackgroundOpacityText(prefs.subtitleBackgroundOpacity),
                        null,
                    ),
                    SettingEntry(SettingId.SubtitleEnabledDefault, "默认开启字幕", prefs.subtitleEnabledDefault, null),
                    SettingEntry(SettingId.PlayerPreferredCodec, "视频编码", prefs.playerPreferredCodec, null),
                    SettingEntry(SettingId.PlayerOsdButtons, "控制栏按钮", SettingsText.playerOsdButtonsText(prefs.playerOsdButtons), null),
                    SettingEntry(SettingId.PlayerUpQuickCardEnabled, "UP关注卡片", prefs.playerUpQuickCardEnabled, null),
                    SettingEntry(SettingId.PlayerDoubleBackToExit, "按两次退出键才退出播放器", prefs.playerDoubleBackToExit, null),
                    SettingEntry(
                        SettingId.PlayerDownKeyOsdFocusTarget,
                        "下键呼出OSD后焦点",
                        SettingsText.downKeyOsdFocusTargetText(prefs.playerDownKeyOsdFocusTarget),
                        null,
                    ),
                    SettingEntry(
                        SettingId.PlayerTogglePlayStateShowOsd,
                        "全屏下切换播放状态是否弹出OSD",
                        prefs.playerTogglePlayStateShowOsd,
                        null,
                    ),
                    SettingEntry(
                        SettingId.PlayerPersistentBottomProgressEnabled,
                        "底部常驻进度条",
                        prefs.playerPersistentBottomProgressEnabled,
                        null,
                    ),
                    SettingEntry(
                        SettingId.PlayerPersistentClockEnabled,
                        "常驻时间显示",
                        prefs.playerPersistentClockEnabled,
                        null,
                    ),
                    SettingEntry(
                        SettingId.PlayerPersistentOnlineCountEnabled,
                        "常驻观看人数",
                        prefs.playerPersistentOnlineCountEnabled,
                        "点播和直播隐藏控制栏时在右上角常驻显示当前观看人数",
                    ),
                    SettingEntry(
                        SettingId.PlayerVideoResizeMode,
                        "默认画面比例",
                        blbl.cat3399.feature.player.PlayerVideoResizeMode.fromPrefValue(prefs.playerVideoResizeMode).label,
                        "竖屏视频推荐使用「适应画面（完整显示）」",
                    ),
                    SettingEntry(
                        SettingId.PlayerTouchGesturesEnabled,
                        "触摸手势",
                        prefs.playerTouchGesturesEnabled,
                        null,
                    ),
                    SettingEntry(
                        SettingId.PlayerVideoShotPreviewSize,
                        "缩略图显示",
                        SettingsText.videoShotPreviewSizeText(prefs.playerVideoShotPreviewSize),
                        null,
                    ),
                )

            "其他设置" ->
                listOf(
                    SettingEntry(SettingId.PlayerRenderView, "渲染视图", SettingsText.renderViewText(prefs.playerRenderViewType), null),
                    SettingEntry(SettingId.PlayerEngineKind, "播放器内核", SettingsText.playerEngineText(prefs.playerEngineKind), null),
                    SettingEntry(
                        SettingId.PlayerCustomShortcuts,
                        "自定义播放快捷键",
                        prefs.playerCustomShortcuts.let { if (it.isEmpty()) "未设置" else "已设置 ${it.size} 个" },
                        "播放时按指定按键执行动作或切换播放设置（再按一次切回上次值）",
                    ),
                    SettingEntry(
                        SettingId.PlayerAudioBalance,
                        "音量均衡",
                        AudioBalanceLevel.fromPrefValue(prefs.playerAudioBalanceLevel).label,
                        null,
                    ),
                    SettingEntry(SettingId.PlayerCdnPreference, "CDN线路", SettingsText.cdnText(prefs.playerCdnPreference), null),
                    SettingEntry(
                        SettingId.LiveHighBitrateEnabled,
                        "提高直播码率",
                        prefs.liveHighBitrateEnabled,
                        "如果直播遇到问题,请关闭此功能",
                    ),
                    SettingEntry(SettingId.PlayerDebugEnabled, "显示视频调试信息", prefs.playerDebugEnabled, null),
                )

            "弹幕设置" ->
                listOf(
                    SettingEntry(SettingId.DanmakuEnabled, "弹幕开关", prefs.danmakuEnabled, null),
                    SettingEntry(
                        SettingId.DanmakuOpacity,
                        "弹幕不透明度",
                        SettingsText.opacityText(prefs.danmakuOpacity),
                        null,
                    ),
                    SettingEntry(SettingId.DanmakuTextSizeSp, "弹幕字体大小", prefs.danmakuTextSizeSp.toInt().toString(), null),
                    SettingEntry(SettingId.DanmakuFontWeight, "字体粗细", SettingsText.danmakuFontWeightText(prefs.danmakuFontWeight), null),
                    SettingEntry(SettingId.DanmakuStrokeWidthPx, "弹幕文字描边粗细", prefs.danmakuStrokeWidthPx.toString(), null),
                    SettingEntry(SettingId.DanmakuArea, "弹幕占屏比", SettingsText.areaText(prefs.danmakuArea), null),
                    SettingEntry(SettingId.DanmakuLaneDensity, "轨道密度", SettingsText.danmakuLaneDensityText(prefs.danmakuLaneDensity), null),
                    SettingEntry(SettingId.DanmakuSpeed, "弹幕速度", prefs.danmakuSpeed.toString(), null),
                    SettingEntry(SettingId.DanmakuFollowBiliShield, "跟随B站弹幕屏蔽", prefs.danmakuFollowBiliShield, null),
                    SettingEntry(SettingId.DanmakuShowHighLikeIcon, "显示高赞弹幕图标", prefs.danmakuShowHighLikeIcon, null),
                    SettingEntry(SettingId.DanmakuMerge, "合并重复弹幕", prefs.danmakuMergeEnabled, "合并短时间内重复的弹幕"),
                    SettingEntry(SettingId.TimelineHeat, "进度条弹幕热度", prefs.timelineHeatEnabled, "显示已加载片段的弹幕密度"),
                    SettingEntry(SettingId.DanmakuAiShieldEnabled, "智能云屏蔽", prefs.danmakuAiShieldEnabled, null),
                    SettingEntry(SettingId.DanmakuAiShieldLevel, "智能云屏蔽等级", SettingsText.aiLevelText(prefs.danmakuAiShieldLevel), null),
                    SettingEntry(SettingId.DanmakuAllowScroll, "允许滚动弹幕", prefs.danmakuAllowScroll, null),
                    SettingEntry(SettingId.DanmakuAllowTop, "允许顶部悬停弹幕", prefs.danmakuAllowTop, null),
                    SettingEntry(SettingId.DanmakuAllowBottom, "允许底部悬停弹幕", prefs.danmakuAllowBottom, null),
                    SettingEntry(SettingId.DanmakuAllowColor, "允许彩色弹幕", prefs.danmakuAllowColor, null),
                    SettingEntry(SettingId.DanmakuAllowSpecial, "允许特殊弹幕", prefs.danmakuAllowSpecial, null),
                )

            "关于应用" ->
                buildList {
                    add(SettingEntry(SettingId.AppVersion, "BiliDeck", BuildConfig.VERSION_NAME, "家庭大屏版 · " + SettingsConstants.MAINTAINER))
                    add(SettingEntry(SettingId.UsageTips, "使用指南", "常用操作", "遥控器、搜索与播放"))
                    if (ApkUpdater.enabled && ApkUpdater.hasUpdateKey) {
                        add(aboutUpdateEntry())
                        add(SettingEntry(SettingId.AutoUpdateCheckEnabled, "自动检查更新", prefs.autoUpdateCheckEnabled, "启动时检查，安装前需确认"))
                    }
                    add(if (titlesOnly) SettingEntry(SettingId.PlayerKernelCheck, "播放器内核检测", "", null) else playerKernelEntry())
                    add(SettingEntry(SettingId.ExportLogs, "导出日志", "保存到本机", "包含设备与播放诊断信息，请妥善保管"))
                    add(SettingEntry(SettingId.ProjectUrl, "项目主页", SettingsConstants.MAINTAINER + "/blbl", "打开或复制地址"))
                    add(SettingEntry(SettingId.OpenSource, "开源致谢", "查看来源", "原始项目、播放与解码组件"))
                }

            "设备信息" ->
                listOf(
                    SettingEntry(SettingId.DeviceCpu, "CPU", Build.SUPPORTED_ABIS.firstOrNull().orEmpty(), null),
                    SettingEntry(SettingId.DeviceModel, "设备", "${Build.MANUFACTURER} ${Build.MODEL}", null),
                    SettingEntry(SettingId.DeviceSystem, "系统", "Android ${Build.VERSION.RELEASE} API${Build.VERSION.SDK_INT}", null),
                    SettingEntry(SettingId.DeviceScreen, "屏幕", SettingsText.screenText(activity.resources), null),
                    SettingEntry(SettingId.DeviceRam, "RAM", if (titlesOnly) "" else SettingsText.ramText(activity), null),
                    SettingEntry(SettingId.DeviceDecoder, "硬件解码器", if (titlesOnly) "" else deviceCodecSupportValue, null),
                )

            else -> emptyList()
        }
    }

    private fun playerKernelEntry(): SettingEntry {
        val available = IjkPlayerPlugin.status(activity) == IjkPlayerPlugin.InstallStatus.Installed
        return SettingEntry(SettingId.PlayerKernelCheck, "播放器内核检测",
            if (available) "ExoPlayer · IjkPlayer" else "ExoPlayer", "在本机检测内置播放组件")
    }

    private fun gaiaVgateStatusText(): String {
        val now = System.currentTimeMillis()
        val tokenCookie = BiliClient.cookies.getCookie("x-bili-gaia-vtoken")
        val tokenOk = tokenCookie != null && tokenCookie.expiresAt > now
        val voucherOk = !BiliClient.prefs.gaiaVgateVVoucher.isNullOrBlank()
        return when {
            tokenOk -> activity.getString(R.string.verification_valid)
            voucherOk -> "待验证"
            else -> "无"
        }
    }

    private fun loginStatusText(): String {
        val count = BiliClient.accounts.accounts().size
        return when {
            count > 1 -> "已登录 ${count} 个帐号"
            BiliClient.cookies.hasSessData() -> "已登录"
            else -> "未登录"
        }
    }

    private fun cacheSizeText(): String {
        val size = state.cacheSizeBytes ?: return "-"
        return SettingsText.formatBytes(size)
    }

    private fun aboutUpdateEntry(): SettingEntry {
        val currentVersion = BuildConfig.VERSION_NAME
        val title = activity.getString(R.string.update_check)
        val defaultDesc = "从家庭后台检查 BiliDeck 新版本"
        return when (val checkState = state.testUpdateCheckState) {
            TestUpdateCheckState.Idle -> SettingEntry(SettingId.CheckUpdate, title, "点击检查", defaultDesc)
            TestUpdateCheckState.Checking -> SettingEntry(SettingId.CheckUpdate, title, "检查中…", "正在获取更新日志…")

            is TestUpdateCheckState.Latest ->
                SettingEntry(
                    SettingId.CheckUpdate,
                    title,
                    "已是最新版",
                    "当前：$currentVersion / 最新：${checkState.latestVersion}",
                )

            is TestUpdateCheckState.UpdateAvailable ->
                SettingEntry(SettingId.CheckUpdate, title, "新版本 ${checkState.latestVersion}", "当前：$currentVersion，点击更新")

            is TestUpdateCheckState.Unavailable -> SettingEntry(SettingId.CheckUpdate, title, "重新检查", checkState.message)
            TestUpdateCheckState.Error ->
                SettingEntry(
                    SettingId.CheckUpdate,
                    title,
                    activity.getString(R.string.update_check_failed),
                    activity.getString(R.string.update_check_retry),
                )
        }
    }

    private fun focusRightById(id: SettingId): Boolean {
        val pos = rightAdapter.indexOfId(id)
        if (pos == RecyclerView.NO_POSITION) return false
        return focusRightAt(pos, id)
    }

    private fun focusRightAt(position: Int, expectedId: SettingId): Boolean {
        if (position < 0 || position >= rightAdapter.itemCount) return false
        return focusRecyclerItemAt(
            recyclerView = binding.recyclerRight,
            position = position,
            onFocused = {
                if (rightAdapter.idAt(position) == expectedId) {
                    state.rememberFocusedRightId(expectedId)
                    state.pendingRestoreRightId = null
                }
            },
        )
    }

    private fun focusLeftAt(position: Int): Boolean {
        if (position < 0 || position >= leftAdapter.itemCount) return false
        return focusRecyclerItemAt(
            recyclerView = binding.recyclerLeft,
            position = position,
            onFocused = {},
        )
    }

    private fun focusRecyclerItemAt(
        recyclerView: RecyclerView,
        position: Int,
        onFocused: () -> Unit,
    ): Boolean {
        val token = ++state.focusRequestToken
        return recyclerView.requestFocusAdapterPositionReliable(
            position = position,
            smoothScroll = false,
            isAlive = {
                token == state.focusRequestToken &&
                    !activity.isFinishing &&
                    !activity.isDestroyed
            },
            onFocused = onFocused,
        )
    }
}
