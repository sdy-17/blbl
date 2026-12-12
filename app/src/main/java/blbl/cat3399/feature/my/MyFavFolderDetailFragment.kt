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
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import blbl.cat3399.core.api.FavoriteOrder
import blbl.cat3399.core.api.FavoriteQuery
import blbl.cat3399.core.ui.popup.AppPopup
import kotlinx.coroutines.Job
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.R
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.BackButtonSizingHelper
import blbl.cat3399.core.ui.DpadGridController
import blbl.cat3399.core.ui.GridViewportFillMonitor
import blbl.cat3399.core.ui.UiScale
import blbl.cat3399.core.ui.postIfAlive
import blbl.cat3399.core.ui.installGridViewportFillMonitor
import blbl.cat3399.core.ui.requestFocusFirstItemOrSelfAfterRefresh
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.core.ui.setTextSizePxIfChanged
import blbl.cat3399.core.ui.uiScaler
import blbl.cat3399.databinding.FragmentMyFavFolderDetailBinding
import blbl.cat3399.feature.following.openUpDetailFromVideoCard
import blbl.cat3399.feature.login.QrLoginActivity
import blbl.cat3399.feature.player.VideoCardPlaylistPage
import blbl.cat3399.feature.video.VideoCardActionController
import blbl.cat3399.feature.video.VideoCardAdapter
import blbl.cat3399.feature.video.VideoCardDismissBehavior
import blbl.cat3399.feature.video.buildPagedVideoCardPlaybackHandle
import blbl.cat3399.feature.video.defaultVideoCardPlaylistItem
import blbl.cat3399.feature.video.openVideoDetailFromPlaybackHandle
import blbl.cat3399.feature.video.openVideoFromPlaybackHandle
import blbl.cat3399.feature.video.removeVideoCardAndRestoreFocus
import blbl.cat3399.ui.RefreshKeyHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MyFavFolderDetailFragment : Fragment(), RefreshKeyHandler {
    private var _binding: FragmentMyFavFolderDetailBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: VideoCardAdapter
    private var lastAppliedHeaderSizingScale: Float? = null
    private var baseTitleTextSizePx: Float? = null

    private val mediaId: Long by lazy { requireArguments().getLong(ARG_MEDIA_ID) }
    private val title: String by lazy { requireArguments().getString(ARG_TITLE).orEmpty() }

    private val folderProfile: String by lazy { requireArguments().getString(ARG_PROFILE) ?: BiliClient.profileKey() }

    private var pages = FavoritePages()
    private var isLoadingMore: Boolean = false
    private val endReached get() = pages.endReached
    private var retryRefresh = false
    private var denied = false
    private var loginRequired = false
    private var query = FavoriteQuery()
    private var pageJob: Job? = null
    private var retryPage = false
    private var awaitingMore = false
    private var requestToken: Int = 0
    private var pendingFocusFirstItem: Boolean = false
    private var dpadGridController: DpadGridController? = null
    private var viewportFillMonitor: GridViewportFillMonitor? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentMyFavFolderDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.btnBack.setOnClickListener { parentFragmentManager.popBackStackImmediate() }
        if (!sameProfile()) {
            binding.root.visibility = View.INVISIBLE
            return
        }
        applyHeaderSizing(uiScale = UiScale.factor(requireContext()))
        renderQuery()
        listOf(binding.search, binding.sort, binding.btnBack).forEach { control ->
            control.setOnKeyListener { _, code, event ->
                if (event.action != KeyEvent.ACTION_DOWN || code != KeyEvent.KEYCODE_DPAD_DOWN) return@setOnKeyListener false
                if (binding.empty.visibility == View.VISIBLE) return@setOnKeyListener binding.empty.requestFocus()
                if (adapter.itemCount == 0) return@setOnKeyListener true
                pendingFocusFirstItem = true
                maybeFocusFirstItem()
                true
            }
        }
        binding.empty.setOnKeyListener { _, code, event ->
            code == KeyEvent.KEYCODE_DPAD_UP && event.action == KeyEvent.ACTION_DOWN &&
                (if (denied) binding.btnBack else binding.search).requestFocus()
        }
        binding.search.setOnClickListener {
            librarySearch(requireContext(), getString(R.string.library_search_favorites), query.keyword,
                getString(R.string.library_query_hint)) { text -> changeQuery(query.copy(keyword = text)) }
        }
        binding.sort.setOnClickListener {
            AppPopup.singleChoice(requireContext(), getString(R.string.library_choose_order),
                FavoriteOrder.entries.map { it.label }, query.order.ordinal) { index, _ ->
                changeQuery(query.copy(order = FavoriteOrder.entries[index]))
            }
        }
        binding.loadMore.setOnClickListener {
            if (retryRefresh) {
                handleRefreshKey()
            } else if (!isLoadingMore && !endReached) {
                binding.swipeRefresh.isRefreshing = true
                loadNextPage()
            }
        }
        binding.loadMore.setOnKeyListener { _, code, event ->
            code == KeyEvent.KEYCODE_DPAD_UP && event.action == KeyEvent.ACTION_DOWN &&
                dpadGridController?.returnFromBottomEdge() == true
        }
        renderPagingAction()
        binding.empty.setOnClickListener {
            when {
                isLoadingMore -> return@setOnClickListener
                loginRequired -> startActivity(Intent(requireContext(), QrLoginActivity::class.java))
                denied || retryRefresh -> handleRefreshKey()
                retryPage || awaitingMore -> {
                    pendingFocusFirstItem = true
                    binding.swipeRefresh.isRefreshing = true
                    loadNextPage()
                }
                query.keyword.isNotEmpty() -> changeQuery(query.copy(keyword = ""))
                else -> handleRefreshKey()
            }
        }

        if (!::adapter.isInitialized) {
            val actionController =
                VideoCardActionController(
                    context = requireContext(),
                    scope = lifecycleScope,
                    dismissBehavior = VideoCardDismissBehavior.DeleteFavFolderItem(mediaId = mediaId),
                    onOpenDetail = { _, pos -> openDetail(pos) },
                    onOpenUp = { card -> openUpDetailFromVideoCard(card) },
                    onCardRemoved = { stableKey ->
                        if (!sameProfile() || !pages.remove(stableKey)) return@VideoCardActionController
                        if (isLoadingMore) {
                            requestToken++
                            pageJob?.cancel()
                            isLoadingMore = false
                            _binding?.swipeRefresh?.isRefreshing = false
                            dpadGridController?.restoreFocusAfterLoadFailure()
                        }
                        (_binding?.recycler).removeVideoCardAndRestoreFocus(
                            adapter = adapter,
                            stableKey = stableKey,
                            isAlive = { _binding != null && isResumed },
                            onEmpty = { if (endReached) _binding?.empty?.requestFocus() },
                        )
                        if (adapter.itemCount == 0 && isResumed && _binding != null) {
                            if (endReached) showEmpty() else loadNextPage()
                        }
                    },
                )
            adapter =
                VideoCardAdapter(
                    onClick = { _, pos ->
                        if (!isResumed || denied || !sameProfile()) return@VideoCardAdapter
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
        binding.recycler.adapter = adapter
        binding.recycler.setHasFixedSize(true)
        binding.recycler.layoutManager = GridLayoutManager(requireContext(), spanCountForWidth(resources))
        (binding.recycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        binding.recycler.clearOnScrollListeners()
        binding.recycler.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0) return
                    if (isLoadingMore || endReached || awaitingMore || retryPage || retryRefresh || denied) return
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
                            binding.search.requestFocus()
                            return true
                        }

                        override fun onBottomEdge(): Boolean =
                            !isLoadingMore && binding.loadMore.visibility == View.VISIBLE && binding.loadMore.requestFocus()

                        override fun onLeftEdge(): Boolean {
                            binding.btnBack.requestFocus()
                            return true
                        }

                        override fun onRightEdge() = Unit

                        override fun canLoadMore(): Boolean = !endReached && !denied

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
                canLoadMore = { !isLoadingMore && !endReached && !awaitingMore && !retryPage && !retryRefresh && !denied },
                loadMore = { loadNextPage() },
            )
        binding.swipeRefresh.setOnRefreshListener { resetAndLoad() }

        if (adapter.itemCount == 0) {
            pendingFocusFirstItem = true
            binding.recycler.requestFocus()
            binding.swipeRefresh.isRefreshing = true
            resetAndLoad()
        }

    }

    private fun changeQuery(next: FavoriteQuery) {
        val b = _binding ?: return
        if (!isResumed || !sameProfile() || denied || query == next) return
        query = next
        renderQuery()
        b.swipeRefresh.isRefreshing = true
        resetAndLoad(keepRows = false)
    }

    private fun renderQuery() {
        binding.tvTitle.text = if (denied) "" else title.ifBlank { getString(R.string.my_fav_default_title) }
        binding.search.visibility = if (denied) View.GONE else View.VISIBLE
        binding.sort.visibility = if (denied) View.GONE else View.VISIBLE
        binding.search.isActivated = query.keyword.isNotEmpty()
        binding.search.text = if (query.keyword.isEmpty()) getString(R.string.library_search)
            else getString(R.string.library_query, query.keyword)
        binding.sort.isActivated = query.order != FavoriteOrder.SAVED
        binding.sort.text = getString(R.string.library_order, query.order.label)
    }

    private fun renderPagingAction() {
        val b = _binding ?: return
        val visible = ::adapter.isInitialized && adapter.itemCount > 0 &&
            (retryRefresh || !endReached && (retryPage || awaitingMore))
        b.loadMore.visibility = if (visible) View.VISIBLE else View.GONE
        b.loadMore.setText(when {
            retryRefresh -> R.string.library_refresh_failed
            retryPage -> R.string.library_failed
            else -> R.string.library_more_result
        })
    }

    private fun showEmpty() {
        val b = _binding ?: return
        b.empty.setText(when {
            loginRequired -> R.string.my_folders_login
            retryPage || retryRefresh || denied -> R.string.library_failed
            awaitingMore -> R.string.library_more_result
            query.keyword.isNotEmpty() -> R.string.library_empty_reset
            else -> R.string.library_empty_favorites
        })
        b.loadMore.visibility = View.GONE
        b.empty.visibility = View.VISIBLE
        pendingFocusFirstItem = false
        dpadGridController?.unparkFocusAfterDataSetReset()
        if (isResumed && (b.recycler.hasFocus() || activity?.currentFocus == null)) b.empty.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        if (!sameProfile() || !::adapter.isInitialized || binding.recycler.adapter == null) {
            requestToken++
            pageJob?.cancel()
            binding.root.visibility = View.INVISIBLE
            AppToast.show(requireContext(), getString(R.string.library_profile_changed))
            parentFragmentManager.popBackStack()
            return
        }
        applyBackButtonSizing()
        if (loginRequired && !isLoadingMore) resetAndLoad()
        (binding.recycler.layoutManager as? GridLayoutManager)?.spanCount = spanCountForWidth(resources)
        if (pendingFocusFirstItem && adapter.itemCount > 0) maybeFocusFirstItem()
        viewportFillMonitor?.scheduleCheck()
    }

    private fun applyHeaderSizing(uiScale: Float) {
        val b = _binding ?: return
        val scale = uiScale.takeIf { it.isFinite() && it > 0f } ?: 1.0f
        if (lastAppliedHeaderSizingScale == scale) return

        val scaler = requireContext().uiScaler(scale)
        val baseTs = baseTitleTextSizePx ?: b.tvTitle.textSize.also { baseTitleTextSizePx = it }
        b.tvTitle.setTextSizePxIfChanged(scaler.scaledPxF(baseTs, minPx = 1f))

        lastAppliedHeaderSizingScale = scale
    }

    private fun applyBackButtonSizing() {
        val sidebarScale = UiScale.factor(requireContext())
        BackButtonSizingHelper.applySidebarSizing(
            view = binding.btnBack,
            resources = resources,
            sidebarScale = sidebarScale,
        )
    }

    override fun handleRefreshKey(): Boolean {
        val b = _binding ?: return false
        if (!isResumed || !sameProfile() || !::adapter.isInitialized) return false
        if (b.swipeRefresh.isRefreshing) return true
        b.swipeRefresh.isRefreshing = true
        resetAndLoad()
        return true
    }

    private fun sameProfile() = BiliClient.cookies.hasSessData() && folderProfile == BiliClient.profileKey()

    private fun resetAndLoad(keepRows: Boolean = true) {
        requestToken++
        pageJob?.cancel()
        isLoadingMore = false
        dpadGridController?.restoreFocusAfterLoadFailure()
        binding.swipeRefresh.isRefreshing = true
        if (!keepRows) {
            pages = FavoritePages()
            pendingFocusFirstItem = true
            retryPage = false
            retryRefresh = false
            awaitingMore = false
            binding.empty.visibility = View.GONE
            binding.loadMore.visibility = View.GONE
            adapter.submit(emptyList())
        }
        loadNextPage(isRefresh = true)
    }

    private fun loadNextPage(isRefresh: Boolean = false) {
        if (isLoadingMore || (!isRefresh && (endReached || denied)) || !sameProfile()) return
        val token = requestToken
        val activeQuery = query
        val previousSize = adapter.itemCount
        isLoadingMore = true
        pageJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val target = if (isRefresh) FavoritePages() else pages
                val visibleItems = target.load { page ->
                    BiliApi.favFolderResources(
                        mediaId = mediaId, pn = page, ps = FavoritePages.PAGE_SIZE, query = activeQuery,
                    ).takeIf { token == requestToken && sameProfile() }
                } ?: return@launch
                if (token != requestToken || !sameProfile()) return@launch
                if (denied) {
                    loginRequired = false
                    denied = false
                    renderQuery()
                }
                if (isRefresh) {
                    pages = target
                    val recycler = binding.recycler
                    pendingFocusFirstItem = pendingFocusFirstItem || recycler.hasFocus() || binding.empty.hasFocus() ||
                        binding.loadMore.hasFocus() || activity?.currentFocus == null
                    dpadGridController?.clearPendingFocusAfterLoadMore()
                    if (recycler.hasFocus()) dpadGridController?.parkFocusForDataSetReset()
                    adapter.submit(visibleItems)
                    dpadGridController?.unparkFocusAfterDataSetReset()
                    if (visibleItems.isNotEmpty()) recycler.scrollToPosition(0)
                } else adapter.append(visibleItems)
                retryPage = false
                retryRefresh = false
                awaitingMore = !endReached && visibleItems.isEmpty()
                if (adapter.itemCount == 0) {
                    showEmpty()
                    return@launch
                }
                val focusFooter = binding.loadMore.hasFocus()
                binding.empty.visibility = View.GONE
                if (!isRefresh && focusFooter && !awaitingMore) {
                    val recycler = binding.recycler
                    recycler.requestFocusAdapterPositionReliable(
                        position = previousSize.coerceAtMost(adapter.itemCount - 1),
                        smoothScroll = false,
                        isAlive = { _binding?.recycler === recycler && isResumed && requestToken == token },
                        onFocused = {},
                    )
                } else {
                    maybeFocusFirstItem()
                }
                if (visibleItems.isEmpty()) {
                    dpadGridController?.restoreFocusAfterLoadFailure()
                    if (awaitingMore) AppToast.show(requireContext(), getString(R.string.library_more_result))
                } else {
                    _binding?.recycler?.postIfAlive(isAlive = { _binding != null && token == requestToken }) {
                        dpadGridController?.consumePendingFocusAfterLoadMore()
                    }
                }
                if (visibleItems.isNotEmpty()) viewportFillMonitor?.scheduleCheck()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (token != requestToken || !sameProfile()) return@launch
                dpadGridController?.restoreFocusAfterLoadFailure()
                val code = (t as? BiliApiException)?.apiCode
                if (code == -101 || code == -403 || code == 53013) {
                    denied = true
                    loginRequired = code == -101
                    query = FavoriteQuery()
                    renderQuery()
                    pages = FavoritePages()
                    adapter.submit(emptyList())
                }
                pendingFocusFirstItem = false
                retryRefresh = isRefresh && adapter.itemCount > 0
                retryPage = !retryRefresh
                if (adapter.itemCount == 0) showEmpty()
                AppLog.e("MyFavDetail", "load failed error=${t.javaClass.simpleName}")
                if (isResumed && !loginRequired) AppToast.show(requireContext(), getString(R.string.error_load_retry))
            } finally {
                if (token == requestToken && _binding != null) {
                    binding.swipeRefresh.isRefreshing = false
                    isLoadingMore = false
                    renderPagingAction()
                    if (!sameProfile()) {
                        binding.root.visibility = View.INVISIBLE
                        pages = FavoritePages()
                        adapter.submit(emptyList())
                        if (isResumed && !parentFragmentManager.isStateSaved) parentFragmentManager.popBackStack()
                    }
                }
            }
        }
    }

    private fun maybeFocusFirstItem() {
        if (!pendingFocusFirstItem) return
        if (_binding == null) return
        val recycler = binding.recycler
        val token = requestToken
        val isUiAlive = { _binding?.recycler === recycler && isResumed && token == requestToken }
        recycler.requestFocusFirstItemOrSelfAfterRefresh(
            itemCount = adapter.itemCount,
            smoothScroll = false,
            isAlive = isUiAlive,
            onDone = {
                pendingFocusFirstItem = false
                dpadGridController?.unparkFocusAfterDataSetReset()
            },
        )
    }

    override fun onDestroyView() {
        requestToken++
        pageJob?.cancel()
        pageJob = null
        isLoadingMore = false
        lastAppliedHeaderSizingScale = null
        dpadGridController?.release()
        dpadGridController = null
        viewportFillMonitor?.release()
        viewportFillMonitor = null
        binding.recycler.adapter = null
        _binding = null
        super.onDestroyView()
    }

    private fun openDetail(position: Int) {
        if (!isResumed || denied || !sameProfile()) return
        requireContext().openVideoDetailFromPlaybackHandle(playbackHandle(), position)
    }

    private fun playbackHandle(): blbl.cat3399.feature.video.VideoCardPlaybackHandle {
        val activeQuery = query
        val folderId = mediaId
        val profile = BiliClient.profileKey()
        return buildPagedVideoCardPlaybackHandle(
            source = "MyFavFolderDetail:$mediaId",
            cardsProvider = adapter::snapshot,
            nextCursorProvider = { pages.next },
            hasMoreProvider = { !endReached },
        ) { targetPage ->
            val pageNum = targetPage.coerceAtLeast(1)
            check(BiliClient.cookies.hasSessData() && profile == BiliClient.profileKey())
            val res = BiliApi.favFolderResources(mediaId = folderId, pn = pageNum, ps = FavoritePages.PAGE_SIZE, query = activeQuery)
            check(BiliClient.cookies.hasSessData() && profile == BiliClient.profileKey())
            VideoCardPlaylistPage(
                cards = res.items,
                nextCursor = pageNum + 1,
                hasMore = res.hasMore,
            )
        }

    }

    companion object {
        private const val ARG_MEDIA_ID = "media_id"
        private const val ARG_TITLE = "title"
        private const val ARG_PROFILE = "profile"

        fun newInstance(mediaId: Long, title: String): MyFavFolderDetailFragment =
            MyFavFolderDetailFragment().apply {
                arguments = Bundle().apply {
                    putLong(ARG_MEDIA_ID, mediaId)
                    putString(ARG_TITLE, title)
                    putString(ARG_PROFILE, BiliClient.profileKey())
                }
            }
    }
}
