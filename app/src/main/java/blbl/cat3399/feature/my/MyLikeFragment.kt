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
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.DpadGridController
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.postIfAlive
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.databinding.FragmentWatchLibraryBinding
import blbl.cat3399.feature.following.openUpDetailFromVideoCard
import blbl.cat3399.feature.login.QrLoginActivity
import blbl.cat3399.feature.video.FeedDuration
import blbl.cat3399.feature.video.VideoCardActionController
import blbl.cat3399.feature.video.VideoCardAdapter
import blbl.cat3399.feature.video.VideoCardDismissBehavior
import blbl.cat3399.feature.video.buildVideoCardPlaybackHandle
import blbl.cat3399.feature.video.openVideoFromPlaybackHandle
import blbl.cat3399.ui.RefreshKeyHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

class MyLikeFragment : Fragment(), MyTabSwitchFocusTarget, RefreshKeyHandler {
    private var binding: FragmentWatchLibraryBinding? = null
    private val adapter get() = checkNotNull(binding?.recycler?.adapter as? VideoCardAdapter)
    private var library = LikeLibrary(null)
    private var loadJob: Job? = null
    private var actionJob: Job? = null
    private var pendingFocus = false
    private var focusRevision = 0
    private var grid: DpadGridController? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val b = FragmentWatchLibraryBinding.inflate(inflater, container, false)
        binding = b
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = binding ?: return
        val scope = viewLifecycleOwner.lifecycleScope
        val actions = SupervisorJob(scope.coroutineContext[Job]).also { actionJob = it }
        b.recycler.adapter = VideoCardAdapter(
            onClick = { card, _ -> open(card, BiliClient.prefs.playerOpenDetailBeforePlay) },
            actionDelegate = VideoCardActionController(
                context = requireContext(),
                scope = scope + actions,
                dismissBehavior = VideoCardDismissBehavior.LocalNotInterested,
                onOpenDetail = { card, _ -> open(card, true) },
                onOpenUp = { card -> if (active(b, library)) openUpDetailFromVideoCard(card) },
                onCardRemoved = { key ->
                    if (active(b, library)) {
                        library.dismiss(key)
                        render()
                    }
                },
            ),
        )
        b.recycler.setHasFixedSize(true)
        b.recycler.layoutManager = GridLayoutManager(requireContext(), spanCountForWidth(resources))
        (b.recycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        grid = DpadGridController(
            recyclerView = b.recycler,
            callbacks = object : DpadGridController.Callbacks {
                override fun onTopEdge() = b.filter.requestFocus()
                override fun onLeftEdge() = switchToPrevMyTabFromContentEdge()
                override fun onRightEdge() { switchToNextMyTabFromContentEdge() }
                override fun canLoadMore() = false
                override fun loadMore() = Unit
            },
            config = DpadGridController.Config(
                isEnabled = { binding === b && isResumed },
                enableCenterLongPressToLongClick = true,
            ),
        ).also { it.install() }
        installControls(b)
        b.swipeRefresh.setOnRefreshListener { reload() }
        syncProfile()
        render()
    }

    private fun installControls(b: FragmentWatchLibraryBinding) {
        val durations = resources.getStringArray(R.array.feed_durations).toList()
        val refresh = b.budget
        listOf(b.filter, b.search, b.sort, refresh).forEach { control ->
            control.setOnKeyListener { _, code, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (code) {
                    KeyEvent.KEYCODE_DPAD_UP -> focusSelectedMyTabIfAvailable()
                    KeyEvent.KEYCODE_DPAD_DOWN -> requestFocusFirstItemFromTabSwitch()
                    else -> false
                }
            }
        }
        b.filter.setOnClickListener {
            val current = library
            AppPopup.singleChoice(requireContext(), getString(R.string.feed_duration_choose), durations, current.duration.ordinal) { i, _ ->
                if (active(b, current)) {
                    current.duration = FeedDuration.entries[i]
                    render(fromStart = true)
                }
            }
        }
        b.search.setOnClickListener {
            val current = library
            librarySearch(requireContext(), getString(R.string.local_search_title, getString(R.string.my_tab_like), current.search.count),
                current.search.text, getString(R.string.local_search_hint_dynamic)) { input ->
                if (active(b, current)) {
                    current.search.search(input)
                    render(fromStart = true)
                }
            }
        }
        b.sort.setOnClickListener {
            val current = library
            AppPopup.singleChoice(requireContext(), getString(R.string.like_order_title),
                LikeOrder.entries.map { it.label }, current.order.ordinal) { i, _ ->
                if (active(b, current)) {
                    current.order = LikeOrder.entries[i]
                    render(fromStart = true)
                }
            }
        }
        refresh.setOnClickListener { reload() }
        b.empty.setOnKeyListener { _, code, event ->
            if (event.action != KeyEvent.ACTION_DOWN || code != KeyEvent.KEYCODE_DPAD_UP) return@setOnKeyListener false
            if (b.controls.visibility == View.VISIBLE) b.filter.requestFocus() else focusSelectedMyTabIfAvailable()
        }
        b.empty.setOnClickListener {
            when {
                library.status == LikeStatus.LOGIN -> startActivity(Intent(requireContext(), QrLoginActivity::class.java))
                library.canReset -> {
                    library.clearFilters()
                    render(fromStart = true)
                }
                else -> reload()
            }
        }
    }

