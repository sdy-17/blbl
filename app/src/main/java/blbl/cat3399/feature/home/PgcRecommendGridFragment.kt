package blbl.cat3399.feature.home

import android.os.Bundle
import android.content.Intent
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import blbl.cat3399.R
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.model.BangumiSeason
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.TabContentSwitchFocusHost
import blbl.cat3399.core.ui.DpadGridController
import blbl.cat3399.core.ui.FocusTreeUtils
import blbl.cat3399.core.ui.GridViewportFillMonitor
import blbl.cat3399.core.ui.TabSwitchFocusTarget
import blbl.cat3399.core.ui.cloneInUserScale
import blbl.cat3399.core.ui.installGridViewportFillMonitor
import blbl.cat3399.core.ui.postIfAlive
import blbl.cat3399.core.ui.postIfAttached
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.databinding.FragmentPagedVideoGridBinding
import blbl.cat3399.feature.video.GridAction
import blbl.cat3399.feature.video.renderGridAction
import blbl.cat3399.feature.my.BangumiFollowAdapter
import blbl.cat3399.feature.my.BangumiDetailActivity
import blbl.cat3399.ui.RefreshKeyHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal data class PgcPagingKey(val cursor: String? = null, val page: Int = 1) {
    // Recommendations use opaque cursors, while media searches advance a numeric page.
    fun canContinue(hasNext: Boolean, visited: Set<PgcPagingKey>): Boolean =
        hasNext && this !in visited &&
            (page > 1 || (!cursor.isNullOrBlank() && cursor != "0" && cursor != "null"))
}

class PgcRecommendGridFragment : Fragment(), RefreshKeyHandler, TabSwitchFocusTarget {

    private data class FetchedPage(
        val items: List<BangumiSeason>,
        val nextKey: PgcPagingKey,
        val hasNext: Boolean,
    )

    private sealed interface PgcGridSource {
        val isDrama: Boolean
        val logName: String

        suspend fun fetch(key: PgcPagingKey): FetchedPage

        data object BangumiRecommend : PgcGridSource {
            override val isDrama: Boolean = false
            override val logName: String = "bangumi_recommend"

            override suspend fun fetch(key: PgcPagingKey): FetchedPage {
                val res = BiliApi.pgcBangumiPage(cursor = key.cursor)
                return FetchedPage(
                    items = res.items,
                    nextKey = key.copy(cursor = res.nextCursor),
                    hasNext = res.hasNext,
                )
            }
        }

        data object CinemaRecommend : PgcGridSource {
            override val isDrama: Boolean = true
            override val logName: String = "cinema_recommend"

            override suspend fun fetch(key: PgcPagingKey): FetchedPage {
                val res = BiliApi.pgcCinemaTabPage(cursor = key.cursor)
                return FetchedPage(
                    items = res.items,
                    nextKey = key.copy(cursor = res.nextCursor),
                    hasNext = res.hasNext,
                )
            }
        }

        data class BangumiSearch(private val keyword: String) : PgcGridSource {
            override val isDrama: Boolean = false
            override val logName: String = "bangumi_search"

            override suspend fun fetch(key: PgcPagingKey): FetchedPage {
                return fetchSearchPage(keyword = keyword, key = key, isDrama = false)
            }
        }

        data class CinemaSearch(private val keyword: String) : PgcGridSource {
            override val isDrama: Boolean = true
            override val logName: String = "cinema_search"

            override suspend fun fetch(key: PgcPagingKey): FetchedPage {
                return fetchSearchPage(keyword = keyword, key = key, isDrama = true)
            }
        }
    }

    private var layout: FragmentPagedVideoGridBinding? = null
    private val _binding get() = layout?.videoGrid
    private val binding get() = _binding!!

    private val source: PgcGridSource by lazy { sourceFromArguments(requireArguments()) }

    private lateinit var adapter: BangumiFollowAdapter
    private val loadedSeasonIds = HashSet<Long>()

    private var nextKey: PgcPagingKey = PgcPagingKey()
    private var hasNext: Boolean = true
    private val visited = HashSet<PgcPagingKey>()
    private var profile: String? = null
    private var action = GridAction.NONE
    private var request: Job? = null
    private var viewport: GridViewportFillMonitor? = null
    private var isLoadingMore: Boolean = false
    private var requestToken: Int = 0
    private var initialLoadTriggered: Boolean = false

