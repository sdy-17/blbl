package blbl.cat3399.feature.my

import blbl.cat3399.R
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import blbl.cat3399.feature.login.QrLoginActivity
import blbl.cat3399.core.api.BiliApi.HistoryType
import kotlinx.coroutines.Job
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.model.HistoryEntry
import blbl.cat3399.core.model.LiveRoomCard
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.DpadGridController
import blbl.cat3399.core.ui.FocusTreeUtils
import blbl.cat3399.core.ui.GridViewportFillMonitor
import blbl.cat3399.core.ui.installGridViewportFillMonitor
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.postIfAlive
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.databinding.FragmentMyHistoryBinding
import blbl.cat3399.feature.following.openUpDetailFromVideoCard
import blbl.cat3399.feature.live.LivePlayerActivity
import blbl.cat3399.feature.player.PlayerActivity
import blbl.cat3399.feature.player.VideoCardPlaylistPage
import blbl.cat3399.feature.video.VideoCardActionController
import blbl.cat3399.feature.video.VideoCardDismissBehavior
import blbl.cat3399.feature.video.buildPagedVideoCardPlaybackHandle
import blbl.cat3399.feature.video.hasVideoDetailIdentity
import blbl.cat3399.feature.video.historyVideoCardPlaylistItem
import blbl.cat3399.feature.video.openVideoDetailFromPlaybackHandle
import blbl.cat3399.feature.video.openVideoFromPlaybackHandle
import blbl.cat3399.ui.RefreshKeyHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MyHistoryFragment : Fragment(), MyTabSwitchFocusTarget, RefreshKeyHandler {
    private var progressRefresh: Job? = null
    private var loadJob: Job? = null
    private var type = HistoryType.ALL
    private var profile: String? = null
    private var actionLabel: Int? = null

    private var _binding: FragmentMyHistoryBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: HistoryAdapter

    private var feed = HistoryFeed()
    private val library get() = feed.library
    private val paging get() = feed.paging
    private val loading get() = loadJob?.isActive == true
    private var refreshingFeed: HistoryFeed? = null
    private var filter = HistoryFilter()
    private var focusRevision = 0
    private var initialLoadTriggered: Boolean = false

    private var pendingFocusFirstItemFromTabSwitch: Boolean = false
    private var pendingFocusFirstItemAfterRefresh: Boolean = false
    private var dpadGridController: DpadGridController? = null
    private var viewportFillMonitor: GridViewportFillMonitor? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentMyHistoryBinding.inflate(inflater, container, false)
        AppLog.d("MyHistory", "onCreateView t=${SystemClock.uptimeMillis()}")
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        if (!::adapter.isInitialized) {
            val actionController =
                VideoCardActionController(
                    context = requireContext(),
                    scope = lifecycleScope,
                    dismissBehavior = VideoCardDismissBehavior.DeleteHistory,
                    onOpenDetail = { card, _ -> adapter.videoPosition(card)?.let(::openDetail) },
                    onOpenUp = { card -> openUpDetailFromVideoCard(card) },
                    onCardRemoved = { stableKey ->
                        if (profile == BiliClient.profileKey()) removeHistoryEntryAndRestoreFocus(stableKey)
                    },
                )
            adapter =
                HistoryAdapter(
                    onVideoClick = click@{ selected, pos ->
                        if (!sameProfile() || _binding == null || !isResumed) return@click
                        if (selected.bvid.isBlank() && (selected.aid ?: 0L) <= 0L) {
                            val episode = selected.epId?.takeIf { it > 0L } ?: return@click
                            startActivity(
                                Intent(requireContext(), BangumiDetailActivity::class.java)
                                    .putExtra(BangumiDetailActivity.EXTRA_EP_ID, episode)
                                    .putExtra(BangumiDetailActivity.EXTRA_CONTINUE_EP_ID, episode),
                            )
                            return@click
                        }
                        requireContext().openVideoFromPlaybackHandle(
                            playbackHandle = historyPlaybackHandle(),
                            position = pos,
                            openDetailBeforePlay = BiliClient.prefs.playerOpenDetailBeforePlay,
                            canOpenDetail = { it.hasVideoDetailIdentity() && (it.epId == null || it.epId <= 0L) },
                            configurePlayerIntent = { card ->
                                card.epId?.let { putExtra(PlayerActivity.EXTRA_EP_ID, it) }
                                card.aid?.let { putExtra(PlayerActivity.EXTRA_AID, it) }
                                card.seasonId?.let { putExtra(PlayerActivity.EXTRA_SEASON_ID, it) }
                                card.historyPositionMs()?.let { putExtra(PlayerActivity.EXTRA_START_POSITION_MS, it) }
                            },
                        )
                    },
                    onLiveClick = ::openLive,
                    actionDelegate = actionController,
                )
        }
        if (!sameProfile()) clearAccountData()
        val options = listOf(binding.filterAll, binding.filterVideo, binding.filterLive)
        options.forEachIndexed { index, option ->
            option.isActivated = type.ordinal == index
            option.setOnClickListener {
                val selected = HistoryType.entries[index]
                if (type == selected) {
                    requestFocusFirstItemFromTabSwitch()
                } else {
                    type = selected
                    if (filter.progress !in availableProgress()) filter = filter.copy(progress = HistoryProgress.ALL)
                    pendingFocusFirstItemAfterRefresh = false
                    options.forEach { it.isActivated = it == option }
                    binding.swipeRefresh.isRefreshing = true
                    resetAndLoad(keepRows = false)
                }
            }
        }
        binding.search.setOnClickListener {
            val owner = profile
            librarySearch(requireContext(), getString(R.string.history_search_title), filter.text, getString(R.string.history_search_hint)) {
                if (_binding?.root === view && isResumed && owner == profile && sameProfile()) changeFilter(filter.copy(text = it))
            }
        }
        binding.progress.setOnClickListener {
            val owner = profile
            val states = availableProgress()
            AppPopup.singleChoice(
                requireContext(), getString(R.string.history_progress),
                states.map { progressLabel(it) }, states.indexOf(filter.progress).coerceAtLeast(0),
            ) { index, _ ->
                if (_binding?.root === view && isResumed && owner == profile && sameProfile()) {
                    changeFilter(filter.copy(progress = states[index]))
                }
            }
        }
        binding.clearFilters.setOnClickListener {
            binding.search.requestFocus()
            changeFilter(HistoryFilter())
        }
        (options + listOf(binding.search, binding.progress, binding.clearFilters)).forEach { option ->
            option.setOnKeyListener { _, key, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (key) {
                    KeyEvent.KEYCODE_DPAD_UP -> { focusSelectedMyTabIfAvailable(); true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> requestFocusFirstItemFromTabSwitch()
                    else -> false
                }
            }
        }
        binding.action.setOnClickListener {
            if (loading) return@setOnClickListener
            when {
                actionLabel == R.string.history_sign_in ->
                    startActivity(Intent(requireContext(), QrLoginActivity::class.java))
                actionLabel == R.string.history_search_clear -> {
                    binding.search.requestFocus()
                    changeFilter(HistoryFilter())
                }
                actionLabel == R.string.library_refresh_failed || paging.snapshot().endReached -> handleRefreshKey()
                else -> {
                    binding.swipeRefresh.isRefreshing = true
                    loadNextPage()
                }
            }
        }
        binding.action.setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_DPAD_UP || event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            if (adapter.itemCount == 0) focusFilters() else dpadGridController?.returnFromBottomEdge() == true
        }
        binding.recycler.adapter = adapter
        renderStatus(actionLabel)
        binding.recycler.setHasFixedSize(true)
        binding.recycler.layoutManager = GridLayoutManager(requireContext(), spanCountForWidth(resources))
        (binding.recycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        binding.recycler.clearOnScrollListeners()
        binding.recycler.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0 || actionLabel != null) return
                    val s = paging.snapshot()
                    if (loading || s.endReached) return
                    val lm = recyclerView.layoutManager as? GridLayoutManager ?: return
                    val lastVisible = lm.findLastVisibleItemPosition()
                    val total = adapter.itemCount
                    if (total <= 0) return
                    if (total - lastVisible - 1 <= 8) loadNextPage()
                }
            },
        )
        dpadGridController?.release()
        dpadGridController =
            DpadGridController(
                recyclerView = binding.recycler,
                callbacks =
                    object : DpadGridController.Callbacks {
                        override fun onTopEdge(): Boolean {
                            return focusFilters()
                        }

                        override fun onBottomEdge(): Boolean =
                            !loading && binding.action.visibility == View.VISIBLE && binding.action.requestFocus()

                        override fun onLeftEdge(): Boolean {
                            return switchToPrevMyTabFromContentEdge()
                        }

                        override fun onRightEdge() {
                            switchToNextMyTabFromContentEdge()
                        }

                        override fun canLoadMore(): Boolean = refreshingFeed == null && !paging.snapshot().endReached && sameProfile()

                        override fun loadMore() {
                            loadNextPage()
                        }
                    },
                config =
                    DpadGridController.Config(
                        isEnabled = { _binding != null && isResumed },
                        enableCenterLongPressToLongClick = true,
                    ),
            ).also { it.install() }
        viewportFillMonitor?.release()
        viewportFillMonitor =
            binding.recycler.installGridViewportFillMonitor(
                isEnabled = { _binding != null && isResumed },
                canLoadMore = {
                    val s = paging.snapshot()
                    actionLabel == null && !filter.active && !loading && !s.endReached && sameProfile()
                },
                loadMore = { loadNextPage() },
            )
        binding.swipeRefresh.setOnRefreshListener {
            pendingFocusFirstItemAfterRefresh = true
            resetAndLoad()
        }
    }

    private fun sameProfile() = BiliClient.cookies.hasSessData() && profile == BiliClient.profileKey()

    private fun clearAccountData() {
        filter = HistoryFilter()
        type = HistoryType.ALL
        feed = HistoryFeed()
        refreshingFeed = null
        focusRevision++
        initialLoadTriggered = false
        actionLabel = null
        adapter.submit(emptyList())
    }

    private fun availableProgress(): List<HistoryProgress> = HistoryProgress.entries.filter {
        when (it) {
            HistoryProgress.ALL -> true
            HistoryProgress.ON_AIR -> type != HistoryType.VIDEO
            else -> type != HistoryType.LIVE
        }
    }

    private fun progressLabel(value: HistoryProgress): String = getString(
        when (value) {
            HistoryProgress.ALL -> R.string.history_filter_all
            HistoryProgress.UNFINISHED -> R.string.history_unfinished
            HistoryProgress.FINISHED -> R.string.history_finished
            HistoryProgress.ON_AIR -> R.string.history_on_air
        },
    )

    private fun focusFilters(): Boolean = with(binding) {
        when {
            filter.text.isNotEmpty() -> search
            filter.progress != HistoryProgress.ALL -> progress
            type == HistoryType.VIDEO -> filterVideo
            type == HistoryType.LIVE -> filterLive
            else -> filterAll
        }.requestFocus()
    }

    private fun resultAction(): Int? = when {
        filter.active && !paging.snapshot().endReached -> R.string.history_search_more
        adapter.itemCount > 0 -> null
        !paging.snapshot().endReached -> R.string.library_more_result
        filter.active -> R.string.history_search_clear
        else -> R.string.history_empty
    }

    private fun changeFilter(next: HistoryFilter) {
        if (!sameProfile() || next == filter) return
        filter = next
        focusRevision++
        dpadGridController?.clearPendingFocusAfterLoadMore()
        pendingFocusFirstItemAfterRefresh = false
        pendingFocusFirstItemFromTabSwitch = false
        adapter.submit(library.visible(filter))
        binding.recycler.scrollToPosition(0)
        renderStatus(currentAction())
        if (!filter.active) viewportFillMonitor?.scheduleCheck()
    }

    override fun onResume() {
        super.onResume()
        (binding.recycler.layoutManager as? GridLayoutManager)?.spanCount = spanCountForWidth(resources)
        val needsLogin = !BiliClient.cookies.hasSessData()
        if (profile != BiliClient.profileKey() || needsLogin != (actionLabel == R.string.history_sign_in)) {
            binding.swipeRefresh.isRefreshing = true
            resetAndLoad()
        } else if (initialLoadTriggered || adapter.itemCount > 0) {
            silentRefreshForProgressDataSource()
        } else {
            maybeTriggerInitialLoad()
        }
        viewportFillMonitor?.scheduleCheck()
        maybeConsumePendingFocusFirstItemFromTabSwitch()
    }

    override fun handleRefreshKey(): Boolean {
        val b = _binding ?: return false
        if (!isResumed) return false
        if (b.swipeRefresh.isRefreshing) return true
        pendingFocusFirstItemAfterRefresh = true
        b.swipeRefresh.isRefreshing = true
        resetAndLoad()
        return true
    }

    override fun requestFocusFirstItemFromTabSwitch(): Boolean {
        pendingFocusFirstItemFromTabSwitch = true
        if (!isResumed) return true
        return maybeConsumePendingFocusFirstItemFromTabSwitch()
    }

    private fun maybeConsumePendingFocusFirstItemFromTabSwitch(): Boolean {
        if (!pendingFocusFirstItemFromTabSwitch) return false
        if (!isAdded || _binding == null) return false
        if (!isResumed) return false
        if (!this::adapter.isInitialized) return false

        val focused = activity?.currentFocus
        if (focused != null && focused != binding.recycler && FocusTreeUtils.isDescendantOf(focused, binding.recycler)) {
            pendingFocusFirstItemFromTabSwitch = false
            return false
        }

        if (adapter.itemCount <= 0) {
            if (actionLabel != null) {
                pendingFocusFirstItemFromTabSwitch = false
                return binding.action.requestFocus()
            }
            binding.recycler.requestFocus()
            return true
        }

        pendingFocusFirstItemFromTabSwitch = false
        focusLoadedRow(0)
        return true
    }

    private fun maybeTriggerInitialLoad() {
        if (initialLoadTriggered) return
        if (adapter.itemCount != 0) {
            initialLoadTriggered = true
            return
        }
        if (binding.swipeRefresh.isRefreshing) return
        binding.swipeRefresh.isRefreshing = true
        resetAndLoad()
        initialLoadTriggered = true
    }

    private fun renderStatus(label: Int?) {
        actionLabel = label
        val b = _binding ?: return
        b.filterAll.isActivated = type == HistoryType.ALL
        b.filterVideo.isActivated = type == HistoryType.VIDEO
        b.filterLive.isActivated = type == HistoryType.LIVE
        b.search.isActivated = filter.text.isNotEmpty()
        b.search.text = if (filter.text.isEmpty()) getString(R.string.history_local_search) else getString(R.string.library_query, filter.text)
        b.progress.isActivated = filter.progress != HistoryProgress.ALL
        b.progress.text = if (b.progress.isActivated) progressLabel(filter.progress) else getString(R.string.history_progress)
        b.clearFilters.visibility = if (filter.active) View.VISIBLE else View.GONE
        val available = label != R.string.history_sign_in
        b.search.visibility = if (available) View.VISIBLE else View.GONE
        b.progress.visibility = if (available) View.VISIBLE else View.GONE
        b.loadedCount.text = when {
            filter.active -> getString(R.string.history_search_count, adapter.itemCount, library.size)
            library.size > 0 -> getString(R.string.history_loaded, library.size)
            else -> ""
        }
        if (label != null) b.action.setText(label)
        b.action.visibility = if (label == null) View.GONE else View.VISIBLE
        if (label != null && adapter.itemCount == 0) {
            dpadGridController?.unparkFocusAfterDataSetReset()
            if (isResumed && (b.recycler.hasFocus() || pendingFocusFirstItemFromTabSwitch ||
                    pendingFocusFirstItemAfterRefresh || activity?.currentFocus == null)) b.action.requestFocus()
            pendingFocusFirstItemAfterRefresh = false
            pendingFocusFirstItemFromTabSwitch = false
        }
    }

    private fun currentAction(): Int? = when (actionLabel) {
        R.string.library_refresh_failed, R.string.library_failed -> actionLabel
        else -> resultAction()
    }

    private fun resetAndLoad(keepRows: Boolean = true) {
        loadJob?.cancel()
        loadJob = null
        progressRefresh?.cancel()
        focusRevision++
        val owner = BiliClient.profileKey()
        if (profile != owner || !BiliClient.cookies.hasSessData()) clearAccountData()
        profile = owner
        initialLoadTriggered = true
        dpadGridController?.restoreFocusAfterLoadFailure()
        if (!keepRows || library.size == 0) {
            feed = HistoryFeed()
            adapter.submit(emptyList())
            if (!binding.action.hasFocus()) renderStatus(null)
        }
        if (!BiliClient.cookies.hasSessData()) {
            binding.swipeRefresh.isRefreshing = false
            renderStatus(R.string.history_sign_in)
            return
        }
        loadNextPage(isRefresh = true)
    }

    private fun silentRefreshForProgressDataSource() {
        val b = _binding ?: return
        if (!initialLoadTriggered) return
        if (library.size == 0 || !sameProfile()) return
        if (b.swipeRefresh.isRefreshing) return
        if (loading) return
        // Returning from playback updates progress without rewinding the pagination cursor.
        val previous = feed
        progressRefresh?.cancel()
        progressRefresh = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val recent = BiliApi.historyCursor(ps = 24, type = type)
                if (isActive && _binding === b && feed === previous && sameProfile()) {
                    if (!library.refresh(recent.items)) return@launch
                    val recycler = b.recycler
                    val old = recycler.findFocus()?.let { recycler.findContainingViewHolder(it)?.bindingAdapterPosition } ?: -1
                    val key = adapter.keyAt(old)
                    val next = library.visible(filter)
                    val moves = key != null && next.getOrNull(old)?.stableKey() != key
                    if (moves) dpadGridController?.parkFocusForDataSetReset()
                    val actionFocused = b.action.hasFocus()
                    adapter.submit(next)
                    renderStatus(currentAction())
                    if (next.isNotEmpty() && (moves || (actionFocused && actionLabel == null))) {
                        val restored = key?.let(adapter::indexOfKey)?.takeIf { it >= 0 } ?: old.coerceIn(next.indices)
                        focusLoadedRow(restored)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isActive || _binding !== b || feed !== previous) return@launch
                if (handleAccountError(e)) return@launch
                AppLog.w("MyHistory", "progress refresh failed error=${e.javaClass.simpleName}")
            } finally {
                if (isActive && _binding === b && feed === previous && !sameProfile()) resetAndLoad()
            }
        }
    }

    private fun handleAccountError(error: Throwable): Boolean {
        val code = (error as? BiliApiException)?.apiCode
        if (code != -101 && code != -403 && code != 53013) return false
        dpadGridController?.clearPendingFocusAfterLoadMore()
        clearAccountData()
        renderStatus(if (code == -101) R.string.history_sign_in else R.string.library_failed)
        return true
    }

    private fun loadNextPage(isRefresh: Boolean = false) {
        if (loading || (!isRefresh && paging.snapshot().endReached)) return
        val activeType = type
        val activeProfile = profile
        val original = feed
        val b = binding
        val target = if (isRefresh) HistoryFeed().also { refreshingFeed = it } else original
        if (filter.active) {
            b.swipeRefresh.isRefreshing = true
            if (actionLabel == R.string.history_search_more) b.action.setText(R.string.history_search_busy)
        }
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            fun current() = isActive && _binding === b && original === feed &&
                profile == activeProfile && type == activeType && sameProfile()
            try {
                val hits = target.load(isRefresh, { filter }) { cursor ->
                    if (!current()) return@load null
                    BiliApi.historyCursor(
                        type = activeType, max = cursor?.max ?: 0L, business = cursor?.business,
                        viewAt = cursor?.viewAt ?: 0L, ps = 24,
                    ).takeIf { current() }
                } ?: return@launch
                if (!current()) return@launch
                val restoreAction = b.action.hasFocus()
                val oldCount = adapter.itemCount
                if (isRefresh) {
                    feed = target
                    if (b.recycler.hasFocus()) dpadGridController?.parkFocusForDataSetReset()
                    adapter.submit(hits)
                    if (hits.isNotEmpty()) b.recycler.scrollToPosition(0)
                    dpadGridController?.unparkFocusAfterDataSetReset()
                } else adapter.append(hits)
                if (hits.isEmpty()) {
                    dpadGridController?.restoreFocusAfterLoadFailure()
                    val label = resultAction()
                    renderStatus(label)
                    if (restoreAction && label == null) focusLoadedRow(adapter.itemCount - 1)
                    return@launch
                }
                val focusFirst = isRefresh && (b.recycler.hasFocus() || pendingFocusFirstItemAfterRefresh)
                pendingFocusFirstItemAfterRefresh = false
                renderStatus(resultAction())
                val revision = focusRevision
                b.recycler.postIfAlive(isAlive = {
                    _binding === b && isResumed && revision == focusRevision && feed === target
                }) {
                    if (restoreAction || focusFirst) {
                        focusLoadedRow(if (isRefresh) 0 else oldCount)
                    } else {
                        maybeConsumePendingFocusFirstItemFromTabSwitch()
                        dpadGridController?.consumePendingFocusAfterLoadMore()
                    }
                    viewportFillMonitor?.scheduleCheck()
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (!current()) return@launch
                dpadGridController?.restoreFocusAfterLoadFailure()
                if (handleAccountError(t)) return@launch
                pendingFocusFirstItemAfterRefresh = false
                val preserved = isRefresh && library.size > 0
                renderStatus(if (preserved) R.string.library_refresh_failed else R.string.library_failed)
                AppLog.e("MyHistory", "load failed error=${t.javaClass.simpleName}")
                if (isResumed) AppToast.show(requireContext(), getString(R.string.error_load_retry))
            } finally {
                if (isActive && _binding === b) {
                    refreshingFeed = null
                    b.swipeRefresh.isRefreshing = false
                    if (profile != BiliClient.profileKey() || !BiliClient.cookies.hasSessData()) resetAndLoad()
                }
            }
        }
    }

    private fun focusLoadedRow(position: Int) {
        val recycler = _binding?.recycler ?: return
        val original = feed
        val revision = ++focusRevision
        recycler.requestFocusAdapterPositionReliable(
            position = position,
            smoothScroll = false,
            isAlive = { _binding?.recycler === recycler && isResumed && revision == focusRevision && feed === original },
            onFocused = {},
        )
    }

    override fun onDestroyView() {
        focusRevision++
        pendingFocusFirstItemFromTabSwitch = false
        loadJob?.cancel()
        loadJob = null
        refreshingFeed = null
        progressRefresh?.cancel()
        progressRefresh = null
        pendingFocusFirstItemAfterRefresh = false
        initialLoadTriggered = adapter.itemCount > 0 || actionLabel != null
        dpadGridController?.release()
        dpadGridController = null
        viewportFillMonitor?.release()
        viewportFillMonitor = null
        binding.recycler.adapter = null
        _binding = null
        super.onDestroyView()
    }

    private fun openDetail(position: Int) {
        if (sameProfile() && isResumed) requireContext().openVideoDetailFromPlaybackHandle(historyPlaybackHandle(), position)
    }

    private fun openLive(room: LiveRoomCard) {
        if (!isResumed || !sameProfile()) return
        if (!room.isLive) {
            AppToast.show(requireContext(), "直播未开播")
            return
        }
        startActivity(
            Intent(requireContext(), LivePlayerActivity::class.java)
                .putExtra(LivePlayerActivity.EXTRA_ROOM_ID, room.roomId)
                .putExtra(LivePlayerActivity.EXTRA_TITLE, room.title)
                .putExtra(LivePlayerActivity.EXTRA_UNAME, room.uname),
        )
    }

    private fun removeHistoryEntryAndRestoreFocus(stableKey: String) {
        library.remove(stableKey)
        refreshingFeed?.library?.remove(stableKey)
        val removedIndex = adapter.removeByStableKey(stableKey)
        if (removedIndex < 0) return
        if (adapter.itemCount == 0) {
            renderStatus(resultAction())
            if (isResumed) _binding?.action?.requestFocus()
            return
        }
        renderStatus(actionLabel)
        val recycler = _binding?.recycler ?: return
        recycler.postIfAlive(isAlive = { _binding != null && isResumed }) {
            val itemCount = adapter.itemCount
            if (itemCount <= 0) {
                recycler.requestFocus()
                return@postIfAlive
            }

            recycler.requestFocusAdapterPositionReliable(
                position = removedIndex.coerceIn(0, itemCount - 1),
                smoothScroll = false,
                isAlive = { _binding != null && isResumed },
                onFocused = {},
            )
        }
    }

    private fun historyPlaybackHandle(): blbl.cat3399.feature.video.VideoCardPlaybackHandle {
        val activeType = type
        val activeProfile = profile
        val activeFilter = filter
        val seenCursors = feed.seenCursors()
        return buildPagedVideoCardPlaybackHandle(
            source = "MyHistory",
            cardsProvider = adapter::videoSnapshot,
            nextCursorProvider = { paging.snapshot().nextKey },
            hasMoreProvider = { !paging.snapshot().endReached },
            playlistItemFactory = ::historyVideoCardPlaylistItem,
        ) { cursor ->
            check(BiliClient.cookies.hasSessData() && activeProfile == BiliClient.profileKey())
            val page =
                BiliApi.historyCursor(
                    type = activeType,
                    max = cursor?.max ?: 0,
                    business = cursor?.business,
                    viewAt = cursor?.viewAt ?: 0,
                    ps = 24,
                )
            check(BiliClient.cookies.hasSessData() && activeProfile == BiliClient.profileKey())
            seenCursors.add(cursor)
            val nextCursor = page.cursor?.takeIf { it !in seenCursors }
            VideoCardPlaylistPage(
                cards = page.items.filter(activeFilter::accepts).videoCards(),
                nextCursor = nextCursor,
                hasMore = nextCursor != null,
                canAdvance = nextCursor != null && nextCursor != cursor,
            )
        }
    }

    private fun List<HistoryEntry>.videoCards(): List<VideoCard> = mapNotNull { (it as? HistoryEntry.Video)?.card }
}