    private fun currentOwner() = if (BiliClient.cookies.hasSessData()) BiliClient.profileKey() else null

    private fun active(b: FragmentWatchLibraryBinding, current: LikeLibrary): Boolean =
        binding === b && isResumed && library === current && current.owner != null && current.owner == currentOwner()

    private fun syncProfile(): Boolean {
        val owner = currentOwner()
        if (library.owner == owner) return false
        loadJob?.cancel()
        loadJob = null
        actionJob?.cancelChildren()
        library = LikeLibrary(owner)
        binding?.swipeRefresh?.isRefreshing = false
        return true
    }

    override fun onResume() {
        super.onResume()
        val b = binding ?: return
        (b.recycler.layoutManager as? GridLayoutManager)?.spanCount = spanCountForWidth(resources)
        adapter.invalidateSizing()
        if (syncProfile()) render()
        if (library.owner != null && (library.status == LikeStatus.INITIAL || library.status == LikeStatus.LOGIN)) reload()
        if (pendingFocus) requestFocusFirstItemFromTabSwitch()
    }

    override fun handleRefreshKey(): Boolean {
        if (binding == null || !isResumed) return false
        reload()
        return true
    }

    private fun reload() {
        val b = binding ?: return
        if (syncProfile()) render()
        val current = library
        val owner = current.owner
        if (owner == null) {
            b.swipeRefresh.isRefreshing = false
            return
        }
        if (loadJob?.isActive == true) return
        b.swipeRefresh.isRefreshing = true
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val nav = BiliApi.nav()
                val code = nav.optInt("code", -1)
                if (code != 0) throw BiliApiException(code, "nav")
                val data = checkNotNull(nav.optJSONObject("data"))
                if (!data.optBoolean("isLogin", true)) throw BiliApiException(-101, "nav")
                val mid = data.optLong("mid")
                check(mid > 0)
                if (owner.startsWith("mid:") && owner != "mid:$mid") throw BiliApiException(-101, "account_changed")
                if (!isActive || binding !== b || current !== library || owner != currentOwner()) return@launch
                val cards = BiliApi.spaceLikeVideoList(vmid = mid)
                if (!isActive || binding !== b || current !== library || owner != currentOwner()) return@launch
                current.replace(cards)
                render()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (!isActive || binding !== b || current !== library || owner != currentOwner()) return@launch
                current.failed((error as? BiliApiException)?.apiCode)
                AppLog.w("MyLike", "load failed type=${error.javaClass.simpleName}")
                if (current.status == LikeStatus.FAILED && current.search.count > 0) {
                    renderControls(b)
                    if (isResumed) AppToast.show(requireContext(), getString(R.string.like_refresh_failed))
                } else render()
            } finally {
                if (isActive && binding === b && current === library) {
                    b.swipeRefresh.isRefreshing = false
                    if (syncProfile()) {
                        render()
                        if (isResumed) reload()
                    }
                }
            }
        }
    }

    private fun renderControls(b: FragmentWatchLibraryBinding) {
        val duration = resources.getStringArray(R.array.feed_durations)[library.duration.ordinal]
        b.filter.text = getString(R.string.watch_filter_fmt, duration, adapter.itemCount)
        b.filter.isActivated = library.duration != FeedDuration.ANY
        b.search.text = if (library.search.active) getString(R.string.library_query, library.search.text) else getString(R.string.library_search)
        b.search.isActivated = library.search.active
        b.sort.text = getString(R.string.watch_order_fmt, library.order.label)
        b.sort.isActivated = library.order != LikeOrder.DEFAULT
        b.budget.setText(if (library.status == LikeStatus.FAILED) R.string.local_search_retry else R.string.feed_refresh)
        b.budget.isActivated = library.status == LikeStatus.FAILED
        b.controls.visibility = if (library.status == LikeStatus.LOGIN || library.status == LikeStatus.PRIVATE) View.GONE else View.VISIBLE
        val empty = when {
            adapter.itemCount > 0 || library.status == LikeStatus.INITIAL -> null
            library.status == LikeStatus.LOGIN -> R.string.my_library_login
            library.status == LikeStatus.PRIVATE -> R.string.like_private
            library.canReset -> R.string.library_empty_reset
            library.status == LikeStatus.FAILED -> R.string.library_failed
            else -> R.string.like_empty
        }
        if (empty != null) b.empty.setText(empty)
        b.empty.visibility = if (empty == null) View.GONE else View.VISIBLE
    }

    private fun render(fromStart: Boolean = false) {
        val b = binding ?: return
        val recycler = b.recycler
        val hadEmptyFocus = b.empty.hasFocus()
        val hadFocus = isResumed && (recycler.hasFocus() || hadEmptyFocus)
        val toolbarFocused = isResumed && b.controls.hasFocus()
        val oldPosition = recycler.findFocus()?.let { recycler.findContainingViewHolder(it)?.bindingAdapterPosition } ?: -1
        val oldKey = if (oldPosition >= 0) adapter.snapshot().getOrNull(oldPosition)?.stableKey() else null
        val cards = library.visible()
        val target = if (fromStart) cards.indices.firstOrNull() else cards.watchFocusPosition(oldKey, oldPosition)
        focusRevision++
        val park = hadFocus && oldPosition >= 0 && (target != oldPosition || cards.getOrNull(oldPosition)?.stableKey() != oldKey)
        if (park) grid?.parkFocusForDataSetReset()
        try {
            if (hadFocus && hadEmptyFocus && cards.isNotEmpty()) recycler.requestFocus()
            val changed = adapter.submitIfChanged(cards)
            renderControls(b)
            if (fromStart && cards.isNotEmpty()) recycler.scrollToPosition(0)
            if (!hadFocus && !(toolbarFocused && b.controls.visibility != View.VISIBLE)) return
            when {
                target == null -> if (b.empty.visibility == View.VISIBLE) b.empty.requestFocus() else recycler.requestFocus()
                changed || fromStart || hadEmptyFocus || recycler.isFocused -> focusCard(b, target)
            }
        } finally {
            if (park) grid?.unparkFocusAfterDataSetReset()
        }
    }

    override fun requestFocusFirstItemFromTabSwitch(): Boolean {
        pendingFocus = !isResumed || binding == null
        if (pendingFocus) return true
        val b = binding ?: return false
        when {
            adapter.itemCount > 0 -> focusCard(b, 0)
            b.empty.visibility == View.VISIBLE -> b.empty.requestFocus()
            else -> b.recycler.requestFocus()
        }
        return true
    }

    private fun focusCard(b: FragmentWatchLibraryBinding, position: Int) {
        val origin = activity?.currentFocus
        val revision = ++focusRevision
        val alive = {
            val focused = activity?.currentFocus
            binding === b && isResumed && revision == focusRevision &&
                (focused == null || focused === origin || focused === b.recycler)
        }
        b.recycler.postIfAlive(isAlive = alive) {
            b.recycler.requestFocusAdapterPositionReliable(position, smoothScroll = false, isAlive = alive, onFocused = {})
        }
    }

    private fun open(card: VideoCard, detail: Boolean) {
        val b = binding ?: return
        if (!active(b, library)) return
        val cards = adapter.snapshot()
        val position = cards.indexOfFirst { it.stableKey() == card.stableKey() }
        if (position < 0) return
        requireContext().openVideoFromPlaybackHandle(
            playbackHandle = buildVideoCardPlaybackHandle(source = "MyLike", cardsProvider = { cards }),
            position = position,
            openDetailBeforePlay = detail,
        )
    }

    override fun onDestroyView() {
        focusRevision++
        pendingFocus = false
        loadJob?.cancel()
        loadJob = null
        actionJob?.cancel()
        actionJob = null
        grid?.release()
        grid = null
        binding?.recycler?.adapter = null
        binding = null
        super.onDestroyView()
    }
}
