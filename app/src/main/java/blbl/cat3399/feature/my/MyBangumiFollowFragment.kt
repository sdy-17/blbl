package blbl.cat3399.feature.my

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import blbl.cat3399.R
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.DpadGridController
import blbl.cat3399.core.ui.GridViewportFillMonitor
import blbl.cat3399.core.ui.installGridViewportFillMonitor
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.postIfAlive
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.databinding.FragmentMyBangumiFollowBinding
import blbl.cat3399.feature.login.QrLoginActivity
import blbl.cat3399.ui.RefreshKeyHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MyBangumiFollowFragment : Fragment(), MyTabSwitchFocusTarget, RefreshKeyHandler {
    private enum class Load { REFRESH, NEXT, PROGRESS }

    private var binding: FragmentMyBangumiFollowBinding? = null
    private val type by lazy { requireArguments().getInt(ARG_TYPE) }
    private lateinit var adapter: BangumiFollowAdapter
    private var grid: DpadGridController? = null
    private var viewport: GridViewportFillMonitor? = null
    private var library = BangumiFollowLibrary(null)
    private var loadJob: Job? = null
    private var loading: Load? = null
    private var lastHeadUpdate = 0L
    private var returning: FollowAnchor? = null
    private var pendingFirst = false
    private var focusRevision = 0

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val b = FragmentMyBangumiFollowBinding.inflate(inflater, container, false)
        binding = b
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = binding ?: return
        adapter = BangumiFollowAdapter { position, season ->
            if (!isResumed || !owns(b, library)) return@BangumiFollowAdapter
            val nav = findMyNavigator() ?: return@BangumiFollowAdapter
            returning = FollowAnchor(season.seasonId, position)
            nav.openBangumiDetail(
                seasonId = season.seasonId, isDrama = type == 2,
                continueEpId = season.lastEpId, continueEpIndex = season.lastEpIndex,
            )
        }
        b.recycler.adapter = adapter
        b.recycler.setHasFixedSize(true)
        b.recycler.layoutManager = GridLayoutManager(requireContext(), spanCount())
        (b.recycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        grid = DpadGridController(
            recyclerView = b.recycler,
            callbacks = object : DpadGridController.Callbacks {
                override fun onTopEdge() = b.status.requestFocus()
                override fun onBottomEdge() = loading == null && b.action.isVisible && b.action.requestFocus()
                override fun onLeftEdge() = switchToPrevMyTabFromContentEdge()
                override fun onRightEdge() { switchToNextMyTabFromContentEdge() }
                override fun canLoadMore() = library.loaded && !library.endReached && loading != Load.REFRESH
                override fun loadMore() { load(Load.NEXT) }
            },
            config = DpadGridController.Config(isEnabled = { binding === b && isResumed }),
        ).also { it.install() }
        viewport = b.recycler.installGridViewportFillMonitor(
            isEnabled = { binding === b && isResumed },
            canLoadMore = ::canPrefetch,
            loadMore = { load(Load.NEXT) },
        )
        b.recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || !isResumed || !canPrefetch()) return
                val layout = recyclerView.layoutManager as? GridLayoutManager ?: return
                if (adapter.itemCount - layout.findLastVisibleItemPosition() <= 8) load(Load.NEXT)
            }
        })
        installControls(b)
        syncProfile()
        render()
    }

    private fun installControls(b: FragmentMyBangumiFollowBinding) {
        val labels = resources.getStringArray(R.array.follow_status).toList()
        listOf(b.status, b.search, b.clearFilters, b.refresh).forEach { control ->
            control.setOnKeyListener { _, code, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (code) {
                    KeyEvent.KEYCODE_DPAD_UP -> focusSelectedMyTabIfAvailable()
                    KeyEvent.KEYCODE_DPAD_DOWN -> requestFocusFirstItemFromTabSwitch()
                    else -> false
                }
            }
        }
        b.status.setOnClickListener {
            val current = library
            AppPopup.singleChoice(requireContext(), getString(R.string.follow_filter_title), labels, current.filter.status.ordinal) { index, _ ->
                if (isResumed && owns(b, current)) changeFilter(current.filter.copy(status = FollowStatus.entries[index]))
            }
        }
        b.search.setOnClickListener {
            val current = library
            librarySearch(requireContext(), getString(R.string.follow_search_title, current.count),
                current.filter.title, getString(R.string.follow_search_hint)) { text ->
                if (isResumed && owns(b, current)) changeFilter(current.filter.copy(title = text))
            }
        }
        b.clearFilters.setOnClickListener {
            b.status.requestFocus()
            changeFilter(FollowFilter())
        }
        b.refresh.setOnClickListener { handleRefreshKey() }
        b.swipeRefresh.setOnRefreshListener { handleRefreshKey() }
        b.action.setOnKeyListener { _, code, event ->
            if (event.action != KeyEvent.ACTION_DOWN || code != KeyEvent.KEYCODE_DPAD_UP) return@setOnKeyListener false
            when {
                adapter.itemCount > 0 -> if (grid?.returnFromBottomEdge() != true) focusRow(b, adapter.itemCount - 1)
                b.toolbar.isVisible -> b.status.requestFocus()
                else -> focusSelectedMyTabIfAvailable()
            }
            true
        }
        b.action.setOnClickListener {
            when {
                library.owner == null -> startActivity(Intent(requireContext(), QrLoginActivity::class.java))
                !library.loaded || library.failedPage == 1 -> handleRefreshKey()
                !library.endReached -> load(Load.NEXT)
                library.filter.active -> changeFilter(FollowFilter())
                else -> handleRefreshKey()
            }
        }
    }

    private fun changeFilter(filter: FollowFilter) {
        if (library.filter == filter) return
        grid?.clearPendingFocusAfterLoadMore()
        library.filter = filter
        render(fromStart = true)
        viewport?.scheduleCheck()
    }

    private fun spanCount() = BiliClient.prefs.pgcGridSpanCount.coerceIn(1, 6)
    private fun canPrefetch() = library.loaded && !library.filter.active && !library.endReached &&
        library.failedPage == null && loading == null

    private fun owner() = if (BiliClient.cookies.hasSessData()) BiliClient.profileKey() else null

    private fun owns(b: FragmentMyBangumiFollowBinding, current: BangumiFollowLibrary) =
        binding === b && library === current && current.owner != null && current.owner == owner()

    private fun syncProfile(): Boolean {
        val profile = owner()
        if (library.owner == profile) return false
        loadJob?.cancel()
        replaceProfile(profile)
        return true
    }

    private fun replaceProfile(profile: String?) {
        grid?.clearPendingFocusAfterLoadMore()
        focusRevision++
        returning = null
        loading = null
        binding?.swipeRefresh?.isRefreshing = false
        library = BangumiFollowLibrary(profile)
    }

    override fun onResume() {
        super.onResume()
        val b = binding ?: return
        (b.recycler.layoutManager as? GridLayoutManager)?.spanCount = spanCount()
        if (syncProfile()) render()
        val anchor = returning
        returning = null
        when {
            pendingFirst -> requestFocusFirstItemFromTabSwitch()
            anchor != null -> anchor.resolve(library.visible())?.let { focusRow(b, it) }
        }
        when {
            library.owner == null -> return
            !library.loaded && library.failedPage == null -> load(Load.REFRESH)
            anchor != null -> load(Load.PROGRESS, anchor)
            library.loaded && loading == null && library.failedPage == null &&
                SystemClock.elapsedRealtime() - lastHeadUpdate > 60_000L -> load(Load.PROGRESS)
        }
        viewport?.scheduleCheck()
    }

    override fun handleRefreshKey(): Boolean {
        if (binding == null || !isResumed) return false
        if (syncProfile()) render()
        load(Load.REFRESH)
        return true
    }

    private suspend fun resolveMid(current: BangumiFollowLibrary): Long {
        val nav = BiliApi.nav()
        val code = nav.optInt("code", -1)
        if (code != 0) throw BiliApiException(code, "nav")
        val data = checkNotNull(nav.optJSONObject("data"))
        if (!data.optBoolean("isLogin", true)) throw BiliApiException(-101, "nav")
        val mid = data.optLong("mid")
        check(mid > 0)
        val expected = current.owner
        if (expected?.startsWith("mid:") == true && expected != "mid:$mid") throw BiliApiException(-101, "account_changed")
        return mid
    }

    private fun load(mode: Load, anchor: FollowAnchor? = null) {
        val b = binding ?: return
        val current = library
        if (!owns(b, current)) {
            b.swipeRefresh.isRefreshing = false
            if (syncProfile()) {
                render()
                if (isResumed && library.owner != null) load(Load.REFRESH)
            }
            return
        }
        if (loading == Load.REFRESH || (mode == Load.NEXT && (loading == Load.NEXT || current.endReached))) return
        loadJob?.cancel()
        if (mode != Load.NEXT) grid?.clearPendingFocusAfterLoadMore()
        val page = when (mode) {
            Load.REFRESH -> 1
            Load.NEXT -> current.nextPage
            Load.PROGRESS -> anchor?.let { current.pageOf(it.seasonId) } ?: 1
        }
        loading = mode
        b.swipeRefresh.isRefreshing = mode == Load.REFRESH || (mode == Load.NEXT && (current.filter.active || current.failedPage != null))
        if (b.action.isVisible && mode != Load.PROGRESS) b.action.setText(R.string.local_search_busy)
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val mid = current.mid?.takeUnless { mode == Load.REFRESH } ?: resolveMid(current)
                if (!isActive || !owns(b, current)) return@launch
                current.mid = mid
                val response = BiliApi.bangumiFollowList(vmid = mid, type = type, pn = page)
                if (!isActive || !owns(b, current)) return@launch
                // A just-watched series can move to the head. Fetch it only if it left its original page.
                val head = if (page > 1 && anchor != null && response.items.none { it.seasonId == anchor.seasonId }) {
                    BiliApi.bangumiFollowList(vmid = mid, type = type, pn = 1)
                } else null
                if (!isActive || !owns(b, current)) return@launch
                val before = adapter.itemCount
                current.applyPage(response, reset = mode == Load.REFRESH)
                if (head != null) current.applyPage(head)
                if (page == 1 || head != null) lastHeadUpdate = SystemClock.elapsedRealtime()
                render(fromStart = mode == Load.REFRESH, appended = mode == Load.NEXT)
                if (mode == Load.NEXT) {
                    if (adapter.itemCount <= before) grid?.restoreFocusAfterLoadFailure()
                    else grid?.consumePendingFocusAfterLoadMore()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (!isActive || !owns(b, current)) return@launch
                grid?.restoreFocusAfterLoadFailure()
                if ((error as? BiliApiException)?.apiCode == -101) {
                    replaceProfile(null)
                    render()
                } else if (mode != Load.PROGRESS) {
                    current.failedPage = page
                    render()
                    if (mode == Load.REFRESH && current.loaded && isResumed) {
                        AppToast.show(requireContext(), getString(R.string.follow_refresh_failed))
                    }
                }
                AppLog.w("MyBangumi", "load failed type=$type page=$page error=${error.javaClass.simpleName}")
            } finally {
                if (isActive && binding === b && current === library) {
                    loading = null
                    b.swipeRefresh.isRefreshing = false
                    if (syncProfile()) {
                        render()
                        if (isResumed) load(Load.REFRESH)
                    } else viewport?.scheduleCheck()
                }
            }
        }
    }

    private fun renderControls(b: FragmentMyBangumiFollowBinding) {
        val filter = library.filter
        b.toolbar.isVisible = library.owner != null
        b.status.text = getString(R.string.follow_filter_fmt, resources.getStringArray(R.array.follow_status)[filter.status.ordinal])
        b.status.isActivated = filter.status != FollowStatus.ALL
        b.search.text = if (filter.title.isBlank()) getString(R.string.library_search) else getString(R.string.library_query, filter.title)
        b.search.isActivated = filter.title.isNotBlank()
        b.clearFilters.isVisible = filter.active
        b.refresh.setText(if (library.failedPage == 1) R.string.local_search_retry else R.string.feed_refresh)
        b.refresh.isActivated = library.failedPage == 1
        b.count.text = when {
            !library.loaded -> ""
            filter.active -> getString(R.string.local_search_result, adapter.itemCount, library.count)
            else -> getString(R.string.local_search_range, library.count)
        }
        val label = when {
            library.owner == null -> getString(R.string.my_library_login)
            library.failedPage != null && (library.failedPage != 1 || adapter.itemCount == 0) -> getString(R.string.library_failed)
            !library.loaded -> null
            !library.endReached && (filter.active || adapter.itemCount == 0) -> getString(R.string.follow_more)
            adapter.itemCount > 0 -> null
            filter.active -> getString(R.string.follow_search_reset)
            else -> getString(R.string.follow_empty, getString(if (type == 2) R.string.my_tab_drama else R.string.my_tab_bangumi))
        }
        b.action.isVisible = label != null
        if (label != null) b.action.text = label
    }

    private fun render(fromStart: Boolean = false, appended: Boolean = false) {
        val b = binding ?: return
        val recycler = b.recycler
        val wasAction = b.action.hasFocus()
        val wasToolbar = b.toolbar.hasFocus()
        val wasGrid = recycler.hasFocus()
        val count = adapter.itemCount
        val position = recycler.findFocus()?.let { recycler.findContainingViewHolder(it)?.bindingAdapterPosition }
        val old = position?.takeIf { it in 0 until count }?.let { FollowAnchor(adapter.getItemId(it), it) }
        val rows = library.visible()
        val moved = old != null && rows.getOrNull(old.position)?.seasonId != old.seasonId
        val park = wasGrid && (moved || fromStart)
        if (park) grid?.parkFocusForDataSetReset()
        try {
            adapter.submit(rows)
            renderControls(b)
            if (fromStart && rows.isNotEmpty()) recycler.scrollToPosition(0)
        } finally {
            if (park) grid?.unparkFocusAfterDataSetReset()
        }
        if (!isResumed) return
        when {
            rows.isEmpty() && b.action.isVisible && (wasGrid || wasAction || (wasToolbar && !b.toolbar.isVisible)) ->
                b.action.requestFocus()
            rows.isEmpty() -> Unit
            wasAction && appended && rows.size > count -> focusRow(b, count)
            wasAction && (!b.action.isVisible || fromStart) -> focusRow(b, 0)
            wasGrid && (count == 0 || fromStart) -> focusRow(b, 0)
            wasGrid && moved -> old?.resolve(rows)?.let { focusRow(b, it) }
        }
    }

    override fun requestFocusFirstItemFromTabSwitch(): Boolean {
        pendingFirst = !isResumed || binding == null
        if (pendingFirst) return true
        val b = binding ?: return false
        when {
            adapter.itemCount > 0 -> focusRow(b, 0)
            b.action.isVisible -> b.action.requestFocus()
            else -> b.recycler.requestFocus()
        }
        return true
    }

    private fun focusRow(b: FragmentMyBangumiFollowBinding, position: Int) {
        val revision = ++focusRevision
        val origin = activity?.currentFocus
        val current = library
        val alive = {
            val focused = activity?.currentFocus
            revision == focusRevision && isResumed && owns(b, current) && position < adapter.itemCount &&
                (focused == null || focused === origin || focused === b.recycler)
        }
        b.recycler.postIfAlive(isAlive = alive) {
            b.recycler.requestFocusAdapterPositionReliable(position, smoothScroll = false, isAlive = alive, onFocused = {})
        }
    }

    override fun onDestroyView() {
        focusRevision++
        pendingFirst = false
        loadJob?.cancel()
        loadJob = null
        loading = null
        viewport?.release()
        viewport = null
        grid?.release()
        grid = null
        binding?.recycler?.adapter = null
        binding = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_TYPE = "type"

        fun newInstance(type: Int): MyBangumiFollowFragment = MyBangumiFollowFragment().apply {
            arguments = Bundle().apply { putInt(ARG_TYPE, type) }
        }
    }
}
