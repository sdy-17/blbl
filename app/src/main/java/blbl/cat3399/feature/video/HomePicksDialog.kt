package blbl.cat3399.feature.video

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.R
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.ui.doOnPreDrawIfAlive
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.popup.PopupHandle
import blbl.cat3399.core.ui.popup.PopupModalSizing
import blbl.cat3399.core.ui.replaceRows
import blbl.cat3399.core.ui.stableRowId
import blbl.cat3399.core.util.Format
import blbl.cat3399.databinding.ItemHomePickBinding
import blbl.cat3399.databinding.ViewHomePicksBinding

/** Keep the same modal and scroll position during removal, including when Back cancels it. */
internal class HomePicksDialog(
    private val state: HomePicks,
    private val alive: () -> Boolean,
    private val onChange: () -> Unit,
    private val onPlay: (String) -> Unit,
) {
    private var handle: PopupHandle? = null
    private lateinit var views: ViewHomePicksBinding
    private val adapter = PicksAdapter()
    private var pendingRemoval: String? = null

    private fun active() = handle?.isShowing == true && alive()

    fun show(context: Context, onDismiss: () -> Unit, restoreFocus: () -> Boolean) {
        handle = AppPopup.custom(
            context = context,
            actions = emptyList(),
            autoFocus = false,
            modalSizing = PopupModalSizing(maxWidthDp = 850f),
            onModalAttached = { focus(0) },
            onRestoreFocus = restoreFocus,
            onBackPressed = {
                if (pendingRemoval == null) false else {
                    endConfirmation(remove = false)
                    true
                }
            },
            onDismiss = {
                handle = null
                views.items.adapter = null
                onDismiss()
            },
        ) { dialog ->
            views = ViewHomePicksBinding.inflate(LayoutInflater.from(dialog))
            views.items.layoutManager = LinearLayoutManager(dialog)
            views.items.itemAnimator = null
            views.items.adapter = adapter
            views.close.setOnClickListener { dismiss() }
            views.cancel.setOnClickListener { endConfirmation(remove = false) }
            views.confirm.setOnClickListener { endConfirmation(remove = true) }
            refresh()
            views.root
        }
        if (handle == null) onDismiss()
    }

    fun dismiss() {
        handle?.dismiss()
        handle = null
    }

    fun refresh() {
        if (state.size == 0 || !alive()) {
            dismiss()
            return
        }
        val context = views.root.context
        val count = context.getString(R.string.feed_pick_summary, state.size)
        views.summary.text = if (state.hasUnknownDuration) count else "$count · ${Format.clock(state.seconds)}"
        adapter.submit(state.snapshot())
        if (pendingRemoval?.let { state.indexOf(it) < 0 } == true) endConfirmation(remove = false)
    }

    private fun focus(position: Int, buttonId: Int = R.id.play) {
        val list = views.items
        list.scrollToPosition(position)
        list.doOnPreDrawIfAlive({ active() && pendingRemoval == null }) {
            val row = list.findViewHolderForAdapterPosition(position)?.itemView ?: return@doOnPreDrawIfAlive
            val button = row.findViewById<View>(buttonId)
            if (!button.isEnabled || !button.requestFocus()) row.findViewById<View>(R.id.play).requestFocus()
        }
    }

    private fun move(key: String, toIndex: Int, buttonId: Int) {
        if (!active() || pendingRemoval != null || !state.move(key, toIndex)) return
        onChange()
        focus(toIndex, buttonId)
    }

    private fun confirmRemoval(card: VideoCard) {
        if (!active() || pendingRemoval != null || state.indexOf(card.stableKey()) < 0) return
        pendingRemoval = card.stableKey()
        views.question.text = views.root.context.getString(R.string.feed_pick_remove_confirm, card.title)
        views.confirmation.isVisible = true
        views.cancel.requestFocus()
        views.items.isVisible = false
        views.hint.isVisible = false
    }

    private fun endConfirmation(remove: Boolean) {
        val key = pendingRemoval ?: return
        if (!active()) return
        pendingRemoval = null
        val position = state.indexOf(key)
        val removed = remove && state.remove(key)
        if (removed) onChange()
        if (state.size == 0) return
        views.items.isVisible = true
        views.hint.isVisible = true
        views.confirmation.isVisible = false
        focus(position.coerceIn(0, state.size - 1), if (removed || position < 0) R.id.play else R.id.remove)
    }

    private data class Row(val card: VideoCard, val position: Int, val last: Boolean)

    private class Holder(val views: ItemHomePickBinding) : RecyclerView.ViewHolder(views.root)

    private inner class PicksAdapter : RecyclerView.Adapter<Holder>() {
        private val rows = ArrayList<Row>()
        init { setHasStableIds(true) }

        fun submit(cards: List<VideoCard>) {
            val next = cards.mapIndexed { index, card -> Row(card, index, index == cards.lastIndex) }
            replaceRows(rows, next) { it.card.stableKey() }
        }

        override fun getItemCount() = rows.size
        override fun getItemId(position: Int) = rows[position].card.stableKey().stableRowId()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val views = ItemHomePickBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            val metrics = parent.resources.displayMetrics
            views.moveFirst.isVisible = metrics.widthPixels / metrics.density >= 480f
            return Holder(views)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = rows[position]
            val card = row.card
            val key = card.stableKey()
            val views = holder.views
            val context = views.root.context
            val duration = if (card.durationSec > 0) Format.clock(card.durationSec.toLong())
                else context.getString(R.string.feed_pick_unknown)
            views.title.text = context.getString(R.string.feed_pick_title, position + 1, card.title)
            views.detail.text = if (card.ownerName.isBlank()) duration else "$duration · ${card.ownerName}"
            views.play.contentDescription = context.getString(R.string.feed_pick_play_label, position + 1, card.title, views.detail.text)
            views.play.setOnClickListener {
                if (active() && pendingRemoval == null && state.indexOf(key) >= 0) {
                    dismiss()
                    onPlay(key)
                }
            }
            views.moveFirst.setOnClickListener { move(key, 0, it.id) }
            views.moveUp.setOnClickListener { move(key, state.indexOf(key) - 1, it.id) }
            views.moveDown.setOnClickListener { move(key, state.indexOf(key) + 1, it.id) }
            views.remove.setOnClickListener { confirmRemoval(card) }
            views.moveFirst.setAvailable(position > 0)
            views.moveUp.setAvailable(position > 0)
            views.moveDown.setAvailable(!row.last)
        }

        private fun View.setAvailable(enabled: Boolean) {
            isEnabled = enabled
            isFocusable = enabled
            alpha = if (enabled) 1f else .35f
        }
    }
}
