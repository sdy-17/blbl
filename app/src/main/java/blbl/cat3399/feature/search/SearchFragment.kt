package blbl.cat3399.feature.search

import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.ImageView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.image.makeQr
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.popup.PopupAction
import blbl.cat3399.core.ui.popup.PopupActionRole
import blbl.cat3399.core.ui.popup.PopupHandle
import blbl.cat3399.feature.following.UpDetailActivity
import blbl.cat3399.feature.live.LivePlayerActivity
import blbl.cat3399.feature.player.PlayerActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import blbl.cat3399.R
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.model.BangumiSeason
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.FocusTreeUtils
import blbl.cat3399.databinding.FragmentSearchBinding
import blbl.cat3399.feature.my.BangumiDetailActivity
import blbl.cat3399.feature.video.removeVideoCardAndRestoreFocus
import blbl.cat3399.ui.BackPressHandler
import blbl.cat3399.ui.RefreshKeyHandler
import blbl.cat3399.ui.SidebarFocusHost

class SearchFragment : Fragment(), BackPressHandler, RefreshKeyHandler {
    private var _binding: FragmentSearchBinding? = null
    private val binding get() = _binding!!

    private val state = SearchState()
    private lateinit var adapters: SearchAdapters
    private var renderer: SearchRenderer? = null
    private var interactor: SearchInteractor? = null
    private var searchOwner: String? = null
    private var privateViewing: Boolean? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSearchBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        ensureAdapters()
        val interactor = SearchInteractor(fragment = this, state = state)
        val renderer = SearchRenderer(fragment = this, binding = binding, state = state, interactor = interactor, adapters = adapters)
        interactor.renderer = renderer

        this.interactor = interactor
        this.renderer = renderer

