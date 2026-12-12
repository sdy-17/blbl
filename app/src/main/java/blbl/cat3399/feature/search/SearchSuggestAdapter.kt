package blbl.cat3399.feature.search

import blbl.cat3399.core.ui.replaceRows
import blbl.cat3399.core.ui.stableRowId
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.core.ui.cloneInUserScale
import blbl.cat3399.databinding.ItemSearchSuggestBinding

class SearchSuggestAdapter(
    private val onClick: (String) -> Unit,
    private val onRetry: () -> Unit,
    private val onWordLongClick: (SearchSuggestionItem, Int) -> Boolean,
) : RecyclerView.Adapter<SearchSuggestAdapter.Vh>() {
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
            ItemSearchSuggestBinding.inflate(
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

    class Vh(private val binding: ItemSearchSuggestBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(
            item: SearchSuggestionItem,
            onClick: (String) -> Unit,
            onRetry: () -> Unit,
            onWordLongClick: (SearchSuggestionItem, Int) -> Boolean,
        ) {
            binding.tvKeyword.text = item.keyword
            binding.root.bindWordAction(item, onClick, onRetry) {
                val position = bindingAdapterPosition
                position != RecyclerView.NO_POSITION && onWordLongClick(item, position)
            }
        }
    }
}

internal fun View.bindWordAction(
    item: SearchSuggestionItem, search: (String) -> Unit, retry: () -> Unit, edit: () -> Boolean,
) {
    setOnLongClickListener(if (item.status == null) View.OnLongClickListener { edit() } else null)
    isLongClickable = item.status == null
    contentDescription = when {
        item.status != null -> item.keyword
        item.isHistory -> "搜索记录，${item.keyword}，长按编辑或删除"
        item.rank > 0 -> "热搜第 ${item.rank} 名，${item.keyword}，长按填入搜索框"
        else -> "联想词，${item.keyword}，长按填入搜索框"
    }
    setOnClickListener {
        when {
            item.canRetry -> retry()
            item.status == null -> search(item.keyword)
        }
    }
    isClickable = item.status != WordStatus.LOADING
    accessibilityLiveRegion = if (item.status != null) View.ACCESSIBILITY_LIVE_REGION_POLITE else View.ACCESSIBILITY_LIVE_REGION_NONE
}
