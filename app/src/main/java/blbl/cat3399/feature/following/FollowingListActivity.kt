package blbl.cat3399.feature.following

import blbl.cat3399.R
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.model.Following
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.paging.PagedGridStateMachine
import blbl.cat3399.core.paging.appliedOrNull
import blbl.cat3399.core.tv.RemoteKeys
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.BaseActivity
import blbl.cat3399.core.ui.DpadGridController
import blbl.cat3399.core.ui.Immersive
import blbl.cat3399.core.ui.cloneInUserScale
import blbl.cat3399.core.ui.popup.PopupHost
import blbl.cat3399.databinding.ActivityFollowingListBinding
import blbl.cat3399.feature.login.QrLoginActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class FollowingListActivity : BaseActivity() {
    private lateinit var binding: ActivityFollowingListBinding
    private lateinit var adapter: FollowingGridAdapter

    private var vmid: Long = 0L
    private var forceLoginUi: Boolean = false
    private val search = LoadedListSearch.creators()
    private lateinit var searchBar: LocalListSearchBar
    private var currentProfile = BiliClient.profileKey()
    private val loadedMids = HashSet<Long>()
    private val paging = PagedGridStateMachine(initialKey = 1)
    private var currentFollowingListOrder: String = BiliClient.prefs.followingListOrder

    private var failedPage = false
    private var dpadGridController: DpadGridController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFollowingListBinding.inflate(layoutInflater.cloneInUserScale(this))
        setContentView(binding.root)
        Immersive.apply(this, BiliClient.prefs.fullscreenEnabled)

        binding.btnBack.setOnClickListener { finish() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!searchBar.clear()) finish()
            }
        })
        binding.btnLogin.setOnClickListener { startActivity(Intent(this, QrLoginActivity::class.java)) }

        adapter =
            FollowingGridAdapter { following ->
                startActivity(
                    Intent(this, UpDetailActivity::class.java)
                        .putExtra(UpDetailActivity.EXTRA_MID, following.mid)
                        .putExtra(UpDetailActivity.EXTRA_NAME, following.name)
                        .putExtra(UpDetailActivity.EXTRA_AVATAR, following.avatarUrl)
                        .putExtra(UpDetailActivity.EXTRA_SIGN, following.sign),
                )
            }

        binding.recycler.setHasFixedSize(true)
        binding.recycler.layoutManager = GridLayoutManager(this, spanCountForWidth())
        binding.recycler.adapter = adapter
        (binding.recycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        searchBar = LocalListSearchBar(
            binding.creatorSearch, binding.recycler, search,
            isAlive = { !isFinishing && !isDestroyed && !binding.loginContainer.isVisible && currentProfile == BiliClient.profileKey() },
            onFilter = {
                dpadGridController?.clearPendingFocusAfterLoadMore()
                adapter.submit(search.visible)
            },
            loadPage = { loadNextPage() },
        )
        binding.recycler.clearOnScrollListeners()
        binding.recycler.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0 || search.active || failedPage) return
                    val s = paging.snapshot()
                    if (s.isLoading || s.endReached) return
                    val lm = recyclerView.layoutManager as? GridLayoutManager ?: return
                    val lastVisible = lm.findLastVisibleItemPosition()
                    val totalCount = adapter.itemCount
                    if (totalCount <= 0) return
                    if (totalCount - lastVisible - 1 <= 12) loadNextPage()
                }
            },
        )
        dpadGridController?.release()
        dpadGridController =
            DpadGridController(
                recyclerView = binding.recycler,
                callbacks =
                    object : DpadGridController.Callbacks {
                        override fun onTopEdge(): Boolean = searchBar.onTopEdge()

                        override fun onLeftEdge(): Boolean {
                            // Allow default focus-search (e.g. to back button if the system picks it).
                            return false
                        }

                        override fun onRightEdge() = Unit

                        override fun canLoadMore(): Boolean = !paging.snapshot().endReached && !binding.swipeRefresh.isRefreshing

                        override fun loadMore() {
                            loadNextPage()
                        }
                    },
                config =
                    DpadGridController.Config(
                        isEnabled = { !isFinishing && !isDestroyed },
                    ),
            ).also { it.install() }

        binding.swipeRefresh.setOnRefreshListener { resetAndLoad() }

        refreshLoginUi()
        if (binding.loginContainer.isVisible) {
            binding.btnLogin.requestFocus()
        } else {
            binding.swipeRefresh.isRefreshing = true
            resetAndLoad()
        }
    }

    override fun onResume() {
        super.onResume()
        Immersive.apply(this, BiliClient.prefs.fullscreenEnabled)
        adapter.invalidateSizing()
        (binding.recycler.layoutManager as? GridLayoutManager)?.spanCount = spanCountForWidth()
        val profile = BiliClient.profileKey()
        val changed = profile != currentProfile
        val wasLoggedOut = binding.loginContainer.isVisible
        if (changed) {
            currentProfile = profile
            clearProfileData()
        }
        forceLoginUi = false
        refreshLoginUi()
        if (!binding.loginContainer.isVisible &&
            (changed || wasLoggedOut || currentFollowingListOrder != BiliClient.prefs.followingListOrder)
        ) {
            binding.swipeRefresh.isRefreshing = true
            resetAndLoad()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (PopupHost.from(this).hasModalView()) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && RemoteKeys.isRefreshKey(event.keyCode)) {
            if (binding.loginContainer.isVisible) {
                AppToast.show(this, "请先登录")
                binding.btnLogin.requestFocus()
                return true
            }
            if (binding.swipeRefresh.isRefreshing) return true
            binding.swipeRefresh.isRefreshing = true
            resetAndLoad()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && currentFocus == null && isNavKey(event.keyCode)) {
            ensureInitialFocus()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun clearProfileData() {
        paging.reset()
        vmid = 0L
        searchBar.release()
        search.reset(clearQuery = true)
        loadedMids.clear()
        dpadGridController?.clearPendingFocusAfterLoadMore()
        adapter.submit(emptyList())
    }

    private fun refreshLoginUi() {
        val loggedIn = !forceLoginUi && BiliClient.cookies.hasSessData()
        binding.loginContainer.isVisible = !loggedIn
        binding.swipeRefresh.isVisible = loggedIn
        binding.creatorSearch.root.isVisible = loggedIn
        if (!loggedIn) {
            binding.swipeRefresh.isRefreshing = false
            clearProfileData()
            binding.btnLogin.requestFocus()
        }
    }

    private fun ensureInitialFocus() {
        if (currentFocus != null) return
        if (binding.loginContainer.isVisible) {
            binding.btnLogin.requestFocus()
            return
        }
        if (adapter.itemCount <= 0) {
            searchBar.focusSearch()
            return
        }
        focusGridAt(0)
    }

    private fun focusGridAt(position: Int) {
        val recycler = binding.recycler
        recycler.post outer@{
            if (isFinishing || isDestroyed) return@outer
            val vh = recycler.findViewHolderForAdapterPosition(position)
            if (vh != null) {
                vh.itemView.requestFocus()
                return@outer
            }
            recycler.scrollToPosition(position)
            recycler.post inner@{
                if (isFinishing || isDestroyed) return@inner
                recycler.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus() ?: recycler.requestFocus()
            }
        }
    }

    private fun resetAndLoad() {
        currentFollowingListOrder = BiliClient.prefs.followingListOrder
        paging.reset()
        dpadGridController?.clearPendingFocusAfterLoadMore()
        loadNextPage()
    }

    private data class FetchedPage(
        val items: List<Following>,
        val hasMore: Boolean,
    )

    private fun loadNextPage() {
        val startSnap = paging.snapshot()
        if (startSnap.isLoading || startSnap.endReached) return
        val startGen = startSnap.generation
        val startPage = startSnap.nextKey
        val isRefresh = startPage == 1
        val profile = currentProfile
        if (binding.loginContainer.isVisible || profile != BiliClient.profileKey()) return
        failedPage = false
        searchBar.render(loading = true, end = false)
        lifecycleScope.launch {
            var failed = false
            try {
                val result =
                    paging.loadNextPage(
                        isRefresh = isRefresh,
                        fetch = { page ->
                            val mid = ensureUserMid(profile, startGen)
                            if (mid == null || paging.snapshot().generation != startGen || profile != BiliClient.profileKey()) {
                                null
                            } else {
                                val res = BiliApi.followingsPage(vmid = mid, pn = page, ps = 50, order = currentFollowingListOrder)
                                FetchedPage(items = res.items, hasMore = res.hasMore)
                            }
                        },
                        reduce = { page, fetched ->
                            if (fetched.items.isEmpty()) {
                                PagedGridStateMachine.Update(
                                    items = emptyList<Following>(),
                                    nextKey = page,
                                    endReached = true,
                                )
                            } else {
                                val seen = HashSet<Long>(fetched.items.size)
                                val filtered =
                                    fetched.items.filter {
                                        if (it.mid <= 0 || (!isRefresh && loadedMids.contains(it.mid))) return@filter false
                                        seen.add(it.mid)
                                    }
                                PagedGridStateMachine.Update(
                                    items = filtered,
                                    nextKey = page + 1,
                                    endReached = !fetched.hasMore,
                                )
                            }
                        },
                    )

                val applied = result.appliedOrNull() ?: return@launch
                if (profile != BiliClient.profileKey()) return@launch
                if (applied.isRefresh) {
                    loadedMids.clear()
                    search.reset()
                }
                applied.items.forEach { loadedMids.add(it.mid) }
                val visible = search.append(applied.items)
                if (applied.isRefresh) adapter.submit(visible) else adapter.append(visible)
                if (visible.isEmpty()) {
                    dpadGridController?.restoreFocusAfterLoadFailure()
                    if (applied.isRefresh && search.count == 0) AppToast.show(this@FollowingListActivity, "暂无关注")
                } else {
                    binding.recycler.post {
                        if (paging.snapshot().generation == startGen) dpadGridController?.consumePendingFocusAfterLoadMore()
                    }
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (paging.snapshot().generation != startGen || profile != BiliClient.profileKey()) return@launch
                if (t is BiliApiException && t.apiCode == -101) {
                    showExpiredSession()
                    return@launch
                }
                failed = true
                dpadGridController?.restoreFocusAfterLoadFailure()
                AppLog.e("FollowingList", "load failed page=$startPage", t)
                AppToast.show(this@FollowingListActivity, getString(R.string.error_load_retry))
            } finally {
                val snap = paging.snapshot()
                if (snap.generation == startGen && profile == BiliClient.profileKey()) {
                    binding.swipeRefresh.isRefreshing = false
                    failedPage = failed
                    searchBar.render(loading = false, end = snap.endReached, failed = failed)
                }
            }
        }
    }

    private suspend fun ensureUserMid(profile: String, generation: Long): Long? {
        if (vmid > 0) return vmid
        val nav = BiliApi.nav()
        if (profile != BiliClient.profileKey() || paging.snapshot().generation != generation) return null
        val mid = followingSessionMid(nav, profile)
        if (mid == null) {
            showExpiredSession()
            return null
        }
        vmid = mid
        return mid
    }

    private fun showExpiredSession() {
        forceLoginUi = true
        refreshLoginUi()
        AppToast.show(this, "登录态失效，请重新登录")
    }

    private fun spanCountForWidth(): Int {
        return followingSpanCountForWidth(binding.root.context)
    }

    override fun onDestroy() {
        searchBar.release()
        dpadGridController?.release()
        dpadGridController = null
        super.onDestroy()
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
}