        // The draft may contain private queries or tracking parameters from a link.
        binding.tvQuery.isSaveEnabled = false
        binding.btnPhoneInput.setOnClickListener { showPhoneInput() }
        binding.btnVoiceInput.setOnClickListener {
            voiceInput.begin(BiliClient.profileKey())
            try {
                voiceSearch.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "说出视频名称或 UP 主"))
            } catch (_: android.content.ActivityNotFoundException) {
                voiceInput.cancel()
                AppToast.show(requireContext(), "设备未安装语音识别服务，可使用手机输入")
            } catch (_: SecurityException) {
                voiceInput.cancel()
                AppToast.show(requireContext(), "系统未允许语音识别，可使用手机输入")
            }
        }
        interactor.reloadHistory()
        renderer.setupInput()
        renderer.setupResults()
        syncSearchSession()
        renderer.applyUiScale()
        interactor.loadHotAndDefault()

        if (state.resultsVisible) {
            renderer.showResults()
        } else {
            renderer.showInput()
            interactor.scheduleMiddleList(state.query)
        }
        if (savedInstanceState == null) {
            renderer.focusFirstKey()
        }
    }

    private var navigation: Job? = null
    private var phoneInput: Job? = null
    private var phoneServer: PhoneInputServer? = null
    private var pairing: PopupHandle? = null
    private val voiceInput = VoiceSearchInput()
    private val voiceSearch = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val text = if (result.resultCode == android.app.Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        } else null
        voiceInput.receive(text)
        consumeVoiceResult()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        voiceInput.begin(savedInstanceState?.getString(VOICE_PROFILE))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        voiceInput.requestedProfile?.let { outState.putString(VOICE_PROFILE, it) }
    }

    private fun consumeVoiceResult() {
        voiceInput.take(BiliClient.profileKey(), isResumed && _binding != null, isHidden)
            ?.let(::onSearchKeywordClicked)
    }

    private fun canAcceptInput(profile: String): Boolean =
        isResumed && !isHidden && _binding != null && BiliClient.profileKey() == profile

    private fun closePhone() {
        phoneServer?.close()
        phoneServer = null
        phoneInput?.cancel()
        phoneInput = null
        val handle = pairing
        pairing = null
        handle?.dismiss()
    }

    private fun showPhoneInput() {
        closePhone()
        val profile = BiliClient.profileKey()
        val server = PhoneInputServer()
        phoneServer = server
        phoneInput = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val bitmap = withContext(Dispatchers.IO) { makeQr(server.start(), 480, margin = 4) }
                if (!canAcceptInput(profile) || phoneServer !== server) return@launch
                val handle = AppPopup.custom(
                    context = requireContext(), title = "局域网扫码 · 2 分钟有效，请勿输入敏感信息",
                    actions = listOf(PopupAction(PopupActionRole.NEGATIVE, "取消")),
                    onDismiss = {
                        if (phoneServer === server) {
                            phoneServer = null
                            pairing = null
                            server.close()
                            phoneInput?.cancel()
                        }
                    },
                ) { context ->
                    ImageView(context).apply {
                        adjustViewBounds = true
                        maxHeight = (resources.displayMetrics.heightPixels * 0.45f).toInt()
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        contentDescription = "手机输入二维码"
                        setImageBitmap(bitmap)
                    }
                } ?: return@launch
                pairing = handle
                val text = withContext(Dispatchers.IO) { server.receive() }
                if (phoneServer !== server || !canAcceptInput(profile)) return@launch
                // PopupHost replaces the QR modal. Keep the new handle for onPause and account changes.
                phoneServer = null
                var confirmation: PopupHandle? = null
                confirmation = AppPopup.confirm(
                    requireContext(), "使用手机发送的内容？", text, positiveText = "打开",
                    onPositive = {
                        if (pairing === confirmation && canAcceptInput(profile)) {
                            pairing = null
                            onSearchKeywordClicked(text)
                        }
                    },
                    onDismiss = { if (pairing === confirmation) pairing = null },
                )
                pairing = confirmation
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (phoneServer === server && canAcceptInput(profile)) {
                    AppToast.show(requireContext(), if (e is java.net.SocketTimeoutException) "二维码已过期，请重新打开"
                        else "无法配对，请确认手机和电视在同一局域网")
                }
            } finally {
                server.close()
                if (phoneServer === server) {
                    phoneServer = null
                    pairing?.dismiss()
                    pairing = null
                }
            }
        }
    }

    internal fun cancelLinkNavigation() {
        navigation?.cancel()
        navigation = null
    }

    internal fun openVideoLink(parsed: SharedMedia) {
        val profile = BiliClient.profileKey()
        navigation = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val target = if (parsed is SharedMedia.ShortLink) SharedMedia.expand(parsed) else parsed
                val context = requireContext()
                val intent = when (target) {
                    is SharedMedia.Video -> {
                        val detail = target.aid?.let { BiliApi.videoDetail(it) }
                        val bvid = detail?.bvid ?: target.bvid
                        val cid = target.page?.let { page ->
                            (detail ?: BiliApi.videoDetail(bvid)).pages.firstOrNull { it.page == page }?.cid
                                ?: error("missing page")
                        }
                        Intent(context, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_BVID, bvid).apply {
                            cid?.let { putExtra(PlayerActivity.EXTRA_CID, it) }
                            target.startSec?.let { putExtra(PlayerActivity.EXTRA_EXPLICIT_POSITION_MS, it * 1000L) }
                        }
                    }
                    is SharedMedia.Live -> Intent(context, LivePlayerActivity::class.java).putExtra(LivePlayerActivity.EXTRA_ROOM_ID, target.id)
                    is SharedMedia.Author -> Intent(context, UpDetailActivity::class.java).putExtra(UpDetailActivity.EXTRA_MID, target.mid)
                    is SharedMedia.Season -> {
                        val season = if (target.episode) BiliApi.bangumiSeasonDetailByEpId(target.id).seasonId else target.id
                        Intent(context, BangumiDetailActivity::class.java)
                            .putExtra(BangumiDetailActivity.EXTRA_SEASON_ID, season).apply {
                                if (target.episode) putExtra(BangumiDetailActivity.EXTRA_CONTINUE_EP_ID, target.id)
                            }
                    }
                    else -> error("unsupported link")
                }
                if (canAcceptInput(profile)) startActivity(intent)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (canAcceptInput(profile)) AppToast.show(requireContext(), "链接无法打开，请检查地址或分 P 后重试")
            }
        }
    }

    override fun onPause() {
        closePhone()
        cancelLinkNavigation()
        super.onPause()
    }

    override fun handleBackPressed(): Boolean {
        val b = _binding ?: return false
        val r = renderer ?: return false
        val resultsVisible = b.panelResults.visibility == View.VISIBLE
        val focused = activity?.currentFocus
        if (focused == null || !FocusTreeUtils.isDescendantOf(focused, b.root)) return false
        AppLog.d("Back", "SearchFragment handleBackPressed resultsVisible=$resultsVisible")
        return if (resultsVisible) {
            r.showInput()
            r.focusFirstKey()
            true
        } else {
            // Search (input panel) behaves like Dynamic: Back in page content returns to the sidebar.
            (activity as? SidebarFocusHost)?.requestFocusSidebarSelectedNav() == true
        }
    }

    override fun onResume() {
        super.onResume()
        refreshDiscoveryIfNeeded()
        renderer?.onResume()
        interactor?.renderInputPanelFromState()
        consumeVoiceResult()
    }

    private fun syncSearchSession(): Boolean {
        val active = interactor ?: return false
        val owner = BiliClient.profileKey()
        val paused = BiliClient.prefs.privateViewing
        if (owner == searchOwner && privateViewing == paused) return false
        val changed = searchOwner != null
        searchOwner = owner
        privateViewing = paused
        state.hot.reset(paused)
        state.suggestions.reset(paused)
        if (changed) {
            voiceInput.cancel()
            closePhone()
            cancelLinkNavigation()
            state.query = ""
            state.lastFocusedSuggestPos = 0
            state.lastFocusedKeyPos = 0
            active.discardResults()
            active.renderInputPanelFromState()
        }
        return changed
    }

    private fun refreshDiscoveryIfNeeded() {
        val active = interactor ?: return
        if (syncSearchSession()) {
            active.loadHotAndDefault()
        } else if (!isHidden && !state.resultsVisible) {
            if (state.hot.expired()) active.loadHot()
            if (state.suggestions.expired()) active.scheduleMiddleList(state.query)
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) {
            voiceInput.cancel()
            closePhone()
            cancelLinkNavigation()
        }
        if (!hidden) {
            // Returning from Bangumi/Media detail uses add+hide, so SearchFragment won't get onResume().
            // Re-run the minimal "shown again" hooks to restore focus and other pending UI actions.
            refreshDiscoveryIfNeeded()
            interactor?.renderInputPanelFromState()
            renderer?.onShown()
        }
    }

    override fun handleRefreshKey(): Boolean {
        val b = _binding ?: return false
        if (!isResumed) return false
        if (b.panelResults.visibility != View.VISIBLE) {
            interactor?.refreshDiscovery()
            return true
        }
        if (b.swipeRefresh.isRefreshing) return true
        interactor?.resetAndLoad()
        return true
    }

    override fun onDestroyView() {
        voiceInput.cancel()
        closePhone()
        cancelLinkNavigation()
        interactor?.release()
        interactor = null
        renderer?.release()
        renderer = null
        state.lastAppliedUiScale = null
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val VOICE_PROFILE = "voice_profile"

        fun newInstance() = SearchFragment()
    }

    private fun ensureAdapters() {
        if (::adapters.isInitialized) return
        adapters = SearchAdapters(this, state)
    }

    internal fun onSearchKeyClicked(key: String) {
        interactor?.onKeyClicked(key)
    }

    internal fun onSearchKeywordClicked(keyword: String) {
        interactor?.onKeywordClicked(keyword)
    }

    internal fun retrySearchWords(hot: Boolean) {
        if (!isResumed || isHidden || state.resultsVisible) return
        if (hot) interactor?.loadHot(force = true) else interactor?.scheduleMiddleList(state.query, force = true)
    }

    internal fun confirmClearHistory() {
        val profile = BiliClient.profileKey()
        if (!canAcceptInput(profile) || state.history.isEmpty() || state.resultsVisible) return
        AppPopup.confirm(
            requireContext(), "清空搜索记录？", "将删除当前账号在本机的 ${state.history.size} 条搜索记录。",
            positiveText = "清空", preferCancel = true,
            onPositive = {
                if (canAcceptInput(profile) && !state.resultsVisible && !BiliClient.prefs.privateViewing) {
                    interactor?.clearHistory()
                }
            },
        )
    }

    internal fun editSearchWord(item: SearchSuggestionItem, position: Int): Boolean {
        val profile = BiliClient.profileKey()
        if (item.status != null || !canAcceptInput(profile) || state.resultsVisible) return false
        fun fill() {
            if (!canAcceptInput(profile) || state.resultsVisible) return
            interactor?.setQuery(item.keyword)
            renderer?.focusFirstKey()
        }
        if (!item.isHistory) {
            fill()
            return true
        }
        var editing = false
        AppPopup.singleChoice(
            requireContext(), item.keyword, listOf("填入搜索框继续编辑", "删除这条搜索记录"), 0,
            onRestoreFocus = {
                if (editing) fill()
                editing
            },
        ) { index, _ ->
            if (!canAcceptInput(profile) || state.resultsVisible || BiliClient.prefs.privateViewing) return@singleChoice
            if (index == 0) editing = true
            else if (index == 1) interactor?.removeHistory(item.keyword, position)
        }
        return true
    }

    internal fun openSearchVideoAt(position: Int) {
        renderer?.openVideoAt(position)
    }

    internal fun openSearchVideoDetailAt(position: Int) {
        renderer?.openDetailAt(position)
    }

    internal fun removeSearchVideoCardAndRestoreFocus(stableKey: String) {
        if (!::adapters.isInitialized) return
        (_binding?.recyclerResults).removeVideoCardAndRestoreFocus(
            adapter = adapters.videoAdapter,
            stableKey = stableKey,
            isAlive = { _binding != null && isResumed },
        )
    }

    internal fun openBangumiDetail(season: BangumiSeason, isDrama: Boolean) {
        if (!isAdded) return
        startActivity(
            Intent(requireContext(), BangumiDetailActivity::class.java)
                .putExtra(BangumiDetailActivity.EXTRA_SEASON_ID, season.seasonId)
                .putExtra(BangumiDetailActivity.EXTRA_IS_DRAMA, isDrama),
        )
    }
}
