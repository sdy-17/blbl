package blbl.cat3399.core.ui

import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView

/**
 * Use range changes for a load/reset and for lists with the same identities.
 * Limit diff work for large replacements on the UI thread, especially random order.
 */
internal fun <T> RecyclerView.Adapter<*>.replaceRows(
    current: ArrayList<T>,
    next: List<T>,
    forceRebind: Boolean = false,
    onReplaced: () -> Unit = {},
    key: (T) -> Any,
) {
    val previousSize = current.size
    if (previousSize == 0 || next.isEmpty()) {
        current.clear()
        current.addAll(next)
        onReplaced()
        if (previousSize > 0) notifyItemRangeRemoved(0, previousSize)
        if (current.isNotEmpty()) notifyItemRangeInserted(0, current.size)
        return
    }
    if (previousSize == next.size && current.indices.all { key(current[it]) == key(next[it]) }) {
        val updates = if (forceRebind) listOf(current.indices) else changedRanges(current, next)
        current.clear()
        current.addAll(next)
        onReplaced()
        for (range in updates) notifyItemRangeChanged(range.first, range.last - range.first + 1)
        return
    }

    if (previousSize + next.size > 600) {
        current.clear()
        current.addAll(next)
        onReplaced()
        notifyItemRangeRemoved(0, previousSize)
        notifyItemRangeInserted(0, current.size)
        return
    }
    val before = current.map(key)
    val after = next.map(key)
    val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
        override fun getOldListSize() = before.size
        override fun getNewListSize() = after.size
        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
            before[oldItemPosition] == after[newItemPosition]
        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
            !forceRebind && current[oldItemPosition] == next[newItemPosition]
    }, false)
    current.clear()
    current.addAll(next)
    onReplaced()
    diff.dispatchUpdatesTo(this)
}

internal fun <T> changedRanges(current: List<T>, next: List<T>): List<IntRange> = buildList {
    require(current.size == next.size)
    var start = -1
    for (position in current.indices) {
        if (current[position] != next[position]) {
            if (start == -1) start = position
        } else if (start != -1) {
            add(start until position)
            start = -1
        }
    }
    if (start != -1) add(start until next.size)
}

// RecyclerView accepts 64-bit stable IDs. Avoid collapsing different BV codes into a 32-bit hash.
internal fun String.stableRowId(): Long {
    var hash = -3750763034362895579L
    for (c in this) hash = (hash xor c.code.toLong()) * 1099511628211L
    return if (hash == -1L) Long.MIN_VALUE else hash
}
