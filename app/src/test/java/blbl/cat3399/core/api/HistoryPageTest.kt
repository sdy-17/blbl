package blbl.cat3399.core.api

import blbl.cat3399.core.api.BiliApi.HistoryType
import blbl.cat3399.core.model.HistoryEntry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryPageTest {
    private val article = """{"history":{"business":"article","oid":40}}"""
    private val video = """{"history":{"business":"archive","bvid":"BV1234"},"duration":200,"progress":40}"""
    private val live = """{"history":{"business":"live","oid":92}}"""
    private val series = """{"history":{"business":"pgc","epid":5,"cid":8}}"""

    private fun parse(list: String, type: HistoryType = HistoryType.ALL, max: Int = 12) =
        BiliApi.parseHistoryPage(JSONObject("""{"cursor":{"max":$max,"business":"article"},"list":[$list]}"""), type)

    @Test fun articleOnlyPageKeepsCursorButRawEmptyPageStops() {
        assertTrue(parse(article).items.isEmpty())
        assertEquals(12L, parse(article).cursor?.max)
        assertNull(parse("").cursor)
        assertNull(parse(article, max = 0).cursor)
    }

    @Test fun typeFilterPreservesOrderAndProgressWithMixedResponse() {
        val list = "$article,$video,$live,$series"
        val mixed = parse(list).items
        assertEquals(3, mixed.size)
        assertEquals(40L, (mixed.first() as HistoryEntry.Video).card.progressSec)
        assertEquals(listOf(mixed.first(), mixed.last()), parse(list, HistoryType.VIDEO).items)
        assertEquals(listOf(mixed[1]), parse(list, HistoryType.LIVE).items)
        assertEquals(92L, (mixed[1] as HistoryEntry.Live).card.roomId)
    }

    @Test fun typeUsesSupportedRequestNames() {
        assertEquals(listOf("all", "archive", "live"), HistoryType.entries.map { it.wireName })
    }
}
