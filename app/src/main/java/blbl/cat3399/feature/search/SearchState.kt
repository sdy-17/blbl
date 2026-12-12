package blbl.cat3399.feature.search

import blbl.cat3399.core.paging.PagedGridStateMachine

class SearchState {
    var defaultHint: String? = null
    var query: String = ""

    // The text being edited can differ from the search backing the current pages and playlist.
    var committedQuery: String = ""
        private set

    internal fun submit(input: String): SearchInput {
        val text = input.trim()
        SharedMedia.parse(text)?.let { return SearchInput.Media(it) }
        if (SearchInput.looksLikeLink(text)) return SearchInput.UnsupportedLink
        committedQuery = text
        return SearchInput.Keyword(text)
    }

    var history: List<String> = emptyList()
    internal val suggestions = SearchWords()
    internal val hot = SearchWords(hot = true)
    var resultsVisible: Boolean = false

    var ignoreQueryTextChanges: Boolean = false

    var lastFocusedKeyPos: Int = 0
    var lastFocusedSuggestPos: Int = 0

    var lastAppliedUiScale: Float? = null

    var currentTabIndex: Int = SearchTab.Video.index

    var videoPreset = VideoSearchPreset()
    var videoFilters = videoPreset.snapshot()
    var currentLiveOrder: LiveOrder = LiveOrder.Online
    var currentUserOrder: UserOrder = UserOrder.Default

    var pendingFocusFirstResultCardFromTab: Boolean = false
    var pendingFocusResultCardFromContentSwitch: Boolean = false
    var pendingFocusFirstResultCardAfterRefresh: Boolean = false
    var pendingRestoreMediaPos: Int? = null

    private val resultPages = Array(SearchTab.entries.size) { SearchResultPage() }

    internal fun resultPage(index: Int) = resultPages[index]

    internal fun resultKey(index: Int, profile: String, privateViewing: Boolean): SearchResultKey {
        val tab = tabForIndex(index)
        return SearchResultKey(
            profile, privateViewing, committedQuery, tab,
            video = videoPreset.takeIf { tab == SearchTab.Video },
            live = currentLiveOrder.takeIf { tab == SearchTab.Live },
            user = currentUserOrder.takeIf { tab == SearchTab.User },
        )
    }

    fun setRefreshing(index: Int, refreshing: Boolean) {
        resultPages[index].refreshing = refreshing
    }

    fun isRefreshing(index: Int) = resultPages[index].refreshing

    private val lastFocusedResultPositions: IntArray = IntArray(SearchTab.entries.size) { -1 }

    val loadedBvids: HashSet<String> = HashSet()
    val loadedBangumiSeasonIds: HashSet<Long> = HashSet()
    val loadedMediaSeasonIds: HashSet<Long> = HashSet()
    val loadedRoomIds: HashSet<Long> = HashSet()
    val loadedMids: HashSet<Long> = HashSet()

    val videoPaging get() = pagingForTab(SearchTab.Video.index)
    val bangumiPaging get() = pagingForTab(SearchTab.Bangumi.index)
    val mediaPaging get() = pagingForTab(SearchTab.Media.index)
    val livePaging get() = pagingForTab(SearchTab.Live.index)
    val userPaging get() = pagingForTab(SearchTab.User.index)

    fun tabForIndex(index: Int): SearchTab = SearchTab.forIndex(index)

    fun pagingForTab(index: Int): PagedGridStateMachine<Int> = resultPages[tabForIndex(index).index].paging

    fun hasMemoryForTab(index: Int): Boolean = resultPages.getOrNull(index)?.hasMemory == true

    internal fun discardResultPages(clearKeyword: Boolean) {
        if (clearKeyword) committedQuery = ""
        pendingRestoreMediaPos = null
        pendingFocusFirstResultCardAfterRefresh = false
        clearAllFocusedResultPositions()
        clearPendingResultFocusRequests()
        for (i in resultPages.indices) {
            resultPages[i].reset()
            clearLoadedForTab(i)
        }
    }

    fun focusedResultPositionForTab(index: Int): Int? {
        if (index !in lastFocusedResultPositions.indices) return null
        val pos = lastFocusedResultPositions[index]
        return pos.takeIf { it >= 0 }
    }

    fun rememberFocusedResultPosition(index: Int, position: Int) {
        if (index !in lastFocusedResultPositions.indices) return
        lastFocusedResultPositions[index] = position.coerceAtLeast(0)
    }

    fun clearFocusedResultPositionForTab(index: Int) {
        if (index !in lastFocusedResultPositions.indices) return
        lastFocusedResultPositions[index] = -1
    }

    fun clearAllFocusedResultPositions() {
        lastFocusedResultPositions.fill(-1)
    }

    fun hasPendingResultFocusRequest(): Boolean {
        return pendingFocusFirstResultCardFromTab || pendingFocusResultCardFromContentSwitch
    }

    fun clearPendingResultFocusRequests() {
        pendingFocusFirstResultCardFromTab = false
        pendingFocusResultCardFromContentSwitch = false
    }

    fun clearLoadedForTab(index: Int) {
        when (tabForIndex(index)) {
            SearchTab.Video -> loadedBvids.clear()
            SearchTab.Bangumi -> loadedBangumiSeasonIds.clear()
            SearchTab.Media -> loadedMediaSeasonIds.clear()
            SearchTab.Live -> loadedRoomIds.clear()
            SearchTab.User -> loadedMids.clear()
        }
    }
}
