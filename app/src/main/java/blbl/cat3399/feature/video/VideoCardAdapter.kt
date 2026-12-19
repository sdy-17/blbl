package blbl.cat3399.feature.video

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.MarginLayoutParams
import android.widget.ImageView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.R
import blbl.cat3399.core.image.ImageLoader
import blbl.cat3399.core.image.ImageUrl
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.ui.DpadItemKeyHandler
import blbl.cat3399.core.ui.cloneInUserScale
import blbl.cat3399.core.ui.replaceRows
import blbl.cat3399.core.ui.stableRowId
import blbl.cat3399.core.ui.setDpadItemKeyHandler
import blbl.cat3399.core.util.Format
import blbl.cat3399.databinding.ItemVideoCardBinding
import blbl.cat3399.databinding.ViewVideoCardActionsBinding
import kotlin.math.roundToInt

/** Single focus target per card. Touch opens the menu without arming any action. */
internal class VideoCardMenu(private val count: Int) {
    var key: String? = null
        private set
    var selection: Int? = null
        private set

    fun open(card: String, pointer: Boolean) {
        if (card != key || pointer) selection = null
        key = card
        if (!pointer && selection == null) selection = 0
    }

    fun close() {
        key = null
        selection = null
    }

    /** An arrow beyond an edge returns control to the grid. */
    fun move(right: Boolean): Boolean {
        if (key == null) return false
        val current = selection
        val next = when {
            current == null -> if (right) 0 else count - 1
            right -> current + 1
            else -> current - 1
        }
        if (next !in 0 until count) return false
        selection = next
        return true
    }

    /** The first OK after a touch long press highlights an action without executing it. */
    fun confirm(): Int? {
        val current = selection
        if (key != null && current == null) selection = 0
        return current
    }
}

