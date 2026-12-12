package blbl.cat3399.feature.my

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
import blbl.cat3399.R
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.model.HistoryEntry
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.DpadGridController
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.postIfAlive
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.core.util.Format
import blbl.cat3399.databinding.FragmentWatchLibraryBinding
import blbl.cat3399.feature.following.LoadedListSearch
import blbl.cat3399.feature.following.openUpDetailFromVideoCard
import blbl.cat3399.feature.login.QrLoginActivity
import blbl.cat3399.feature.player.PlayerActivity
import blbl.cat3399.feature.video.VideoCardActionController
import blbl.cat3399.feature.video.VideoCardAdapter
import blbl.cat3399.feature.video.VideoCardDismissBehavior
import blbl.cat3399.feature.video.VideoCardVisibilityFilter
import blbl.cat3399.feature.video.buildVideoCardPlaylistToken
import blbl.cat3399.feature.video.historyVideoCardPlaylistItem
import blbl.cat3399.feature.video.openVideoDetailFromCards
import blbl.cat3399.ui.RefreshKeyHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext

class MyToViewFragment : Fragment(), MyTabSwitchFocusTarget, RefreshKeyHandler {
    private val continuing get() = arguments?.getBoolean("continue") == true
    private var filter = WatchFilter.ALL
    private var order = WatchOrder.ORIGINAL
    private var shuffleSeed = 0
    private val library = LoadedListSearch.videos()
    private var budgetMinutes = 0
    private var planJob: Job? = null

    companion object {
        fun newContinue() = MyToViewFragment().apply { arguments = Bundle().apply { putBoolean("continue", true) } }
    }

    private var _binding: FragmentWatchLibraryBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: VideoCardAdapter
    private var loadState = WatchLoadState.INITIAL
    private var profile: String? = null
    private var loadJob: Job? = null
    private var actionJob: Job? = null
    private val removedDuringLoad = HashSet<String>()
    private var focusRequest = 0
    private var pendingFocusFirstItemFromTabSwitch: Boolean = false
    private var dpadGridController: DpadGridController? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentWatchLibraryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        fun isCurrent(owner: String?) = _binding?.root === view && owner == profile && sameProfile()

