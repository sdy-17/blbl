package blbl.cat3399.core.api

import org.junit.Assert.*
import org.junit.Test

class FavoriteQueryTest {
    @Test
    fun defaultKeepsTheExistingEndpointAndLimits() {
        assertEquals(mapOf("media_id" to "46", "pn" to "1", "ps" to "20", "platform" to "web"),
            FavoriteQuery().parameters(46, 0, 25))
    }

    @Test
    fun folderKeywordAndOrderStayFixedAcrossPages() {
        val query = FavoriteQuery("  入门 & 音乐  ", FavoriteOrder.PUBLISHED)
        val first = query.parameters(81, 1, 20)
        assertEquals("pubtime", first["order"])
        assertEquals("入门 & 音乐", first["keyword"])
        assertEquals("0", first["type"])
        assertEquals(first + ("pn" to "2"), query.parameters(81, 2, 20))
        assertEquals("view", query.copy(order = FavoriteOrder.VIEWS).parameters(81, 2, 20)["order"])
    }
}
