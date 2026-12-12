package blbl.cat3399.feature.settings

import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.databinding.ItemSettingsLeftBinding

class SettingsLeftAdapter(
    private val items: List<String>,
    private val onClick: (Int) -> Unit,
) : RecyclerView.Adapter<SettingsLeftAdapter.Vh>() {
    private var selected = 0

    init {
        setHasStableIds(true)
    }

    fun setSelected(position: Int) {
        if (position !in items.indices || position == selected) return
        val oldSelected = selected
        selected = position
        if (oldSelected in items.indices) notifyItemChanged(oldSelected)
        notifyItemChanged(position)
    }

    override fun getItemId(position: Int): Long {
        return position.toLong()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Vh {
        val binding = ItemSettingsLeftBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Vh(binding, onClick)
    }

    override fun onBindViewHolder(holder: Vh, position: Int) {
        holder.bind(items[position], position == selected)
    }

    override fun getItemCount(): Int = items.size

    class Vh(private val binding: ItemSettingsLeftBinding, onClick: (Int) -> Unit) : RecyclerView.ViewHolder(binding.root) {
        init {
            binding.root.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) onClick(position)
            }
        }

        fun bind(text: String, selected: Boolean) {
            binding.tvTitle.text = text
            binding.root.isSelected = selected
            binding.tvTitle.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
    }
}
