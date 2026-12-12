package blbl.cat3399.feature.my

import blbl.cat3399.R
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.SimpleItemAnimator
import androidx.recyclerview.widget.GridLayoutManager
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.BiliApiException
import blbl.cat3399.core.api.libraryAccountMid
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.model.FavFolder
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.feature.login.QrLoginActivity
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.DpadGridController
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.databinding.FragmentMyFoldersBinding
import blbl.cat3399.ui.RefreshKeyHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MyFavFoldersFragment : Fragment(), MyTabSwitchFocusTarget, RefreshKeyHandler {
    private var _binding: FragmentMyFoldersBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: FavFolderAdapter
    private var initialLoadTriggered: Boolean = false
    private var requestToken: Int = 0
    private var pendingFolderId: Long? = null
    private var folders = emptyList<FavFolder>()
    private var query = ""
    private var profile: String? = null
    private var emptyLabel: Int? = null
    private var refreshFailed = false
    private var pendingFocusFirstItemFromTabSwitch: Boolean = false
    private var dpadGridController: DpadGridController? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentMyFoldersBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        if (!::adapter.isInitialized) {
            adapter = FavFolderAdapter { _, folder ->
                if (!isResumed || currentProfile() != profile) return@FavFolderAdapter
                pendingFolderId = folder.mediaId
                val nav = findMyNavigator()
                nav?.openFavFolder(folder.mediaId, folder.title)
            }
        }

        checkAccount()
        binding.search.setOnClickListener {
            val owner = profile
            librarySearch(requireContext(), getString(R.string.my_folders_search), query,
                getString(R.string.my_folders_hint)) { text ->
                if (_binding?.root !== view || !isResumed || owner != currentProfile() || owner != profile) return@librarySearch
                query = text
                render()
                binding.recycler.scrollToPosition(0)
            }
        }
        binding.retry.setOnClickListener { handleRefreshKey() }
        val toolbarKeys = View.OnKeyListener { _, code, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@OnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_DPAD_DOWN -> requestFocusFirstItemFromTabSwitch()
                KeyEvent.KEYCODE_DPAD_UP -> focusSelectedMyTabIfAvailable()
                else -> false
            }
        }
        binding.search.setOnKeyListener(toolbarKeys)
        binding.retry.setOnKeyListener(toolbarKeys)
        binding.empty.setOnClickListener {
            when (emptyLabel) {
                R.string.my_folders_login -> startActivity(Intent(requireContext(), QrLoginActivity::class.java))
                R.string.my_folders_clear -> {
                    query = ""
                    binding.search.requestFocus()
                    render()
                }
                else -> handleRefreshKey()
            }
        }
        binding.empty.setOnKeyListener { _, code, event ->
            if (event.action != KeyEvent.ACTION_DOWN || code != KeyEvent.KEYCODE_DPAD_UP) return@setOnKeyListener false
            if (binding.controls.visibility == View.VISIBLE) binding.search.requestFocus() else focusSelectedMyTabIfAvailable()
        }
        binding.recycler.adapter = adapter
        binding.recycler.setHasFixedSize(true)
        binding.recycler.layoutManager = GridLayoutManager(binding.recycler.context, spanCountForWidth(resources))
        (binding.recycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        dpadGridController?.release()
        dpadGridController =
            DpadGridController(
                recyclerView = binding.recycler,
                callbacks =
                    object : DpadGridController.Callbacks {
                        override fun onTopEdge(): Boolean {
                            return binding.search.requestFocus() || focusSelectedMyTabIfAvailable()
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
                    ),
            ).also { it.install() }
        binding.swipeRefresh.setOnRefreshListener { reload() }
        render()
    }

    override fun onResume() {
        super.onResume()
        (binding.recycler.layoutManager as? GridLayoutManager)?.spanCount = spanCountForWidth(resources)
        if (checkAccount()) render()
        if (!initialLoadTriggered) reload()
        val id = pendingFolderId
        pendingFolderId = null
        if (id != null) {
            val pos = (0 until adapter.itemCount).firstOrNull { adapter.getItemId(it) == id }
            if (pos != null) focusFolder(pos)
        }
        maybeConsumePendingFocusFirstItemFromTabSwitch()
    }

    override fun handleRefreshKey(): Boolean {
        val b = _binding ?: return false
        if (!isResumed) return false
        if (b.swipeRefresh.isRefreshing) return true
        b.swipeRefresh.isRefreshing = true
        reload()
        return true
    }

    override fun requestFocusFirstItemFromTabSwitch(): Boolean {
        pendingFocusFirstItemFromTabSwitch = true
        if (!isResumed) return true
        return maybeConsumePendingFocusFirstItemFromTabSwitch()
    }

    private fun currentProfile(): String? =
        if (BiliClient.cookies.hasSessData()) BiliClient.profileKey() else null

    private fun checkAccount(): Boolean {
        val owner = currentProfile()
        if (profile == owner) return false
        requestToken++
        profile = owner
        pendingFolderId = null
        query = ""
        folders = emptyList()
        emptyLabel = null
        refreshFailed = false
        initialLoadTriggered = false
        binding.swipeRefresh.isRefreshing = false
        return true
    }

    private fun maybeConsumePendingFocusFirstItemFromTabSwitch(): Boolean {
        if (!pendingFocusFirstItemFromTabSwitch || _binding == null || !isResumed) return false
        pendingFocusFirstItemFromTabSwitch = false
        return when {
            adapter.itemCount > 0 -> focusFolder(0)
            binding.empty.visibility == View.VISIBLE -> binding.empty.requestFocus()
            else -> {
                pendingFocusFirstItemFromTabSwitch = true
                binding.recycler.requestFocus()
            }
        }
    }

    private fun focusFolder(position: Int): Boolean {
        val b = _binding ?: return false
        val token = requestToken
        return b.recycler.requestFocusAdapterPositionReliable(
            position = position,
            smoothScroll = false,
            isAlive = { _binding === b && isResumed && token == requestToken },
            onFocused = {},
        )
    }

    private fun render() {
        val b = _binding ?: return
        val visible = folders.matchingFolders(query)
        val hadFocus = isResumed && (b.recycler.hasFocus() || b.empty.hasFocus() ||
            b.retry.hasFocus() || (b.controls.hasFocus() && folders.isEmpty()))
        val oldPosition = b.recycler.findFocus()?.let { b.recycler.findContainingViewHolder(it)?.bindingAdapterPosition }
            ?.takeIf { it in 0 until adapter.itemCount }
        val oldId = oldPosition?.let(adapter::getItemId)
        val moved = oldPosition != null && oldId != visible.getOrNull(oldPosition)?.mediaId
        val wasEmpty = adapter.itemCount == 0
        val fromRetry = b.retry.hasFocus() && !refreshFailed
        if (hadFocus && moved) dpadGridController?.parkFocusForDataSetReset()
        adapter.submit(visible)
        if (hadFocus && moved) dpadGridController?.unparkFocusAfterDataSetReset()
        b.retry.visibility = if (refreshFailed && folders.isNotEmpty()) View.VISIBLE else View.GONE
        b.controls.visibility = if (folders.isEmpty()) View.GONE else View.VISIBLE
        b.search.isActivated = query.isNotEmpty()
        b.search.text = if (query.isEmpty()) getString(R.string.my_folders_search) else getString(R.string.library_query, query)
        b.count.text = if (query.isEmpty()) getString(R.string.my_folders_count, folders.size)
            else getString(R.string.my_folders_hits, visible.size, folders.size)
        emptyLabel = when {
            visible.isNotEmpty() -> null
            profile == null -> R.string.my_folders_login
            query.isNotEmpty() && folders.isNotEmpty() -> R.string.my_folders_clear
            refreshFailed -> R.string.library_failed
            initialLoadTriggered -> R.string.my_folders_empty
            else -> null
        }
        emptyLabel?.let { b.empty.setText(it) }
        b.empty.visibility = if (emptyLabel == null) View.GONE else View.VISIBLE
        if (hadFocus && moved && visible.isNotEmpty()) {
            val pos = visible.indexOfFirst { it.mediaId == oldId }.takeIf { it >= 0 }
            focusFolder(pos ?: (oldPosition ?: 0).coerceIn(visible.indices))
        } else if (hadFocus && (visible.isEmpty() || wasEmpty || fromRetry)) pendingFocusFirstItemFromTabSwitch = true
        maybeConsumePendingFocusFirstItemFromTabSwitch()
    }

    private fun reload() {
        if (checkAccount()) render()
        val owner = profile
        initialLoadTriggered = true
        if (owner == null) {
            binding.swipeRefresh.isRefreshing = false
            render()
            return
        }
        binding.swipeRefresh.isRefreshing = true
        val token = ++requestToken
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val nav = BiliApi.nav()
                if (token != requestToken || owner != currentProfile()) return@launch
                val mid = nav.libraryAccountMid(owner)
                val result = BiliApi.favFolders(upMid = mid)
                if (token != requestToken || owner != currentProfile()) return@launch
                folders = result
                refreshFailed = false
                render()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (token != requestToken || owner != currentProfile()) return@launch
                val code = (error as? BiliApiException)?.apiCode
                if (code == -101 || code == -403 || code == 53013) {
                    folders = emptyList()
                    pendingFolderId = null
                    query = ""
                    if (code == -101) profile = null
                }
                refreshFailed = code != -101
                render()
                AppLog.w("MyFav", "load failed error=${error.javaClass.simpleName}")
                if (adapter.itemCount > 0 && isResumed) AppToast.show(requireContext(), getString(R.string.error_load_retry))
            } finally {
                if (token == requestToken && _binding != null) {
                    binding.swipeRefresh.isRefreshing = false
                    if (owner != currentProfile() && checkAccount()) {
                        render()
                        if (isResumed) reload()
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        requestToken++
        initialLoadTriggered = folders.isNotEmpty()
        binding.recycler.adapter = null
        dpadGridController?.release()
        dpadGridController = null
        _binding = null
        super.onDestroyView()
    }
}

internal fun List<FavFolder>.matchingFolders(query: String): List<FavFolder> {
    if (query.isBlank()) return this
    val words = query.trim().split(Regex("""[\s　]+"""))
    return filter { folder -> words.all { word -> folder.title.contains(word, ignoreCase = true) } }
}
