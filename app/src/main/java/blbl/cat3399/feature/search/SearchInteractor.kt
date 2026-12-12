package blbl.cat3399.feature.search

import android.os.SystemClock
import androidx.lifecycle.lifecycleScope
import blbl.cat3399.R
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.paging.PagedGridStateMachine
import blbl.cat3399.core.paging.appliedOrNull
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

class SearchInteractor(
    private val fragment: SearchFragment,
    private val state: SearchState,
) {
    lateinit var renderer: SearchRenderer
    private val pageJobs = arrayOfNulls<Job>(SearchTab.entries.size)
    private var hintJob: Job? = null
    private var hintVersion = 0L

    private fun cancelHint() {
        hintVersion++
        hintJob?.cancel()
        hintJob = null
    }

    fun release() {
        cancelHint()
        for (i in pageJobs.indices) {
            val result = state.resultPage(i)
            result.abort(result.paging.snapshot().generation, failed = false)
            pageJobs[i]?.cancel()
        }
        state.suggestions.cancel()
        state.hot.cancel()
    }

    private fun clearPages(clearKeyword: Boolean) {
        state.discardResultPages(clearKeyword)
        renderer.clearPendingFocusAfterLoadMore()
        for (i in pageJobs.indices) {
            pageJobs[i]?.cancel()
            pageJobs[i] = null
            renderer.clearResultsForTab(i)
        }
    }

    internal fun discardResults() {
        cancelHint()
        state.defaultHint = null
        state.resultsVisible = false
        renderer.showInput()
        clearPages(clearKeyword = true)
        renderer.setRefreshing(false)
        renderer.updateQueryHint()
    }

    fun reloadHistory() {
        val prefs = BiliClient.prefs
        state.history = if (prefs.privateViewing) emptyList() else prefs.searchHistory
    }

    fun renderInputPanelFromState() {
        reloadHistory()
        renderer.updateQueryUi()
        renderSuggestions()
        renderer.updateClearHistoryButton(state.query)
        renderHot()
    }

    fun clearHistory() {
        BiliClient.prefs.clearSearchHistory()
        reloadHistory()
        renderSuggestions()
        renderer.updateClearHistoryButton(state.query)
        renderer.focusFirstKey()
    }

    fun removeHistory(keyword: String, position: Int) {
        BiliClient.prefs.removeSearchHistory(keyword)
        reloadHistory()
        renderSuggestions()
        renderer.updateClearHistoryButton(state.query)
        renderer.focusSuggestionAfterRemoval(position)
    }

    private fun renderSuggestions() {
        renderer.updateMiddleUi(state.suggestions.rows(historyMatches(state.query)))
    }

    private fun renderHot() = renderer.updateHotUi(state.hot.rows())

    fun loadHotAndDefault() {
        loadHot()
        cancelHint()
        val version = hintVersion
        val owner = BiliClient.profileKey()
        val privateViewing = BiliClient.prefs.privateViewing
        hintJob = fragment.viewLifecycleOwner.lifecycleScope.launch {
            val hint = try {
                BiliApi.searchDefaultText()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@launch
            }
            if (version != hintVersion || owner != BiliClient.profileKey() ||
                privateViewing != BiliClient.prefs.privateViewing || fragment.view == null
            ) return@launch
            state.defaultHint = hint
            renderer.updateQueryHint()
        }
    }

    fun loadHot(force: Boolean = false) {
        state.hot.load(fragment.viewLifecycleOwner.lifecycleScope, "", force, ::renderHot) {
            BiliApi.searchHot(limit = 12)
        }
    }

    fun refreshDiscovery() {
        loadHot(force = true)
        scheduleMiddleList(state.query, force = true)
    }

    fun onKeyClicked(key: String) {
        if (renderer.isResultsVisible()) renderer.showInput()
        setQuery(state.query + key)
    }

    fun onKeywordClicked(keyword: String) {
        performSearch(keyword)
    }

    fun onQueryTextChangedFromIme(text: String) {
        val trimmed = text.trim()
        if (state.query == trimmed) {
            renderer.updateQueryAlpha(query = trimmed)
            return
        }
        state.query = trimmed
        renderer.updateQueryAlpha(query = trimmed)
        scheduleMiddleList(trimmed)
    }

    fun setQuery(value: String) {
        val trimmed = value.trim()
        if (state.query == trimmed) return
        state.query = trimmed
        renderer.updateQueryUi()
        scheduleMiddleList(trimmed)
    }

    fun scheduleMiddleList(term: String, force: Boolean = false) {
        renderer.updateClearHistoryButton(term)
        state.suggestions.load(fragment.viewLifecycleOwner.lifecycleScope, term, force, ::renderSuggestions) {
            BiliApi.searchSuggest(it.lowercase())
        }
    }

    fun performSearch(input: String = effectiveKeyword()) {
        if (input.isBlank()) return
        fragment.cancelLinkNavigation()
        renderer.hideImeAndClearQueryFocusIfNeeded()
        val keyword = when (val submission = state.submit(input)) {
            is SearchInput.Media -> return fragment.openVideoLink(submission.target)
            SearchInput.UnsupportedLink -> {
                fragment.context?.let { AppToast.show(it, "暂不支持此链接，请检查地址或输入关键词") }
                return
            }
            is SearchInput.Keyword -> submission.text
        }
        state.suggestions.cancel()
        state.query = keyword

        BiliClient.prefs.addSearchHistory(keyword)
        reloadHistory()
        renderer.updateQueryUi()
        renderer.showResults()
        if (!state.resultPage(state.currentTabIndex).matches(keyForTab(state.currentTabIndex))) {
            renderer.parkResultsFocusForDataSetReset()
            clearPages(clearKeyword = false)
        }

        resetAndLoad()
        renderer.focusSelectedTabAfterShow()
    }

    fun onTabSelected(position: Int) {
        state.currentTabIndex = position
        if (!renderer.isResultsVisible()) return
        renderer.switchTab(position)
        if (!state.resultPage(position).matches(keyForTab(position)) && !state.pagingForTab(position).snapshot().isLoading) {
            resetAndLoad()
        }
    }

    fun onTabReselected(position: Int) {
        state.currentTabIndex = position
        if (!renderer.isResultsVisible()) return
        resetAndLoad()
    }

    fun showSortDialog() {
        val context = fragment.context ?: return
        when (state.tabForIndex(state.currentTabIndex)) {
            SearchTab.Video -> {
                showVideoSearchFilters(context, state.committedQuery, state.videoPreset) { selected ->
                    if (selected != state.videoPreset && fragment.view != null) {
                        state.videoPreset = selected
                        renderer.updateSortUi()
                        resetAndLoad()
                    }
                }
            }

            SearchTab.Bangumi,
            SearchTab.Media,
            -> Unit

            SearchTab.Live -> {
                val items = LiveOrder.entries
                val labels = items.map { context.getString(it.labelRes) }
                val checked = items.indexOf(state.currentLiveOrder).coerceAtLeast(0)
                AppPopup.singleChoice(
                    context = context,
                    title = context.getString(R.string.search_sort_title),
                    items = labels,
                    checkedIndex = checked,
                ) { which, _ ->
                    val picked = items.getOrNull(which) ?: return@singleChoice
                    if (picked != state.currentLiveOrder) {
                        state.currentLiveOrder = picked
                        renderer.updateSortUi()
                        resetAndLoad()
                    }
                }
            }

            SearchTab.User -> {
                val items = UserOrder.entries
                val labels = items.map { context.getString(it.labelRes) }
                val checked = items.indexOf(state.currentUserOrder).coerceAtLeast(0)
                AppPopup.singleChoice(
                    context = context,
                    title = context.getString(R.string.search_sort_title),
                    items = labels,
                    checkedIndex = checked,
                ) { which, _ ->
                    val picked = items.getOrNull(which) ?: return@singleChoice
                    if (picked != state.currentUserOrder) {
                        state.currentUserOrder = picked
                        renderer.updateSortUi()
                        resetAndLoad()
                    }
                }
            }
        }
    }

    private fun keyForTab(index: Int) =
        state.resultKey(index, BiliClient.profileKey(), BiliClient.prefs.privateViewing)

    fun resetAndLoad() {
        if (!renderer.isResultsVisible() || state.committedQuery.isBlank()) return
        state.pendingFocusFirstResultCardAfterRefresh = true
        state.clearPendingResultFocusRequests()
        val tabIndex = state.currentTabIndex
        val keep = state.resultPage(tabIndex).beginRefresh(keyForTab(tabIndex))
        pageJobs[tabIndex]?.cancel()
        if (keep) {
            renderer.restorePendingLoadFocus()
        } else {
            renderer.parkResultsFocusForDataSetReset()
            renderer.clearPendingFocusAfterLoadMore()
            state.clearLoadedForTab(tabIndex)
            state.clearFocusedResultPositionForTab(tabIndex)
            renderer.clearResultsForTab(tabIndex)
            renderer.scrollResultsToTop()
        }
        renderer.setRefreshing(true)
        loadNextPage(isRefresh = true)
    }

    fun loadNextPage(isRefresh: Boolean = false) {
        if (!renderer.isResultsVisible()) return

        val tabIndexAtStart = state.currentTabIndex
        val resultPage = state.resultPage(tabIndexAtStart)
        val key = keyForTab(tabIndexAtStart)
        val keyword = key.keyword
        val tabAtStart = key.tab
        val paging = resultPage.paging

        val startSnap = paging.snapshot()
        if (keyword.isBlank() || startSnap.isLoading || startSnap.endReached) return
        if (!isRefresh && (resultPage.refreshing || !resultPage.matches(key))) return

        val startGen = startSnap.generation
        val startPage = startSnap.nextKey
        val videoOrder = state.videoPreset.order.apiValue
        val videoFilters = if (isRefresh && tabAtStart == SearchTab.Video) state.videoPreset.snapshot() else state.videoFilters
        val liveOrder = state.currentLiveOrder.apiValue
        val userOrder = state.currentUserOrder.apiValue

        val startAt = SystemClock.uptimeMillis()
        AppLog.d("Search", "load start tab=${tabAtStart.name} keywordLength=${keyword.length} page=$startPage t=$startAt")

        pageJobs[tabIndexAtStart] = fragment.viewLifecycleOwner.lifecycleScope.launch {
            try {
                when (tabAtStart) {
                    SearchTab.Video -> {
                        loadPaged(
                            paging = paging,
                            isRefresh = isRefresh,
                            tabIndexAtStart = tabIndexAtStart,
                            fetch = { page ->
                                BiliApi.searchVideo(keyword = keyword, page = page, order = videoOrder, filters = videoFilters)
                            },
                            idOf = { it.bvid },
                            loaded = state.loadedBvids,
                            apply = { items, appliedRefresh ->
                                if (appliedRefresh) state.videoFilters = videoFilters
                                if (appliedRefresh) renderer.videoAdapter.submit(items) else renderer.videoAdapter.append(items)
                            },
                        )
                    }

                    SearchTab.Bangumi -> {
                        loadPaged(
                            paging = paging,
                            isRefresh = isRefresh,
                            tabIndexAtStart = tabIndexAtStart,
                            fetch = { page ->
                                BiliApi.searchMediaBangumi(keyword = keyword, page = page, order = "totalrank")
                            },
                            idOf = { it.seasonId },
                            loaded = state.loadedBangumiSeasonIds,
                            apply = { items, appliedRefresh ->
                                if (appliedRefresh) renderer.bangumiAdapter.submit(items) else renderer.bangumiAdapter.append(items)
                            },
                        )
                    }

                    SearchTab.Media -> {
                        loadPaged(
                            paging = paging,
                            isRefresh = isRefresh,
                            tabIndexAtStart = tabIndexAtStart,
                            fetch = { page ->
                                BiliApi.searchMediaFt(keyword = keyword, page = page, order = "totalrank")
                            },
                            idOf = { it.seasonId },
                            loaded = state.loadedMediaSeasonIds,
                            apply = { items, appliedRefresh ->
                                if (appliedRefresh) renderer.mediaAdapter.submit(items) else renderer.mediaAdapter.append(items)
                            },
                        )
                    }

                    SearchTab.Live -> {
                        loadPaged(
                            paging = paging,
                            isRefresh = isRefresh,
                            tabIndexAtStart = tabIndexAtStart,
                            fetch = { page ->
                                BiliApi.searchLiveRoom(keyword = keyword, page = page, order = liveOrder)
                            },
                            idOf = { it.roomId },
                            loaded = state.loadedRoomIds,
                            apply = { items, appliedRefresh ->
                                if (appliedRefresh) renderer.liveAdapter.submit(items) else renderer.liveAdapter.append(items)
                            },
                        )
                    }

                    SearchTab.User -> {
                        loadPaged(
                            paging = paging,
                            isRefresh = isRefresh,
                            tabIndexAtStart = tabIndexAtStart,
                            fetch = { page ->
                                BiliApi.searchUser(keyword = keyword, page = page, order = userOrder)
                            },
                            idOf = { it.mid },
                            loaded = state.loadedMids,
                            apply = { items, appliedRefresh ->
                                if (appliedRefresh) renderer.userAdapter.submit(items) else renderer.userAdapter.append(items)
                            },
                        )
                    }
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (paging.snapshot().generation != startGen || keyForTab(tabIndexAtStart) != key) return@launch
                AppLog.e("Search", "load failed tab=${tabAtStart.name} page=$startPage error=${t.javaClass.simpleName}")
                if (isRefresh) resultPage.abort(startGen, failed = true)
                if (state.currentTabIndex == tabIndexAtStart && fragment.view != null && renderer.isResultsVisible()) {
                    if (isRefresh) renderer.setRefreshing(false)
                    renderer.onLoadFailed(isRefresh)
                    if (!isRefresh && fragment.isResumed && !fragment.isHidden) {
                        fragment.context?.let { AppToast.show(it, "加载失败，在列表底部向下重试") }
                    }
                }
            } finally {
                if (isRefresh && paging.snapshot().generation == startGen) {
                    resultPage.abort(startGen, failed = false)
                    if (state.currentTabIndex == tabIndexAtStart && fragment.view != null) renderer.setRefreshing(false)
                }
            }
        }
    }

    private suspend fun <Item, Id> loadPaged(
        paging: PagedGridStateMachine<Int>,
        isRefresh: Boolean,
        tabIndexAtStart: Int,
        fetch: suspend (page: Int) -> BiliApi.PagedResult<Item>,
        idOf: (Item) -> Id,
        loaded: MutableSet<Id>,
        apply: (items: List<Item>, isRefresh: Boolean) -> Unit,
    ) {
        val generation = paging.snapshot().generation
        val key = keyForTab(tabIndexAtStart)
        val result = paging.loadNextPage(
            isRefresh = isRefresh,
            fetch = { page ->
                val known = if (isRefresh) emptySet() else loaded
                fetchDistinctSearchPage(page, known, idOf) { next ->
                    val batch = fetch(next)
                    currentCoroutineContext().ensureActive()
                    if (key != keyForTab(tabIndexAtStart) || paging.snapshot().generation != generation) {
                        throw CancellationException("Search context changed")
                    }
                    batch
                }
            },
            reduce = { _, update -> update },
        )
        val applied = result.appliedOrNull() ?: return
        if (!state.resultPage(tabIndexAtStart).commit(key, generation)) return
        // A committed page always belongs to its own adapter, even if another tab is now visible.
        if (applied.isRefresh) {
            loaded.clear()
            state.clearFocusedResultPositionForTab(tabIndexAtStart)
            if (state.currentTabIndex == tabIndexAtStart && renderer.isResultsVisible()) {
                renderer.parkResultsFocusForDataSetReset()
            }
        }
        applied.items.forEach { loaded.add(idOf(it)) }
        apply(applied.items, applied.isRefresh)
        if (state.currentTabIndex == tabIndexAtStart && renderer.isResultsVisible()) {
            renderer.onResultsApplied(isRefresh = applied.isRefresh)
        }
    }

    private fun effectiveKeyword(): String {
        return state.query.ifBlank { state.defaultHint?.trim().orEmpty() }
    }

    private fun historyMatches(term: String, limit: Int = 12): List<String> {
        val history = state.history
        if (history.isEmpty()) return emptyList()
        val t = term.trim()
        val list =
            if (t.isBlank()) {
                history
            } else {
                history.filter { it.contains(t, ignoreCase = true) }
            }
        return list.take(limit)
    }
}
