package blbl.cat3399.feature.following

import android.view.FocusFinder
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.R
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.ui.FocusTreeUtils
import blbl.cat3399.core.ui.replaceRows
import blbl.cat3399.core.ui.stableRowId
import blbl.cat3399.core.ui.cloneInUserScale
import blbl.cat3399.core.ui.postIfAlive
import blbl.cat3399.core.ui.requestFocusAdapterPositionReliable
import blbl.cat3399.databinding.ItemUpSectionBinding
import blbl.cat3399.feature.video.VideoCardAdapter
import kotlin.math.roundToInt

enum class UpDetailSectionKind { SEASON, SERIES }

data class UpDetailSection(
    val kind: UpDetailSectionKind,
    val id: Long,
    val title: String,
    val totalCount: Int?,
    val videos: List<VideoCard>,
) {
    val stableId: String
        get() =
            when (kind) {
                UpDetailSectionKind.SEASON -> "season:$id"
                UpDetailSectionKind.SERIES -> "series:$id"
            }
}

class UpDetailSectionAdapter(
    private val onVideoClick: (section: UpDetailSection, card: VideoCard, index: Int) -> Unit,
    private val onRequestLoadMore: (section: UpDetailSection, requestedNextIndex: Int) -> Unit,
    private val onRequestMoveToTabs: (() -> Boolean)? = null,
    private val actionLabel: (UpDetailSection) -> Int? = { null },
) : RecyclerView.Adapter<UpDetailSectionAdapter.Vh>() {
    private val items = ArrayList<UpDetailSection>()
    private var attachedRecyclerView: RecyclerView? = null

    init {
        setHasStableIds(true)
    }

    fun replaceAll(list: List<UpDetailSection>) {
        replaceRows(items, list, forceRebind = true) { it.stableId }
    }

    fun appendSections(list: List<UpDetailSection>) {
        if (list.isEmpty()) return
        val start = items.size
        items.addAll(list)
        notifyItemRangeInserted(start, list.size)
    }

    fun appendVideos(updated: UpDetailSection, videos: List<VideoCard>) {
        if (videos.isEmpty()) return
        val pos = items.indexOfFirst { it.stableId == updated.stableId }
        if (pos < 0) return
        items[pos] = updated

        val holder = attachedRecyclerView?.findViewHolderForAdapterPosition(pos) as? Vh
        if (holder?.isBoundTo(updated.stableId) == true) {
            holder.appendVideos(updatedSection = updated, newVideos = videos)
        } else {
            notifyItemChanged(pos)
        }
    }

    fun refreshAction(sectionStableId: String) {
        val pos = items.indexOfFirst { it.stableId == sectionStableId }
        if (pos < 0) return
        val holder = attachedRecyclerView?.findViewHolderForAdapterPosition(pos) as? Vh
        if (holder?.isBoundTo(sectionStableId) == true) holder.renderAction()
        else notifyItemChanged(pos)
    }

    fun advanceIfStillFocused(sectionStableId: String, index: Int) {
        val rv = attachedRecyclerView ?: return
        val holder = rv.findFocus()?.let { rv.findContainingViewHolder(it) } as? Vh ?: return
        if (holder.isBoundTo(sectionStableId) && holder.canAdvanceFrom(index - 1)) holder.requestVideoFocus(index)
    }

    fun requestVideoFocus(sectionStableId: String, index: Int): Boolean {
        val rv = attachedRecyclerView ?: return false
        val pos = items.indexOfFirst { it.stableId == sectionStableId }
        if (pos < 0) return false
        val holder = rv.findViewHolderForAdapterPosition(pos) as? Vh ?: return false
        if (!holder.isBoundTo(sectionStableId)) return false
        holder.requestVideoFocus(index)
        return true
    }

    fun snapshot(): List<UpDetailSection> = items.toList()

    fun invalidateSizing() {
        if (itemCount <= 0) return
        notifyItemRangeChanged(0, itemCount)
    }

    override fun getItemId(position: Int): Long = items[position].stableId.stableRowId()

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        attachedRecyclerView = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        attachedRecyclerView = null
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Vh {
        val binding =
            ItemUpSectionBinding.inflate(
                LayoutInflater.from(parent.context).cloneInUserScale(parent.context),
                parent,
                false,
            )
        return Vh(binding, onVideoClick, onRequestLoadMore, onRequestMoveToTabs, actionLabel)
    }

    override fun onBindViewHolder(holder: Vh, position: Int) = holder.bind(items[position])

    override fun getItemCount(): Int = items.size

    class Vh(
        private val binding: ItemUpSectionBinding,
        private val onVideoClick: (section: UpDetailSection, card: VideoCard, index: Int) -> Unit,
        private val onRequestLoadMore: (section: UpDetailSection, requestedNextIndex: Int) -> Unit,
        private val onRequestMoveToTabs: (() -> Boolean)?,
        private val actionLabel: (UpDetailSection) -> Int?,
    ) : RecyclerView.ViewHolder(binding.root) {
        private val videoAdapter: VideoCardAdapter
        private var boundSection: UpDetailSection? = null
        private var firstNewVideo: Int? = null

        init {
            videoAdapter =
                VideoCardAdapter(
                    onClick = { card, index ->
                        val section = boundSection ?: return@VideoCardAdapter
                        onVideoClick(section, card, index)
                    },
                    onLongClick = null,
                    fixedItemWidthDimenRes = R.dimen.video_detail_section_card_width,
                    fixedItemMarginDimenRes = null,
                )

            binding.recyclerVideos.layoutManager =
                LinearLayoutManager(binding.root.context, LinearLayoutManager.HORIZONTAL, false)
            binding.recyclerVideos.itemAnimator = null
            binding.recyclerVideos.adapter = videoAdapter

            binding.sectionMore.setOnClickListener {
                val section = boundSection ?: return@setOnClickListener
                firstNewVideo = videoAdapter.itemCount
                onRequestLoadMore(section, if (it.isInTouchMode) -1 else videoAdapter.itemCount)
            }
            binding.recyclerVideos.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) firstNewVideo = null
                }
            })
            installHorizontalVideoFocusHandlers()
        }

        fun isBoundTo(stableId: String) = boundSection?.stableId == stableId

        fun canAdvanceFrom(position: Int): Boolean {
            if (binding.sectionMore.hasFocus()) return true
            val rv = binding.recyclerVideos
            return rv.findFocus()?.let { rv.findContainingViewHolder(it)?.bindingAdapterPosition } == position
        }

        fun renderAction() {
            val label = boundSection?.let(actionLabel)
            val button = binding.sectionMore
            val wasFocused = button.hasFocus()
            val target = firstNewVideo?.takeIf { it in 0 until videoAdapter.itemCount }
            if (label != R.string.local_search_busy) firstNewVideo = null
            button.isVisible = label != null
            if (label != null) {
                button.setText(label)
                button.isClickable = label != R.string.local_search_busy
            } else if (wasFocused && !button.isInTouchMode && videoAdapter.itemCount > 0) {
                requestVideoFocus(target ?: videoAdapter.itemCount - 1)
            }
            if (target != null && button.isInTouchMode && binding.recyclerVideos.isAttachedToWindow) {
                (binding.recyclerVideos.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(target, 0)
            }
        }

        fun bind(section: UpDetailSection) {
            val changed = !isBoundTo(section.stableId)
            boundSection = section
            val kindPrefix =
                when (section.kind) {
                    UpDetailSectionKind.SEASON -> binding.root.context.getString(R.string.up_tab_collection)
                    UpDetailSectionKind.SERIES -> binding.root.context.getString(R.string.up_tab_series)
                }
            val titleText =
                if (section.totalCount != null && section.totalCount > 0) {
                    "${kindPrefix}：${section.title}（${section.totalCount}）"
                } else {
                    "${kindPrefix}：${section.title}"
                }
            binding.tvTitle.text = titleText
            videoAdapter.submit(section.videos)
            if (changed) {
                firstNewVideo = null
                binding.recyclerVideos.scrollToPosition(0)
            }
            renderAction()
        }

        fun appendVideos(updatedSection: UpDetailSection, newVideos: List<VideoCard>) {
            boundSection = updatedSection
            videoAdapter.append(newVideos)
        }

        fun requestVideoFocus(index: Int) {
            val id = boundSection?.stableId ?: return
            val recycler = binding.recyclerVideos
            val origin = recycler.rootView.findFocus()
            val alive = {
                isBoundTo(id) && bindingAdapterPosition != RecyclerView.NO_POSITION &&
                    recycler.isAttachedToWindow && !recycler.isInTouchMode &&
                    (recycler.rootView.findFocus() == null || recycler.rootView.findFocus() === origin)
            }
            recycler.postIfAlive(isAlive = alive) {
                recycler.requestFocusAdapterPositionReliable(
                    position = index, smoothScroll = false, isAlive = alive, onFocused = {},
                )
            }
        }

        private fun installHorizontalVideoFocusHandlers() {
            val recycler = binding.recyclerVideos
            recycler.addOnChildAttachStateChangeListener(
                object : RecyclerView.OnChildAttachStateChangeListener {
                    override fun onChildViewAttachedToWindow(view: View) {
                        view.setOnKeyListener { _, keyCode, event ->
                            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false

                            val holder = recycler.findContainingViewHolder(view)
                            val pos =
                                holder?.bindingAdapterPosition
                                    ?.takeIf { it != RecyclerView.NO_POSITION }
                                    ?: return@setOnKeyListener false
                            val total = recycler.adapter?.itemCount ?: 0

                            when (keyCode) {
                                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                    if (total <= 0) return@setOnKeyListener true
                                    if (pos >= total - 1) {
                                        val section = boundSection ?: return@setOnKeyListener true
                                        onRequestLoadMore(section, pos + 1)
                                        return@setOnKeyListener true
                                    }

                                    val itemView = recycler.findContainingItemView(view) ?: view
                                    val next =
                                        FocusFinder.getInstance().findNextFocus(recycler, itemView, View.FOCUS_RIGHT)
                                    if (next != null && FocusTreeUtils.isDescendantOf(next, recycler)) {
                                        if (next.requestFocus()) return@setOnKeyListener true
                                    }

                                    if (recycler.canScrollHorizontally(1)) {
                                        val dx = (itemView.width * 0.8f).roundToInt().coerceAtLeast(1)
                                        recycler.scrollBy(dx, 0)
                                    }
                                    requestVideoFocus(pos + 1)
                                    true
                                }

                                KeyEvent.KEYCODE_DPAD_LEFT -> {
                                    if (total <= 0) return@setOnKeyListener true
                                    if (pos <= 0) return@setOnKeyListener true

                                    val itemView = recycler.findContainingItemView(view) ?: view
                                    val next =
                                        FocusFinder.getInstance().findNextFocus(recycler, itemView, View.FOCUS_LEFT)
                                    if (next != null && FocusTreeUtils.isDescendantOf(next, recycler)) {
                                        if (next.requestFocus()) return@setOnKeyListener true
                                    }

                                    if (recycler.canScrollHorizontally(-1)) {
                                        val dx = (itemView.width * 0.8f).roundToInt().coerceAtLeast(1)
                                        recycler.scrollBy(-dx, 0)
                                    }
                                    requestVideoFocus(pos - 1)
                                    true
                                }

                                KeyEvent.KEYCODE_DPAD_UP -> {
                                    // Let focus move to the previous section when possible; if no candidate exists,
                                    // explicitly route focus to the Activity tab bar to avoid "focus sink" behavior.
                                    if (view.focusSearch(View.FOCUS_UP) != null) return@setOnKeyListener false
                                    onRequestMoveToTabs?.invoke() == true
                                }

                                KeyEvent.KEYCODE_DPAD_DOWN -> {
                                    // Let focus move to the next section when possible; only consume when
                                    // no candidate exists to avoid escaping to global/system UI.
                                    view.focusSearch(View.FOCUS_DOWN) == null
                                }

                                else -> false
                            }
                        }
                    }

                    override fun onChildViewDetachedFromWindow(view: View) {
                        view.setOnKeyListener(null)
                    }
                },
            )
        }
    }
}
