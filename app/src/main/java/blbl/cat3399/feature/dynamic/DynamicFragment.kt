package blbl.cat3399.feature.dynamic

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.R
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.model.Following
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.DpadGridController
import blbl.cat3399.core.ui.FocusTreeUtils
import blbl.cat3399.core.ui.GridSpanPolicy
import blbl.cat3399.core.ui.UiScale
import blbl.cat3399.core.ui.parkFocusForDataSetReset
import blbl.cat3399.core.ui.requestFocusFirstItemOrSelfAfterRefresh
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.core.ui.uiScaler
import blbl.cat3399.core.ui.unparkFocusAfterDataSetReset
import blbl.cat3399.core.ui.postIfAlive
import blbl.cat3399.databinding.FragmentDynamicBinding
import blbl.cat3399.feature.following.FollowingListActivity
import blbl.cat3399.feature.following.LoadedListSearch
import blbl.cat3399.feature.following.UpDetailActivity
import blbl.cat3399.feature.following.followingSessionMid
import blbl.cat3399.feature.following.LocalListSearchBar
import blbl.cat3399.feature.following.openUpDetailFromVideoCard
import blbl.cat3399.feature.login.QrLoginActivity
import blbl.cat3399.feature.player.VideoCardPlaylistPage
import blbl.cat3399.feature.video.VideoCardActionController
import blbl.cat3399.feature.video.VideoCardAdapter
import blbl.cat3399.feature.video.VideoCardDismissBehavior
import blbl.cat3399.feature.video.VideoCardVisibilityFilter
import blbl.cat3399.feature.video.buildPagedVideoCardPlaybackHandle
import blbl.cat3399.feature.video.openVideoDetailFromPlaybackHandle
import blbl.cat3399.feature.video.openVideoFromPlaybackHandle
import blbl.cat3399.feature.video.removeVideoCardAndRestoreFocus
import blbl.cat3399.ui.BackPressHandler
import blbl.cat3399.ui.RefreshKeyHandler
import blbl.cat3399.ui.SidebarFocusHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

class DynamicFragment : Fragment(), RefreshKeyHandler, BackPressHandler {
    private data class FeedContinuationCursor(
        val selectedMid: Long,
        val page: Int,
        val offset: String?,
    )

    private var _binding: FragmentDynamicBinding? = null

    private lateinit var followAdapter: FollowingAdapter
    private lateinit var videoAdapter: VideoCardAdapter
    private val creators = LoadedListSearch.creators()
    private val videos = LoadedListSearch.videos()
    private lateinit var creatorBar: LocalListSearchBar
    private lateinit var feedBar: LocalListSearchBar
    private var profile = ""
    private var refreshJob: Job? = null
    private var feedJob: Job? = null
    private var followJob: Job? = null
    private var expired = false

    private fun isCurrent(): Boolean = _binding != null && profile == BiliClient.profileKey() && !expired

    private val loggedIn: Boolean
        get() = BiliClient.cookies.hasSessData()

    private val loadedStableKeys = HashSet<String>()
    private var isLoadingMore: Boolean = false
    private var endReached: Boolean = false
    private var feedNeedsRefresh = false
    private var feedFailed = false
    private var followingFailed = false
    private val visitedOffsets = HashSet<String>()
    private var nextOffset: String? = null
    private var nextPage: Int = 1
    private var requestToken: Int = 0
    private var dynamicGridController: DpadGridController? = null

    private var userMid: Long = 0L
    private var followPage: Int = 1
    private var followIsLoadingMore: Boolean = false
    private var followEndReached: Boolean = false
    private var followRequestToken: Int = 0
    private var currentFollowingListOrder: String = BiliClient.prefs.followingListOrder
    private var currentRecentUpdatePriorityEnabled: Boolean = BiliClient.prefs.dynamicFollowingRecentUpdateDotEnabled
    private var recentUpdatePriorityMids: Set<Long> = emptySet()
    private val consumingRecentUpdateMids = HashSet<Long>()
    private val consumedRecentUpdateMids = HashSet<Long>()
    private val loadedFollowMids = HashSet<Long>()
    private var followingListController: DpadGridController? = null