        val controls = listOf(binding.filter, binding.search, binding.sort, binding.budget)
        controls.forEach { control ->
            control.setOnKeyListener { _, code, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (code) {
                    KeyEvent.KEYCODE_DPAD_UP -> focusSelectedMyTabIfAvailable()
                    KeyEvent.KEYCODE_DPAD_DOWN -> requestFocusFirstItemFromTabSwitch()
                    else -> false
                }
            }
        }
        binding.empty.setOnKeyListener { _, code, event ->
            if (event.action != KeyEvent.ACTION_DOWN || code != KeyEvent.KEYCODE_DPAD_UP) return@setOnKeyListener false
            if (binding.controls.visibility == View.VISIBLE) binding.filter.requestFocus() else focusSelectedMyTabIfAvailable()
        }
        binding.search.setOnClickListener {
            val owner = profile
            librarySearch(requireContext(), getString(R.string.library_search_later), library.text,
                getString(R.string.library_local_hint)) { text ->
                if (isCurrent(owner)) {
                    library.search(text)
                    applyFilter()
                    binding.recycler.scrollToPosition(0)
                }
            }
        }
        binding.budget.setOnClickListener {
            val owner = profile
            val options = listOf(0, 10, 15, 20, 30, 45, 60, 90, 120)
            val labels = options.map {
                if (it == 0) getString(R.string.watch_plan_off) else getString(R.string.watch_plan_minutes, it)
            }
            AppPopup.singleChoice(requireContext(), getString(R.string.watch_plan_dialog), labels,
                options.indexOf(budgetMinutes)) { index, _ ->
                if (!isCurrent(owner)) return@singleChoice
                budgetMinutes = options[index]
                applyFilter()
                binding.recycler.scrollToPosition(0)
            }
        }
        binding.sort.setOnClickListener {
            val owner = profile
            AppPopup.singleChoice(requireContext(), "稍后再看排序",
                WatchOrder.entries.map { it.label }, order.ordinal) { index, _ ->
                if (!isCurrent(owner)) return@singleChoice
                order = WatchOrder.entries[index]
                if (order == WatchOrder.RANDOM) shuffleSeed = kotlin.random.Random.nextInt()
                applyFilter()
                binding.recycler.scrollToPosition(0)
            }
        }
        binding.filter.setOnClickListener {
            val owner = profile
            AppPopup.singleChoice(requireContext(), "按剩余时间筛选 · ${BiliClient.prefs.playerSpeed}×",
                WatchFilter.entries.map { it.label }, filter.ordinal) { index, _ ->
                if (!isCurrent(owner)) return@singleChoice
                filter = WatchFilter.entries[index]
                applyFilter()
                binding.recycler.scrollToPosition(0)
            }
        }
        binding.empty.setOnClickListener {
            when (emptyAction()) {
                WatchEmptyAction.LOGIN -> startActivity(Intent(requireContext(), QrLoginActivity::class.java))
                WatchEmptyAction.CLEAR_FILTERS -> {
                    library.search("")
                    filter = WatchFilter.ALL
                    budgetMinutes = 0
                    binding.filter.requestFocus()
                    applyFilter()
                }
                WatchEmptyAction.RETRY, WatchEmptyAction.REFRESH -> handleRefreshKey()
                null -> Unit
            }
        }
        run {
            val viewScope = viewLifecycleOwner.lifecycleScope
            val actions = SupervisorJob(viewScope.coroutineContext[Job]).also { actionJob = it }
            val actionController =
                VideoCardActionController(
                    context = requireContext(),
                    scope = viewScope + actions,
                    dismissBehavior = VideoCardDismissBehavior.DeleteToView,
                    onOpenDetail = { _, pos -> openDetail(pos) },
                    onOpenUp = { card -> openUpDetailFromVideoCard(card) },
                    onCardRemoved = { stableKey ->
                        if (!sameProfile()) return@VideoCardActionController
                        if (loadJob?.isActive == true) removedDuringLoad.add(stableKey)
                        library.remove { it.stableKey() == stableKey }
                        // Keep the old focus anchor until the replacement plan is ready.
                        applyFilter()
                    },
                )
            adapter =
                VideoCardAdapter(
                    onClick = { card, pos ->
                        if (!isResumed || !sameProfile()) return@VideoCardAdapter
                        if (continuing) {
                            openContinue(card, restart = false)
                        } else if (BiliClient.prefs.playerOpenDetailBeforePlay) {
                            requireContext().openVideoDetailFromCards(
                                cards = adapter.snapshot(),
                                position = pos,
                                source = "MyToView",
                            )
                        } else {
                            val token =
                                adapter.snapshot().buildVideoCardPlaylistToken(
                                    index = pos,
                                    source = "MyToView",
                                ) ?: return@VideoCardAdapter
                            startActivity(
                                Intent(requireContext(), PlayerActivity::class.java)
                                    .putExtra(PlayerActivity.EXTRA_BVID, card.bvid)
                                    .putExtra(PlayerActivity.EXTRA_CID, card.cid ?: -1L)
                                    .putExtra(PlayerActivity.EXTRA_AID, card.aid ?: -1L)
                                    .apply {
                                        card.historyPositionMs()?.let { putExtra(PlayerActivity.EXTRA_START_POSITION_MS, it) }
                                    }
                                    .putExtra(PlayerActivity.EXTRA_PLAYLIST_TOKEN, token)
                                    .putExtra(PlayerActivity.EXTRA_PLAYLIST_INDEX, pos),
                            )
                        }
                    },
                    onLongClick = { card, _ ->
                        if (continuing) {
                            val owner = profile
                            val screen = _binding
                            val restart = getString(R.string.my_restart_video)
                            AppPopup.confirm(context = requireContext(), title = restart, message = card.title,
                                positiveText = restart, onPositive = {
                                    if (_binding === screen && owner == profile && sameProfile()) openContinue(card, restart = true)
                                })
                        } else openUpDetailFromVideoCard(card)
                        true
                    },
                    actionDelegate = if (continuing) null else actionController,
                )
        }
        binding.recycler.adapter = adapter
        binding.recycler.setHasFixedSize(true)
        binding.recycler.layoutManager = GridLayoutManager(requireContext(), spanCountForWidth(resources))
        (binding.recycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        dpadGridController?.release()
        dpadGridController =
            DpadGridController(
                recyclerView = binding.recycler,
                callbacks =
                    object : DpadGridController.Callbacks {
                        override fun onTopEdge(): Boolean {
                            if (continuing) focusSelectedMyTabIfAvailable() else binding.filter.requestFocus()
                            return true
                        }

                        override fun onLeftEdge(): Boolean {
                            return switchToPrevMyTabFromContentEdge()
                        }

                        override fun onRightEdge() {
                            switchToNextMyTabFromContentEdge()
                        }

                        override fun canLoadMore(): Boolean = false

                        override fun loadMore() = Unit
                    },
                config =
                    DpadGridController.Config(
                        isEnabled = { _binding != null && isResumed },
                        enableCenterLongPressToLongClick = true,
                    ),
            ).also { it.install() }
        binding.swipeRefresh.setOnRefreshListener { reload(explicit = true) }
        val owner = currentProfile()
        if (owner == null || owner != profile) resetForProfile(owner) else applyFilterLabel()
    }

