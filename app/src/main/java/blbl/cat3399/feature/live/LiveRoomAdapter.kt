package blbl.cat3399.feature.live

import blbl.cat3399.core.ui.replaceRows
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.R
import blbl.cat3399.core.image.ImageLoader
import blbl.cat3399.core.image.ImageUrl
import blbl.cat3399.core.model.LiveRoomCard
import blbl.cat3399.core.ui.cloneInUserScale
import blbl.cat3399.core.util.Format
import blbl.cat3399.databinding.ItemLiveCardBinding

class LiveRoomAdapter(
    private val onClick: (position: Int, room: LiveRoomCard) -> Unit,
) : RecyclerView.Adapter<LiveRoomAdapter.Vh>() {
    private val items = ArrayList<LiveRoomCard>()
    internal var onSave: ((LiveRoomCard) -> Unit)? = null
    private var saved = emptySet<Long>()

    internal fun updateSaved(ids: Set<Long>) {
        if (saved == ids) return
        val previous = saved
        saved = ids
        items.forEachIndexed { position, card ->
            if ((card.roomId in ids) != (card.roomId in previous)) notifyItemChanged(position, SAVED_BADGE)
        }
    }

    init {
        setHasStableIds(true)
    }

    fun invalidateSizing() {
        if (itemCount <= 0) return
        notifyItemRangeChanged(0, itemCount)
    }

    fun submit(list: List<LiveRoomCard>) {
        replaceRows(items, list) { it.roomId }
    }

    fun append(list: List<LiveRoomCard>) {
        if (list.isEmpty()) return
        val start = items.size
        items.addAll(list)
        notifyItemRangeInserted(start, list.size)
    }

    override fun getItemId(position: Int): Long = items[position].roomId

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Vh {
        val binding =
            ItemLiveCardBinding.inflate(
                LayoutInflater.from(parent.context).cloneInUserScale(parent.context),
                parent,
                false,
            )
        return Vh(binding)
    }

    override fun onBindViewHolder(holder: Vh, position: Int) {
        val room = items[position]
        holder.bind(room, onClick)
        holder.showSaved(room.roomId in saved)
        holder.itemView.setOnLongClickListener(onSave?.let { action ->
            View.OnLongClickListener {
                if (holder.bindingAdapterPosition != RecyclerView.NO_POSITION) action(room)
                true
            }
        })
        holder.itemView.isLongClickable = onSave != null
        if (onSave != null) {
            holder.itemView.setOnFocusChangeListener { view, focused ->
                // A modal can consume CENTER_UP after a long press. The next press is independent.
                if (focused) view.setTag(R.id.tag_long_press_handled, false)
            }
        }
    }

    override fun onBindViewHolder(holder: Vh, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it === SAVED_BADGE }) {
            holder.showSaved(items[position].roomId in saved)
        } else onBindViewHolder(holder, position)
    }

    override fun onViewRecycled(holder: Vh) {
        holder.recycle()
        super.onViewRecycled(holder)
    }

    private companion object {
        val SAVED_BADGE = Any()
    }

    override fun getItemCount(): Int = items.size

    class Vh(private val binding: ItemLiveCardBinding) : RecyclerView.ViewHolder(binding.root) {
        fun showSaved(value: Boolean) {
            binding.savedBadge.visibility = if (value) View.VISIBLE else View.GONE
        }

        fun recycle() {
            ImageLoader.loadInto(binding.ivCover, null)
            binding.root.setOnLongClickListener(null)
            binding.root.onFocusChangeListener = null
        }

        fun bind(item: LiveRoomCard, onClick: (position: Int, room: LiveRoomCard) -> Unit) {
            binding.tvTitle.text = item.title
            binding.tvSubtitle.text =
                buildString {
                    if (item.uname.isNotBlank()) append(item.uname)
                    val area = item.areaName ?: item.parentAreaName
                    if (!area.isNullOrBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(area)
                    }
                    if (!item.isLive) {
                        if (isNotEmpty()) append(" · ")
                        append("未开播")
                    }
                }
            binding.tvOnline.text = if (item.isLive) Format.count(item.online) else "-"
            binding.tvBadge.visibility = if (item.isLive) View.VISIBLE else View.GONE
            ImageLoader.loadInto(binding.ivCover, ImageUrl.cover(item.coverUrl))

            applyStatsOverlayTranslation()

            binding.root.setOnClickListener {
                val pos = bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION } ?: return@setOnClickListener
                onClick(pos, item)
            }
        }

        private fun applyStatsOverlayTranslation() {
            val res = binding.root.resources
            val textMargin = res.getDimensionPixelSize(R.dimen.video_card_text_margin)
            val padV = res.getDimensionPixelSize(R.dimen.video_card_duration_padding_v)

            fun applyShiftY() {
                val overlayH = binding.llStats.height
                val shiftY = (textMargin + padV) * 0.2f + overlayH * 0.2f
                binding.llStats.translationY = shiftY
            }

            if (binding.llStats.height > 0) {
                applyShiftY()
            } else {
                binding.root.post { applyShiftY() }
            }
        }
    }
}
