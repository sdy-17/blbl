package blbl.cat3399.feature.video

import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.doOnPreDraw
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.R
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.paging.PagedGridStateMachine
import blbl.cat3399.core.paging.appliedOrNull
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.DpadGridController
import blbl.cat3399.core.ui.FocusTreeUtils
import blbl.cat3399.core.ui.GridViewportFillMonitor
import blbl.cat3399.core.ui.GridSpanPolicy
import blbl.cat3399.core.ui.TabContentSwitchFocusHost
import blbl.cat3399.core.ui.TabSwitchFocusTarget
import blbl.cat3399.core.ui.cloneInUserScale
import blbl.cat3399.core.ui.postIfAlive
import blbl.cat3399.core.ui.postIfAttached
import blbl.cat3399.core.ui.installGridViewportFillMonitor
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.core.ui.requestFocusFirstItemOrSelfAfterRefresh
import blbl.cat3399.databinding.FragmentPagedVideoGridBinding
import blbl.cat3399.feature.following.openUpDetailFromVideoCard
import blbl.cat3399.feature.home.HomeFragment
import blbl.cat3399.feature.player.VideoCardPlaylistPage
import blbl.cat3399.feature.search.VideoSearchPreset
import blbl.cat3399.ui.RefreshKeyHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal fun FeedDuration.conflictsWithMinimum(seconds: Int): Boolean = when (this) {
    FeedDuration.SHORT -> seconds >= 300
    FeedDuration.MEDIUM -> seconds >= 1200
    FeedDuration.LONG -> seconds >= 3600
    FeedDuration.ANY, FeedDuration.FEATURE -> false
}

/** A local filter or a removal has not exhausted the next three network pages. */
internal fun localGridAction(count: Int, end: Boolean, duration: FeedDuration, minimum: Int, loading: Boolean): GridAction =
    when {
        duration.conflictsWithMinimum(minimum) -> GridAction.CLEAR_DURATION
        loading || count > 0 || !end -> GridAction.NONE
        duration != FeedDuration.ANY -> GridAction.CLEAR_DURATION
        else -> GridAction.REFRESH
    }

class VideoGridFragment : Fragment(), RefreshKeyHandler, TabSwitchFocusTarget {
    private data class PagingKey(
        val page: Int,
        val recommendFetchRow: Int,
        val searchTimeSec: Long = System.currentTimeMillis() / 1000,
    )

    private data class FetchedPage(
        val items: List<VideoCard>,
        val nextKey: PagingKey,
        val hasMore: Boolean,
    )

    private var layout: FragmentPagedVideoGridBinding? = null
    private val _binding get() = layout?.videoGrid
    private val picks by lazy {
        (parentFragment as? HomeFragment)?.let {
            ViewModelProvider(it)[HomePicksViewModel::class.java].forPage(source)
        } ?: HomePicks()
    }
    private var gridOwner: String? = null
    private var pageJob: Job? = null
    private var action = GridAction.NONE
    private val manualContinuation get() = action != GridAction.NONE
    private var committedPage = PagingKey(page = 1, recommendFetchRow = 1)
    private var committedEnd = false
    private val binding get() = _binding!!

    private lateinit var adapter: VideoCardAdapter
    private var initialLoadTriggered: Boolean = false

    private val source: String by lazy { requireArguments().getString(ARG_SOURCE) ?: SRC_POPULAR }
    private val rid: Int by lazy { requireArguments().getInt(ARG_RID, 0) }
    private val searchKeyword: String by lazy { requireArguments().getString(ARG_SEARCH_KEYWORD).orEmpty().trim() }

    private val searchPreset: VideoSearchPreset by lazy {
        VideoSearchPreset.decode(requireArguments().getString(ARG_SEARCH_PRESET).orEmpty())?.second ?: VideoSearchPreset()
    }
    private var recommendationRules = RecommendationRules()
    private val candidates = ArrayList<VideoCard>()
    private val loadedStableKeys = HashSet<String>()
    private val paging = PagedGridStateMachine(initialKey = PagingKey(page = 1, recommendFetchRow = 1))

