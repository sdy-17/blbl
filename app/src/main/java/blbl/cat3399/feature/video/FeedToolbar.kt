package blbl.cat3399.feature.video

import android.view.KeyEvent
import android.view.View
import androidx.core.view.isVisible
import blbl.cat3399.R
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.UiUserScale
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.util.Format
import blbl.cat3399.databinding.FragmentPagedVideoGridBinding
import kotlin.random.Random

/** View-scoped controls. The queue itself lives with the page across view recreation. */
internal class FeedToolbar(
    private val views: FragmentPagedVideoGridBinding,
    private val state: HomePicks,
    private val adapter: VideoCardAdapter,
    recommend: Boolean,
    private val alive: () -> Boolean,
    private val focusTab: () -> Boolean,
    private val focusCard: (Int) -> Unit,
    returnToCards: () -> Unit,
    refresh: () -> Unit,
    refilter: () -> Unit,
) {
    private val context = UiUserScale.unwrap(views.root.context)
    private val labels = context.resources.getStringArray(R.array.feed_durations)
    private var previousRandom = -1
    private var lastTool: View = views.duration
    private var manager: HomePicksDialog? = null

    init {
        views.tools.isVisible = true
        views.newBatch.setText(if (recommend) R.string.feed_new_batch else R.string.feed_refresh)
        val controls = listOf(views.duration, views.newBatch, views.randomPick, views.pick,
            views.playPicks, views.managePicks, views.clearPicks)
        controls.forEach { button ->
            button.setOnFocusChangeListener { _, focused -> if (focused) lastTool = button }
            button.setOnKeyListener { _, key, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (key) {
                    KeyEvent.KEYCODE_DPAD_UP -> focusTab()
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (event.repeatCount == 0) returnToCards()
                        true
                    }
                    else -> false
                }
            }
        }
        views.duration.setOnClickListener {
            val owner = BiliClient.profileKey()
            AppPopup.singleChoice(context, context.getString(R.string.feed_duration_choose), labels.toList(),
                state.duration.ordinal) { index, _ ->
                if (!alive() || !state.matches(owner) || owner != BiliClient.profileKey()) return@singleChoice
                val next = FeedDuration.entries[index]
                if (state.duration == next) return@singleChoice
                state.duration = next
                refilter()
            }
        }
        views.newBatch.setOnClickListener { if (alive() && state.matches(BiliClient.profileKey())) refresh() }
        views.randomPick.setOnClickListener {
            val count = adapter.itemCount
            if (count == 0 || !alive() || !state.matches(BiliClient.profileKey())) return@setOnClickListener
            val exclude = previousRandom in 0 until count && count > 1
            val index = Random.nextInt(if (exclude) count - 1 else count)
            previousRandom = if (exclude && index >= previousRandom) index + 1 else index
            focusCard(previousRandom)
        }
        views.pick.setOnClickListener {
            if (alive() && state.matches(BiliClient.profileKey()) && !finish()) {
                state.editing = true
                render()
                AppToast.show(context, context.getString(R.string.feed_hint))
                returnToCards()
            }
        }
        views.playPicks.setOnClickListener { play(null) }
        views.managePicks.setOnClickListener {
            val owner = BiliClient.profileKey()
            if (!alive() || !state.matches(owner) || state.size == 0 || manager != null) return@setOnClickListener
            val dialog = HomePicksDialog(
                state = state,
                alive = { alive() && state.matches(owner) && BiliClient.profileKey() == owner },
                onChange = { render(updateBadges = true) },
                onPlay = ::play,
            )
            manager = dialog
            dialog.show(context, onDismiss = { if (manager === dialog) manager = null }) {
                alive() && (if (state.size > 0) views.managePicks else views.pick).requestFocus()
            }
        }
        views.clearPicks.setOnClickListener {
            val owner = BiliClient.profileKey()
            AppPopup.confirm(context, context.getString(R.string.feed_clear),
                context.getString(R.string.feed_clear_confirm, state.size), preferCancel = true,
                onPositive = {
                    if (alive() && state.matches(owner) && BiliClient.profileKey() == owner) {
                        state.clear()
                        views.pick.requestFocus()
                        render(updateBadges = true)
                    }
                })
        }
        render()
    }

    private fun play(key: String?) {
        if (!alive() || !state.matches(BiliClient.profileKey())) return
        val start = if (key == null) 0 else state.indexOf(key)
        if (start !in 0 until state.size) return
        val cards = state.snapshot()
        finish()
        context.openPlayerFromPlaybackSource(VideoCardPlaybackSource(cards, source = HomePicks.SOURCE), start)
    }

    fun dismissManager() {
        manager?.dismiss()
        manager = null
    }

    fun focus(): Boolean = if (lastTool.isShown && lastTool.isEnabled) lastTool.requestFocus()
        else views.duration.requestFocus()

    fun finish(): Boolean {
        if (!state.editing) return false
        state.editing = false
        render()
        return true
    }

    fun toggle(card: VideoCard) {
        if (!alive() || !state.matches(BiliClient.profileKey())) {
            render(updateBadges = true)
            return
        }
        when (state.toggle(card)) {
            PickChange.FULL -> AppToast.show(context, context.getString(R.string.feed_pick_full, HomePicks.LIMIT))
            PickChange.UNPLAYABLE -> AppToast.show(context, context.getString(R.string.feed_cannot_pick))
            else -> render(updateBadges = true)
        }
    }

    fun render(updateBadges: Boolean = false) {
        val count = state.size
        val picking = state.editing
        views.duration.text = context.getString(R.string.feed_duration, labels[state.duration.ordinal])
        views.duration.isActivated = state.duration != FeedDuration.ANY
        views.pick.setText(if (picking) R.string.feed_done else R.string.feed_pick)
        views.pick.isActivated = picking
        views.randomPick.isVisible = adapter.itemCount > 0 && count == 0 && !picking
        views.playPicks.isVisible = count > 0
        views.playPicks.isActivated = count > 0
        views.playPicks.text = context.getString(R.string.feed_play, count)
        views.managePicks.isVisible = count > 0
        views.clearPicks.isVisible = count > 0
        views.count.text = when {
            count > 0 && state.hasUnknownDuration -> context.getString(R.string.feed_pick_count, count)
            count > 0 -> context.getString(R.string.feed_pick_sum, Format.clock(state.seconds))
            picking -> context.getString(R.string.feed_hint)
            adapter.itemCount > 0 -> context.getString(R.string.feed_count, adapter.itemCount)
            else -> ""
        }
        if (updateBadges) {
            adapter.refreshPickNumbers()
            manager?.refresh()
        }
    }
}

internal fun FragmentPagedVideoGridBinding.renderGridAction(action: GridAction, empty: Boolean, busy: Boolean = false) {
    emptyAction.visibility = if (action != GridAction.NONE && empty) View.VISIBLE else View.GONE
    continueLoading.visibility = if (action != GridAction.NONE && !empty) View.VISIBLE else View.GONE
    val label = when (action) {
        GridAction.REFRESH -> R.string.feed_empty
        GridAction.RETRY_REFRESH -> if (empty) R.string.feed_retry else R.string.feed_retry_refresh
        GridAction.MORE -> R.string.grid_continue_loading
        GridAction.CLEAR_DURATION -> R.string.feed_empty_duration
        GridAction.RETRY_PAGE -> R.string.feed_retry
        GridAction.NONE -> return
    }
    (if (empty) emptyAction else continueLoading).setText(if (busy) R.string.feed_loading else label)
}
