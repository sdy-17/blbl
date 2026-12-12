package blbl.cat3399.feature.video.comment

import blbl.cat3399.core.note.NoteImageRepository
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCommentPagingTest {
    private fun comment(id: Int) = checkNotNull(
        parseVideoCommentReplyItem(JSONObject().put("rpid", id), 18, null, false, 0L),
    )

    private fun rootPage(vararg ids: Int) = VideoCommentRootPage(5, ids.map(::comment))

    @Test fun overlappingPagesOnlyAppendNewCommentsAndIgnoreLatePages() {
        val state = VideoCommentRootPagingState()
        state.replace(rootPage(1, 2, 1))
        assertEquals(listOf(1L, 2L), state.items.map { it.rpid })
        assertTrue(state.append(3, rootPage(5)).isEmpty())
        assertEquals(1, state.page)
        assertEquals(listOf(3L), state.append(2, rootPage(2, 3, 3)).map { it.rpid })
        assertTrue(state.append(2, rootPage(4)).isEmpty())
        assertFalse(state.endReached)
        assertEquals(2, state.append(3, rootPage(3, 4, 5)).size)
        assertTrue(state.endReached)
        state.beginReload()
        state.replace(rootPage(5, 4))
        assertEquals(listOf(5L, 4L), state.items.map { it.rpid })
    }

    @Test fun duplicateOnlyPagePreservesNextPageAndEmptyResponseStops() {
        val state = VideoCommentRootPagingState()
        state.replace(rootPage(1, 2))
        assertTrue(state.append(2, rootPage(2, 1)).isEmpty())
        assertFalse(state.endReached)
        assertEquals(1, state.append(3, rootPage(2, 3)).size)
        assertTrue(state.append(4, rootPage()).isEmpty())
        assertTrue(state.endReached)
    }

    @Test fun threadDoesNotCountParentTwiceAndRestoresOriginalFocus() {
        val state = VideoCommentThreadPagingState()
        state.open(10L)
        val root = comment(10).copy(isThreadRoot = true)
        state.replace(VideoCommentThreadPage(2, root, listOf(comment(10), comment(11))))
        assertEquals(2, state.items.size)
        assertFalse(state.endReached)
        assertEquals(listOf(comment(12)), state.append(2, listOf(comment(11), comment(12))))
        assertTrue(state.endReached)
        state.clearRoot()
        assertEquals(10L, state.consumeReturnFocusRpid())
        assertEquals(0L, state.consumeReturnFocusRpid())
        state.beginReload()
        state.replace(VideoCommentThreadPage(1, null, listOf(comment(12))))
        assertTrue(state.endReached)
    }

    @Test fun notePicturesKeepOrderAndSkipDuplicatesAndMalformedSchemes() {
        val content = listOf("//example.org/1", "https://example.org/1", "httpbroken", "https://example.org/2",
            "https://example.org/3").joinToString(",", "[", "]") {
            """{"insert":{"imageUpload":{"url":"$it","width":20,"height":0}}}"""
        }
        val images = NoteImageRepository.extractFirstImagesFromContent(content, 2)
        assertEquals(listOf("https://example.org/1", "https://example.org/2"), images.map { it.url })
        assertTrue(images.all { it.width == 20 && it.height == null })
    }
}
