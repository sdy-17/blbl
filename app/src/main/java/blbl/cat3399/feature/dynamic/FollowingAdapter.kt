package blbl.cat3399.feature.dynamic

import blbl.cat3399.core.ui.replaceRows
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.core.image.ImageLoader
import blbl.cat3399.core.image.ImageUrl
import blbl.cat3399.core.ui.ThemeColor
import blbl.cat3399.core.ui.cloneInUserScale
import blbl.cat3399.databinding.ItemFollowingBinding
import com.google.android.material.R as MaterialR

class FollowingAdapter(
    private val onClick: (FollowingUi) -> Unit,
    private val onHold: (FollowingUi) -> Unit,
) : RecyclerView.Adapter<FollowingAdapter.Vh>() {
    data class FollowingUi(
        val mid: Long,
        val name: String,
        val avatarUrl: String?,
        val showRecentUpdateDot: Boolean = false,
        val isAll: Boolean = false,
    )

    private val items = ArrayList<FollowingUi>()
    private var selectedMid: Long = MID_ALL

    init {
        setHasStableIds(true)
    }

    fun invalidateSizing() {
        if (itemCount <= 0) return
        notifyItemRangeChanged(0, itemCount)
    }

    fun submit(list: List<FollowingUi>, selected: Long = MID_ALL) {
        val prevSelected = selectedMid
        val sameItems =
            items.size == list.size &&
                items.indices.all { idx -> items[idx] == list[idx] }

        selectedMid = selected
        if (sameItems) {
            if (prevSelected == selectedMid) return
            val prevPos = items.indexOfFirst { it.mid == prevSelected }
            val newPos = items.indexOfFirst { it.mid == selectedMid }
            if (prevPos >= 0) notifyItemChanged(prevPos)
            if (newPos >= 0 && newPos != prevPos) notifyItemChanged(newPos)
            return
        }

        replaceRows(items, list, forceRebind = prevSelected != selectedMid) { it.mid }
    }

    override fun getItemId(position: Int): Long = items[position].mid

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Vh {
        val binding =
            ItemFollowingBinding.inflate(
                LayoutInflater.from(parent.context).cloneInUserScale(parent.context),
                parent,
                false,
            )
        return Vh(binding)
    }

    override fun onViewRecycled(holder: Vh) {
        holder.releaseImage()
        super.onViewRecycled(holder)
    }

    override fun onBindViewHolder(holder: Vh, position: Int) =
        holder.bind(items[position], items[position].mid == selectedMid, onClick, onHold)

    override fun getItemCount(): Int = items.size

    class Vh(private val binding: ItemFollowingBinding) : RecyclerView.ViewHolder(binding.root) {
        fun releaseImage() = ImageLoader.loadInto(binding.ivAvatar, null)

        fun bind(item: FollowingUi, selected: Boolean, onClick: (FollowingUi) -> Unit, onHold: (FollowingUi) -> Unit) {
            binding.tvName.text = item.name
            val ctx = binding.root.context
            val primaryText = ThemeColor.resolve(ctx, MaterialR.attr.colorOnSurface, blbl.cat3399.R.color.blbl_text)
            val secondaryText = ThemeColor.resolve(ctx, android.R.attr.textColorSecondary, blbl.cat3399.R.color.blbl_text_secondary)
            if (item.isAll) {
                // A recycled creator image must not replace the local icon after clearing a search.
                ImageLoader.loadInto(binding.ivAvatar, null)
                binding.ivAvatar.setImageResource(blbl.cat3399.R.drawable.ic_all)
                binding.ivAvatar.imageTintList =
                    android.content.res.ColorStateList.valueOf(
                        primaryText,
                    )
            } else {
                binding.ivAvatar.imageTintList = null
                ImageLoader.loadInto(binding.ivAvatar, ImageUrl.avatar(item.avatarUrl))
            }
            binding.vAvatarUpdateDot.isVisible = !item.isAll && item.showRecentUpdateDot
            binding.vSelected.visibility = if (selected) android.view.View.VISIBLE else android.view.View.GONE
            binding.root.isSelected = selected
            binding.tvName.setTextColor(
                if (selected) primaryText else secondaryText,
            )
            val hint = if (item.isAll) blbl.cat3399.R.string.dynamic_hold_all else blbl.cat3399.R.string.dynamic_hold_creator
            val update = if (item.showRecentUpdateDot) ctx.getString(blbl.cat3399.R.string.dynamic_unread) else ""
            binding.root.contentDescription = ctx.getString(hint, item.name, update)
            binding.root.setOnClickListener { onClick(item) }
            binding.root.setOnLongClickListener {
                onHold(item)
                true
            }
        }
    }

    companion object {
        const val MID_ALL: Long = -1L
    }
}