    override fun onResume() {
        super.onResume()
        (binding.recycler.layoutManager as? GridLayoutManager)?.spanCount = spanCountForWidth(resources)
        // The first load and subsequent progress refreshes share one request.
        reload()
        maybeConsumePendingFocusFirstItemFromTabSwitch()
    }

    override fun handleRefreshKey(): Boolean {
        val b = _binding ?: return false
        if (!isResumed) return false
        if (!b.swipeRefresh.isRefreshing) reload(explicit = true)
        return true
    }

    override fun requestFocusFirstItemFromTabSwitch(): Boolean {
        pendingFocusFirstItemFromTabSwitch = true
        if (!isResumed) return true
        return maybeConsumePendingFocusFirstItemFromTabSwitch()
    }

    private fun maybeConsumePendingFocusFirstItemFromTabSwitch(): Boolean {
        val b = _binding ?: return false
        if (!pendingFocusFirstItemFromTabSwitch || !isResumed) return false
        pendingFocusFirstItemFromTabSwitch = false
        if (b.recycler.hasFocus() && !b.recycler.isFocused) return false
        when {
            adapter.itemCount > 0 -> focusCard(0)
            b.empty.visibility == View.VISIBLE -> b.empty.requestFocus()
            else -> b.recycler.requestFocus()
        }
        return true
    }

    private fun focusCard(position: Int) {
        val b = _binding ?: return
        val origin = activity?.currentFocus
        val request = ++focusRequest
        val alive = {
            val focused = activity?.currentFocus
            _binding === b && isResumed && request == focusRequest &&
                (focused == null || focused === origin || focused === b.recycler)
        }
        b.recycler.postIfAlive(isAlive = alive) {
            b.recycler.requestFocusAdapterPositionReliable(
                position = position,
                smoothScroll = false,
                isAlive = alive,
                onFocused = {},
            )
        }
    }

    private fun openContinue(selected: VideoCard, restart: Boolean) {
        if (!isResumed || !sameProfile()) return
        val cards = adapter.snapshot()
        val index = cards.continuePosition(selected)
        val card = cards.getOrNull(index) ?: return
        val position = if (restart) 0L else card.historyPositionMs() ?: return
        val token = cards.buildVideoCardPlaylistToken(index, "Continue", ::historyVideoCardPlaylistItem) ?: return
        startActivity(Intent(requireContext(), PlayerActivity::class.java)
            .putExtra(PlayerActivity.EXTRA_BVID, card.bvid)
            .putExtra(PlayerActivity.EXTRA_CID, card.cid ?: -1L)
            .putExtra(PlayerActivity.EXTRA_AID, card.aid ?: -1L)
            .putExtra(PlayerActivity.EXTRA_EP_ID, card.epId ?: -1L)
            .putExtra(PlayerActivity.EXTRA_SEASON_ID, card.seasonId ?: -1L)
            .putExtra(PlayerActivity.EXTRA_EXPLICIT_POSITION_MS, position)
            .putExtra(PlayerActivity.EXTRA_PLAYLIST_TOKEN, token)
            .putExtra(PlayerActivity.EXTRA_PLAYLIST_INDEX, index))
    }

    private fun emptyAction() = loadState.emptyAction(
        hasFilteredItems = !continuing && library.count > 0 &&
            (library.active || filter != WatchFilter.ALL || budgetMinutes > 0),
    )

