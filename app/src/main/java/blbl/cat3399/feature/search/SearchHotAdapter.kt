package blbl.cat3399.feature.search

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.drawable.DrawableCompat
import blbl.cat3399.R
import blbl.cat3399.core.ui.replaceRows
import blbl.cat3399.core.ui.stableRowId
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.core.ui.cloneInUserScale
import blbl.cat3399.databinding.ItemSearchHotBinding

class SearchHotAdapter(
    private val onClick: (String) -> Unit,
    private val onRetry: () -> Unit,
    private val onWordLongClick: (SearchSuggestionItem, Int) -> Boolean,
) : RecyclerView.Adapter<SearchHotAdapter.Vh>() {
    private val items = ArrayList<SearchSuggestionItem>()

    init {
        setHasStableIds(true)
    }

    fun invalidateSizing() {
        if (itemCount <= 0) return
        notifyItemRangeChanged(0, itemCount)
    }

    fun submit(list: List<SearchSuggestionItem>) {
        replaceRows(items, list) { it.id }
    }

    override fun getItemId(position: Int): Long = items[position].id.stableRowId()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Vh {
        val binding =
            ItemSearchHotBinding.inflate(
                LayoutInflater.from(parent.context).cloneInUserScale(parent.context),
                parent,
                false,
            )
        return Vh(binding)
    }

    override fun onBindViewHolder(holder: Vh, position: Int) {
        holder.bind(items[position], onClick, onRetry, onWordLongClick)
    }

    override fun getItemCount(): Int = items.size

    class Vh(private val binding: ItemSearchHotBinding) : RecyclerView.ViewHolder(binding.root) {
        private val fire = with(binding.tvKeyword) {
            val side = resources.getDimensionPixelSize(R.dimen.search_hot_icon_size)
            AppCompatResources.getDrawable(context, R.drawable.ic_hot_fire)?.mutate()?.also {
                it.setBounds(0, 0, side, side)
                DrawableCompat.setTintList(it, hintTextColors)
            }
        }

        fun bind(
            item: SearchSuggestionItem, onClick: (String) -> Unit, onRetry: () -> Unit,
            onWordLongClick: (SearchSuggestionItem, Int) -> Boolean,
        ) {
            binding.tvKeyword.apply {
                setCompoundDrawablesRelative(if (item.rank > 0) fire else null, null, null, null)
                text = if (item.rank <= 0) item.keyword else {
                    val rank = item.rank.toString().padStart(2, '0')
                    SpannableStringBuilder(rank).apply {
                        if (item.rank <= 3) setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        append("  ").append(item.keyword)
                    }
                }
            }
            binding.root.bindWordAction(item, onClick, onRetry) {
                val position = bindingAdapterPosition
                position != RecyclerView.NO_POSITION && onWordLongClick(item, position)
            }
        }
    }
}
