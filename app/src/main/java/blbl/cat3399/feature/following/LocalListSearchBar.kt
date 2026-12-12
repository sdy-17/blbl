package blbl.cat3399.feature.following

import android.view.KeyEvent
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.R
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.popup.PopupHandle
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.databinding.ViewLocalListSearchBinding

/** Search and paging for locally loaded creator and video lists. */
internal class LocalListSearchBar(
    private val binding: ViewLocalListSearchBinding,
    private val recycler: RecyclerView,
    private val search: LoadedListSearch<*>,
    private val isAlive: () -> Boolean,
    private val onFilter: () -> Unit,
    private val loadPage: () -> Unit,
    private val videos: Boolean = false,
    private val compact: Boolean = false,
    titleRes: Int = if (videos) R.string.local_search_dynamic else R.string.local_search_creator,
    private val showMore: Boolean = false,
    private val selectedCreator: (() -> String?)? = null,
) {
    private val context get() = binding.root.context
    private val defaultTitle = context.getString(titleRes)
    private val title get() = selectedCreator?.invoke()?.takeIf { it.isNotBlank() }
        ?.let { context.getString(R.string.dynamic_creator_posts, it) } ?: defaultTitle
    private var dialog: PopupHandle? = null
    private var loading = false
    private var end = false
    private var failed = false
    private var restoreId: Long? = null
    private var topId: Long? = null
    private var pendingFirstNewPosition: Int? = null
    private var touchAnchor: Int? = null
    private var version = 0

    init {
        binding.editFilter.setOnClickListener { edit() }
        binding.clearFilter.setOnClickListener { clear() }
        binding.loadMore.setOnClickListener {
            if (loading || !isAlive()) return@setOnClickListener
            pendingFirstNewPosition = recycler.adapter?.itemCount
            touchAnchor = if (showMore && recycler.isInTouchMode) firstVisiblePosition() else null
            loadPage()
        }
        for (button in listOf(binding.editFilter, binding.clearFilter, binding.loadMore)) {
            button.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN || keyCode != KeyEvent.KEYCODE_DPAD_DOWN) {
                    return@setOnKeyListener false
                }
                if (event.repeatCount == 0) focusList(topId)
                true
            }
        }
        render(loading = true, end = false)
    }

    fun render(loading: Boolean, end: Boolean, failed: Boolean = false) {
        this.loading = loading
        this.end = end
        this.failed = failed
        val count = search.visible.size
        val renderTitle = title
        binding.title.text = search.text.ifEmpty { renderTitle }
        binding.summary.text = when {
            loading -> context.getString(R.string.local_search_busy)
            failed -> context.getString(R.string.local_search_failure)
            search.active && count == 0 -> context.getString(R.string.local_search_empty, search.count)
            search.active -> context.getString(R.string.local_search_result, count, search.count)
            search.count == 0 && end -> context.getString(R.string.local_search_no_items)
            else -> context.getString(R.string.local_search_range, search.count)
        }
        val moreFocused = binding.loadMore.hasFocus()
        binding.clearFilter.isVisible = search.active
        binding.loadMore.isVisible = failed || (!end && (showMore || search.active || (count == 0 && !loading) || moreFocused))
        binding.loadMore.setText(when {
            failed -> R.string.local_search_retry
            compact -> R.string.local_search_more_short
            else -> R.string.local_search_more
        })
        binding.loadMore.contentDescription = if (failed) binding.loadMore.text else context.getString(R.string.local_search_more_label, renderTitle)
        if (!loading) {
            val first = pendingFirstNewPosition
            val anchor = touchAnchor
            touchAnchor = null
            pendingFirstNewPosition = null
            if (!isAlive()) return
            val touchWaiting = anchor != null && recycler.isInTouchMode && anchor == firstVisiblePosition() &&
                recycler.scrollState == RecyclerView.SCROLL_STATE_IDLE
            if ((moreFocused || touchWaiting) && first != null && !failed && (recycler.adapter?.itemCount ?: 0) > first) {
                goTo(first)
            } else if (moreFocused && !binding.loadMore.isVisible) {
                focusList(null)
            }
        }
    }

    fun onTopEdge(): Boolean {
        topId = recycler.findFocus()?.let { recycler.findContainingViewHolder(it)?.itemId }
        return binding.editFilter.requestFocus()
    }

    fun focusSearch() = binding.editFilter.requestFocus()

    fun clear(): Boolean {
        if (!search.active) return false
        apply("")
        return true
    }

    fun release() {
        version++
        dialog?.dismiss()
        dialog = null
        pendingFirstNewPosition = null
        touchAnchor = null
        topId = null
        restoreId = null
    }

    private fun edit() {
        if (!isAlive()) return
        val token = ++version
        var entered: String? = null
        dialog = AppPopup.input(
            context, context.getString(R.string.local_search_title, title, search.count),
            initial = search.text,
            hint = context.getString(if (videos) R.string.local_search_hint_dynamic else R.string.local_search_hint_creator),
            positiveText = context.getString(R.string.local_search_apply),
            validate = {
                val valid = it.trim().length <= 64
                if (!valid) AppToast.show(context, context.getString(R.string.local_search_length))
                valid
            },
            onPositive = { entered = it.trim() },
            onDismiss = {
                if (version == token) {
                    dialog = null
                    entered?.let { value ->
                        // Let PopupHost return focus to the control before focusing the result.
                        binding.root.post { if (version == token && isAlive()) apply(value) }
                    }
                }
            },
        )
    }

    private fun firstVisiblePosition() =
        (recycler.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION

    private fun apply(value: String) {
        if (!isAlive()) return
        if (!search.active) {
            val first = firstVisiblePosition()
            restoreId = topId?.takeUnless { recycler.isInTouchMode }
                ?: recycler.adapter?.takeIf { first in 0 until it.itemCount }?.getItemId(first)
        }
        pendingFirstNewPosition = null
        touchAnchor = null
        search.search(value)
        onFilter()
        render(loading, end, failed)
        topId = null
        val target = if (search.active) null else restoreId.also { restoreId = null }
        focusList(target)
    }

    private fun focusList(id: Long?) {
        val adapter = recycler.adapter ?: return
        if (adapter.itemCount == 0) {
            when {
                binding.loadMore.isVisible -> binding.loadMore.requestFocus()
                binding.clearFilter.isVisible -> binding.clearFilter.requestFocus()
                else -> binding.editFilter.requestFocus()
            }
            return
        }
        val index = id?.let { (0 until adapter.itemCount).firstOrNull { pos -> adapter.getItemId(pos) == it } } ?: 0
        goTo(index)
    }

    private fun goTo(position: Int) {
        val token = ++version
        if (recycler.isInTouchMode) {
            val layout = recycler.layoutManager as? LinearLayoutManager
            if (layout != null) layout.scrollToPositionWithOffset(position, 0) else recycler.scrollToPosition(position)
            return
        }
        recycler.post {
            recycler.requestFocusAdapterPositionReliable(
                position, smoothScroll = false, isAlive = { token == version && isAlive() }, onFocused = {},
            )
        }
    }
}