    private fun applyFilterLabel(cards: List<VideoCard> = emptyList()) {
        val b = _binding ?: return
        b.search.text = if (library.active) getString(R.string.library_query, library.text) else getString(R.string.library_search)
        b.search.isActivated = library.active
        b.sort.text = getString(R.string.watch_order_fmt, order.label)
        b.sort.isActivated = order != WatchOrder.ORIGINAL
        b.filter.text = getString(R.string.watch_filter_fmt, filter.label, cards.size)
        b.filter.isActivated = filter != WatchFilter.ALL
        b.budget.isActivated = budgetMinutes > 0
        b.budget.text = if (budgetMinutes == 0) getString(R.string.watch_plan) else {
            val speed = BiliClient.prefs.playerSpeed
            val resume = BiliClient.prefs.playerAutoResumeEnabled
            val remaining = cards.sumOf { it.remainingSeconds(speed, resume) ?: 0L }
            getString(R.string.watch_plan_duration, Format.clock(remaining), budgetMinutes)
        }
        val action = emptyAction()
        b.controls.visibility = if (continuing || action == WatchEmptyAction.LOGIN) View.GONE else View.VISIBLE
        b.continueHint.visibility = if (continuing && cards.isNotEmpty()) View.VISIBLE else View.GONE
        b.empty.text = when (action) {
            WatchEmptyAction.LOGIN -> getString(R.string.my_library_login)
            WatchEmptyAction.RETRY -> getString(R.string.library_failed)
            WatchEmptyAction.CLEAR_FILTERS -> getString(R.string.library_empty_reset)
            WatchEmptyAction.REFRESH -> getString(if (continuing) R.string.continue_library_empty else R.string.watch_library_empty)
            null -> ""
        }
        b.empty.visibility = if (cards.isEmpty() && action != null) View.VISIBLE else View.GONE
    }

