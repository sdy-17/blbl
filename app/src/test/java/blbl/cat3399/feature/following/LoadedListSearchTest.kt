package blbl.cat3399.feature.following

import blbl.cat3399.core.model.Following
import blbl.cat3399.core.model.VideoCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoadedListSearchTest {
    private val alice = Following(123, "Alice", null, sign = "手冲咖啡")
    private val bob = Following(1234, "Bob", null, sign = "Alice 的朋友")
    private val video = VideoCard(
        bvid = "BV1AbC", cid = null, title = "手冲咖啡 Vlog", coverUrl = "", durationSec = 26,
        ownerName = "Alice", ownerFace = null, ownerMid = 123, view = null, danmaku = null,
        pubDate = null, pubDateText = null,
    )

    @Test
    fun creatorMatchesNicknameSignatureAndExactUid() {
        val list = LoadedListSearch.creators()
        list.append(listOf(bob, alice))
        list.search("alice")
        assertEquals(listOf(bob, alice), list.visible)
        list.search("  @ALICE  ")
        assertEquals(listOf(alice), list.visible)
        list.search("UID：123")
        assertEquals(listOf(alice), list.visible)
        list.search("123 朋友")
        assertEquals(listOf(bob), list.visible)
        list.search("  ")
        assertFalse(list.active)
        assertEquals(listOf(bob, alice), list.visible)
    }

    @Test
    fun multipleTermsCanMatchAuthorAndTitleWithoutMatchingTitleAsAuthor() {
        val feed = LoadedListSearch.videos()
        val other = video.copy(bvid = "BV2", ownerName = "Bob", ownerMid = null, title = "Alice 咖啡 Vlog")
        feed.append(listOf(video, other))
        feed.search("@alice　咖啡  vlog")
        assertEquals(listOf(video), feed.visible)
        feed.search("bV1AbC uid:123")
        assertEquals(listOf(video), feed.visible)
        feed.search("alice")
        assertEquals(listOf(video, other), feed.visible)
    }

    @Test
    fun avMatchesTheWholeAidWithoutUsingSubstringsOrMissingIds() {
        val feed = LoadedListSearch.videos()
        val exact = video.copy(aid = 123L)
        val longer = video.copy(aid = 1234L, bvid = "BV2", title = "av1234")
        feed.append(listOf(exact, longer, video.copy(title = "av123")))
        feed.search("AV123")
        assertEquals(listOf(exact), feed.visible)
        feed.search("aV1234 @Alice")
        assertEquals(listOf(longer), feed.visible)
        feed.search("av12")
        assertTrue(feed.visible.isEmpty())
    }

    @Test
    fun emptyMatchesDoNotConsumeOrDiscardTheNextPage() {
        val list = LoadedListSearch.creators()
        list.search("coffee")
        assertTrue(list.append(listOf(alice, bob)).isEmpty())
        assertEquals(2, list.count)
        val carol = Following(7, "CoffeeRoaster", null)
        val another = Following(8, "Other", null)
        assertEquals(listOf(carol), list.append(listOf(carol, another)))
        assertEquals(listOf(carol), list.visible)
        list.search("")
        assertEquals(listOf(alice, bob, carol, another), list.visible)
    }

    @Test
    fun dismissalFromAFilteredFeedSurvivesClearing() {
        val feed = LoadedListSearch.videos()
        val second = video.copy(bvid = "BV2", title = "其他")
        feed.append(listOf(video, second))
        feed.search("咖啡")
        feed.remove { it.stableKey() == video.stableKey() }
        assertTrue(feed.visible.isEmpty())
        feed.search("")
        assertEquals(listOf(second), feed.visible)
    }

    @Test
    fun refreshPreservesTheFilterWhileChangingAccountDropsBothDataAndTerms() {
        val list = LoadedListSearch.creators()
        list.append(listOf(alice))
        list.search("手冲")
        list.reset()
        assertTrue(list.active)
        assertTrue(list.append(listOf(bob)).isEmpty())
        list.reset(clearQuery = true)
        assertEquals("", list.text)
        assertFalse(list.active)
        assertEquals(0, list.count)
        assertTrue(list.visible.isEmpty())
        assertEquals(listOf(bob), list.append(listOf(bob)))
    }
}