class VideoCardAdapter(
    private val onClick: (VideoCard, Int) -> Unit,
    private val onLongClick: ((VideoCard, Int) -> Boolean)? = null,
    private val actionDelegate: VideoCardActionDelegate? = null,
    private val fixedItemWidthDimenRes: Int? = null,
    private val fixedItemMarginDimenRes: Int? = null,
    private val stableIdKey: ((VideoCard) -> String)? = null,
    private val isSelected: ((VideoCard, Int) -> Boolean)? = null,
) : RecyclerView.Adapter<VideoCardAdapter.Vh>() {
    private val items = ArrayList<VideoCard>()
    private val menu = VideoCardMenu(ACTION_BUTTON_COUNT)

    private data class WatchProgressUi(
        val labelLeft: String,
        val labelRight: String?,
        val progressPermille: Int,
    )

    data class ActionOverlayUi(
        val actions: List<VideoCardQuickAction>,
        val selectedIndex: Int?,
    )

    init {
        setHasStableIds(true)
    }

    internal var pickNumber: ((VideoCard) -> Int?)? = null

    internal fun refreshPickNumbers() {
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount, PICK_NUMBER)
    }

    fun invalidateSizing() {
        if (itemCount <= 0) return
        notifyItemRangeChanged(0, itemCount)
    }

    fun submit(list: List<VideoCard>) {
        if (menu.key != null && list.none { isOverlayExpanded(it) }) menu.close()
        replaceRows(items, list, forceRebind = isSelected != null, key = ::stableKeyFor)
    }

    fun append(list: List<VideoCard>) {
        if (list.isEmpty()) return
        val start = items.size
        items.addAll(list)
        notifyItemRangeInserted(start, list.size)
    }

    /** Keep existing card views and their focus when a shelf is reopened or extended. */
    fun submitIfChanged(list: List<VideoCard>): Boolean {
        if (items == list) return false
        if (list.size > items.size && items == list.subList(0, items.size)) {
            append(list.subList(items.size, list.size))
        } else {
            submit(list)
        }
        return true
    }

    fun snapshot(): List<VideoCard> = items.toList()

    fun removeByStableKey(stableKey: String): Int {
        val index = items.indexOfFirst { stableKeyFor(it) == stableKey }
        if (index < 0) return -1
        items.removeAt(index)
        if (menu.key == stableKey) menu.close()
        notifyItemRemoved(index)
        if (isSelected != null && index < items.size) {
            notifyItemRangeChanged(index, items.size - index)
        }
        return index
    }

    override fun getItemId(position: Int): Long {
        val item = items[position]
        val key = stableKeyFor(item)
        return key.stableRowId()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Vh {
        val binding =
            ItemVideoCardBinding.inflate(
                LayoutInflater.from(parent.context).cloneInUserScale(parent.context),
                parent,
                false,
            )
        return Vh(
            binding = binding,
            fixedItemWidthDimenRes = fixedItemWidthDimenRes,
            fixedItemMarginDimenRes = fixedItemMarginDimenRes,
            onItemClick = ::handleItemClick,
            onItemLongClick = if (actionDelegate != null || onLongClick != null) ::handleItemLongClick else null,
            onOverlayActionClick = ::handleOverlayActionClick,
            onItemFocusLost = ::handleItemFocusLost,
            onOverlayArrow = ::moveSelection,
            hasActions = actionDelegate != null,
            isOverlayExpanded = ::isOverlayExpanded,
        )
    }

    override fun onBindViewHolder(holder: Vh, position: Int) {
        val item = items[position]
        holder.bind(
            item = item,
            position = position,
            isSelected = isSelected,
            overlayUi = currentOverlayUi(item, position),
        )
        if (pickNumber != null || holder.hasPickNumber) holder.showPickNumber(pickNumber?.invoke(item))
    }

    override fun onBindViewHolder(holder: Vh, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty() || payloads.any { it != PICK_NUMBER && it != ACTION_SELECTION && it != ACTION_OVERLAY }) {
            onBindViewHolder(holder, position)
            return
        }
        val item = items[position]
        if (PICK_NUMBER in payloads) holder.showPickNumber(pickNumber?.invoke(item))
        if (ACTION_OVERLAY in payloads || ACTION_SELECTION in payloads) {
            val overlay = currentOverlayUi(item, position)
            if (ACTION_OVERLAY in payloads || overlay == null || !holder.updateActionSelection(item, overlay)) {
                holder.bindActionOverlay(item, overlay)
            }
        }
    }

    override fun onViewRecycled(holder: Vh) {
        holder.recycle()
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int = items.size

    private fun stableKeyFor(item: VideoCard): String = stableIdKey?.invoke(item) ?: item.stableKey()

    private fun isOverlayExpanded(item: VideoCard): Boolean = menu.key != null && menu.key == stableKeyFor(item)

    private fun handleItemClick(
        item: VideoCard,
        position: Int,
        fromRemote: Boolean,
    ) {
        if (!isOverlayExpanded(item)) {
            collapseExpandedOverlay()
            onClick(item, position)
        } else if (!fromRemote) {
            collapseExpandedOverlay()
        } else {
            val index = menu.confirm()
            if (index == null) {
                notifySelectionChanged()
            } else {
                handleOverlayActionClick(item, position, index)
            }
        }
    }

    private fun handleItemLongClick(
        item: VideoCard,
        position: Int,
        isPointerLongClick: Boolean,
    ): Boolean {
        val delegate = actionDelegate ?: return onLongClick?.invoke(item, position) ?: false
        val target = when (delegate.resolveLongPressAction(item, position)) {
            VideoCardConfiguredLongPressAction.MANUAL -> {
                val previous = menu.key
                val key = stableKeyFor(item)
                menu.open(key, pointer = isPointerLongClick)
                if (previous != null && previous != key) notifyExpandedKeyChanged(previous)
                notifyExpandedKeyChanged(key)
                return true
            }
            VideoCardConfiguredLongPressAction.WATCH_LATER -> VideoCardQuickActionId.WATCH_LATER
            VideoCardConfiguredLongPressAction.OPEN_DETAIL -> VideoCardQuickActionId.OPEN_DETAIL
            VideoCardConfiguredLongPressAction.OPEN_UP -> VideoCardQuickActionId.OPEN_UP
            VideoCardConfiguredLongPressAction.DISMISS -> VideoCardQuickActionId.DISMISS
        }
        delegate.manualActions(item, position).firstOrNull { it.id == target }
            ?.let { delegate.onActionSelected(item, position, it) }
        return true
    }

    private fun handleOverlayActionClick(
        item: VideoCard,
        position: Int,
        actionIndex: Int,
    ) {
        val overlayUi = currentOverlayUi(item = item, position = position) ?: return
        val action = overlayUi.actions.getOrNull(actionIndex) ?: return
        collapseExpandedOverlay()
        actionDelegate?.onActionSelected(item, position, action)
    }

    private fun handleItemFocusLost(item: VideoCard) {
        if (!isOverlayExpanded(item)) return
        collapseExpandedOverlay()
    }

    private fun moveSelection(right: Boolean): Boolean {
        if (!menu.move(right)) {
            collapseExpandedOverlay()
            return false
        }
        notifySelectionChanged()
        return true
    }

    private fun notifySelectionChanged() {
        val key = menu.key ?: return
        val position = items.indexOfFirst { stableKeyFor(it) == key }
        if (position >= 0) notifyItemChanged(position, ACTION_SELECTION)
    }

    private fun collapseExpandedOverlay() {
        val key = menu.key ?: return
        menu.close()
        notifyExpandedKeyChanged(key)
    }

    private fun notifyExpandedKeyChanged(stableKey: String) {
        val index = items.indexOfFirst { stableKeyFor(it) == stableKey }
        if (index >= 0) notifyItemChanged(index, ACTION_OVERLAY)
    }

    private fun currentOverlayUi(
        item: VideoCard,
        position: Int,
    ): ActionOverlayUi? {
        if (!isOverlayExpanded(item)) return null
        val actions = actionDelegate?.manualActions(item, position).orEmpty().take(ACTION_BUTTON_COUNT)
        if (actions.size != ACTION_BUTTON_COUNT) return null
        return ActionOverlayUi(
            actions = actions,
            selectedIndex = menu.selection,
        )
    }

    companion object {
        private const val PICK_NUMBER = "pick_number"
        private const val ACTION_SELECTION = "card_action_selection"
        private const val ACTION_OVERLAY = "card_action_overlay"
        private const val ACTION_BUTTON_COUNT = 4
    }

    class Vh(
        private val binding: ItemVideoCardBinding,
        private val fixedItemWidthDimenRes: Int?,
        private val fixedItemMarginDimenRes: Int?,
        private val onItemClick: (VideoCard, Int, Boolean) -> Unit,
        private val onItemLongClick: ((VideoCard, Int, Boolean) -> Boolean)?,
        private val onOverlayActionClick: (VideoCard, Int, Int) -> Unit,
        private val onItemFocusLost: (VideoCard) -> Unit,
        private val onOverlayArrow: (Boolean) -> Boolean,
        hasActions: Boolean,
        private val isOverlayExpanded: (VideoCard) -> Boolean,
    ) : RecyclerView.ViewHolder(binding.root) {
        private var boundItem: VideoCard? = null
        private var controls: ActionControls? = null

        // Most cards never open this panel. Inflate once on demand and reuse it with the holder.
        private inner class ActionControls {
            val panel = ViewVideoCardActionsBinding.bind(binding.stubActions.inflate())
            val buttons = with(panel) { listOf(btnActionWatchLater, btnActionDetail, btnActionUp, btnActionDismiss) }
            val icons = with(panel) { listOf(ivActionWatchLater, ivActionDetail, ivActionUp, ivActionDismiss) }

            init {
                // The card keeps keyboard focus. Each button owns its click and accessible name.
                buttons.forEachIndexed { index, button ->
                    button.setOnClickListener {
                        val item = boundItem ?: return@setOnClickListener
                        val pos = bindingAdapterPosition
                        if (pos != RecyclerView.NO_POSITION) onOverlayActionClick(item, pos, index)
                    }
                }
            }
        }

        fun recycle() {
            boundItem = null
            binding.root.cancelPendingInputEvents()
            ImageLoader.loadInto(binding.ivCover, null)
        }

        val hasPickNumber get() = binding.pickNumber.isVisible

        fun showPickNumber(order: Int?) {
            val label = binding.pickNumber
            label.isVisible = order != null
            label.text = order?.toString()
            label.contentDescription = order?.let { label.context.getString(R.string.feed_number, it) }
            binding.tvPortraitBadge.isVisible = order == null && boundItem?.isPortrait == true
        }

        fun updateActionSelection(item: VideoCard, overlay: ActionOverlayUi): Boolean {
            val actions = controls?.takeIf { it.panel.root.isVisible } ?: return false
            actions.buttons.forEachIndexed { index, button -> button.isSelected = overlay.selectedIndex == index }
            val description = overlay.selectedIndex?.let { overlay.actions.getOrNull(it)?.contentDescription }
                ?: binding.root.context.getString(R.string.video_card_choose_action)
            binding.tvTitle.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            binding.tvTitle.text = binding.root.context.getString(R.string.video_card_action_title, description, item.title)
            return true
        }

        init {
            binding.root.setOnClickListener { view ->
                val item = boundItem ?: return@setOnClickListener
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onItemClick(item, pos, view.isFocused && !view.isInTouchMode)
            }
            onItemLongClick?.let { longClick ->
                binding.root.setOnLongClickListener { view ->
                    val item = boundItem ?: return@setOnLongClickListener false
                    val pos = bindingAdapterPosition
                    pos != RecyclerView.NO_POSITION && longClick(item, pos, view.isInTouchMode)
                }
            }
            if (hasActions) installMenuControls()
        }

        private fun installMenuControls() {
            binding.root.onFocusChangeListener = View.OnFocusChangeListener { view, hasFocus ->
                val item = boundItem ?: return@OnFocusChangeListener
                if (!hasFocus && isOverlayExpanded(item)) {
                    view.post {
                        if (boundItem === item && bindingAdapterPosition != RecyclerView.NO_POSITION && !view.hasFocus() && !view.isInTouchMode) {
                            onItemFocusLost(item)
                        }
                    }
                }
            }
            binding.root.setDpadItemKeyHandler(
                DpadItemKeyHandler { _, keyCode, event ->
                    val item = boundItem ?: return@DpadItemKeyHandler false
                    if (event.action != KeyEvent.ACTION_DOWN || !isOverlayExpanded(item)) return@DpadItemKeyHandler false
                    when (keyCode) {
                        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B -> {
                            onItemFocusLost(item)
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT ->
                            onOverlayArrow(keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                            onItemFocusLost(item)
                            false
                        }
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                            event.repeatCount > 0
                        else -> false
                    }
                },
            )
        }

        fun bind(
            item: VideoCard,
            position: Int,
            isSelected: ((VideoCard, Int) -> Boolean)?,
            overlayUi: ActionOverlayUi?,
        ) {
            if (boundItem != null && boundItem !== item) binding.root.cancelPendingInputEvents()
            boundItem = item
            applyFixedSizing()
            binding.root.isSelected = isSelected?.invoke(item, position) == true
            val isEpisodeStyleCard = item.coverLeftBottomText != null
            val subtitleText =
                item.pubDateText
                    ?: if (item.ownerName.isBlank()) "" else "UP ${item.ownerName}"
            binding.tvSubtitle.text = subtitleText
            val pubDateText = item.pubDate?.let { Format.pubDateText(it) }.orEmpty()
            binding.tvPubdate.text = pubDateText
            val showSubtitleRow = !isEpisodeStyleCard && (subtitleText.isNotBlank() || pubDateText.isNotBlank())
            binding.llSubtitle.isVisible = showSubtitleRow
            binding.tvSubtitle.isVisible = showSubtitleRow && subtitleText.isNotBlank()
            binding.tvPubdate.isVisible = showSubtitleRow && pubDateText.isNotBlank()

            val accessBadgeText = item.accessBadgeText?.trim()?.takeIf { it.isNotBlank() }
            binding.tvChargeBadge.isVisible = accessBadgeText != null || item.isChargingArc
            binding.tvChargeBadge.text =
                accessBadgeText
                    ?: if (item.isChargingArc) {
                        binding.root.context.getString(R.string.badge_charging)
                    } else {
                        ""
                    }
            binding.tvPortraitBadge.isVisible = item.isPortrait && !hasPickNumber
            val desiredScaleType = if (item.isPortrait) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            if (binding.ivCover.scaleType != desiredScaleType) {
                binding.ivCover.scaleType = desiredScaleType
            }
            if (item.isPortrait) {
                binding.clCover.setBackgroundColor(0xFF141820.toInt())
            } else {
                binding.clCover.background = null
            }
            val coverUrl = if (item.isPortrait) ImageUrl.coverContain(item.coverUrl) else ImageUrl.cover(item.coverUrl)
            ImageLoader.loadInto(binding.ivCover, coverUrl)

            bindActionOverlay(item, overlayUi)
        }

        private fun bindCoverMetadata(item: VideoCard) {
            val watchProgressUi = buildWatchProgressUi(item)
            val coverLeftBottomText = item.coverLeftBottomText?.trim()
            val isEpisodeStyleCard = item.coverLeftBottomText != null
            binding.tvCoverLeftBottom.isVisible = watchProgressUi == null && coverLeftBottomText?.isNotBlank() == true
            binding.tvCoverLeftBottom.text = coverLeftBottomText.orEmpty()
            binding.tvProgressLeft.isVisible = watchProgressUi != null
            binding.tvProgressLeft.text = watchProgressUi?.labelLeft.orEmpty()
            binding.tvProgressTime.isVisible = watchProgressUi?.labelRight != null
            binding.tvProgressTime.text = watchProgressUi?.labelRight.orEmpty()
            binding.progressWatch.isVisible = watchProgressUi != null
            binding.progressWatch.progress = watchProgressUi?.progressPermille ?: 0

            val showDuration = !isEpisodeStyleCard && watchProgressUi == null && item.durationSec > 0
            binding.tvDuration.isVisible = showDuration
            if (showDuration) {
                binding.tvDuration.text = Format.duration(item.durationSec)
            }

            val viewCount = item.view?.takeIf { it > 0 }
            val danmakuCount = item.danmaku?.takeIf { it > 0 }
            val showStats = !isEpisodeStyleCard && watchProgressUi == null && (viewCount != null || danmakuCount != null)
            binding.llStats.isVisible = showStats
            binding.ivStatPlay.isVisible = viewCount != null
            binding.tvView.isVisible = viewCount != null
            binding.ivStatDanmaku.isVisible = danmakuCount != null
            binding.tvDanmaku.isVisible = danmakuCount != null
            viewCount?.let { binding.tvView.text = Format.count(it) }
            danmakuCount?.let { binding.tvDanmaku.text = Format.count(it) }
        }

        private fun applyFixedSizing() {
            if (fixedItemWidthDimenRes != null) {
                val w =
                    binding.root.resources
                        .getDimensionPixelSize(fixedItemWidthDimenRes)
                        .coerceAtLeast(1)
                val lp = binding.root.layoutParams
                if (lp != null && lp.width != w) {
                    lp.width = w
                    binding.root.layoutParams = lp
                }
            }

            if (fixedItemMarginDimenRes != null) {
                val margin = binding.root.resources.getDimensionPixelSize(fixedItemMarginDimenRes).coerceAtLeast(0)
                (binding.root.layoutParams as? MarginLayoutParams)?.let { lp ->
                    if (lp.leftMargin != margin || lp.topMargin != margin || lp.rightMargin != margin || lp.bottomMargin != margin) {
                        lp.setMargins(margin, margin, margin, margin)
                        binding.root.layoutParams = lp
                    }
                }
            }
        }

        fun bindActionOverlay(item: VideoCard, overlayUi: ActionOverlayUi?) {
            if (overlayUi == null) {
                controls?.panel?.root?.isVisible = false
                binding.tvTitle.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
                binding.tvTitle.text = item.title
                binding.tvPortraitBadge.isVisible = item.isPortrait && !hasPickNumber
                bindCoverMetadata(item)
                return
            }

            binding.llStats.isVisible = false
            binding.tvDuration.isVisible = false
            binding.tvProgressLeft.isVisible = false
            binding.tvProgressTime.isVisible = false
            binding.progressWatch.isVisible = false
            binding.tvCoverLeftBottom.isVisible = false
            binding.tvPortraitBadge.isVisible = false
            val actions = controls ?: ActionControls().also { controls = it }
            actions.panel.root.isVisible = true
            overlayUi.actions.forEachIndexed { index, action ->
                actions.icons[index].setImageResource(action.iconResId)
                actions.buttons[index].contentDescription = action.contentDescription
            }
            updateActionSelection(item, overlayUi)
        }

        private fun buildWatchProgressUi(item: VideoCard): WatchProgressUi? {
            val durationSec = item.durationSec.takeIf { it > 0 } ?: return if (item.progressFinished) {
                WatchProgressUi(
                    labelLeft = binding.root.context.getString(R.string.video_card_progress_complete),
                    labelRight = null,
                    progressPermille = 1000,
                )
            } else {
                null
            }
            if (item.progressFinished) {
                val full = Format.clock(durationSec.toLong())
                return WatchProgressUi(
                    labelLeft = binding.root.context.getString(R.string.video_card_progress_complete),
                    labelRight = "$full / $full",
                    progressPermille = 1000,
                )
            }

            val positionSec = item.progressSec?.takeIf { it > 0L } ?: return null
            val clampedPositionSec = positionSec.coerceIn(0L, durationSec.toLong())
            if (clampedPositionSec >= durationSec.toLong()) {
                val full = Format.clock(durationSec.toLong())
                return WatchProgressUi(
                    labelLeft = binding.root.context.getString(R.string.video_card_progress_complete),
                    labelRight = "$full / $full",
                    progressPermille = 1000,
                )
            }

            val percent =
                ((clampedPositionSec.toDouble() * 100.0) / durationSec.toDouble())
                    .roundToInt()
                    .coerceIn(1, 99)
            val permille =
                ((clampedPositionSec.toDouble() * 1000.0) / durationSec.toDouble())
                    .roundToInt()
                    .coerceIn(1, 999)
            return WatchProgressUi(
                labelLeft = "${percent}%",
                labelRight = "${Format.clock(clampedPositionSec)} / ${Format.clock(durationSec.toLong())}",
                progressPermille = permille,
            )
        }
    }
}
