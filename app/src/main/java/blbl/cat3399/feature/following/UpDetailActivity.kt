package blbl.cat3399.feature.following

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import blbl.cat3399.R
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import blbl.cat3399.core.api.video.VideoCollectionKind
import blbl.cat3399.core.api.video.VideoCollectionSection
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.tv.RemoteKeys
import blbl.cat3399.core.ui.ActivityStackLimiter
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.BaseActivity
import blbl.cat3399.core.ui.DpadGridController
import blbl.cat3399.core.ui.FocusTreeUtils
import blbl.cat3399.core.ui.GridSpanPolicy
import blbl.cat3399.core.ui.Immersive
import blbl.cat3399.core.ui.ThemeColor
import blbl.cat3399.core.ui.cloneInUserScale
import blbl.cat3399.core.ui.enableDpadTabFocus
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.popup.PopupHost
import blbl.cat3399.core.ui.postIfAlive
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.core.util.Format
import blbl.cat3399.databinding.ActivityUpDetailBinding
import blbl.cat3399.feature.login.QrLoginActivity
import blbl.cat3399.feature.player.PlayerPlaylistContinuation
import blbl.cat3399.feature.player.VideoCardPlaylistPage
import blbl.cat3399.feature.player.buildFreshVideoCardPlaylistContinuation
import blbl.cat3399.feature.video.VideoCardActionController
import blbl.cat3399.feature.video.VideoCardAdapter
import blbl.cat3399.feature.video.VideoCardDismissBehavior
import blbl.cat3399.feature.video.VideoCardVisibilityFilter
import blbl.cat3399.feature.video.buildPagedVideoCardPlaybackHandle
import blbl.cat3399.feature.video.buildVideoCardPlaybackHandle
import blbl.cat3399.feature.video.defaultVideoCardPlaylistItem
import blbl.cat3399.feature.video.openVideoDetailFromPlaybackHandle
import blbl.cat3399.feature.video.openVideoFromPlaybackHandle
import blbl.cat3399.feature.video.removeVideoCardAndRestoreFocus
import com.google.android.material.R as MaterialR
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class UpDetailActivity : BaseActivity() {
    private lateinit var binding: ActivityUpDetailBinding

    private lateinit var archiveAdapter: VideoCardAdapter
    private lateinit var sectionAdapter: UpDetailSectionAdapter

    private lateinit var archiveLayoutManager: GridLayoutManager
    private lateinit var sectionsLayoutManager: LinearLayoutManager

    private val mid: Long by lazy { intent.getLongExtra(EXTRA_MID, 0L) }

    private enum class UpTab { ARCHIVE, COLLECTION_SERIES }

    private var currentTab: UpTab = UpTab.ARCHIVE

    private var isFollowed: Boolean = false
    private var followActionInFlight: Boolean = false
    private var loadedInitialInfo: Boolean = false
    private var headerJob: Job? = null
    private lateinit var pageProfile: String
    private var appBarVerticalOffset: Int = 0
    private var pendingFocusHeaderAfterExpand: Boolean = false
    private var tabSwitchRequestToken: Int = 0

    private val loadedArchiveStableKeys = HashSet<String>()
    private var archivePage = UpPageState()
    private var archiveJob: Job? = null
    private val archives = LoadedListSearch.videos()
    private lateinit var archiveSearch: LocalListSearchBar
    private val clearSearchOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            archiveSearch.clear()
        }
    }

    private val seasonsSeriesSections = ArrayList<UpDetailSection>()
    private val loadedSectionStableIds = HashSet<String>()
    private var sectionsPage = UpPageState()
    private var sectionsJob: Job? = null

    private data class SectionPagingState(
        var nextPage: Int = 1,
        var isLoading: Boolean = false,
        var failed: Boolean = false,
        var endReached: Boolean = false,
        var totalCount: Int? = null,
        val loadedBvids: HashSet<String> = HashSet(),
    )

    private val sectionPagingStates = HashMap<String, SectionPagingState>()
    private val sectionPendingAdvanceIndex = HashMap<String, Int>()

    private var pendingFocusFirstArchiveItemAfterLoad: Boolean = false
    private var pendingFocusFirstSectionItemAfterLoad: Boolean = false
    private var forceFocusFirstContentAfterRefresh: Boolean = false
    private var archiveGridController: DpadGridController? = null
    private var focusListener: android.view.ViewTreeObserver.OnGlobalFocusChangeListener? = null
    private var didRequestInitialTab0Focus: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ActivityStackLimiter.register(group = ACTIVITY_STACK_GROUP, activity = this, maxDepth = ACTIVITY_STACK_MAX_DEPTH)
        binding = ActivityUpDetailBinding.inflate(layoutInflater.cloneInUserScale(this))
        setContentView(binding.root)
        Immersive.apply(this, BiliClient.prefs.fullscreenEnabled)
        binding.swipeRefresh.isNestedScrollingEnabled = true

        if (mid <= 0L) {
            AppToast.show(this, "无效的 UP 主 mid")
            finish()
            return
        }

        pageProfile = BiliClient.profileKey()
        archiveLayoutManager = GridLayoutManager(this, spanCountForWidth())
        sectionsLayoutManager = LinearLayoutManager(this, LinearLayoutManager.VERTICAL, false)

        setupHeaderButtons()
        prefillHeaderFromIntent()
        updateFollowUi()
        setupAppBar()
        setupAdapters()
        setupPageControls()
        setupTabs()

        binding.recycler.setHasFixedSize(true)
        (binding.recycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        applyRecyclerForCurrentTab()
        installFocusListener()

        binding.swipeRefresh.setOnRefreshListener { refreshCurrentTab() }
        refreshCurrentTab(initial = true)
    }

    override fun onDestroy() {
        if (::archiveSearch.isInitialized) archiveSearch.release()
        uninstallFocusListener()
        archiveGridController?.release()
        archiveGridController = null
        ActivityStackLimiter.unregister(group = ACTIVITY_STACK_GROUP, activity = this)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        Immersive.apply(this, BiliClient.prefs.fullscreenEnabled)

        if (!::archiveAdapter.isInitialized) return
        val profile = BiliClient.profileKey()
        if (pageProfile != profile) resetForProfile(profile)
        archiveAdapter.invalidateSizing()
        sectionAdapter.invalidateSizing()

        if (currentTab == UpTab.ARCHIVE) archiveLayoutManager.spanCount = spanCountForWidth()
        ensureTabLoadedIfNeeded()
    }

    private fun resetForProfile(profile: String) {
        pageProfile = profile
        headerJob?.cancel()
        archiveJob?.cancel()
        sectionsJob?.cancel()
        tabSwitchRequestToken++
        clearPendingPageFocus()
        archiveGridController?.clearPendingFocusAfterLoadMore()
        archiveSearch.release()
        // Replacing both cursors also invalidates callbacks that outlive cancellation.
        archivePage = UpPageState()
        sectionsPage = UpPageState()
        archives.reset(clearQuery = true)
        loadedArchiveStableKeys.clear()
        loadedSectionStableIds.clear()
        seasonsSeriesSections.clear()
        sectionPagingStates.clear()
        sectionPendingAdvanceIndex.clear()
        archiveAdapter.submit(emptyList())
        sectionAdapter.replaceAll(emptyList())
        isFollowed = false
        followActionInFlight = false
        loadedInitialInfo = false
        binding.tvLikesCount.setText(R.string.stat_placeholder)
        binding.tvPlayCount.setText(R.string.stat_placeholder)
        updateFollowUi()
        if (!isArchiveVisible() && !isSectionsVisible()) applyRecyclerForCurrentTab()
        refreshCurrentTab(initial = true)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!::archiveAdapter.isInitialized) return
        if (hasFocus) Immersive.apply(this, BiliClient.prefs.fullscreenEnabled)
        // Avoid showing focus highlight when user entered via touch; rely on first DPAD nav key to
        // establish focus in that case (see dispatchKeyEvent()).
        if (hasFocus && !binding.root.isInTouchMode) {
            scheduleInitialTab0Focus()
            ensureInitialFocus()
        }
        if (hasFocus) maybeConsumePendingFocusFirstContentAfterLoad()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!::archiveAdapter.isInitialized || PopupHost.from(this).hasModalView()) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && RemoteKeys.isRefreshKey(event.keyCode)) {
            if (activePage().refreshing) return true
            refreshCurrentTab()
            return true
        }

        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && event.keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (binding.archiveSearch.root.hasFocus() || binding.sectionStatus.hasFocus()) return focusSelectedTab()
            val focused = currentFocus
            if (focused != null && FocusTreeUtils.isDescendantOf(focused, binding.recycler)) {
                val next = focused.focusSearch(android.view.View.FOCUS_UP)
                if (next == null || !FocusTreeUtils.isDescendantOf(next, binding.recycler)) {
                    // Only consume when we really moved focus; otherwise let the framework attempt
                    // default focus-search (better than trapping DPAD_UP inside the grid).
                    return focusTabsFromContentEdge()
                }
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN && currentFocus == null && isNavKey(event.keyCode)) {
            ensureInitialFocus()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun setupHeaderButtons() {
        binding.btnBack.setOnClickListener { finish() }
        binding.btnBack.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            if (keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return@setOnKeyListener false
            focusSelectedTab()
            true
        }

        binding.btnFollow.setOnClickListener { onFollowClicked() }
        binding.btnFollow.isFocusableInTouchMode = true
        binding.btnFollow.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            if (keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return@setOnKeyListener false
            focusSelectedTab()
            true
        }
    }

    private fun setupAppBar() {
        binding.appBar.addOnOffsetChangedListener(
            AppBarLayout.OnOffsetChangedListener { _, verticalOffset ->
                appBarVerticalOffset = verticalOffset
                if (pendingFocusHeaderAfterExpand && verticalOffset == 0) {
                    pendingFocusHeaderAfterExpand = false
                    val focused = currentFocus
                    if (focused == null || FocusTreeUtils.isDescendantOf(focused, binding.tabLayout)) {
                        focusHeaderPreferred()
                    }
                }
            },
        )
    }

    private fun installFocusListener() {
        if (focusListener != null) return
        focusListener =
            android.view.ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
                if (newFocus == null) return@OnGlobalFocusChangeListener
                if (FocusTreeUtils.isDescendantOf(newFocus, binding.recycler)) {
                    collapseHeaderForContent()
                }
            }.also { binding.root.viewTreeObserver.addOnGlobalFocusChangeListener(it) }
    }

    private fun uninstallFocusListener() {
        focusListener?.let { binding.root.viewTreeObserver.removeOnGlobalFocusChangeListener(it) }
        focusListener = null
    }

    private fun focusHeaderPreferred() {
        if (binding.btnFollow.isVisible) {
            binding.btnFollow.requestFocus()
        } else {
            binding.btnBack.requestFocus()
        }
    }

    private fun requestExpandHeaderAndFocus() {
        if (appBarVerticalOffset == 0) {
            focusHeaderPreferred()
            return
        }
        pendingFocusHeaderAfterExpand = true
        binding.appBar.setExpanded(true, true)
    }

    private fun collapseHeaderForContent() {
        val total = binding.appBar.totalScrollRange
        if (total <= 0) return
        val fullyCollapsedOffset = -total
        if (appBarVerticalOffset > fullyCollapsedOffset) binding.appBar.setExpanded(false, true)
    }

    private fun prefillHeaderFromIntent() {
        binding.tvName.text = intent.getStringExtra(EXTRA_NAME).orEmpty()
        binding.tvSign.text = intent.getStringExtra(EXTRA_SIGN).orEmpty()
        binding.tvSign.isVisible = binding.tvSign.text.isNotBlank()
        binding.tvFansCount.text = "-"
        binding.tvLikesCount.text = "-"
        binding.tvPlayCount.text = "-"
        val avatar = intent.getStringExtra(EXTRA_AVATAR)
        blbl.cat3399.core.image.ImageLoader.loadInto(binding.ivAvatar, blbl.cat3399.core.image.ImageUrl.avatar(avatar))
    }

    private fun setupAdapters() {
        val archiveActionController =
            VideoCardActionController(
                context = this,
                scope = lifecycleScope,
                dismissBehavior = VideoCardDismissBehavior.LocalNotInterested,
                onOpenDetail = { _, pos ->
                    openVideoDetailFromPlaybackHandle(
                        playbackHandle = archivePlaybackHandle(),
                        position = pos,
                    )
                },
                onOpenUp = { card -> openUpDetailForCard(card) },
                onCardRemoved = { stableKey ->
                    archives.remove { it.stableKey() == stableKey }
                    renderPageControls()
                    binding.recycler.removeVideoCardAndRestoreFocus(
                        adapter = archiveAdapter,
                        stableKey = stableKey,
                        isAlive = { isArchiveVisible() },
                        onEmpty = { archiveSearch.focusSearch() },
                    )
                },
            )
        archiveAdapter =
            VideoCardAdapter(
                onClick = { _, pos ->
                    openVideoFromPlaybackHandle(
                        playbackHandle = archivePlaybackHandle(),
                        position = pos,
                        openDetailBeforePlay = BiliClient.prefs.playerOpenDetailBeforePlay,
                    )
                },
                actionDelegate = archiveActionController,
            )

        sectionAdapter =
            UpDetailSectionAdapter(
                onVideoClick = { section, _, index ->
                    openVideoFromPlaybackHandle(
                        playbackHandle = buildSectionPlaybackHandle(section),
                        position = index,
                        openDetailBeforePlay = BiliClient.prefs.playerOpenDetailBeforePlay,
                    )
                },
                onRequestLoadMore = { section, requestedNextIndex ->
                    onSectionLoadMoreRequested(section, requestedNextIndex)
                },
                onRequestMoveToTabs = { focusTabsFromContentEdge() },
                actionLabel = { section ->
                    val state = sectionPagingStates[section.stableId]
                    when {
                        state?.isLoading == true -> R.string.local_search_busy
                        state?.failed == true -> R.string.up_retry_section
                        state?.endReached == true -> null
                        else -> R.string.up_more_section
                    }
                },
            )
    }

    private fun isArchiveVisible() =
        !isFinishing && !isDestroyed && currentTab == UpTab.ARCHIVE && binding.recycler.adapter === archiveAdapter

    private fun isSectionsVisible() =
        !isFinishing && !isDestroyed && currentTab == UpTab.COLLECTION_SERIES && binding.recycler.adapter === sectionAdapter

    private fun activePage() = if (currentTab == UpTab.ARCHIVE) archivePage else sectionsPage

    private fun setupPageControls() {
        archiveSearch = LocalListSearchBar(
            binding.archiveSearch, binding.recycler, archives,
            isAlive = ::isArchiveVisible,
            onFilter = {
                clearPendingPageFocus()
                archiveGridController?.clearPendingFocusAfterLoadMore()
                archiveAdapter.submit(archives.visible)
                clearSearchOnBack.isEnabled = archives.active
            },
            loadPage = { loadMoreArchive() },
            videos = true,
            titleRes = R.string.up_find_archive,
            showMore = true,
        )
        onBackPressedDispatcher.addCallback(this, clearSearchOnBack)
        binding.sectionStatus.setOnClickListener {
            if (isSectionsVisible() && !sectionsPage.loading) loadMoreSeasonsSeries()
        }
        binding.sectionStatus.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN || keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return@setOnKeyListener false
            if (event.repeatCount == 0) requestFocusFirstContentFromTab()
            true
        }
    }

    private fun renderPageControls() {
        val archive = currentTab == UpTab.ARCHIVE
        binding.archiveSearch.root.isVisible = archive
        clearSearchOnBack.isEnabled = archive && archives.active
        binding.swipeRefresh.isRefreshing = activePage().refreshing
        val status = binding.sectionStatus
        val wasFocused = status.hasFocus()
        status.isVisible = !archive && (!sectionsPage.end || sectionsPage.failed || sectionsPage.loading || seasonsSeriesSections.isEmpty())
        if (archive) {
            archiveSearch.render(archivePage.loading, archivePage.end, archivePage.failed)
        } else {
            status.setText(when {
                sectionsPage.loading -> R.string.local_search_busy
                sectionsPage.failed -> R.string.up_retry_collections
                sectionsPage.end -> R.string.up_empty_collections
                else -> R.string.up_more_collections
            })
            status.isFocusable = sectionsPage.failed || !sectionsPage.end || sectionsPage.loading
            status.isClickable = status.isFocusable && !sectionsPage.loading
            if (wasFocused && !status.isFocusable && !binding.root.isInTouchMode) {
                if (seasonsSeriesSections.isEmpty()) focusSelectedTab() else focusFirstSectionVideo()
            }
        }
    }

    private fun clearPendingPageFocus() {
        pendingFocusFirstArchiveItemAfterLoad = false
        pendingFocusFirstSectionItemAfterLoad = false
        forceFocusFirstContentAfterRefresh = false
    }

    private fun setupTabs() {
        binding.tabLayout.removeAllTabs()
        binding.tabLayout.addTab(binding.tabLayout.newTab().setText(R.string.up_tab_archive))
        binding.tabLayout.addTab(binding.tabLayout.newTab().setText(R.string.up_tab_collection_series))

        binding.tabLayout.addOnTabSelectedListener(
            object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    val next =
                        when (tab.position) {
                            1 -> UpTab.COLLECTION_SERIES
                            else -> UpTab.ARCHIVE
                        }
                    switchTab(next)
                }

                override fun onTabUnselected(tab: TabLayout.Tab) = Unit

                override fun onTabReselected(tab: TabLayout.Tab) = Unit
            },
        )

        val tabLayout = binding.tabLayout
        tabLayout.postIfAlive(isAlive = { !isFinishing && !isDestroyed }) {
            tabLayout.enableDpadTabFocus(selectOnFocusProvider = { BiliClient.prefs.tabSwitchFollowsFocus })
            val tabStrip = tabLayout.getChildAt(0) as? ViewGroup ?: return@postIfAlive
            for (i in 0 until tabStrip.childCount) {
                val tabView = tabStrip.getChildAt(i)
                tabView.isFocusableInTouchMode = true
                tabView.setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            requestExpandHeaderAndFocus()
                            true
                        }

                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            collapseHeaderForContent()
                            when {
                                isArchiveVisible() -> archiveSearch.focusSearch()
                                binding.sectionStatus.isVisible && binding.sectionStatus.isFocusable -> binding.sectionStatus.requestFocus()
                                else -> requestFocusFirstContentFromTab()
                            }
                            true
                        }

                        else -> false
                    }
                }
            }
        }
    }

    private fun scheduleInitialTab0Focus() {
        // Mirror VideoDetailActivity: post a single initial focus request after the first layout,
        // so focus lands on the primary entry control (Tab0) instead of the header button.
        val tabLayout = binding.tabLayout
        tabLayout.postIfAlive(isAlive = { !isFinishing && !isDestroyed }) {
            // Don't create focus highlight when entering via touch.
            if (binding.root.isInTouchMode) return@postIfAlive
            if (didRequestInitialTab0Focus) return@postIfAlive
            didRequestInitialTab0Focus = true

            tabLayout.getTabAt(0)?.select()
            requestFocusSelectedTabView()
        }
    }

    private fun switchTab(next: UpTab) {
        if (currentTab == next) return
        clearPendingPageFocus()
        sectionPendingAdvanceIndex.clear()
        archiveGridController?.clearPendingFocusAfterLoadMore()
        currentTab = next
        // Tab switching can be triggered by focus changes while RecyclerView is recycling children
        // (e.g. during generic motion scroll). Switching adapter/layout manager synchronously at that
        // moment can crash with "Cannot call removeView(At) within removeView(At)".
        val token = ++tabSwitchRequestToken
        binding.recycler.postIfAlive(isAlive = { !isFinishing && !isDestroyed }) {
            if (token != tabSwitchRequestToken) return@postIfAlive
            applyRecyclerForCurrentTab()
            ensureTabLoadedIfNeeded()
        }
    }

    private fun applyRecyclerForCurrentTab() {
        binding.recycler.stopScroll()
        releaseArchiveGridController()
        binding.recycler.clearOnScrollListeners()
        when (currentTab) {
            UpTab.ARCHIVE -> {
                binding.recycler.adapter = archiveAdapter
                binding.recycler.layoutManager = archiveLayoutManager
                archiveLayoutManager.spanCount = spanCountForWidth()

                binding.recycler.addOnScrollListener(
                    object : RecyclerView.OnScrollListener() {
                        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                            if (dy > 0) collapseHeaderForContent()
                            if (dy <= 0) return
                            if (archives.active || archivePage.loading || archivePage.end || archivePage.failed) return
                            val lm = recyclerView.layoutManager as? GridLayoutManager ?: return
                            val lastVisible = lm.findLastVisibleItemPosition()
                            val total = archiveAdapter.itemCount
                            if (total <= 0) return
                            if (total - lastVisible - 1 <= 8) loadMoreArchive()
                        }
                    },
                )

                installArchiveGridController()
            }

            UpTab.COLLECTION_SERIES -> {
                binding.recycler.adapter = sectionAdapter
                binding.recycler.layoutManager = sectionsLayoutManager
                sectionAdapter.replaceAll(seasonsSeriesSections)
                installSeasonsSeriesScrollListener()
            }
        }
        renderPageControls()
    }

    private fun installSeasonsSeriesScrollListener() {
        binding.recycler.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy > 0) collapseHeaderForContent()
                    if (dy <= 0) return
                    if (sectionsPage.loading || sectionsPage.end || sectionsPage.failed) return
                    val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
                    val lastVisible = lm.findLastVisibleItemPosition()
                    val total = recyclerView.adapter?.itemCount ?: 0
                    if (total <= 0) return
                    if (total - lastVisible - 1 <= 2) loadMoreSeasonsSeries()
                }
            },
        )
    }

    private fun ensureTabLoadedIfNeeded() {
        if (!activePage().initial) return
        if (currentTab == UpTab.ARCHIVE) loadMoreArchive() else loadMoreSeasonsSeries()
    }

    private fun refreshCurrentTab(initial: Boolean = false) {
        if (activePage().refreshing) return
        forceFocusFirstContentAfterRefresh = !initial && !binding.root.isInTouchMode && binding.recycler.hasFocus()
        loadHeader()
        when (currentTab) {
            UpTab.ARCHIVE -> loadMoreArchive(isRefresh = true)
            UpTab.COLLECTION_SERIES -> loadMoreSeasonsSeries(isRefresh = true)
        }
    }

    private fun ensureInitialFocus() {
        if (currentFocus != null) return
        if (focusSelectedTab()) return
        if (isArchiveVisible() && archiveSearch.focusSearch()) return
        if (appBarVerticalOffset == 0 && binding.btnFollow.isVisible) {
            binding.btnFollow.requestFocus()
            return
        }
        binding.btnBack.requestFocus()
    }

    private fun requestFocusSelectedTabView(): Boolean {
        val tabLayout = binding.tabLayout
        val tabStrip = tabLayout.getChildAt(0) as? ViewGroup ?: return false
        if (tabStrip.childCount <= 0) return false
        val selected = tabLayout.selectedTabPosition.takeIf { it >= 0 } ?: 0

        fun tryFocusTabView(view: android.view.View?): Boolean {
            if (view == null) return false
            view.isFocusable = true
            view.isFocusableInTouchMode = true
            return view.requestFocus()
        }

        if (tryFocusTabView(tabStrip.getChildAt(selected))) return true
        for (i in 0 until tabStrip.childCount) {
            if (tryFocusTabView(tabStrip.getChildAt(i))) return true
        }
        return false
    }

    private fun focusSelectedTab(): Boolean {
        if (requestFocusSelectedTabView()) return true
        return binding.btnBack.requestFocus()
    }

    private fun focusTabsFromContentEdge(): Boolean {
        if (isArchiveVisible()) return archiveSearch.onTopEdge()
        if (binding.sectionStatus.isVisible && binding.sectionStatus.isFocusable) return binding.sectionStatus.requestFocus()
        return requestFocusSelectedTabView()
    }

    private fun requestFocusFirstContentFromTab(): Boolean {
        when (currentTab) {
            UpTab.ARCHIVE -> {
                if (archiveAdapter.itemCount > 0) {
                    focusGridAt(0)
                    return true
                }
                if (archivePage.loading || archivePage.initial) {
                    pendingFocusFirstArchiveItemAfterLoad = true
                    ensureTabLoadedIfNeeded()
                } else archiveSearch.focusSearch()
                return true
            }

            UpTab.COLLECTION_SERIES -> {
                if (seasonsSeriesSections.isNotEmpty()) {
                    focusFirstSectionVideo()
                    return true
                }
                if (sectionsPage.loading || sectionsPage.initial) {
                    pendingFocusFirstSectionItemAfterLoad = true
                    ensureTabLoadedIfNeeded()
                } else if (binding.sectionStatus.isFocusable) binding.sectionStatus.requestFocus()
                return true
            }
        }
    }

    private fun loadHeader() {
        headerJob?.cancel()
        val profile = pageProfile
        if (profile != BiliClient.profileKey()) return
        headerJob = lifecycleScope.launch {
            val info =
                try {
                    BiliApi.spaceAccInfo(mid)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    AppLog.w("UpDetail", "loadHeader failed mid=$mid", t)
                    null
                }
            if (profile != BiliClient.profileKey()) return@launch

            if (info != null) {
                loadedInitialInfo = true
                binding.tvName.text = info.name
                binding.tvSign.text = info.sign.orEmpty()
                binding.tvSign.isVisible = !info.sign.isNullOrBlank()
                blbl.cat3399.core.image.ImageLoader.loadInto(binding.ivAvatar, blbl.cat3399.core.image.ImageUrl.avatar(info.faceUrl))
                if (!followActionInFlight) isFollowed = info.isFollowed
                updateFollowUi()
            } else if (!loadedInitialInfo) {
                binding.tvName.text = binding.tvName.text.takeIf { it.isNotBlank() } ?: "加载失败"
            }

            val relation =
                try {
                    BiliApi.relationStat(mid)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    null
                }
            if (relation != null) {
                if (profile != BiliClient.profileKey()) return@launch
                binding.tvFansCount.text = Format.count(relation.follower)
            }

            if (BiliClient.cookies.hasSessData()) {
                val upstat =
                    try {
                        BiliApi.spaceUpStat(mid)
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        null
                    }
                if (upstat != null) {
                    if (profile != BiliClient.profileKey()) return@launch
                    binding.tvLikesCount.text = Format.count(upstat.likes)
                    binding.tvPlayCount.text = Format.count(upstat.archiveView)
                }
            }
        }
    }

    private fun loadMoreArchive(isRefresh: Boolean = false) {
        val request = archivePage.begin(isRefresh) ?: return
        if (request.refresh) {
            archiveJob?.cancel()
            archiveGridController?.clearPendingFocusAfterLoadMore()
        }
        renderPageControls()
        archiveJob = lifecycleScope.launch {
            try {
                val page = BiliApi.spaceArcSearchPage(mid = mid, pn = request.page, ps = 30)
                val fresh = VideoCardVisibilityFilter.filterVisibleFresh(
                    page.items, if (request.refresh) emptySet() else loadedArchiveStableKeys,
                )
                if (!archivePage.complete(request, page.items.isEmpty() || !page.hasMore)) return@launch
                if (request.refresh) {
                    if (isArchiveVisible() && forceFocusFirstContentAfterRefresh && binding.recycler.hasFocus()) {
                        archiveGridController?.parkFocusForDataSetReset()
                    }
                    archives.reset()
                    loadedArchiveStableKeys.clear()
                }
                fresh.forEach { loadedArchiveStableKeys.add(it.stableKey()) }
                val visible = archives.append(fresh)
                if (request.refresh) archiveAdapter.submit(archives.visible) else archiveAdapter.append(visible)
                if (!isArchiveVisible()) return@launch
                renderPageControls()
                val token = tabSwitchRequestToken
                binding.recycler.postIfAlive(isAlive = { isArchiveVisible() && token == tabSwitchRequestToken && !archivePage.refreshing }) {
                    maybeConsumePendingFocusFirstContentAfterLoad()
                    if (visible.isEmpty()) archiveGridController?.restoreFocusAfterLoadFailure()
                    else archiveGridController?.consumePendingFocusAfterLoadMore()
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (!archivePage.fail(request)) return@launch
                AppLog.e("UpDetail", "loadArchive failed mid=$mid page=${request.page}", t)
                if (!isArchiveVisible()) return@launch
                clearPendingPageFocus()
                archiveGridController?.restoreFocusAfterLoadFailure()
                renderPageControls()
                AppToast.show(this@UpDetailActivity, getString(R.string.error_load_retry))
            }
        }
    }

    private fun ensureSectionPagingState(section: UpDetailSection): SectionPagingState {
        val key = section.stableId
        val state = sectionPagingStates.getOrPut(key) { SectionPagingState(totalCount = section.totalCount) }
        if (state.totalCount == null && section.totalCount != null && section.totalCount > 0) {
            state.totalCount = section.totalCount
        }
        for (v in section.videos) {
            val bvid = v.bvid.trim()
            if (bvid.isBlank()) continue
            state.loadedBvids.add(bvid)
        }
        val total = state.totalCount
        if (!state.endReached && total != null && total > 0 && state.loadedBvids.size >= total) {
            state.endReached = true
        }
        return state
    }

    private fun onSectionLoadMoreRequested(section: UpDetailSection, requestedNextIndex: Int) {
        val stableId = section.stableId
        if (!isSectionsVisible() || sectionsPage.refreshing) return
        val latest = seasonsSeriesSections.firstOrNull { it.stableId == stableId } ?: return
        val state = sectionPagingStates[stableId] ?: ensureSectionPagingState(latest)
        if (state.isLoading || state.endReached) return
        if (requestedNextIndex >= 0) sectionPendingAdvanceIndex[stableId] = requestedNextIndex
        loadMoreSectionVideos(section = latest, state = state)
    }

    private data class SectionArchivesParsedPage(
        val totalCount: Int?,
        val videos: List<VideoCard>,
    )

    private fun List<VideoCard>.withOwnerFallback(ownerFallback: String): List<VideoCard> {
        if (ownerFallback.isBlank()) return this
        return map { card ->
            if (card.ownerName.isBlank()) card.copy(ownerName = ownerFallback) else card
        }
    }

    private fun VideoCollectionSection.toUpDetailSection(ownerFallback: String): UpDetailSection =
        UpDetailSection(
            kind =
                when (kind) {
                    VideoCollectionKind.SEASON -> UpDetailSectionKind.SEASON
                    VideoCollectionKind.SERIES -> UpDetailSectionKind.SERIES
                },
            id = id,
            title = title,
            totalCount = totalCount,
            videos = items.withOwnerFallback(ownerFallback),
        )

    private fun sectionArchivesPage(
        total: Int,
        videos: List<VideoCard>,
        ownerFallback: String,
    ): SectionArchivesParsedPage {
        return SectionArchivesParsedPage(
            totalCount = total.takeIf { it > 0 },
            videos = videos.withOwnerFallback(ownerFallback),
        )
    }

    private fun appendVideosToSectionInMemory(sectionStableId: String, videos: List<VideoCard>): UpDetailSection? {
        if (videos.isEmpty()) return null
        val idx = seasonsSeriesSections.indexOfFirst { it.stableId == sectionStableId }
        if (idx < 0) return null
        val old = seasonsSeriesSections[idx]
        val updated = old.copy(videos = old.videos + videos)
        seasonsSeriesSections[idx] = updated
        return updated
    }

    private fun loadMoreSectionVideos(section: UpDetailSection, state: SectionPagingState) {
        if (state.isLoading || state.endReached) return
        val stableId = section.stableId
        val targetPage = state.nextPage.coerceAtLeast(1)
        state.isLoading = true
        state.failed = false
        sectionAdapter.refreshAction(stableId)
        val ownerFallback = binding.tvName.text?.toString().orEmpty().trim()
        lifecycleScope.launch {
            try {
                val parsed =
                    when (section.kind) {
                        UpDetailSectionKind.SEASON -> {
                            val page =
                                BiliApi.ugcSeasonArchives(
                                    mid = mid,
                                    seasonId = section.id,
                                    pageNum = targetPage,
                                    pageSize = 30,
                                    sortReverse = false,
                                )
                            SectionArchivesParsedPage(
                                totalCount = page.totalCount,
                                videos = page.items.withOwnerFallback(ownerFallback),
                            )
                        }

                        UpDetailSectionKind.SERIES -> {
                            val page =
                                BiliApi.seriesArchives(
                                    mid = mid,
                                    seriesId = section.id,
                                    pageNum = targetPage,
                                    pageSize = 20,
                                    sort = "desc",
                                    onlyNormal = true,
                                )
                            sectionArchivesPage(
                                total = page.total,
                                videos = page.items,
                                ownerFallback = ownerFallback,
                            )
                        }
                    }
                if (sectionPagingStates[stableId] !== state) return@launch

                val newVideos =
                    buildList {
                        for (v in parsed.videos) {
                            val bvid = v.bvid.trim()
                            if (bvid.isBlank()) continue
                            if (state.loadedBvids.add(bvid)) add(v)
                        }
                    }

                if (parsed.totalCount != null && parsed.totalCount > 0) {
                    state.totalCount = parsed.totalCount
                }

                state.nextPage = targetPage + 1
                if (parsed.videos.isEmpty()) state.endReached = true
                val total = state.totalCount
                if (!state.endReached && total != null && total > 0 && state.loadedBvids.size >= total) {
                    state.endReached = true
                }

                val pendingIndex = sectionPendingAdvanceIndex.remove(stableId)
                if (newVideos.isNotEmpty()) {
                    val updated = appendVideosToSectionInMemory(stableId, newVideos) ?: return@launch
                    sectionAdapter.appendVideos(updated, newVideos)
                    if (pendingIndex != null && isSectionsVisible()) {
                        val token = tabSwitchRequestToken
                        binding.recycler.postIfAlive(isAlive = {
                            token == tabSwitchRequestToken && isSectionsVisible() &&
                                !sectionsPage.refreshing && sectionPagingStates[stableId] === state &&
                                hasWindowFocus() && !binding.recycler.isInTouchMode
                        }) { sectionAdapter.advanceIfStillFocused(stableId, pendingIndex) }
                    }
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (sectionPagingStates[stableId] !== state) return@launch
                state.failed = true
                AppLog.w("UpDetail", "loadSectionVideos failed mid=$mid section=$stableId page=$targetPage", t)
                if (isSectionsVisible()) AppToast.show(this@UpDetailActivity, getString(R.string.error_load_retry))
                sectionPendingAdvanceIndex.remove(stableId)
            } finally {
                state.isLoading = false
                if (!isDestroyed && sectionPagingStates[stableId] === state) sectionAdapter.refreshAction(stableId)
            }
        }
    }

    private fun loadMoreSeasonsSeries(isRefresh: Boolean = false) {
        val request = sectionsPage.begin(isRefresh) ?: return
        if (request.refresh) {
            sectionsJob?.cancel()
            sectionPendingAdvanceIndex.clear()
        }
        renderPageControls()
        sectionsJob = lifecycleScope.launch {
            try {
                val parsed = BiliApi.collectionSections(mid = mid, pageNum = request.page, pageSize = 10)
                val owner = binding.tvName.text?.toString().orEmpty().trim()
                val inserted = parsed.sections.map { it.toUpDetailSection(owner) }
                    .filter { request.refresh || it.stableId !in loadedSectionStableIds }
                    .distinctBy { it.stableId }
                val end = parsed.sections.isEmpty() || (parsed.totalPages > 0 && request.page >= parsed.totalPages)
                if (!sectionsPage.complete(request, end)) return@launch
                if (request.refresh) {
                    if (isSectionsVisible() && forceFocusFirstContentAfterRefresh && binding.recycler.hasFocus()) {
                        parkFocusInRecyclerForDataSetReset()
                    }
                    loadedSectionStableIds.clear()
                    seasonsSeriesSections.clear()
                    sectionPagingStates.clear()
                    sectionPendingAdvanceIndex.clear()
                }
                for (section in inserted) {
                    loadedSectionStableIds.add(section.stableId)
                    seasonsSeriesSections.add(section)
                    ensureSectionPagingState(section)
                }
                if (!isSectionsVisible()) return@launch
                if (request.refresh) sectionAdapter.replaceAll(seasonsSeriesSections) else sectionAdapter.appendSections(inserted)
                renderPageControls()
                val token = tabSwitchRequestToken
                binding.recycler.postIfAlive(isAlive = { isSectionsVisible() && token == tabSwitchRequestToken && !sectionsPage.refreshing }) {
                    maybeConsumePendingFocusFirstContentAfterLoad()
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (!sectionsPage.fail(request)) return@launch
                AppLog.e("UpDetail", "loadSeasonsSeries failed mid=$mid page=" + request.page, t)
                if (!isSectionsVisible()) return@launch
                clearPendingPageFocus()
                renderPageControls()
                AppToast.show(this@UpDetailActivity, getString(R.string.error_load_retry))
            }
        }
    }

    private fun onFollowClicked() {
        if (!BiliClient.cookies.hasSessData()) {
            startActivity(Intent(this, QrLoginActivity::class.java))
            AppToast.show(this, "登录后才能关注")
            return
        }
        if (followActionInFlight) return
        val selfMid = BiliClient.cookies.getCookieValue("DedeUserID")?.trim()?.toLongOrNull()
        if (selfMid != null && selfMid == mid) return

        val profile = BiliClient.profileKey()
        if (isFollowed) {
            val name = binding.tvName.text.toString().ifBlank { "UID $mid" }
            AppPopup.confirm(
                context = this,
                title = getString(R.string.up_unfollow),
                message = getString(R.string.up_unfollow_confirm, name),
                positiveText = getString(R.string.up_unfollow),
                preferCancel = true,
                onPositive = { changeFollow(profile, wantFollow = false) },
            )
        } else changeFollow(profile, wantFollow = true)
    }

    private fun changeFollow(profile: String, wantFollow: Boolean) {
        if (isFinishing || isDestroyed || followActionInFlight || isFollowed == wantFollow) return
        if (profile != BiliClient.profileKey() || !BiliClient.cookies.hasSessData()) return
        followActionInFlight = true
        updateFollowUi()
        lifecycleScope.launch {
            try {
                BiliApi.modifyRelation(fid = mid, act = if (wantFollow) 1 else 2, reSrc = 11)
                if (profile != BiliClient.profileKey()) return@launch
                isFollowed = wantFollow
                AppToast.show(this@UpDetailActivity, if (wantFollow) "已关注" else "已取消关注")
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (profile != BiliClient.profileKey()) return@launch
                AppLog.w("UpDetail", "modifyRelation failed mid=$mid wantFollow=$wantFollow", t)
                val raw =
                    (t as? BiliApiException)?.apiMessage?.takeIf { it.isNotBlank() }
                        ?: t.message.orEmpty()
                val msg =
                    when (raw) {
                        "missing_csrf" -> "登录态不完整，请重新登录"
                        else -> raw
                    }
                AppToast.show(this@UpDetailActivity, if (msg.isBlank()) "操作失败" else msg)
            } finally {
                if (!isFinishing && !isDestroyed && pageProfile == profile && profile == BiliClient.profileKey()) {
                    followActionInFlight = false
                    updateFollowUi()
                    loadHeader()
                }
            }
        }
    }

    private fun updateFollowUi() {
        val selfMid = BiliClient.cookies.getCookieValue("DedeUserID")?.trim()?.toLongOrNull()
        val isSelf = selfMid != null && selfMid == mid
        binding.btnFollow.isVisible = !isSelf
        if (isSelf) return

        binding.btnFollow.isEnabled = !followActionInFlight
        binding.btnFollow.text = if (isFollowed) "已关注" else "关注"

        val bg =
            if (isFollowed) {
                ThemeColor.resolve(this, MaterialR.attr.colorSurface, R.color.blbl_surface)
            } else {
                ThemeColor.resolve(this, R.attr.blblAccent, R.color.blbl_purple)
            }
        val fg =
            if (isFollowed) {
                ThemeColor.resolve(this, android.R.attr.textColorSecondary, R.color.blbl_text_secondary)
            } else {
                ThemeColor.resolve(this, MaterialR.attr.colorOnSecondary, R.color.blbl_text)
            }
        binding.btnFollow.backgroundTintList = ColorStateList.valueOf(bg)
        binding.btnFollow.setTextColor(fg)
    }

    private fun focusGridAt(position: Int) {
        val token = tabSwitchRequestToken
        binding.recycler.requestFocusAdapterPositionReliable(
            position = position, smoothScroll = false,
            isAlive = { isArchiveVisible() && token == tabSwitchRequestToken && !PopupHost.from(this).hasModalView() },
            onFocused = {},
        )
    }

    private fun focusFirstSectionVideo() {
        val token = tabSwitchRequestToken
        val recycler = binding.recycler
        val isAlive = { isSectionsVisible() && token == tabSwitchRequestToken && !PopupHost.from(this).hasModalView() }
        if (!isAlive()) return
        recycler.scrollToPosition(0)
        recycler.postIfAlive(isAlive = isAlive) {
            val first = seasonsSeriesSections.firstOrNull() ?: return@postIfAlive
            if (!sectionAdapter.requestVideoFocus(first.stableId, 0)) {
                recycler.postOnAnimation {
                    if (isAlive()) sectionAdapter.requestVideoFocus(first.stableId, 0)
                }
            }
        }
    }

    private fun maybeConsumePendingFocusFirstContentAfterLoad() {
        if (!hasWindowFocus() || activePage().refreshing || PopupHost.from(this).hasModalView()) return
        if (binding.root.isInTouchMode || (forceFocusFirstContentAfterRefresh && !binding.recycler.hasFocus() && currentFocus != null)) {
            clearPendingPageFocus()
            return
        }
        val force = forceFocusFirstContentAfterRefresh
        if (!force) {
            val focused = currentFocus
            if (focused != null && focused != binding.recycler && FocusTreeUtils.isDescendantOf(focused, binding.recycler)) {
                pendingFocusFirstArchiveItemAfterLoad = false
                pendingFocusFirstSectionItemAfterLoad = false
                return
            }
        }

        when (currentTab) {
            UpTab.ARCHIVE -> {
                if (!force && !pendingFocusFirstArchiveItemAfterLoad) return
                clearPendingPageFocus()
                if (archiveAdapter.itemCount <= 0) archiveSearch.focusSearch() else focusGridAt(0)
            }

            UpTab.COLLECTION_SERIES -> {
                if (!force && !pendingFocusFirstSectionItemAfterLoad) return
                clearPendingPageFocus()
                if (seasonsSeriesSections.isEmpty()) focusTabsFromContentEdge() else focusFirstSectionVideo()
            }
        }
    }

    private fun parkFocusInRecyclerForDataSetReset() {
        val focused = currentFocus
        if (focused != null && focused != binding.recycler && !FocusTreeUtils.isDescendantOf(focused, binding.recycler)) return
        val recycler = binding.recycler
        val original = recycler.descendantFocusability
        recycler.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        recycler.requestFocus()
        recycler.descendantFocusability = original
    }

    private fun installArchiveGridController() {
        if (archiveGridController != null) return
        archiveGridController =
            DpadGridController(
                recyclerView = binding.recycler,
                callbacks =
                    object : DpadGridController.Callbacks {
                        override fun onTopEdge(): Boolean {
                            return focusTabsFromContentEdge()
                        }

                        override fun onLeftEdge(): Boolean {
                            return switchToPrevTabFromContentEdge()
                        }

                        override fun onRightEdge() {
                            switchToNextTabFromContentEdge()
                        }

                        override fun canLoadMore(): Boolean = !archivePage.end && !archivePage.failed && !archivePage.refreshing

                        override fun loadMore() {
                            loadMoreArchive()
                        }
                    },
                config =
                    DpadGridController.Config(
                        isEnabled = { !isFinishing && !isDestroyed && currentTab == UpTab.ARCHIVE },
                        enableCenterLongPressToLongClick = true,
                        // Let DPAD_UP bubble if we couldn't move focus to the tab strip. Consuming
                        // unconditionally creates a focus trap (can't reach header/tab).
                        consumeUpAtTopEdge = false,
                    ),
            ).also { it.install() }
    }

    private fun releaseArchiveGridController() {
        archiveGridController?.release()
        archiveGridController = null
    }

    private fun switchToNextTabFromContentEdge(): Boolean {
        val cur = binding.tabLayout.selectedTabPosition.takeIf { it >= 0 } ?: 0
        val next = cur + 1
        if (next >= binding.tabLayout.tabCount) return false
        binding.tabLayout.getTabAt(next)?.select() ?: return false
        val token = tabSwitchRequestToken
        binding.recycler.postIfAlive(isAlive = { !isFinishing && !isDestroyed && token == tabSwitchRequestToken }) {
            requestFocusFirstContentFromTab()
        }
        return true
    }

    private fun switchToPrevTabFromContentEdge(): Boolean {
        val cur = binding.tabLayout.selectedTabPosition.takeIf { it >= 0 } ?: 0
        val prev = cur - 1
        if (prev < 0) return false
        binding.tabLayout.getTabAt(prev)?.select() ?: return false
        val token = tabSwitchRequestToken
        binding.recycler.postIfAlive(isAlive = { !isFinishing && !isDestroyed && token == tabSwitchRequestToken }) {
            requestFocusFirstContentFromTab()
        }
        return true
    }

    private fun archivePlaybackHandle() =
        buildPagedVideoCardPlaybackHandle(
            source = "UpDetail:$mid:archive",
            cardsProvider = archiveAdapter::snapshot,
            nextCursorProvider = { archivePage.nextPage },
            hasMoreProvider = { !archivePage.end && !archives.active },
        ) { pageNum ->
            val targetPage = pageNum.coerceAtLeast(1)
            val page = BiliApi.spaceArcSearchPage(mid = mid, pn = targetPage, ps = 30)
            VideoCardPlaylistPage(
                cards = page.items,
                nextCursor = targetPage + 1,
                hasMore = page.hasMore,
                canAdvance = page.hasMore && page.items.isNotEmpty(),
            )
        }

    private fun buildSectionPlaybackHandle(section: UpDetailSection) =
        buildVideoCardPlaybackHandle(
            source = "UpDetail:$mid:${section.stableId}",
            cardsProvider = { section.videos },
        ) { cards ->
            buildSectionPlaylistContinuation(section, cards)
        }

    private fun buildSectionPlaylistContinuation(
        section: UpDetailSection,
        cards: List<VideoCard>,
    ): PlayerPlaylistContinuation? {
        val state = sectionPagingStates[section.stableId] ?: return null
        val pageSize = if (section.kind == UpDetailSectionKind.SEASON) 30 else 20
        val ownerFallback = binding.tvName.text?.toString().orEmpty().trim()
        return buildFreshVideoCardPlaylistContinuation(
            seedCards = cards,
            nextCursor = state.nextPage,
            hasMore = !state.endReached,
            playlistItemFactory = ::defaultVideoCardPlaylistItem,
        ) { pageNum ->
            val safePageNum = pageNum.coerceAtLeast(1)
            val parsedPage =
                when (section.kind) {
                    UpDetailSectionKind.SEASON -> {
                        val page =
                            BiliApi.ugcSeasonArchives(
                                mid = mid,
                                seasonId = section.id,
                                pageNum = safePageNum,
                                pageSize = pageSize,
                                sortReverse = false,
                            )
                        SectionArchivesParsedPage(
                            totalCount = page.totalCount,
                            videos = page.items.withOwnerFallback(ownerFallback),
                        )
                    }

                    UpDetailSectionKind.SERIES -> {
                        val page =
                            BiliApi.seriesArchives(
                                mid = mid,
                                seriesId = section.id,
                                pageNum = safePageNum,
                                pageSize = pageSize,
                                sort = "desc",
                                onlyNormal = true,
                            )
                        sectionArchivesPage(
                            total = page.total,
                            videos = page.items,
                            ownerFallback = ownerFallback,
                        )
                    }
                }
            val totalCount = parsedPage.totalCount ?: state.totalCount
            val hasMore =
                totalCount?.let { safePageNum * pageSize < it }
                    ?: (parsedPage.videos.size >= pageSize)
            VideoCardPlaylistPage(
                cards = parsedPage.videos,
                nextCursor = safePageNum + 1,
                hasMore = hasMore,
                canAdvance = hasMore && parsedPage.videos.isNotEmpty(),
            )
        }
    }

    private fun openUpDetailForCard(card: blbl.cat3399.core.model.VideoCard) {
        val targetMid = card.ownerMid?.takeIf { it > 0L } ?: mid
        if (targetMid == mid) return
        startActivity(
            Intent(this, UpDetailActivity::class.java)
                .putExtra(EXTRA_MID, targetMid)
                .apply {
                    card.ownerName.takeIf { it.isNotBlank() }?.let { putExtra(EXTRA_NAME, it) }
                    card.ownerFace?.takeIf { it.isNotBlank() }?.let { putExtra(EXTRA_AVATAR, it) }
                },
        )
    }

    private fun spanCountForWidth(): Int {
        val dm = resources.displayMetrics
        val widthDp = dm.widthPixels / dm.density
        return GridSpanPolicy.fixedSpanCountForWidthDp(
            widthDp = widthDp,
            overrideSpanCount = BiliClient.prefs.gridSpanCount,
        )
    }

    private fun isNavKey(keyCode: Int): Boolean {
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

    companion object {
        const val EXTRA_MID: String = "mid"
        const val EXTRA_NAME: String = "name"
        const val EXTRA_AVATAR: String = "avatar"
        const val EXTRA_SIGN: String = "sign"
        private const val ACTIVITY_STACK_GROUP: String = "player_up_flow"
        private const val ACTIVITY_STACK_MAX_DEPTH: Int = 3
    }
}
