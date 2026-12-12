package blbl.cat3399.core.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImageUrlTest {
    @Test fun coverAndEmoteShareNormalizationWithoutChangingQueries() {
        assertNull(normalizeImageUrl("   "))
        assertEquals("https://i0.hdslb.com/a?x=1", normalizeImageUrl(" //i0.hdslb.com/a?x=1 "))
        assertEquals("https://a.biliimg.com/a", normalizeImageUrl("http://a.biliimg.com/a"))
        assertEquals("http://example.org/a", normalizeImageUrl("http://example.org/a"))
    }

    @Test fun resizeAppliesOnceAndPreservesTheQuery() {
        val original = "//i0.hdslb.com/bfs/face/avatar.png?x=1"
        val resized = ImageUrl.avatar(original)
        assertEquals("https://i0.hdslb.com/bfs/face/avatar.png@80w_80h_1c.webp?x=1", resized)
        assertEquals(resized, ImageUrl.avatar(resized))
        assertEquals("https://example.org/bfs/a", ImageUrl.avatar("https://example.org/bfs/a"))
    }
}