    private var pendingFocusFirstCardFromTab: Boolean = false
    private var pendingFocusFirstCardFromContentSwitch: Boolean = false
    private var pendingFocusFirstCardFromBackToTab0: Boolean = false
    private var waitingForCards = false
    private var lastFocusedAdapterPosition: Int? = null
    private var dpadGridController: DpadGridController? = null
    private var viewportFillMonitor: GridViewportFillMonitor? = null
    private var pendingFocusFirstCardAfterRefresh: Boolean = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val page = FragmentPagedVideoGridBinding.inflate(inflater.cloneInUserScale(requireContext()), container, false)
        layout = page
        page.continueLoading.setOnClickListener { runGridAction() }
        page.continueLoading.setOnKeyListener { _, code, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.repeatCount == 0) focusCard(lastFocusedAdapterPosition ?: (adapter.itemCount - 1))
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> true
                else -> false
            }
        }
        page.emptyAction.setOnClickListener { runGridAction() }
        page.emptyAction.setOnKeyListener { _, code, event ->
            if (event.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_DPAD_UP) {
                focusSelectedTabIfAvailable()
            } else false
        }
        AppLog.d("VideoGrid", "onCreateView source=$source rid=$rid t=${SystemClock.uptimeMillis()}")
        return page.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        AppLog.d("VideoGrid", "onViewCreated source=$source rid=$rid t=${SystemClock.uptimeMillis()}")
        if (!::adapter.isInitialized) {
            val actionController =
                VideoCardActionController(
                    context = requireContext(),
                    scope = lifecycleScope,
                    dismissBehavior = VideoCardDismissBehavior.LocalNotInterested,
                    onOpenDetail = { _, pos -> openDetail(pos) },
                    onOpenUp = { card -> openUpDetailFromVideoCard(card) },
                    onRecommendationRulesChanged = if (source == SRC_RECOMMEND) ::reloadRecommendationRules else null,
                    onCardRemoved = { stableKey ->
                        if (!ownsGrid()) return@VideoCardActionController
                        candidates.removeAll { it.stableKey() == stableKey }
                        picks.remove(stableKey)
                        (_binding?.recycler).removeVideoCardAndRestoreFocus(
                            adapter = adapter,
                            stableKey = stableKey,
                            isAlive = { isResumed && ownsGrid() && canRestoreGridFocus() },
                            onEmpty = { focusCard(0) },
                        )
                        if (adapter.itemCount == 0) updateAfterLocalChange()
                    },
                )
            adapter =
                VideoCardAdapter(
                    onClick = { card, pos ->
                        if (!isResumed || !ownsGrid()) return@VideoCardAdapter
                        requireContext().openVideoFromPlaybackHandle(
                            playbackHandle = playbackHandle(),
                            position = pos,
                            openDetailBeforePlay = BiliClient.prefs.playerOpenDetailBeforePlay,
                        )
                    },
                    onLongClick = { card, _ ->
                        openUpDetailFromVideoCard(card)
                        true
                    },
                    actionDelegate = actionController,
                )
        }
        attachOwner()
        renderAction()
        binding.recycler.adapter = adapter
        binding.recycler.setHasFixedSize(true)
        binding.recycler.layoutManager = GridLayoutManager(requireContext(), spanCountForWidth())
        (binding.recycler.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false
        binding.recycler.clearOnScrollListeners()
        binding.recycler.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0 || manualContinuation) return
                    val s = paging.snapshot()
                    if (s.isLoading || s.endReached) return

                    val lm = recyclerView.layoutManager as? GridLayoutManager ?: return
                    val lastVisible = lm.findLastVisibleItemPosition()
                    val total = adapter.itemCount
                    if (total <= 0) return

                    if (total - lastVisible - 1 <= 8) {
                        AppLog.d("VideoGrid", "near end source=$source rid=$rid t=${SystemClock.uptimeMillis()}")
                        loadNextPage()
                    }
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
                            captureCurrentFocusedAdapterPosition()
                            focusSelectedTabIfAvailable()
                            return true
                        }

                        override fun onLeftEdge(): Boolean {
                            return switchToPrevTabFromContentEdge()
                        }

                        override fun onRightEdge() {
                            switchToNextTabFromContentEdge()
                        }

                        override fun canLoadMore(): Boolean = manualContinuation || !paging.snapshot().endReached

                        override fun loadMore() {
                            if (manualContinuation) {
                                captureCurrentFocusedAdapterPosition()
                                dpadGridController?.clearPendingFocusAfterLoadMore()
                                layout?.continueLoading?.requestFocus()
                            } else loadNextPage()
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
                    !manualContinuation && !s.isLoading && !s.endReached
                },
                loadMore = { loadNextPage() },
            )

        binding.swipeRefresh.setOnRefreshListener {
            captureCurrentFocusedAdapterPosition()
            pendingFocusFirstCardAfterRefresh = true
            dpadGridController?.parkFocusForDataSetReset()
            resetAndLoad()
        }

        binding.recycler.doOnPreDraw {
            AppLog.d("VideoGrid", "first preDraw source=$source rid=$rid t=${SystemClock.uptimeMillis()}")
        }
    }

    override fun onResume() {
        super.onResume()
        AppLog.d("VideoGrid", "onResume source=$source rid=$rid t=${SystemClock.uptimeMillis()}")
        val columns = spanCountForWidth()
        (binding.recycler.layoutManager as? GridLayoutManager)?.spanCount = columns
        layout?.skeleton?.columns = columns
        attachOwner()
        if (source == SRC_RECOMMEND) reloadRecommendationRules()
        viewportFillMonitor?.scheduleCheck()
        maybeTriggerInitialLoad()
        maybeConsumePendingFocusFirstCard()
    }

    private fun ownsGrid(owner: String = BiliClient.profileKey()): Boolean =
        gridOwner == owner && picks.matches(owner)

    private fun attachOwner() {
        val owner = BiliClient.profileKey()
        val changed = picks.attach(owner) || (gridOwner != null && gridOwner != owner)
        gridOwner = owner
        if (!changed) return
        committedPage = PagingKey(page = 1, recommendFetchRow = 1)
        committedEnd = false
        cancelPageLoad()
        candidates.clear()
        loadedStableKeys.clear()
        adapter.submit(emptyList())
        recommendationRules = RecommendationRules()
        action = GridAction.NONE
        initialLoadTriggered = false
        lastFocusedAdapterPosition = null
        clearPendingFocusFlags()
        renderAction()
    }

    override fun onPause() {
        captureCurrentFocusedAdapterPosition()
        clearPendingFocusFlags()
        pendingFocusFirstCardAfterRefresh = false
        dpadGridController?.clearPendingFocusAfterLoadMore()
        super.onPause()
    }

    private fun canRestoreGridFocus(): Boolean {
        val page = layout ?: return false
        return activity?.currentFocus == null || page.videoGrid.recycler.hasFocus() ||
            page.emptyAction.hasFocus() || page.continueLoading.hasFocus()
    }

    override fun handleRefreshKey(): Boolean {
        val b = _binding ?: return false
        if (!isResumed || !ownsGrid()) return false
        if (b.swipeRefresh.isRefreshing) return true
        captureCurrentFocusedAdapterPosition()
        pendingFocusFirstCardAfterRefresh = true
        dpadGridController?.parkFocusForDataSetReset()
        b.swipeRefresh.isRefreshing = true
        resetAndLoad()
        return true
    }

    private fun maybeTriggerInitialLoad() {
        if (initialLoadTriggered) return
        if (!this::adapter.isInitialized) return
        if (adapter.itemCount != 0 || manualContinuation || paging.snapshot().isLoading) {
            initialLoadTriggered = true
            return
        }
        if (binding.swipeRefresh.isRefreshing) return
        binding.swipeRefresh.isRefreshing = true
        resetAndLoad()
        initialLoadTriggered = true
    }

    internal fun finishPicking(): Boolean = false

    private fun focusCard(position: Int) {
        val b = _binding ?: return
        if (!isResumed || !ownsGrid()) return
        val origin = activity?.currentFocus
        if (adapter.itemCount == 0) {
            clearPendingFocusFlags()
            if (manualContinuation) layout?.emptyAction?.requestFocus() else {
                pendingFocusFirstCardFromContentSwitch = true
                waitingForCards = true
                b.recycler.requestFocus()
            }
            return
        }
        val pos = position.coerceIn(0, adapter.itemCount - 1)
        b.recycler.requestFocusAdapterPositionReliable(
            position = pos, smoothScroll = false,
            isAlive = { _binding === b && isResumed && (activity?.currentFocus === origin || canRestoreGridFocus()) },
            onFocused = { lastFocusedAdapterPosition = pos },
        )
    }

    private fun runGridAction() {
        if (!isResumed || !ownsGrid() || paging.snapshot().isLoading) return
        when (action) {
            GridAction.RETRY_REFRESH, GridAction.REFRESH -> handleRefreshKey()
            GridAction.RETRY_PAGE, GridAction.MORE -> loadNextPage()
            GridAction.CLEAR_DURATION -> {
                picks.duration = FeedDuration.ANY
                applyDuration()
                focusCard(0)
            }
            GridAction.NONE -> Unit
        }
    }

    private fun renderAction(busy: Boolean = false) {
        layout?.renderGridAction(action, adapter.itemCount == 0, busy)
    }

    private fun accepts(card: VideoCard) =
        picks.duration.includes(card.durationSec) && (source != SRC_RECOMMEND || recommendationRules.accepts(card))

    private fun applyDuration() {
        val cards = candidates.filter(::accepts)
        adapter.submitIfChanged(cards)
        binding.recycler.scrollToPosition(0)
        lastFocusedAdapterPosition = 0
        updateAfterLocalChange()
    }

    private fun updateAfterLocalChange() {
        val count = adapter.itemCount
        val minimum = if (source == SRC_RECOMMEND) recommendationRules.minimumSeconds else 0
        dpadGridController?.clearPendingFocusAfterLoadMore()
        action = localGridAction(count, committedEnd, picks.duration, minimum, paging.snapshot().isLoading)
        if (picks.duration.conflictsWithMinimum(minimum)) cancelPageLoad()
        renderAction()
        if (paging.snapshot().isLoading) {
            layout?.skeleton?.visibility = if (count == 0) View.VISIBLE else View.GONE
        }
        if (count > 0) {
            viewportFillMonitor?.scheduleCheck()
        } else if (!manualContinuation && isResumed && !paging.snapshot().isLoading) {
            loadNextPage()
        }
    }

    private fun reloadRecommendationRules(selectedPosition: Int? = null) {
        val b = _binding ?: return
        if (!ownsGrid()) return
        val next = RecommendationFilters.read(requireContext())
        if (next == recommendationRules) return
        recommendationRules = next
        picks.retain(next::accepts)
        if (candidates.isEmpty()) {
            if (initialLoadTriggered || action == GridAction.CLEAR_DURATION || picks.duration.conflictsWithMinimum(next.minimumSeconds)) {
                updateAfterLocalChange()
            }
            return
        }
        val recycler = b.recycler
        val focused = selectedPosition ?: recycler.findFocus()?.let { recycler.findContainingViewHolder(it) }?.bindingAdapterPosition
            ?.takeIf { it >= 0 } ?: lastFocusedAdapterPosition ?: 0
        val previousKey = adapter.snapshot().getOrNull(focused)?.stableKey()
        val visible = candidates.filter(::accepts)
        val hadGridFocus = recycler.hasFocus() || (selectedPosition != null && activity?.currentFocus == null)
        if (hadGridFocus && visible.isEmpty()) dpadGridController?.parkFocusForDataSetReset()
        val changed = adapter.submitIfChanged(visible)
        if (!changed && visible.isNotEmpty()) return
        updateAfterLocalChange()
        if (visible.isEmpty()) {
            if (hadGridFocus && canRestoreGridFocus()) focusCard(0)
            return
        }
        val index = visible.indexOfFirst { it.stableKey() == previousKey }.takeIf { it >= 0 }
            ?: focused.coerceIn(0, visible.lastIndex)
        lastFocusedAdapterPosition = index
        recycler.postIfAlive(isAlive = { _binding === b && isResumed }) {
            if (hadGridFocus && canRestoreGridFocus()) focusCard(index)
            viewportFillMonitor?.scheduleCheck()
        }
    }

    private fun cancelPageLoad() {
        // Invalidate the request before cancellation. A late finally must never reset its replacement.
        paging.resetTo(committedPage, committedEnd)
        pageJob?.cancel()
        pageJob = null
        dpadGridController?.clearPendingFocusAfterLoadMore()
        pendingFocusFirstCardAfterRefresh = false
        layout?.skeleton?.visibility = View.GONE
        _binding?.swipeRefresh?.isRefreshing = false
    }

    private fun resetAndLoad() {
        AppLog.d("VideoGrid", "resetAndLoad source=$source rid=$rid t=${SystemClock.uptimeMillis()}")
        if (!ownsGrid() || (source == SRC_RECOMMEND && picks.duration.conflictsWithMinimum(recommendationRules.minimumSeconds))) {
            cancelPageLoad()
            return
        }
        dpadGridController?.clearPendingFocusAfterLoadMore()
        paging.resetTo(PagingKey(page = 1, recommendFetchRow = 1))
        pageJob?.cancel()
        loadNextPage(isRefresh = true)
    }

    private fun loadNextPage(isRefresh: Boolean = false) {
        val startSnap = paging.snapshot()
        if (startSnap.isLoading || startSnap.endReached || !ownsGrid()) return
        val startGen = startSnap.generation
        val previousSize = adapter.itemCount
        if (manualContinuation) _binding?.swipeRefresh?.isRefreshing = true
        val startKey = startSnap.nextKey
        val startAt = SystemClock.uptimeMillis()
        AppLog.d(
            "VideoGrid",
            "loadNextPage start source=$source rid=$rid page=${startKey.page} refresh=$isRefresh t=$startAt",
        )
        val page = layout ?: return
        if (manualContinuation) renderAction(busy = true)
        val profile = BiliClient.profileKey()
        if (previousSize == 0 && !manualContinuation) {
            page.skeleton.columns = spanCountForWidth()
            page.skeleton.visibility = View.VISIBLE
        }
        pageJob = viewLifecycleOwner.lifecycleScope.launch {
            var committed = false
            try {
                val result =
                    paging.loadNextPage(
                        isRefresh = isRefresh,
                        fetch = { key ->
                            val fetched = fetchVisiblePage(key, isRefresh)
                            coroutineContext.ensureActive()
                            fetched.takeIf { layout === page && profile == BiliClient.profileKey() && ownsGrid(profile) }
                        },
                        reduce = { _, fetched ->
                            PagedGridStateMachine.Update(
                                items = fetched.items,
                                nextKey = fetched.nextKey,
                                endReached = !fetched.hasMore,
                            )
                        },
                    )

                val applied = result.appliedOrNull() ?: return@launch
                if (profile != BiliClient.profileKey() || !ownsGrid(profile) || layout !== page) return@launch
                committedPage = paging.snapshot().nextKey
                committedEnd = paging.snapshot().endReached
                committed = true
                if (applied.isRefresh) {
                    loadedStableKeys.clear()
                    candidates.clear()
                }
                applied.items.forEach { loadedStableKeys.add(it.stableKey()) }
                val visible = if (source == SRC_RECOMMEND) {
                    candidates.addAll(applied.items)
                    applied.items.filter(::accepts)
                } else applied.items
                val restoreFromButton = page.emptyAction.hasFocus() || page.continueLoading.hasFocus()
                val refocusAfterRefresh = pendingFocusFirstCardAfterRefresh && applied.isRefresh
                if (applied.isRefresh) pendingFocusFirstCardAfterRefresh = false
                val restoreEmpty = restoreFromButton || binding.recycler.hasFocus() ||
                    (refocusAfterRefresh && canRestoreGridFocus())
                val firstNew = if (applied.isRefresh) 0 else adapter.itemCount
                if (applied.isRefresh) {
                    adapter.submit(visible)
                    lastFocusedAdapterPosition = if (visible.isEmpty()) null else 0
                } else if (visible.isNotEmpty()) {
                    adapter.append(visible)
                } else {
                    dpadGridController?.restoreFocusAfterLoadFailure()
                }
                action = GridAction.afterPage(adapter.itemCount, visible.size, committedEnd, picks.duration != FeedDuration.ANY)
                if (restoreFromButton && !manualContinuation && isResumed) {
                    // Keep focus in the grid while the button disappears and the new row attaches.
                    binding.recycler.requestFocus()
                    dpadGridController?.parkFocusForDataSetReset()
                }
                renderAction()
                if (adapter.itemCount == 0) {
                    dpadGridController?.unparkFocusAfterDataSetReset()
                    if (isResumed && restoreEmpty && canRestoreGridFocus()) {
                        page.emptyAction.requestFocus()
                    }
                    maybeConsumePendingFocusFirstCard()
                    return@launch
                }
                _binding?.let { b ->
                    b.recycler.postIfAlive(isAlive = { _binding === b && isResumed && paging.snapshot().generation == startGen }) {
                        if (restoreFromButton && !manualContinuation && adapter.itemCount > 0 && canRestoreGridFocus()) {
                            dpadGridController?.unparkFocusAfterDataSetReset()
                            clearPendingFocusFlags()
                            focusCard(firstNew.coerceAtMost(adapter.itemCount - 1))
                        } else if (refocusAfterRefresh) {
                            clearPendingFocusFlags()
                            val recycler = b.recycler
                            val isUiAlive = { _binding === b && isResumed && canRestoreGridFocus() }
                            lastFocusedAdapterPosition = adapter.itemCount.takeIf { it > 0 }?.let { 0 }
                            recycler.requestFocusFirstItemOrSelfAfterRefresh(
                                itemCount = adapter.itemCount,
                                smoothScroll = false,
                                isAlive = isUiAlive,
                                onDone = { focusedFirstItem ->
                                    if (focusedFirstItem) lastFocusedAdapterPosition = 0
                                    dpadGridController?.unparkFocusAfterDataSetReset()
                                },
                            )
                            viewportFillMonitor?.scheduleCheck()
                            return@postIfAlive
                        }
                        maybeConsumePendingFocusFirstCard()
                        dpadGridController?.consumePendingFocusAfterLoadMore()
                        viewportFillMonitor?.scheduleCheck()
                    }
                }
                AppLog.i(
                    "VideoGrid",
                    "load ok source=$source rid=$rid page=${startKey.page} add=${applied.items.size} total=${adapter.itemCount} cost=${SystemClock.uptimeMillis() - startAt}ms",
                )
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (paging.snapshot().generation != startGen) return@launch
                if (profile != BiliClient.profileKey() || !ownsGrid(profile) || layout !== page) return@launch
                action = if (isRefresh) GridAction.RETRY_REFRESH else GridAction.RETRY_PAGE
                renderAction()
                dpadGridController?.restoreFocusAfterLoadFailure()
                if (isRefresh) {
                    val refocus = binding.recycler.hasFocus() ||
                        (pendingFocusFirstCardAfterRefresh && activity?.currentFocus == null)
                    pendingFocusFirstCardAfterRefresh = false
                    dpadGridController?.unparkFocusAfterDataSetReset()
                    if (isResumed && refocus) focusCard(lastFocusedAdapterPosition ?: 0)
                }
                maybeConsumePendingFocusFirstCard()
                AppLog.e("VideoGrid", "load failed source=$source rid=$rid page=${startKey.page} error=${t.javaClass.simpleName}")
                if (isResumed) context?.let { AppToast.show(it, getString(R.string.error_load_retry)) }
            } finally {
                if (layout === page && paging.snapshot().generation == startGen) {
                    if (!committed) {
                        paging.resetTo(committedPage, committedEnd)
                        pendingFocusFirstCardAfterRefresh = false
                        renderAction()
                    }
                    page.skeleton.visibility = View.GONE
                    page.videoGrid.swipeRefresh.isRefreshing = false
                }
                AppLog.d(
                    "VideoGrid",
                    "loadNextPage end source=$source rid=$rid page=${paging.snapshot().nextKey.page} refresh=$isRefresh t=${SystemClock.uptimeMillis()}",
                )
            }
        }
    }

    private fun spanCountForWidth(): Int {
        val dm = binding.recycler.resources.displayMetrics
        val widthDp = dm.widthPixels / dm.density
        return GridSpanPolicy.fixedSpanCountForWidthDp(
            widthDp = widthDp,
            overrideSpanCount = BiliClient.prefs.gridSpanCount,
        )
    }

    override fun requestFocusFirstCardFromTab(): Boolean {
        waitingForCards = false
        pendingFocusFirstCardFromTab = true
        pendingFocusFirstCardFromContentSwitch = false
        pendingFocusFirstCardFromBackToTab0 = false
        if (!isResumed) return true
        return maybeConsumePendingFocusFirstCard()
    }

    override fun requestFocusFirstCardFromContentSwitch(): Boolean {
        waitingForCards = false
        pendingFocusFirstCardFromContentSwitch = true
        pendingFocusFirstCardFromTab = false
        pendingFocusFirstCardFromBackToTab0 = false
        if (!isResumed) return true
        return maybeConsumePendingFocusFirstCard()
    }

    override fun requestFocusFirstCardFromBackToTab0(): Boolean {
        waitingForCards = false
        pendingFocusFirstCardFromBackToTab0 = true
        pendingFocusFirstCardFromTab = false
        pendingFocusFirstCardFromContentSwitch = false
        if (!isResumed) return true
        return maybeConsumePendingFocusFirstCard()
    }

    private fun maybeConsumePendingFocusFirstCard(): Boolean {
        if (!pendingFocusFirstCardFromTab && !pendingFocusFirstCardFromContentSwitch && !pendingFocusFirstCardFromBackToTab0) return false
        if (!isAdded || _binding == null) return false
        if (!isResumed) return false

        val focused = activity?.currentFocus
        if (waitingForCards && !canRestoreGridFocus()) {
            clearPendingFocusFlags()
            return false
        }
        if (focused != null && focused != binding.recycler && FocusTreeUtils.isDescendantOf(focused, binding.recycler)) {
            // If we are already focused inside the grid, consider the request satisfied, except for
            // "Back -> tab0 content" which must deterministically land on the first card.
            val holder = binding.recycler.findContainingViewHolder(focused)
            val pos = holder?.bindingAdapterPosition?.takeIf { it != RecyclerView.NO_POSITION }
            if (pendingFocusFirstCardFromBackToTab0) {
                if (pos == 0) {
                    lastFocusedAdapterPosition = 0
                    clearPendingFocusFlags()
                    return false
                }
            } else {
                rememberFocusedAdapterPositionFromView(focused)
                clearPendingFocusFlags()
                return false
            }
        }

        val parentView = parentFragment?.view
        val tabLayout =
            parentView?.findViewById<com.google.android.material.tabs.TabLayout?>(blbl.cat3399.R.id.tab_layout)
        if (focused != null && !canRestoreGridFocus()) {
            val origin = if (pendingFocusFirstCardFromTab) tabLayout else parentView
            if (origin == null || !FocusTreeUtils.isDescendantOf(focused, origin)) {
                clearPendingFocusFlags()
                return false
            }
        }

        if (!this::adapter.isInitialized) return false
        if (adapter.itemCount <= 0) {
            if (manualContinuation) {
                clearPendingFocusFlags()
                return layout?.emptyAction?.requestFocus() == true
            }
            waitingForCards = true
            binding.recycler.requestFocus()
            return true
        }

        val targetPosition = resolvePendingFocusTarget(itemCount = adapter.itemCount)
        val b = _binding ?: return false
        val recycler = b.recycler
        val isUiAlive = { _binding === b && isResumed && (activity?.currentFocus === focused || canRestoreGridFocus()) }
        recycler.requestFocusAdapterPositionReliable(
            position = targetPosition,
            smoothScroll = false,
            isAlive = isUiAlive,
            onFocused = {
                lastFocusedAdapterPosition = targetPosition
                clearPendingFocusFlags()
            },
        )
        return true
    }

    private fun resolvePendingFocusTarget(itemCount: Int): Int {
        if (pendingFocusFirstCardFromTab || pendingFocusFirstCardFromBackToTab0) return 0
        if (!pendingFocusFirstCardFromContentSwitch) return 0
        val saved = lastFocusedAdapterPosition ?: return 0
        return saved.coerceIn(0, itemCount - 1)
    }

    private fun clearPendingFocusFlags() {
        waitingForCards = false
        pendingFocusFirstCardFromTab = false
        pendingFocusFirstCardFromContentSwitch = false
        pendingFocusFirstCardFromBackToTab0 = false
    }

    private fun captureCurrentFocusedAdapterPosition() {
        val recycler = _binding?.recycler ?: return
        val focused = activity?.currentFocus ?: return
        rememberFocusedAdapterPositionFromView(focused, recycler)
    }

    private fun rememberFocusedAdapterPositionFromView(
        focusedView: View,
        recycler: RecyclerView = binding.recycler,
    ) {
        val holder = recycler.findContainingViewHolder(focusedView) ?: return
        val position = holder.bindingAdapterPosition
        if (position == RecyclerView.NO_POSITION) return
        lastFocusedAdapterPosition = position
    }

    private fun focusSelectedTabIfAvailable(): Boolean {
        val parentView = parentFragment?.view ?: return false
        val tabLayout = parentView.findViewById<com.google.android.material.tabs.TabLayout?>(blbl.cat3399.R.id.tab_layout) ?: return false
        val tabStrip = tabLayout.getChildAt(0) as? ViewGroup ?: return false
        val pos = tabLayout.selectedTabPosition.takeIf { it >= 0 } ?: 0
        tabStrip.getChildAt(pos)?.requestFocus() ?: return false
        return true
    }

    private fun switchToNextTabFromContentEdge(): Boolean {
        val parentView = parentFragment?.view ?: return false
        val tabLayout = parentView.findViewById<com.google.android.material.tabs.TabLayout?>(blbl.cat3399.R.id.tab_layout) ?: return false
        if (tabLayout.tabCount <= 1) return false
        val tabStrip = tabLayout.getChildAt(0) as? ViewGroup ?: return false
        val cur = tabLayout.selectedTabPosition.takeIf { it >= 0 } ?: 0
        val next = cur + 1
        if (next >= tabLayout.tabCount) return false
        captureCurrentFocusedAdapterPosition()
        tabLayout.getTabAt(next)?.select() ?: return false
        tabLayout.postIfAttached {
            (parentFragment as? TabContentSwitchFocusHost)?.requestFocusCurrentPagePrimaryItemFromContentSwitch()
                ?: tabStrip.getChildAt(next)?.requestFocus()
        }
        return true
    }

    private fun switchToPrevTabFromContentEdge(): Boolean {
        val parentView = parentFragment?.view ?: return false
        val tabLayout = parentView.findViewById<com.google.android.material.tabs.TabLayout?>(blbl.cat3399.R.id.tab_layout) ?: return false
        if (tabLayout.tabCount <= 1) return false
        val tabStrip = tabLayout.getChildAt(0) as? ViewGroup ?: return false
        val cur = tabLayout.selectedTabPosition.takeIf { it >= 0 } ?: 0
        val prev = cur - 1
        if (prev < 0) return false
        captureCurrentFocusedAdapterPosition()
        tabLayout.getTabAt(prev)?.select() ?: return false
        tabLayout.postIfAttached {
            (parentFragment as? TabContentSwitchFocusHost)?.requestFocusCurrentPagePrimaryItemFromContentSwitch()
                ?: tabStrip.getChildAt(prev)?.requestFocus()
        }
        return true
    }

    override fun onDestroyView() {
        AppLog.d("VideoGrid", "onDestroyView source=$source rid=$rid t=${SystemClock.uptimeMillis()}")
        initialLoadTriggered = false
        dpadGridController?.release()
        dpadGridController = null
        viewportFillMonitor?.release()
        viewportFillMonitor = null
        cancelPageLoad()
        clearPendingFocusFlags()
        binding.recycler.adapter = null
        layout = null
        super.onDestroyView()
    }

    private suspend fun fetchVisiblePage(key: PagingKey, isRefresh: Boolean): FetchedPage {
        var currentKey = key
        val collected = ArrayList<VideoCard>()
        val seen = HashSet<String>()
        val prior = if (isRefresh) emptySet() else loadedStableKeys
        val generation = paging.snapshot().generation
        while (true) {
            val rawPage = fetchRawPage(currentKey, 24)
            if (generation != paging.snapshot().generation || !ownsGrid()) return rawPage
            val fresh = VideoCardVisibilityFilter.filterVisibleFresh(rawPage.items, prior)
                .filter { seen.add(it.stableKey()) }
            collected.addAll(fresh)
            val hasVisible = fresh.any(::accepts)
            val canAdvance = rawPage.hasMore && rawPage.nextKey != currentKey && rawPage.items.isNotEmpty()
            // A feed can return the same nonempty set indefinitely. Bound both network and viewport refill.
            if (hasVisible || !canAdvance || currentKey.page - key.page >= 2) {
                return FetchedPage(items = collected, nextKey = rawPage.nextKey, hasMore = canAdvance)
            }
            currentKey = rawPage.nextKey
        }
    }

    private suspend fun fetchRawPage(
        key: PagingKey,
        ps: Int,
    ): FetchedPage {
        return when (source) {
            SRC_RECOMMEND -> {
                val items = BiliApi.recommend(freshIdx = key.page, ps = ps, fetchRow = key.recommendFetchRow)
                FetchedPage(
                    items = items,
                    nextKey =
                        key.copy(
                            page = key.page + 1,
                            recommendFetchRow = key.recommendFetchRow + items.size,
                        ),
                    hasMore = items.isNotEmpty(),
                )
            }

            SRC_REGION -> {
                val res = BiliApi.regionRankPage(rid = rid, pn = key.page, ps = ps)
                FetchedPage(
                    items = res.items,
                    nextKey = key.copy(page = key.page + 1),
                    hasMore = res.hasMore,
                )
            }

            SRC_SEARCH -> {
                val keyword = searchKeyword
                if (keyword.isBlank()) {
                    FetchedPage(
                        items = emptyList(),
                        nextKey = key.copy(page = key.page + 1),
                        hasMore = false,
                    )
                } else {
                    val res = BiliApi.searchVideo(
                        keyword = keyword,
                        page = key.page,
                        order = searchPreset.order.apiValue,
                        filters = searchPreset.snapshot().copy(untilSec = key.searchTimeSec),
                    )
                    FetchedPage(
                        items = res.items,
                        nextKey = key.copy(page = key.page + 1),
                        hasMore = res.items.isNotEmpty() && (res.pages <= 0 || res.page < res.pages),
                    )
                }
            }

            SRC_POPULAR_WEEKLY -> {
                val res = blbl.cat3399.core.api.BiliExtrasApi.popularWeeklyLatest()
                FetchedPage(
                    items = res.items,
                    nextKey = key.copy(page = key.page + 1),
                    hasMore = false,
                )
            }

            SRC_POPULAR_PRECIOUS -> {
                val items = blbl.cat3399.core.api.BiliExtrasApi.popularPrecious()
                FetchedPage(
                    items = items,
                    nextKey = key.copy(page = key.page + 1),
                    hasMore = false,
                )
            }

            SRC_POPULAR_RANKING -> {
                val items = blbl.cat3399.core.api.BiliExtrasApi.popularRankingAll()
                FetchedPage(
                    items = items,
                    nextKey = key.copy(page = key.page + 1),
                    hasMore = false,
                )
            }

            else -> {
                val res = BiliApi.popularPage(pn = key.page, ps = ps)
                FetchedPage(
                    items = res.items,
                    nextKey = key.copy(page = key.page + 1),
                    hasMore = res.hasMore,
                )
            }
        }
    }

    private fun openDetail(position: Int) {
        requireContext().openVideoDetailFromPlaybackHandle(playbackHandle(), position)
    }

    private fun playbackHandle(): VideoCardPlaybackHandle {
        val duration = picks.duration
        val rules = if (source == SRC_RECOMMEND) recommendationRules else null
        val owner = BiliClient.profileKey()
        return buildPagedVideoCardPlaybackHandle(
            source = "VideoGrid:$source/$rid",
            cardsProvider = adapter::snapshot,
            nextCursorProvider = { committedPage },
            hasMoreProvider = { !committedEnd },
        ) { key ->
            check(owner == BiliClient.profileKey())
            val page = fetchRawPage(key, ps = 24)
            check(owner == BiliClient.profileKey())
            VideoCardPlaylistPage(
                cards = page.items.filter { duration.includes(it.durationSec) && rules?.accepts(it) != false },
                nextCursor = page.nextKey,
                hasMore = page.hasMore,
                canAdvance = page.hasMore && page.nextKey != key && page.items.isNotEmpty(),
            )
        }
    }

    companion object {
        private const val ARG_SOURCE = "source"
        private const val ARG_RID = "rid"
        private const val ARG_SEARCH_KEYWORD = "search_keyword"
        private const val ARG_SEARCH_PRESET = "search_preset"

        const val SRC_RECOMMEND = "recommend"
        const val SRC_POPULAR = "popular"
        const val SRC_POPULAR_WEEKLY = "popular_weekly"
        const val SRC_POPULAR_PRECIOUS = "popular_precious"
        const val SRC_POPULAR_RANKING = "popular_ranking"
        const val SRC_REGION = "region"
        const val SRC_SEARCH = "search"

        fun newRecommend() = VideoGridFragment().apply { arguments = Bundle().apply { putString(ARG_SOURCE, SRC_RECOMMEND) } }
        fun newPopular() = VideoGridFragment().apply { arguments = Bundle().apply { putString(ARG_SOURCE, SRC_POPULAR) } }
        fun newPopularWeekly() = VideoGridFragment().apply { arguments = Bundle().apply { putString(ARG_SOURCE, SRC_POPULAR_WEEKLY) } }
        fun newPopularPrecious() = VideoGridFragment().apply { arguments = Bundle().apply { putString(ARG_SOURCE, SRC_POPULAR_PRECIOUS) } }
        fun newPopularRanking() = VideoGridFragment().apply { arguments = Bundle().apply { putString(ARG_SOURCE, SRC_POPULAR_RANKING) } }
        fun newRegion(rid: Int) = VideoGridFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_SOURCE, SRC_REGION)
                putInt(ARG_RID, rid)
            }
        }

        fun newSearch(keyword: String, preset: VideoSearchPreset = VideoSearchPreset()) = VideoGridFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_SOURCE, SRC_SEARCH)
                putString(ARG_SEARCH_KEYWORD, keyword.trim())
                putString(ARG_SEARCH_PRESET, preset.encode(keyword))
            }
        }
    }
}