    private var pendingFocusFirstFeedCardAfterRefresh: Boolean = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentDynamicBinding.inflate(inflater, container, false)
        return _binding!!.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = _binding ?: return
        binding.loginPanel.btnLogin.setOnClickListener {
            startActivity(Intent(requireContext(), QrLoginActivity::class.java))
        }

        followAdapter = FollowingAdapter(::onFollowingClicked, ::onFollowingHeld)
        binding.recyclerFollowing.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerFollowing.adapter = followAdapter
        creatorBar = LocalListSearchBar(
            binding.creatorSearch, binding.recyclerFollowing, creators,
            isAlive = { _binding === binding && isResumed && isCurrent() },
            onFilter = {
                followingListController?.clearPendingFocusAfterLoadMore()
                renderFollowings()
            },
            loadPage = { if (userMid > 0) loadMoreFollowings() else loadAll() },
            compact = true,
        )
        binding.recyclerFollowing.clearOnScrollListeners()
        binding.recyclerFollowing.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0) return
                    if (creators.active || followIsLoadingMore || followEndReached || followingFailed) return
                    val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
                    val lastVisible = lm.findLastVisibleItemPosition()
                    val totalCount = followAdapter.itemCount
                    if (totalCount <= 0) return
                    if (totalCount - lastVisible - 1 <= 6) loadMoreFollowings()
                }
            },
        )
        followingListController?.release()
        followingListController =
            DpadGridController(
                recyclerView = binding.recyclerFollowing,
                callbacks =
                    object : DpadGridController.Callbacks {
                        override fun onTopEdge(): Boolean = creatorBar.onTopEdge()

                        override fun onLeftEdge(): Boolean {
                            // Let MainActivity handle entering sidebar when appropriate.
                            return false
                        }

                        override fun onRightEdge() = Unit

                        override fun canLoadMore(): Boolean = userMid > 0 && !followEndReached && !(followIsLoadingMore && followPage == 1)

                        override fun loadMore() {
                            loadMoreFollowings()
                        }
                    },
                config =
                    DpadGridController.Config(
                        isEnabled = { _binding != null && isResumed },
                        consumeRightEdge = false,
                        enableCenterLongPressToLongClick = true,
                    ),
            ).also { it.install() }
        applyUiMode()

        val actionController =
            VideoCardActionController(
                context = requireContext(),
                scope = viewLifecycleOwner.lifecycleScope,
                dismissBehavior = VideoCardDismissBehavior.LocalNotInterested,
                onOpenDetail = { _, pos -> openDetail(pos) },
                onOpenUp = { card -> openUpDetailFromVideoCard(card) },
                onCardRemoved = { stableKey ->
                    videos.remove { it.stableKey() == stableKey }
                    feedBar.render(isLoadingMore, endReached, failed = feedFailed)
                    (_binding?.recyclerDynamic).removeVideoCardAndRestoreFocus(
                        adapter = videoAdapter,
                        stableKey = stableKey,
                        isAlive = { _binding === binding && isResumed && isCurrent() },
                        onEmpty = { feedBar.focusSearch() },
                    )
                },
            )
        videoAdapter =
            VideoCardAdapter(
                onClick = { _, pos ->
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
        binding.recyclerDynamic.setHasFixedSize(true)
        binding.recyclerDynamic.layoutManager = GridLayoutManager(requireContext(), spanCountForWidth())
        binding.recyclerDynamic.adapter = videoAdapter
        (binding.recyclerDynamic.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false
        feedBar = LocalListSearchBar(
            binding.feedSearch, binding.recyclerDynamic, videos,
            isAlive = { _binding === binding && isResumed && isCurrent() },
            onFilter = {
                dynamicGridController?.clearPendingFocusAfterLoadMore()
                pendingFocusFirstFeedCardAfterRefresh = false
                videoAdapter.submitIfChanged(videos.visible)
            },
            loadPage = { if (userMid > 0) loadMoreFeed() else loadAll() },
            videos = true,
            selectedCreator = { selectedFollowing?.name },
        )
        dynamicGridController?.release()
        dynamicGridController =
            DpadGridController(
                recyclerView = binding.recyclerDynamic,
                callbacks =
                    object : DpadGridController.Callbacks {
                        override fun onTopEdge(): Boolean = feedBar.onTopEdge()

                        override fun onLeftEdge(): Boolean {
                            return focusSelectedFollowingIfAvailable()
                        }

                        override fun onRightEdge() = Unit

                        override fun canLoadMore(): Boolean = userMid > 0 && !endReached && !feedNeedsRefresh

                        override fun loadMore() {
                            loadMoreFeed()
                        }
                    },
                config =
                    DpadGridController.Config(
                        isEnabled = { _binding != null && isResumed },
                        enableCenterLongPressToLongClick = true,
                    ),
            ).also { it.install() }
        binding.recyclerDynamic.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0) return
                    if (videos.active || isLoadingMore || endReached || feedFailed) return
                    if (binding.swipeRefresh.isRefreshing) return

                    val lm = recyclerView.layoutManager as? GridLayoutManager ?: return
                    val lastVisible = lm.findLastVisibleItemPosition()
                    val total = videoAdapter.itemCount
                    if (total <= 0) return

                    if (total - lastVisible - 1 <= 8) {
                        loadMoreFeed()
                    }
                }
            },
        )

        binding.swipeRefresh.setOnRefreshListener {
            pendingFocusFirstFeedCardAfterRefresh = false
            loadAll()
        }
        syncLogin(initial = true)
    }

    private var selectedFollowing: FollowingAdapter.FollowingUi? = null
    private var followItems: List<FollowingAdapter.FollowingUi> = emptyList()
    private var selectedMid: Long = FollowingAdapter.MID_ALL

    private fun onFollowingClicked(following: FollowingAdapter.FollowingUi) {
        if (!isCurrent() || userMid <= 0) return
        val changed = selectedMid != following.mid
        if (!changed && isLoadingMore && feedNeedsRefresh) return
        pendingFocusFirstFeedCardAfterRefresh = false
        selectedMid = following.mid
        selectedFollowing = following.takeUnless { it.isAll }
        renderFollowings()
        resetAndLoadFeed(sourceChanged = changed)
    }

    private fun onFollowingHeld(following: FollowingAdapter.FollowingUi) {
        if (!isCurrent() || !isResumed) return
        if (following.isAll) {
            val unreadMids =
                if (currentRecentUpdatePriorityEnabled) {
                    recentUpdatePriorityMids.filter { it > 0L && it !in consumedRecentUpdateMids }
                } else {
                    emptyList()
                }
            if (unreadMids.isNotEmpty()) {
                blbl.cat3399.core.ui.popup.AppPopup.singleChoice(
                    context = requireContext(),
                    title = "关注动态",
                    items = listOf("全部标为已看（${unreadMids.size} 位）", "打开全部关注列表"),
                    checkedIndex = 0,
                ) { which, _ ->
                    if (which == 0) {
                        markAllRecentUpdatesRead(unreadMids)
                    } else {
                        startActivity(Intent(requireContext(), FollowingListActivity::class.java))
                    }
                }
                return
            }
            startActivity(Intent(requireContext(), FollowingListActivity::class.java))
            return
        }
        val target =
            Intent(requireContext(), UpDetailActivity::class.java)
                .putExtra(UpDetailActivity.EXTRA_MID, following.mid)
                .putExtra(UpDetailActivity.EXTRA_NAME, following.name)
                .putExtra(UpDetailActivity.EXTRA_AVATAR, following.avatarUrl)
        startActivity(target)
    }

    private fun markAllRecentUpdatesRead(mids: List<Long>) {
        if (mids.isEmpty()) return
        val token = followRequestToken
        consumedRecentUpdateMids.addAll(mids)
        renderFollowings()
        AppToast.show(requireContext(), "已将 ${mids.size} 位 UP 主标为已看")
        viewLifecycleOwner.lifecycleScope.launch {
            for (mid in mids) {
                if (!isCurrent() || token != followRequestToken) return@launch
                runCatching { BiliApi.consumeDynamicRecentUpdate(hostMid = mid) }
            }
        }
    }

    private fun renderFollowings() {
        followItems = buildFollowingUiList()
        followAdapter.submit(followItems, selected = selectedMid)
    }

    private fun buildFollowingUiList(): List<FollowingAdapter.FollowingUi> {
        val items = ArrayList<FollowingAdapter.FollowingUi>(creators.visible.size + 1)
        if (!creators.active) {
            items += FollowingAdapter.FollowingUi(FollowingAdapter.MID_ALL, "所有", null, isAll = true)
            // A refresh only loads the first page. Keep the current UP reachable until their row returns.
            selectedFollowing?.takeIf { it.mid !in loadedFollowMids }?.let { items += it.copy(showRecentUpdateDot = false) }
        }
        val orderedFollowings = orderedFollowings()
        for (following in orderedFollowings) {
            val mid = following.mid
            val hasRecentUpdate = recentUpdatePriorityMids.contains(mid)
            items +=
                FollowingAdapter.FollowingUi(
                    mid = mid,
                    name = following.name,
                    avatarUrl = following.avatarUrl,
                    showRecentUpdateDot =
                        currentRecentUpdatePriorityEnabled &&
                            hasRecentUpdate &&
                            !consumedRecentUpdateMids.contains(mid),
                )
        }
        return items
    }

    private fun orderedFollowings(): List<Following> {
        val baseFollowings = creators.visible
        if (!currentRecentUpdatePriorityEnabled) return baseFollowings
        if (baseFollowings.isEmpty()) return baseFollowings
        val recentRank = HashMap<Long, Int>(recentUpdatePriorityMids.size * 2)
        recentUpdatePriorityMids.forEachIndexed { idx, mid -> recentRank[mid] = idx }
        val updated = ArrayList<Following>(baseFollowings.size)
        val normal = ArrayList<Following>(baseFollowings.size)
        for (following in baseFollowings) {
            if (following.mid in recentRank) {
                updated += following
            } else {
                normal += following
            }
        }
        updated.sortBy { recentRank[it.mid] ?: Int.MAX_VALUE }
        return updated + normal
    }

    private fun maybeConsumeRecentUpdateForMid(mid: Long) {
        if (!currentRecentUpdatePriorityEnabled) return
        if (mid <= 0L || mid == FollowingAdapter.MID_ALL) return
        if (mid !in recentUpdatePriorityMids || mid in consumedRecentUpdateMids) return
        if (!consumingRecentUpdateMids.add(mid)) return
        val token = followRequestToken
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                BiliApi.consumeDynamicRecentUpdate(hostMid = mid)
                if (!isCurrent() || token != followRequestToken) return@launch
                consumedRecentUpdateMids.add(mid)
                renderFollowings()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                AppLog.w("Dynamic", "consume recent update failed mid=$mid", t)
            } finally {
                if (token == followRequestToken) consumingRecentUpdateMids.remove(mid)
            }
        }
    }

    private fun cancelLoads() {
        followRequestToken++
        requestToken++
        refreshJob?.cancel()
        feedJob?.cancel()
        followJob?.cancel()
        consumingRecentUpdateMids.clear()
        followIsLoadingMore = false
        isLoadingMore = false
        followingListController?.clearPendingFocusAfterLoadMore()
        dynamicGridController?.clearPendingFocusAfterLoadMore()
    }

    private fun syncLogin(initial: Boolean = false, invalid: Boolean = false) {
        val binding = _binding ?: return
        val next = BiliClient.profileKey()
        val requiresLogin = invalid || !loggedIn
        if (!initial && next == profile && requiresLogin == expired) return
        cancelLoads()
        if (requiresLogin || next != profile) {
            creatorBar.release()
            feedBar.release()
            selectedMid = FollowingAdapter.MID_ALL
            selectedFollowing = null
            pendingFocusFirstFeedCardAfterRefresh = false
            userMid = 0
            creators.reset(clearQuery = true)
            videos.reset(clearQuery = true)
            loadedFollowMids.clear()
            loadedStableKeys.clear()
            visitedOffsets.clear()
            feedNeedsRefresh = false
            feedFailed = false
            followingFailed = false
            recentUpdatePriorityMids = emptySet()
            consumedRecentUpdateMids.clear()
            followItems = emptyList()
            followAdapter.submit(emptyList())
            videoAdapter.submit(emptyList())
        } else if (initial) {
            // A fragment can outlive its views. Restore only the active account before revalidation.
            renderFollowings()
            videoAdapter.submit(videos.visible)
        }
        profile = next
        expired = requiresLogin
        binding.loginPanel.root.isVisible = requiresLogin
        binding.swipeRefresh.isVisible = !requiresLogin
        binding.feedSearch.root.isVisible = !requiresLogin
        binding.cardFollowing.isVisible = !requiresLogin
        if (requiresLogin) {
            binding.swipeRefresh.isRefreshing = false
            if (invalid) {
                AppToast.show(requireContext(), "登录态失效，请重新登录")
                binding.loginPanel.btnLogin.requestFocus()
            }
        } else loadAll()
    }

    private fun loadAll() {
        if (!isCurrent()) return
        cancelLoads()
        val token = followRequestToken
        userMid = 0
        creatorBar.render(loading = true, end = false)
        feedBar.render(loading = true, end = false)
        _binding?.swipeRefresh?.isRefreshing = true
        refreshJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val nav = BiliApi.nav()
                if (!isCurrent() || token != followRequestToken) return@launch
                val mid = followingSessionMid(nav, profile)
                if (mid == null) {
                    syncLogin(invalid = true)
                    return@launch
                }
                userMid = mid
                // Loading the subscription rail should never block the video feed.
                resetAndLoadFollowings()
                resetAndLoadFeed()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (!isCurrent() || token != followRequestToken) return@launch
                _binding?.swipeRefresh?.isRefreshing = false
                pendingFocusFirstFeedCardAfterRefresh = false
                unparkFocusAfterDataSetReset(followingListController, dynamicGridController)
                feedFailed = true
                followingFailed = true
                creatorBar.render(loading = false, end = false, failed = true)
                feedBar.render(loading = false, end = false, failed = true)
                AppLog.e("Dynamic", "load failed", t)
                context?.let { AppToast.show(it, getString(R.string.error_load_retry)) }
            }
        }
    }

    private fun resetAndLoadFollowings() {
        currentFollowingListOrder = BiliClient.prefs.followingListOrder
        currentRecentUpdatePriorityEnabled = BiliClient.prefs.dynamicFollowingRecentUpdateDotEnabled
        followPage = 1
        followEndReached = false
        loadMoreFollowings()
    }

    private fun loadMoreFollowings() {
        if (!isCurrent() || followIsLoadingMore || followEndReached || userMid <= 0) return
        val token = followRequestToken
        val targetPage = followPage.coerceAtLeast(1)
        followIsLoadingMore = true
        followingFailed = false
        creatorBar.render(loading = true, end = false)
        followJob = viewLifecycleOwner.lifecycleScope.launch {
            var failed = false
            try {
                val (res, recent) = coroutineScope {
                    val updates: Deferred<Set<Long>>? = if (targetPage == 1 && currentRecentUpdatePriorityEnabled) async {
                        try {
                            BiliApi.dynamicRecentUpdateUpMids()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLog.w("Dynamic", "recent update unavailable", e)
                            emptySet<Long>()
                        }
                    } else null
                    val page = BiliApi.followingsPage(vmid = userMid, pn = targetPage, ps = 50, order = currentFollowingListOrder)
                    page to updates?.await()
                }
                if (!isCurrent() || token != followRequestToken) return@launch
                if (targetPage == 1) {
                    recentUpdatePriorityMids = recent.orEmpty()
                    consumedRecentUpdateMids.clear()
                    loadedFollowMids.clear()
                    creators.reset()
                }
                val fresh = res.items.filter { it.mid > 0 && loadedFollowMids.add(it.mid) }
                val visible = creators.append(fresh)
                followPage = targetPage + 1
                followEndReached = !res.hasMore || res.items.isEmpty()
                if (targetPage == 1 || visible.isNotEmpty()) renderFollowings()
                if (visible.isNotEmpty()) {
                    _binding?.let { b ->
                        b.recyclerFollowing.postIfAlive(isAlive = { _binding === b && isResumed && token == followRequestToken }) {
                            followingListController?.consumePendingFocusAfterLoadMore()
                        }
                    }
                } else followingListController?.restoreFocusAfterLoadFailure()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (!isCurrent() || token != followRequestToken) return@launch
                if (t is BiliApiException && t.apiCode == -101) {
                    syncLogin(invalid = true)
                    return@launch
                }
                failed = true
                followingListController?.restoreFocusAfterLoadFailure()
                AppLog.e("Dynamic", "load followings failed page=$targetPage", t)
                context?.let { AppToast.show(it, getString(R.string.error_following_load_retry)) }
            } finally {
                if (isCurrent() && token == followRequestToken) {
                    followIsLoadingMore = false
                    followingFailed = failed
                    creatorBar.render(loading = false, end = followEndReached, failed = failed)
                }
            }
        }
    }

    private fun resetAndLoadFeed(sourceChanged: Boolean = false) {
        dynamicGridController?.clearPendingFocusAfterLoadMore()
        requestToken++
        feedJob?.cancel()
        if (sourceChanged) {
            videos.reset()
            loadedStableKeys.clear()
            visitedOffsets.clear()
            nextOffset = null
            nextPage = 1
            endReached = false
            videoAdapter.submit(emptyList())
        }
        feedNeedsRefresh = true
        isLoadingMore = false
        _binding?.swipeRefresh?.isRefreshing = true
        loadMoreFeed()
    }

    private fun loadMoreFeed() {
        if (!isCurrent() || isLoadingMore || (endReached && !feedNeedsRefresh) || userMid <= 0) return
        val token = requestToken
        val refresh = feedNeedsRefresh
        isLoadingMore = true
        feedFailed = false
        feedBar.render(loading = true, end = false)
        feedJob = viewLifecycleOwner.lifecycleScope.launch {
            var failed = false
            try {
                // Stage empty pages too. A later failure must leave the old list and its cursor together.
                val visited = HashSet<FeedContinuationCursor>()
                var cursor = if (refresh) FeedContinuationCursor(selectedMid, 1, null)
                    else FeedContinuationCursor(selectedMid, nextPage, nextOffset)
                while (true) {
                    visited.add(cursor)
                    val page = fetchFeedPage(cursor)
                    if (!isCurrent() || token != requestToken) return@launch
                    val fresh = VideoCardVisibilityFilter.filterVisibleFresh(page.cards, if (refresh) emptySet() else loadedStableKeys)
                    val next = page.nextCursor
                    val end = !page.canAdvance || next in visited ||
                        (!refresh && next.offset != null && next.offset in visitedOffsets)
                    // A manual extension of a filtered list fetches exactly one source page.
                    if (!videos.active && fresh.isEmpty() && !end && visited.size < 3) {
                        cursor = next
                        continue
                    }
                    if (refresh) {
                        if (pendingFocusFirstFeedCardAfterRefresh && _binding?.recyclerDynamic?.hasFocus() == true) {
                            parkFocusForDataSetReset(dynamicGridController)
                        }
                        videos.reset()
                        loadedStableKeys.clear()
                        visitedOffsets.clear()
                        feedNeedsRefresh = false
                    }
                    visited.mapNotNullTo(visitedOffsets) { it.offset }
                    nextPage = next.page
                    nextOffset = next.offset
                    endReached = end
                    fresh.forEach { loadedStableKeys.add(it.stableKey()) }
                    val visible = videos.append(fresh)
                    if (refresh) videoAdapter.submitIfChanged(videos.visible) else videoAdapter.append(visible)
                    if (refresh && selectedMid != FollowingAdapter.MID_ALL) {
                        maybeConsumeRecentUpdateForMid(selectedMid)
                    }
                    if (visible.isEmpty()) dynamicGridController?.restoreFocusAfterLoadFailure()
                    break
                }
                _binding?.let { b ->
                    val isUiAlive = { _binding === b && isResumed && token == requestToken }
                    b.recyclerDynamic.postIfAlive(isAlive = isUiAlive) {
                        if (pendingFocusFirstFeedCardAfterRefresh) {
                            pendingFocusFirstFeedCardAfterRefresh = false
                            if (b.root.isInTouchMode || (!b.recyclerDynamic.hasFocus() && activity?.currentFocus != null)) {
                                unparkFocusAfterDataSetReset(followingListController, dynamicGridController)
                            } else if (videoAdapter.itemCount == 0) {
                                unparkFocusAfterDataSetReset(followingListController, dynamicGridController)
                                feedBar.focusSearch()
                            } else {
                                b.recyclerDynamic.requestFocusFirstItemOrSelfAfterRefresh(
                                    itemCount = videoAdapter.itemCount,
                                    smoothScroll = false,
                                    isAlive = isUiAlive,
                                    onDone = { unparkFocusAfterDataSetReset(followingListController, dynamicGridController) },
                                )
                            }
                            return@postIfAlive
                        }
                        dynamicGridController?.consumePendingFocusAfterLoadMore()
                    }
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (!isCurrent() || token != requestToken) return@launch
                if (t is BiliApiException && t.apiCode == -101) {
                    syncLogin(invalid = true)
                    return@launch
                }
                failed = true
                dynamicGridController?.restoreFocusAfterLoadFailure()
                if (pendingFocusFirstFeedCardAfterRefresh) {
                    pendingFocusFirstFeedCardAfterRefresh = false
                    unparkFocusAfterDataSetReset(followingListController, dynamicGridController)
                    if (isResumed && videoAdapter.itemCount == 0 && _binding?.root?.isInTouchMode == false) feedBar.focusSearch()
                }
                AppLog.e("Dynamic", "load feed failed mid=$selectedMid", t)
                context?.let { AppToast.show(it, getString(R.string.error_load_retry)) }
            } finally {
                if (isCurrent() && token == requestToken) {
                    _binding?.swipeRefresh?.isRefreshing = false
                    isLoadingMore = false
                    feedFailed = failed
                    feedBar.render(loading = false, end = endReached, failed = failed)
                }
            }
        }
    }

    private fun spanCountForWidth(): Int {
        val prefs = BiliClient.prefs
        val dm = resources.displayMetrics
        val widthDp = dm.widthPixels / dm.density
        return GridSpanPolicy.dynamicSpanCountForWidthDp(
            widthDp = widthDp,
            dynamicOverrideSpanCount = prefs.dynamicGridSpanCount,
            globalOverrideSpanCount = prefs.gridSpanCount,
        )
    }

    private fun focusSelectedFollowingIfAvailable(): Boolean {
        val binding = _binding ?: return false
        if (followItems.isEmpty()) return creatorBar.focusSearch()
        val selected = followItems.indexOfFirst { it.mid == selectedMid }.coerceAtLeast(0)
        return binding.recyclerFollowing.requestFocusAdapterPositionReliable(
            position = selected,
            smoothScroll = false,
            isAlive = { _binding === binding && isResumed && isCurrent() },
            onFocused = {},
        )
    }

    override fun onDestroyView() {
        cancelLoads()
        creatorBar.release()
        feedBar.release()
        dynamicGridController?.release()
        dynamicGridController = null
        followingListController?.release()
        followingListController = null
        _binding?.recyclerFollowing?.adapter = null
        _binding?.recyclerDynamic?.adapter = null
        _binding = null
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        syncLogin()
        (_binding?.recyclerDynamic?.layoutManager as? GridLayoutManager)?.let { lm ->
            val desired = spanCountForWidth()
            if (lm.spanCount != desired) lm.spanCount = desired
        }
    }

    override fun handleBackPressed(): Boolean {
        val binding = _binding ?: return false
        val focused = activity?.currentFocus ?: return false
        if (!FocusTreeUtils.isDescendantOf(focused, binding.root)) return false
        if (binding.cardFollowing.hasFocus() && creatorBar.clear()) return true
        if (feedBar.clear() || creatorBar.clear()) return true
        return (activity as? SidebarFocusHost)?.requestFocusSidebarSelectedNav() == true
    }

    override fun handleRefreshKey(): Boolean {
        if (!isResumed) return false
        if (!loggedIn || expired) {
            AppToast.show(requireContext(), "请先登录")
            _binding?.loginPanel?.btnLogin?.requestFocus()
            return true
        }

        val b = _binding ?: return false
        if (b.swipeRefresh.isRefreshing) return true
        pendingFocusFirstFeedCardAfterRefresh = b.recyclerDynamic.hasFocus() && !b.root.isInTouchMode
        b.swipeRefresh.isRefreshing = true
        loadAll()
        return true
    }

    private fun applyUiMode() {
        val binding = _binding ?: return
        val uiScale = UiScale.factor(requireContext())
        val scaler = requireContext().uiScaler(uiScale)
        fun scaledPx(id: Int): Int = scaler.scaledDimenPx(id)

        val width =
            scaledPx(
                blbl.cat3399.R.dimen.dynamic_following_panel_width,
            )
        val margin =
            scaledPx(
                blbl.cat3399.R.dimen.dynamic_following_panel_margin,
            )
        val padding =
            scaledPx(
                blbl.cat3399.R.dimen.dynamic_following_list_padding,
            )

        val cardLp = binding.cardFollowing.layoutParams
        var changed = false
        if (cardLp.width != width.coerceAtLeast(1)) {
            cardLp.width = width.coerceAtLeast(1)
            changed = true
        }
        val mlp = cardLp as? ViewGroup.MarginLayoutParams
        if (mlp != null && (mlp.leftMargin != margin || mlp.topMargin != margin || mlp.rightMargin != margin || mlp.bottomMargin != margin)) {
            mlp.setMargins(margin, margin, margin, margin)
            changed = true
        }
        if (changed) binding.cardFollowing.layoutParams = cardLp

        if (binding.recyclerFollowing.paddingLeft != padding || binding.recyclerFollowing.paddingTop != padding || binding.recyclerFollowing.paddingRight != padding || binding.recyclerFollowing.paddingBottom != padding) {
            binding.recyclerFollowing.setPadding(padding, padding, padding, padding)
        }
    }

    companion object {
        fun newInstance() = DynamicFragment()
    }

    private fun openDetail(position: Int) {
        requireContext().openVideoDetailFromPlaybackHandle(playbackHandle(), position)
    }

    private fun playbackHandle() =
        buildPagedVideoCardPlaybackHandle(
            source = "Dynamic",
            cardsProvider = videoAdapter::snapshot,
            nextCursorProvider = {
                FeedContinuationCursor(selectedMid = selectedMid, page = nextPage, offset = nextOffset)
            },
            // The filtered queue is the visible result set. More items must be loaded explicitly.
            hasMoreProvider = { !videos.active && !endReached },
            fetchPage = ::fetchFeedPage,
        )

    private suspend fun fetchFeedPage(cursor: FeedContinuationCursor): VideoCardPlaylistPage<FeedContinuationCursor> {
        if (cursor.selectedMid == FollowingAdapter.MID_ALL) {
            val page = BiliApi.dynamicAllVideo(offset = cursor.offset)
            val offset = page.nextOffset
            return VideoCardPlaylistPage(
                cards = page.items,
                nextCursor = cursor.copy(offset = offset),
                hasMore = offset != null && offset != cursor.offset,
            )
        }
        val pageNum = cursor.page.coerceAtLeast(1)
        val page = BiliApi.spaceArcSearchPage(mid = cursor.selectedMid, pn = pageNum, ps = 30)
        return VideoCardPlaylistPage(
            cards = page.items,
            nextCursor = cursor.copy(page = pageNum + 1),
            hasMore = page.hasMore && page.items.isNotEmpty(),
        )
    }
}