    private fun applyFilter(moveToFirst: Boolean = false) {
        planJob?.cancel()
        planJob = null
        if (loadState == WatchLoadState.FAILED && library.count > 0) loadState = WatchLoadState.READY
        val speed = BiliClient.prefs.playerSpeed
        val resume = continuing || BiliClient.prefs.playerAutoResumeEnabled
        val candidates = order.arrange(library.visible.filter { filter.accepts(it, speed, resume) }, speed, shuffleSeed, resume)
        val minutes = budgetMinutes
        if (minutes == 0 || candidates.isEmpty()) {
            renderCards(candidates, moveToFirst)
            return
        }
        val owner = profile
        planJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) { fitWatchTime(candidates, speed, minutes, resume) }
            if (owner == profile && sameProfile()) renderCards(result, moveToFirst)
        }
    }

    private fun renderCards(cards: List<VideoCard>, moveToFirst: Boolean = false) {
        val b = _binding ?: return
        val recycler = b.recycler
        val wasEmptyFocused = b.empty.hasFocus()
        val hadFocus = isResumed && (recycler.hasFocus() || wasEmptyFocused)
        val oldPosition = recycler.findFocus()?.let { recycler.findContainingViewHolder(it)?.bindingAdapterPosition } ?: -1
        val oldKey = if (oldPosition >= 0) adapter.snapshot().getOrNull(oldPosition)?.stableKey() else null
        val target = if (moveToFirst) cards.indices.firstOrNull() else cards.watchFocusPosition(oldKey, oldPosition)

        // Park only during an actual replacement, never while waiting for the network or a budget plan.
        val anchorMoves = oldPosition >= 0 && (target != oldPosition || cards.getOrNull(oldPosition)?.stableKey() != oldKey)
        if (hadFocus && anchorMoves) dpadGridController?.parkFocusForDataSetReset()
        try {
            if (hadFocus && wasEmptyFocused && (cards.isNotEmpty() || loadState == WatchLoadState.INITIAL)) {
                recycler.requestFocus()
            }
            val changed = adapter.submitIfChanged(cards)
            applyFilterLabel(cards)
            if (moveToFirst && cards.isNotEmpty()) recycler.scrollToPosition(0)
            if (!hadFocus) return
            when {
                target == null -> {
                    focusRequest++
                    if (b.empty.visibility == View.VISIBLE) b.empty.requestFocus()
                }
                changed || moveToFirst || wasEmptyFocused -> focusCard(target)
            }
        } finally {
            dpadGridController?.unparkFocusAfterDataSetReset()
        }
    }

    private fun currentProfile(): String? = if (BiliClient.cookies.hasSessData()) BiliClient.profileKey() else null

    private fun sameProfile(): Boolean = profile != null && profile == currentProfile()

    private fun resetForProfile(owner: String?) {
        actionJob?.cancelChildren()
        loadJob?.cancel()
        loadJob = null
        planJob?.cancel()
        planJob = null
        focusRequest++
        profile = owner
        library.reset(clearQuery = true)
        removedDuringLoad.clear()
        filter = WatchFilter.ALL
        order = WatchOrder.ORIGINAL
        budgetMinutes = 0
        loadState = if (owner == null) WatchLoadState.LOGIN_REQUIRED else WatchLoadState.INITIAL
        binding.swipeRefresh.isRefreshing = false
        renderCards(emptyList())
    }

    private fun reload(explicit: Boolean = false) {
        val b = _binding ?: return
        val owner = currentProfile()
        if (owner == null || owner != profile) resetForProfile(owner)
        if (owner == null) return
        if (!explicit && loadJob?.isActive == true) return
        loadJob?.cancel()
        removedDuringLoad.clear()
        b.swipeRefresh.isRefreshing = explicit || loadState == WatchLoadState.INITIAL
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val list = if (continuing) loadContinue(owner) else BiliApi.toViewList()
                if (!isActive || _binding !== b) return@launch
                if (currentProfile() != owner) {
                    reload()
                    return@launch
                }
                library.reset()
                library.append(VideoCardVisibilityFilter.filterVisibleFresh(list, removedDuringLoad))
                loadState = WatchLoadState.READY
                applyFilter(moveToFirst = explicit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isActive || _binding !== b) return@launch
                when {
                    currentProfile() != owner -> reload()
                    (e as? BiliApiException)?.apiCode == -101 -> resetForProfile(null)
                    else -> {
                        if (e is BiliApiException && (e.apiCode == -403 || e.apiCode == 53013)) resetForProfile(owner)
                        if (library.count == 0) {
                            loadState = WatchLoadState.FAILED
                            renderCards(emptyList())
                        }
                        AppLog.e("MyToView", "load failed error=${e.javaClass.simpleName}")
                        if (isResumed) AppToast.show(requireContext(), getString(R.string.error_load_retry))
                    }
                }
            } finally {
                if (isActive && _binding === b) {
                    b.swipeRefresh.isRefreshing = false
                    removedDuringLoad.clear()
                }
            }
        }
    }

    private suspend fun loadContinue(owner: String): List<VideoCard> {
        // The mixed feed includes series as well as archives. A whole page can be live rooms.
        val videos = ArrayList<VideoCard>()
        val visited = HashSet<BiliApi.HistoryCursor?>()
        var cursor: BiliApi.HistoryCursor? = null
        while (visited.size < 3 && visited.add(cursor) && currentProfile() == owner) {
            val page = BiliApi.historyCursor(
                ps = 30, max = cursor?.max ?: 0L, business = cursor?.business, viewAt = cursor?.viewAt ?: 0L,
            )
            if (currentProfile() != owner) return emptyList()
            page.items.forEach { if (it is HistoryEntry.Video) videos.add(it.card) }
            val cards = continueWatching(videos, BiliClient.prefs.playerSpeed)
            if (cards.isNotEmpty()) return cards
            cursor = page.cursor ?: break
        }
        return emptyList()
    }

    override fun onDestroyView() {
        actionJob?.cancel()
        actionJob = null
        loadJob?.cancel()
        loadJob = null
        planJob?.cancel()
        planJob = null
        focusRequest++
        pendingFocusFirstItemFromTabSwitch = false
        loadState = WatchLoadState.INITIAL
        binding.recycler.adapter = null
        library.reset()
        removedDuringLoad.clear()
        dpadGridController?.unparkFocusAfterDataSetReset()
        dpadGridController?.release()
        dpadGridController = null
        _binding = null
        super.onDestroyView()
    }

    private fun openDetail(position: Int) {
        if (!sameProfile() || !isResumed) return
        requireContext().openVideoDetailFromCards(
            cards = adapter.snapshot(),
            position = position,
            source = "MyToView",
        )
    }
}
