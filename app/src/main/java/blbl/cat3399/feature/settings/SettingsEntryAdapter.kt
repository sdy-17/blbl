package blbl.cat3399.feature.settings

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.R
import blbl.cat3399.databinding.ItemSettingEntryBinding

class SettingsEntryAdapter(
    private val onClick: (SettingEntry) -> Unit,
) : RecyclerView.Adapter<SettingsEntryAdapter.Vh>() {
    private var items: List<SettingEntry> = emptyList()

    init {
        setHasStableIds(true)
    }

    fun submit(list: List<SettingEntry>): Boolean {
        val old = items
        if (old == list) return false
        items = list
        if (old.size == list.size && old.indices.all { old[it].id == list[it].id }) {
            old.indices.forEach { if (old[it] != list[it]) notifyItemChanged(it) }
            return true
        }
        val diff =
            DiffUtil.calculateDiff(
                object : DiffUtil.Callback() {
                    override fun getOldListSize(): Int = old.size

                    override fun getNewListSize(): Int = list.size

                    override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                        return old[oldItemPosition].id == list[newItemPosition].id
                    }

                    override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                        return old[oldItemPosition] == list[newItemPosition]
                    }
                },
            )
        diff.dispatchUpdatesTo(this)
        return true
    }

    fun indexOfId(id: SettingId): Int = items.indexOfFirst { it.id == id }

    fun idAt(position: Int): SettingId? = items.getOrNull(position)?.id

    override fun getItemId(position: Int): Long {
        return items[position].id.ordinal.toLong()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Vh {
        val binding = ItemSettingEntryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        val holder = Vh(binding)
        binding.root.setOnClickListener {
            items.getOrNull(holder.bindingAdapterPosition)?.let(onClick)
        }
        return holder
    }

    override fun onBindViewHolder(holder: Vh, position: Int) = holder.bind(items[position])

    override fun getItemCount(): Int = items.size

    class Vh(private val binding: ItemSettingEntryBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: SettingEntry) {
            binding.root.tag = item.id
            binding.tvTitle.text = item.title
            with(binding.tvValue) {
                isVisible = item.checked != null || item.value.isNotBlank()
                isActivated = item.checked == true
                if (item.checked != null) {
                    setBackgroundResource(R.drawable.bg_settings_toggle)
                    setText(if (item.checked) R.string.settings_enabled else R.string.settings_disabled)
                } else {
                    if (background != null) {
                        background = null
                        setPadding(0, 0, 0, 0)
                    }
                    text = item.value
                }
            }
            binding.tvDesc.isVisible = !item.desc.isNullOrBlank()
            binding.tvDesc.text = item.desc
        }
    }
}
