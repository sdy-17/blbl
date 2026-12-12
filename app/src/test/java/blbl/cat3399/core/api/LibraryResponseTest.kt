package blbl.cat3399.core.api

import blbl.cat3399.core.model.FavFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LibraryResponseTest {
    @Test fun accountCheckDistinguishesBadNavAndExpiredOrChangedSessions() {
        val owner = "mid:55"
        fun mid(raw: String) = JSONObject(raw).libraryAccountMid(owner)
        assertEquals(55L, mid("""{"code":0,"data":{"isLogin":true,"mid":55}}"""))
        for (raw in listOf("""{"code":-101}""", """{"code":0,"data":{"isLogin":false}}""", """{"code":0,"data":{"mid":66}}""")) {
            assertEquals(-101, assertThrows(BiliApiException::class.java) { mid(raw) }.apiCode)
        }
        assertEquals(-412, assertThrows(BiliApiException::class.java) { mid("""{"code":-412}""") }.apiCode)
        assertThrows(IllegalStateException::class.java) { mid("""{"code":0,"data":{}}""") }
        assertThrows(BiliApiException::class.java) { mid("""{"data":{"mid":55}}""") }
    }

    @Test fun watchLaterRejectsMissingStatusMalformedListsAndInvalidCards() {
        fun read(raw: String) = VideoApi.parseToViewList(JSONObject(raw))
        for (raw in listOf("""{"code":0}""", """{"code":0,"data":null}""", """{"code":0,"data":{}}""",
            """{"code":0,"data":{"list":null,"count":1}}""", """{"code":0,"data":{"list":false,"count":0}}""",
            """{"code":0,"data":{"list":[{}]}}""")) {
            assertThrows(IllegalStateException::class.java) { read(raw) }
        }
        assertThrows(BiliApiException::class.java) { read("""{"data":{"list":[]}}""") }
        assertEquals(-101, assertThrows(BiliApiException::class.java) { read("""{"code":-101}""") }.apiCode)
        for (data in listOf("""{"count":0,"list":null}""", """{"total":0}""", """{"list":[]}""")) {
            assertTrue(read("""{"code":0,"data":$data}""").isEmpty())
        }
        assertEquals("BV100", read("""{"code":0,"data":{"list":[{"bvid":"BV100"}]}}""").single().bvid)
    }

    @Test fun historyRecognizesTerminalNullButNotMissingRowsOrBrokenItems() {
        fun read(raw: String) = BiliApi.parseHistoryPage(JSONObject(raw), BiliApi.HistoryType.ALL)
        for (raw in listOf("{}", """{"list":[{}]}""", """{"list":"bad"}""", """{"list":null,"cursor":{"max":42}}""")) {
            assertThrows(IllegalStateException::class.java) { read(raw) }
        }
        assertTrue(read("""{"list":null,"cursor":{"max":0,"view_at":0}}""").items.isEmpty())
        assertTrue(read("""{"list":null,"total":0}""").items.isEmpty())
    }

    @Test fun searchCanMatchNothingInANonemptyFolderWhileIncompletePagesFail() {
        fun rows(data: String, search: String = "", page: Int = 1) =
            JSONObject(data).folderMediaRows(FavoriteQuery(search), page).length()
        val noMatch = """{"info":{"media_count":8},"medias":null,"has_more":false}"""
        assertEquals(0, rows(noMatch, "未命中"))
        assertEquals(0, rows(noMatch, page = 2))
        assertEquals(0, rows("""{"info":{"media_count":0},"medias":null}"""))
        assertEquals(0, rows("""{"medias":[]}"""))
        assertEquals(1, rows("""{"medias":[{"bvid":"BV1"}],"has_more":true}"""))
        for (raw in listOf("{}", noMatch, """{"medias":"bad","total":0}""", """{"medias":[],"has_more":true}""")) {
            assertThrows(IllegalStateException::class.java) { rows(raw) }
        }
    }

    @Test fun fallbackCoversAreBoundedAndKeepOrderWhenAnIndividualImageFails() = runTest {
        val folders = (1L..8L).map { FavFolder(it, "f$it", if (it == 1L) "existing" else null, if (it == 8L) 0 else 1) }
        val requests = mutableListOf<Long>()
        var active = 0
        var peak = 0
        val result = folders.withFolderCovers { id ->
            requests += id
            peak = maxOf(peak, ++active)
            delay(10L - id)
            active--
            if (id == 3L) error("no cover")
            "cover$id"
        }
        assertEquals((2L..7L).toList(), requests.sorted())
        assertEquals(3, peak)
        assertEquals(folders.map { it.mediaId }, result.map { it.mediaId })
        assertEquals(listOf("existing", "cover2", null, "cover4", "cover5", "cover6", "cover7", null), result.map { it.coverUrl })
    }

    @Test fun coverFallbackDoesNotSwallowCancellation() = runTest {
        val result = runCatching {
            listOf(FavFolder(1L, "a", null, 1)).withFolderCovers { throw CancellationException("cancel") }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
    }
}
