package blbl.cat3399.core.prefs

/** Share navigation across profiles while keeping search terms in the profile's private store. */
internal object ProfileSearchTabs {
    private fun isSearch(tab: CustomPageTabConfig) = tab.sourceType.startsWith("search_")

    fun shared(config: CustomPageConfig): CustomPageConfig =
        config.copy(tabs = config.tabs.filterNot(::isSearch))

    fun importLayout(incoming: CustomPageConfig, previous: CustomPageConfig): CustomPageConfig =
        CustomPageConfigStore.normalize(incoming.copy(tabs = incoming.tabs + previous.tabs.filter(::isSearch)))

    fun merge(shared: CustomPageConfig, savedLayout: CustomPageConfig): CustomPageConfig {
        val tabs = shared.tabs.filterNot(::isSearch).toMutableList()
        savedLayout.tabs.forEachIndexed { index, tab ->
            if (isSearch(tab)) tabs.add(index.coerceAtMost(tabs.size), tab)
        }
        return shared.copy(tabs = tabs)
    }
}
