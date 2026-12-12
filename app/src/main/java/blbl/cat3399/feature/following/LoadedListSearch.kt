package blbl.cat3399.feature.following

import blbl.cat3399.core.model.Following
import blbl.cat3399.core.model.VideoCard

/** Owned by one screen. The query never affects the source list, page cursor or visited IDs. */
internal class LoadedListSearch<T> private constructor(private val matches: (T, String) -> Boolean) {
    private val source = ArrayList<T>()
    private val hits = ArrayList<T>()
    private var words = emptyList<String>()
    var text: String = ""
        private set
    val active get() = words.isNotEmpty()
    val count get() = source.size
    val visible: List<T> get() = if (active) hits else source

    fun search(input: String) {
        text = input.trim()
        words = text.split(whitespace).filter { it.isNotBlank() }
        hits.clear()
        if (active) source.filterTo(hits, ::accept)
    }

    fun append(page: List<T>): List<T> {
        source.addAll(page)
        if (!active) return page
        return page.filter(::accept).also { hits.addAll(it) }
    }

    fun remove(predicate: (T) -> Boolean) {
        source.removeAll(predicate)
        hits.removeAll(predicate)
    }

    fun reset(clearQuery: Boolean = false) {
        source.clear()
        hits.clear()
        if (clearQuery) search("")
    }

    private fun accept(item: T) = words.all { matches(item, it) }

    companion object {
        private val whitespace = Regex("""[\s　]+""")

        private fun matchAuthor(word: String, name: String, mid: Long?): Boolean? {
            if (word.startsWith("@")) return word.length > 1 && name.contains(word.drop(1), ignoreCase = true)
            if (word.startsWith("uid", ignoreCase = true)) {
                val id = word.drop(3).trimStart(':', '：')
                if (id.isNotEmpty() && id.all { it in '0'..'9' }) return mid != null && mid.toString() == id
            }
            return null
        }

        private fun matchesCreator(name: String, mid: Long?, word: String): Boolean =
            name.contains(word, ignoreCase = true) || mid?.toString()?.contains(word) == true

        fun creators() = LoadedListSearch<Following> { item, word ->
            matchAuthor(word, item.name, item.mid)
                ?: (matchesCreator(item.name, item.mid, word) || item.sign?.contains(word, ignoreCase = true) == true)
        }

        fun videos() = LoadedListSearch<VideoCard> { item, word ->
            if (word.startsWith("av", ignoreCase = true) && word.length > 2 && word.drop(2).all { it in '0'..'9' }) {
                item.aid != null && item.aid > 0 && word.drop(2) == item.aid.toString()
            } else {
                matchAuthor(word, item.ownerName, item.ownerMid)
                    ?: (matchesCreator(item.ownerName, item.ownerMid, word) ||
                        item.title.contains(word, ignoreCase = true) || item.bvid.contains(word, ignoreCase = true))
            }
        }
    }
}
