package blbl.cat3399.feature.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class WordStatus { IDLE, LOADING, READY, EMPTY, FAILED }

data class SearchSuggestionItem(
    val keyword: String,
    val isHistory: Boolean = false,
    val status: WordStatus? = null,
    val rank: Int = 0,
) {
    val id get() = if (status != null) "status" else "keyword:" + keyword.trim().lowercase()
    val canRetry get() = status == WordStatus.EMPTY || status == WordStatus.FAILED
}

/** Keep a few successful prefixes in this screen only, so deleting a character needn't hit the network. */
internal class SearchWords(
    private val hot: Boolean = false,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Hit(val values: List<String>, val time: Long)
    private val recent = LinkedHashMap<String, Hit>(8, 0.75f, true)
    private var rememberTerms = true
    private var readyAt: Long? = null
    private val lifetimeMs = if (hot) 10 * 60_000L else 90_000L
    private var job: Job? = null
    private var version = 0L
    private var key: String? = null
    private var words = emptyList<String>()
    var status = WordStatus.IDLE
        private set

    private fun fresh(at: Long?) = at != null && now() - at in 0 until lifetimeMs

    fun expired() = status == WordStatus.READY && !fresh(readyAt)

    fun reset(privateViewing: Boolean) {
        cancel()
        key = null
        words = emptyList()
        readyAt = null
        status = WordStatus.IDLE
        rememberTerms = !privateViewing
        recent.clear()
    }

    fun cancel() {
        version++
        job?.cancel()
        job = null
        if (status == WordStatus.LOADING) status = if (words.isEmpty()) WordStatus.IDLE else WordStatus.READY
    }

    fun load(
        scope: CoroutineScope,
        term: String,
        force: Boolean = false,
        render: () -> Unit,
        fetch: suspend (String) -> List<String>,
    ) {
        val target = if (hot) "" else term.trim()
        if (key == target && (status == WordStatus.LOADING || (!force && status == WordStatus.READY && !expired()))) {
            render()
            return
        }
        cancel()
        val request = version
        if (key != target) {
            words = emptyList()
            readyAt = null
        }
        key = target
        if (!hot && (target.isEmpty() || SearchInput.suppressSuggestions(target))) {
            status = WordStatus.IDLE
            render()
            return
        }
        val cacheKey = if (rememberTerms && !hot && target.length <= 128) target.lowercase() else null
        if (cacheKey != null) {
            val cached = recent[cacheKey]
            if (!force && cached != null && fresh(cached.time)) {
                words = cached.values
                readyAt = cached.time
                status = WordStatus.READY
                render()
                return
            }
            recent.remove(cacheKey)
        }
        status = WordStatus.LOADING
        render()
        job = scope.launch {
            if (!hot && !force) delay(200)
            val result = try {
                withTimeoutOrNull(8_000) { fetch(target) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (request != version) return@launch
            val cleaned = result?.asSequence()?.map(String::trim)?.filter(String::isNotEmpty)
                ?.distinctBy { it.lowercase() }?.take(50)?.toList()
            status = when {
                cleaned == null -> WordStatus.FAILED
                cleaned.isEmpty() -> {
                    if (!hot) words = emptyList()
                    WordStatus.EMPTY
                }
                else -> {
                    words = cleaned
                    val time = now()
                    readyAt = time
                    if (cacheKey != null) {
                        recent[cacheKey] = Hit(cleaned, time)
                        if (recent.size > 6) recent.remove(recent.keys.first())
                    }
                    WordStatus.READY
                }
            }
            render()
        }
    }

    fun rows(history: List<String> = emptyList()): List<SearchSuggestionItem> {
        val found = LinkedHashMap<String, SearchSuggestionItem>()
        fun add(row: SearchSuggestionItem) {
            if (row.keyword.isNotBlank() && row.id !in found) found[row.id] = row
        }
        val label = if (hot) "热搜" else "联想词"
        val message = when (status) {
            WordStatus.FAILED -> "${label}加载失败 · 重试"
            WordStatus.EMPTY -> if (words.isEmpty()) "暂无$label · 刷新" else "$label 暂未更新 · 重试"
            WordStatus.LOADING -> if (words.isEmpty() && history.isEmpty()) "正在加载$label…" else null
            else -> null
        }
        if (message != null) add(SearchSuggestionItem(message, status = status))
        // Keep room above the fold for online matches even with many matching history entries.
        val local = history.map { SearchSuggestionItem(it, isHistory = true) }
        val localById = local.associateBy { it.id }
        local.take(2).forEach(::add)
        for ((index, word) in words.withIndex()) {
            val row = SearchSuggestionItem(word, rank = if (hot) index + 1 else 0)
            add(localById[row.id] ?: row)
        }
        local.drop(2).forEach(::add)
        return found.values.toList()
    }
}
