package blbl.cat3399.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OrderedVisibleTabsTest {
    private val all = listOf("recommend", "continue", "popular", "weekly", "precious", "ranking", "bangumi", "cinema")

    @Test
    fun resolvePreservesCustomOrderAndDeduplicates() {
        val resolved =
            OrderedVisibleTabs.resolve(
                all = all,
                selectedKeys = listOf("ranking", "recommend", "unknown", "ranking", "cinema"),
            ) { it }
        assertEquals(listOf("ranking", "recommend", "cinema"), resolved)
    }

    @Test
    fun resolveFallsBackWhenEmptyOrAllInvalid() {
        assertEquals(all, OrderedVisibleTabs.resolve(all = all, selectedKeys = emptyList()) { it })
        assertEquals(all, OrderedVisibleTabs.resolve(all = all, selectedKeys = listOf("missing")) { it })
    }

    @Test
    fun moveHideAndShowRespectBoundsAndKeepAtLeastOne() {
        val visible = listOf("recommend", "popular", "weekly")
        assertEquals(listOf("weekly", "recommend", "popular"), OrderedVisibleTabs.move(visible, "weekly", 0))
        assertEquals(listOf("recommend", "weekly", "popular"), OrderedVisibleTabs.move(visible, "weekly", 1))
        assertEquals(listOf("recommend", "weekly"), OrderedVisibleTabs.hide(visible, "popular"))
        assertNull(OrderedVisibleTabs.hide(listOf("recommend"), "recommend"))
        assertEquals(listOf("recommend", "popular", "weekly", "cinema"), OrderedVisibleTabs.show(visible, "cinema"))
        assertEquals(visible, OrderedVisibleTabs.show(visible, "popular"))
    }
}