    private var pendingRestorePosition: Int? = null
    private var waitingForCards = false

    private var pendingFocusFirstCardFromTab: Boolean = false
    private var pendingFocusFirstCardFromContentSwitch: Boolean = false
    private var pendingFocusFirstCardFromBackToTab0: Boolean = false
    private var lastFocusedAdapterPosition: Int? = null
    private var dpadGridController: DpadGridController? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val page = FragmentPagedVideoGridBinding.inflate(inflater.cloneInUserScale(requireContext()), container, false)
        layout = page
        page.skeleton.posterCovers = true
        page.emptyAction.setOnClickListener { runAction() }
        page.continueLoading.setOnClickListener { runAction() }
        page.emptyAction.setOnKeyListener { _, code, event ->
            event.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_DPAD_UP && focusSelectedTabIfAvailable()
        }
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
        return page.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        if (!::adapter.isInitialized) {
            adapter =
                BangumiFollowAdapter { position, season ->
                    if (!isResumed || profile != BiliClient.profileKey()) return@BangumiFollowAdapter
                    pendingRestorePosition = position
                    openBangumiDetail(season)
                }
        }

        attachProfile()
        layout?.renderGridAction(action, adapter.itemCount == 0)
        binding.recycler.adapter = adapter
        binding.recycler.setHasFixedSize(true)
        binding.recycler.layoutManager = GridLayoutManager(requireContext(), spanCountForPgc())
        (binding.recycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        binding.recycler.clearOnScrollListeners()
        dpadGridController?.release()
        dpadGridController =
            DpadGridController(
                recyclerView = binding.recycler,
                callbacks =
                    object : DpadGridController.Callbacks {
                        override fun onTopEdge(): Boolean {
                            focusSelectedTabIfAvailable()
                            return true
                        }

                        override fun onLeftEdge(): Boolean {
                            return switchToPrevTabFromContentEdge()
                        }

                        override fun onRightEdge() {
                            switchToNextTabFromContentEdge()
                        }

                        override fun canLoadMore(): Boolean = action != GridAction.NONE || hasNext

                        override fun loadMore() {
                            if (action != GridAction.NONE) {
                                captureCurrentFocusedAdapterPosition()
                                dpadGridController?.clearPendingFocusAfterLoadMore()
                                layout?.continueLoading?.requestFocus()
                            } else loadNextPage()
                        }
                    },
                config =
                    DpadGridController.Config(
                        isEnabled = { _binding != null && isResumed },
                    ),
            ).also { it.install() }
        binding.recycler.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0) return
                    if (!isResumed || isLoadingMore || !hasNext || action != GridAction.NONE) return
                    val lm = recyclerView.layoutManager as? GridLayoutManager ?: return
                    val last = lm.findLastVisibleItemPosition()
                    val total = adapter.itemCount
                    if (total <= 0) return
                    if (total - last - 1 <= 8) loadNextPage()
                }
            },
        )

        viewport = binding.recycler.installGridViewportFillMonitor(
            isEnabled = { _binding != null && isResumed },
            canLoadMore = { !isLoadingMore && hasNext && action == GridAction.NONE },
            loadMore = { loadNextPage() },
        )
        binding.swipeRefresh.setOnRefreshListener { resetAndLoad(fromUserRefresh = true) }
    }

    override fun onResume() {
        super.onResume()
        attachProfile()
        val columns = spanCountForPgc()
        (binding.recycler.layoutManager as? GridLayoutManager)?.spanCount = columns
        layout?.skeleton?.columns = columns
        viewport?.scheduleCheck()
        maybeTriggerInitialLoad()
        restoreFocusIfNeeded()
        maybeConsumePendingFocusFirstCard()
    }

    override fun onPause() {
        captureCurrentFocusedAdapterPosition()
        clearPendingFocusFlags()
        dpadGridController?.clearPendingFocusAfterLoadMore()
        super.onPause()
    }

    private fun attachProfile() {
        val owner = BiliClient.profileKey()
        if (owner == profile) return
        profile = owner
        cancelRequest()
        nextKey = PgcPagingKey()
        hasNext = true
        visited.clear()
        loadedSeasonIds.clear()
        adapter.submit(emptyList())
        lastFocusedAdapterPosition = null
        pendingRestorePosition = null
        action = GridAction.NONE
        initialLoadTriggered = false
        layout?.renderGridAction(action, true)
    }

    private fun runAction() {
        if (isLoadingMore || !isResumed || profile != BiliClient.profileKey()) return
        when (action) {
            GridAction.REFRESH, GridAction.RETRY_REFRESH -> handleRefreshKey()
            GridAction.MORE, GridAction.RETRY_PAGE -> loadNextPage()
            else -> Unit
        }
    }

    override fun handleRefreshKey(): Boolean {
        val b = _binding ?: return false
        if (!isResumed || profile != BiliClient.profileKey()) return false
        if (b.swipeRefresh.isRefreshing) return true
        resetAndLoad(fromUserRefresh = true)
        return true
    }

    private fun spanCountForPgc(): Int = BiliClient.prefs.pgcGridSpanCount.coerceIn(1, 6)

    override fun requestFocusFirstCardFromTab(): Boolean {
        waitingForCards = false
        pendingFocusFirstCardFromTab = true
        pendingFocusFirstCardFromContentSwitch = false
        pendingFocusFirstCardFromBackToTab0 = false
        pendingRestorePosition = null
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
        pendingRestorePosition = null
        if (!isResumed) return true
        return maybeConsumePendingFocusFirstCard()
    }

    private fun maybeConsumePendingFocusFirstCard(): Boolean {
        if (!pendingFocusFirstCardFromTab && !pendingFocusFirstCardFromContentSwitch && !pendingFocusFirstCardFromBackToTab0) return false
        if (!isAdded || _binding == null) return false
        if (!isResumed) return false
        if (!this::adapter.isInitialized) return false
        if (pendingRestorePosition != null) return false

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
            parentView?.findViewById<com.google.android.material.tabs.TabLayout?>(R.id.tab_layout)
        if (focused != null && !canRestoreGridFocus()) {
            val origin = if (pendingFocusFirstCardFromTab) tabLayout else parentView
            if (origin == null || !FocusTreeUtils.isDescendantOf(focused, origin)) {
                clearPendingFocusFlags()
                return false
            }
        }

        if (adapter.itemCount <= 0) {
            if (action != GridAction.NONE) {
                clearPendingFocusFlags()
                return layout?.emptyAction?.requestFocus() == true
            }
            waitingForCards = true
            binding.recycler.requestFocus()
            return true
        }

        focusCard(resolvePendingFocusTarget(adapter.itemCount))
        return true
    }

    private fun canRestoreGridFocus(): Boolean {
        val page = layout ?: return false
        return activity?.currentFocus == null || page.root.hasFocus()
    }

    private fun focusCard(position: Int) {
        val b = _binding ?: return
        if (!isResumed || adapter.itemCount == 0) return
        val target = position.coerceIn(0, adapter.itemCount - 1)
        val origin = activity?.currentFocus
        val token = requestToken
        b.recycler.requestFocusAdapterPositionReliable(
            position = target,
            smoothScroll = false,
            isAlive = {
                _binding === b && isResumed && requestToken == token && profile == BiliClient.profileKey() &&
                    (activity?.currentFocus === origin || canRestoreGridFocus())
            },
            onFocused = {
                lastFocusedAdapterPosition = target
                clearPendingFocusFlags()
            },
        )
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

    private fun maybeTriggerInitialLoad() {
        if (initialLoadTriggered) return
        if (!this::adapter.isInitialized) return
        if (adapter.itemCount != 0 || action != GridAction.NONE || isLoadingMore) {
            initialLoadTriggered = true
            return
        }
        if (binding.swipeRefresh.isRefreshing) return
        resetAndLoad(fromUserRefresh = false)
        initialLoadTriggered = true
    }

    private fun cancelRequest() {
        requestToken++
        request?.cancel()
        request = null
        isLoadingMore = false
        dpadGridController?.clearPendingFocusAfterLoadMore()
        layout?.skeleton?.visibility = View.GONE
        _binding?.swipeRefresh?.isRefreshing = false
    }

    private fun resetAndLoad(fromUserRefresh: Boolean = false) {
        cancelRequest()
        if (!isResumed || profile != BiliClient.profileKey()) return
        if (fromUserRefresh) {
            captureCurrentFocusedAdapterPosition()
            pendingRestorePosition = null
            clearPendingFocusFlags()
            dpadGridController?.parkFocusForDataSetReset()
        }
        loadNextPage(isRefresh = true)
    }

    private fun loadNextPage(isRefresh: Boolean = false) {
        val page = layout ?: return
        if (isLoadingMore || (!isRefresh && !hasNext) || profile != BiliClient.profileKey()) return
        val token = requestToken
        val key = if (isRefresh) PgcPagingKey() else nextKey
        val recycler = page.videoGrid.recycler
        isLoadingMore = true
        page.videoGrid.swipeRefresh.isRefreshing = isRefresh || action != GridAction.NONE
        if (action != GridAction.NONE) page.renderGridAction(action, adapter.itemCount == 0, busy = true)
        if (adapter.itemCount == 0 && action == GridAction.NONE) page.skeleton.visibility = View.VISIBLE
        request = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val fetched = source.fetch(key)
                coroutineContext.ensureActive()
                if (layout !== page || token != requestToken || profile != BiliClient.profileKey()) return@launch

                // Commit the cursor and seen IDs together. A failed refresh keeps both with the old rows.
                if (isRefresh) {
                    loadedSeasonIds.clear()
                    visited.clear()
                }
                visited.add(key)
                nextKey = fetched.nextKey
                hasNext = nextKey.canContinue(fetched.hasNext, visited)
                val filtered = fetched.items.filter { it.seasonId > 0 && loadedSeasonIds.add(it.seasonId) }
                val firstNew = if (isRefresh) 0 else adapter.itemCount
                val fromButton = page.emptyAction.hasFocus() || page.continueLoading.hasFocus()
                val restoreGrid = fromButton || recycler.hasFocus()
                if (isRefresh) {
                    adapter.submit(filtered)
                    lastFocusedAdapterPosition = if (filtered.isEmpty()) null else 0
                    if (!restoreGrid && filtered.isNotEmpty()) recycler.scrollToPosition(0)
                } else if (filtered.isNotEmpty()) {
                    adapter.append(filtered)
                } else {
                    dpadGridController?.restoreFocusAfterLoadFailure()
                }
                action = GridAction.afterPage(adapter.itemCount, filtered.size, end = !hasNext, limited = false)
                if (fromButton && action == GridAction.NONE && isResumed) {
                    recycler.requestFocus()
                    dpadGridController?.parkFocusForDataSetReset()
                }
                page.renderGridAction(action, adapter.itemCount == 0)
                recycler.postIfAlive(isAlive = { layout === page && isResumed && token == requestToken && profile == BiliClient.profileKey() }) {
                    if (isRefresh || fromButton) dpadGridController?.unparkFocusAfterDataSetReset()
                    if (restoreGrid && canRestoreGridFocus() && adapter.itemCount == 0) {
                        clearPendingFocusFlags()
                        page.emptyAction.requestFocus()
                    } else if (restoreGrid && canRestoreGridFocus() && (isRefresh || fromButton) && action == GridAction.NONE) {
                        clearPendingFocusFlags()
                        focusCard(firstNew)
                    } else {
                        maybeConsumePendingFocusFirstCard()
                        dpadGridController?.consumePendingFocusAfterLoadMore()
                    }
                    viewport?.scheduleCheck()
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (layout !== page || token != requestToken || profile != BiliClient.profileKey()) return@launch
                action = if (isRefresh) GridAction.RETRY_REFRESH else GridAction.RETRY_PAGE
                page.renderGridAction(action, adapter.itemCount == 0)
                dpadGridController?.restoreFocusAfterLoadFailure()
                dpadGridController?.unparkFocusAfterDataSetReset()
                if (isResumed && canRestoreGridFocus() && recycler.hasFocus()) {
                    if (adapter.itemCount == 0) page.emptyAction.requestFocus()
                    else if (isRefresh) focusCard(lastFocusedAdapterPosition ?: 0)
                }
                maybeConsumePendingFocusFirstCard()
                AppLog.e("PgcRecommend", "load failed source=${source.logName} error=${t.javaClass.simpleName}")
                if (isResumed) context?.let { AppToast.show(it, getString(R.string.error_load_retry)) }
            } finally {
                if (layout === page && token == requestToken) {
                    page.videoGrid.swipeRefresh.isRefreshing = false
                    page.skeleton.visibility = View.GONE
                    isLoadingMore = false
                }
            }
        }
    }

    private fun openBangumiDetail(season: BangumiSeason) {
        if (!isAdded) return
        startActivity(
            Intent(requireContext(), BangumiDetailActivity::class.java)
                .putExtra(BangumiDetailActivity.EXTRA_SEASON_ID, season.seasonId)
                .putExtra(BangumiDetailActivity.EXTRA_IS_DRAMA, source.isDrama),
        )
    }

    private fun restoreFocusIfNeeded() {
        val pos = pendingRestorePosition ?: return
        pendingRestorePosition = null
        if (pos in 0 until adapter.itemCount && canRestoreGridFocus()) focusCard(pos)
    }

    private fun focusSelectedTabIfAvailable(): Boolean {
        val parentView = parentFragment?.view ?: return false
        val tabLayout = parentView.findViewById<com.google.android.material.tabs.TabLayout?>(R.id.tab_layout) ?: return false
        val tabStrip = tabLayout.getChildAt(0) as? ViewGroup ?: return false
        val pos = tabLayout.selectedTabPosition.takeIf { it >= 0 } ?: 0
        tabStrip.getChildAt(pos)?.requestFocus() ?: return false
        return true
    }

    private fun switchToNextTabFromContentEdge(): Boolean {
        val parentView = parentFragment?.view ?: return false
        val tabLayout = parentView.findViewById<com.google.android.material.tabs.TabLayout?>(R.id.tab_layout) ?: return false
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
        val tabLayout = parentView.findViewById<com.google.android.material.tabs.TabLayout?>(R.id.tab_layout) ?: return false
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
        initialLoadTriggered = false
        pendingRestorePosition = null
        clearPendingFocusFlags()
        cancelRequest()
        viewport?.release()
        viewport = null
        dpadGridController?.release()
        dpadGridController = null
        binding.recycler.adapter = null
        layout = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_KIND = "kind"
        private const val ARG_SEARCH_KEYWORD = "search_keyword"

        private const val KIND_BANGUMI = 1
        private const val KIND_CINEMA = 2
        private const val KIND_SEARCH_BANGUMI = 3
        private const val KIND_SEARCH_CINEMA = 4

        private fun sourceFromArguments(args: Bundle): PgcGridSource {
            val keyword = args.getString(ARG_SEARCH_KEYWORD).orEmpty().trim()
            return when (args.getInt(ARG_KIND)) {
                KIND_BANGUMI -> PgcGridSource.BangumiRecommend
                KIND_SEARCH_BANGUMI -> PgcGridSource.BangumiSearch(keyword)
                KIND_SEARCH_CINEMA -> PgcGridSource.CinemaSearch(keyword)
                else -> PgcGridSource.CinemaRecommend
            }
        }

        private suspend fun fetchSearchPage(
            keyword: String,
            key: PgcPagingKey,
            isDrama: Boolean,
        ): FetchedPage {
            if (keyword.isBlank()) {
                return FetchedPage(
                    items = emptyList(),
                    nextKey = key.copy(page = key.page + 1),
                    hasNext = false,
                )
            }

            val res =
                if (isDrama) {
                    BiliApi.searchMediaFt(keyword = keyword, page = key.page, order = "totalrank")
                } else {
                    BiliApi.searchMediaBangumi(keyword = keyword, page = key.page, order = "totalrank")
                }
            return FetchedPage(
                items = res.items,
                nextKey = key.copy(page = key.page + 1),
                hasNext = res.items.isNotEmpty() && (res.pages <= 0 || res.page < res.pages),
            )
        }

        fun newBangumi(): PgcRecommendGridFragment = PgcRecommendGridFragment().apply {
            arguments = Bundle().apply { putInt(ARG_KIND, KIND_BANGUMI) }
        }

        fun newCinema(): PgcRecommendGridFragment = PgcRecommendGridFragment().apply {
            arguments = Bundle().apply { putInt(ARG_KIND, KIND_CINEMA) }
        }

        fun newSearchBangumi(keyword: String): PgcRecommendGridFragment = PgcRecommendGridFragment().apply {
            arguments =
                Bundle().apply {
                    putInt(ARG_KIND, KIND_SEARCH_BANGUMI)
                    putString(ARG_SEARCH_KEYWORD, keyword.trim())
                }
        }

        fun newSearchCinema(keyword: String): PgcRecommendGridFragment = PgcRecommendGridFragment().apply {
            arguments =
                Bundle().apply {
                    putInt(ARG_KIND, KIND_SEARCH_CINEMA)
                    putString(ARG_SEARCH_KEYWORD, keyword.trim())
                }
        }
    }
}
