package blbl.cat3399.core.prefs

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileSearchTabsTest {
    @Test
    fun preservesMixedOrderButOnlySharesNonSearchTabs() {
        val history = CustomPageTabConfig("my_history")
        val liked = CustomPageTabConfig("my_like")
        val saved = CustomPageTabConfig("search_video_preset", "totalrank:1:4:7:test")
        val live = CustomPageTabConfig("search_live", "stream")
        val layout = CustomPageConfig(true, listOf(history, saved, live, liked))
        val shared = ProfileSearchTabs.shared(layout)
        assertEquals(listOf(history, liked), shared.tabs)
        assertEquals(layout, ProfileSearchTabs.merge(shared, layout))
        val otherProfile = CustomPageConfig(true, listOf(CustomPageTabConfig("search_video", "second")))
        assertEquals(otherProfile.tabs + shared.tabs, ProfileSearchTabs.merge(shared, otherProfile).tabs)
        assertEquals(shared, ProfileSearchTabs.merge(layout, CustomPageConfigStore.empty()))
    }

    @Test
    fun importMergesOnlyPrivateSearchesWithoutDuplicates() {
        val shared = CustomPageTabConfig("home_cinema")
        val saved = CustomPageTabConfig("search_video", "猫")
        val another = CustomPageTabConfig("search_video", "狗")
        val previous = CustomPageConfig(true, listOf(another, shared, saved))
        val imported = CustomPageConfig(false, listOf(saved))
        assertEquals(CustomPageConfig(false, listOf(saved, another)), ProfileSearchTabs.importLayout(imported, previous))
    }

    @Test
    fun removingSharedTabsDoesNotLoseSearchTermsOrReEnableTheCustomPage() {
        val pinned = CustomPageTabConfig("search_bangumi", "abc")
        val previous = CustomPageConfig(true, listOf(CustomPageTabConfig("home_cinema"), pinned))
        assertEquals(CustomPageConfig(false, listOf(pinned)), ProfileSearchTabs.merge(CustomPageConfigStore.empty(), previous))
    }
}
