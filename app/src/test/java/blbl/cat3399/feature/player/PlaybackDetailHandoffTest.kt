package blbl.cat3399.feature.player

import blbl.cat3399.core.api.BiliApiException
import blbl.cat3399.core.api.BiliApiSource
import blbl.cat3399.core.api.video.VideoDetail
import blbl.cat3399.core.api.video.VideoDetailPage
import blbl.cat3399.core.api.video.VideoDetailRequest
import blbl.cat3399.core.api.video.VideoDetailStat
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class PlaybackDetailHandoffTest {
    private val owner = "mid:12"
    private var now = 120_000L
    private val slot = DetailSlot { now }
    // Keep a strong reference, as the production slot intentionally holds only a weak one.
    private val detail = VideoDetail(
        source = BiliApiSource.WEB,
        request = VideoDetailRequest(bvid = "BV1xx411c7mD"),
        aid = 123L,
        bvid = "BV1xx411c7mD",
        cid = 456L,
        title = "测试",
        description = null,
        coverUrl = null,
        tabId = null,
        tabName = null,
        redirectUrl = null,
        owner = null,
        stat = VideoDetailStat(null, null, null, null, null, null),
        pubDateSec = null,
        durationSec = 120L,
        dimension = null,
        pages = listOf(VideoDetailPage(cid = 789L, page = 2, title = "第二部分", durationSec = 60, dimension = null)),
        ugcSeason = null,
        subtitles = emptyList(),
        upFollowed = null,
    )

    @Test fun missingPageLengthNeverUsesAnotherPartToRejectABookmark() {
        val first = detail.pages.single()
        val both = detail.copy(pages = listOf(first, first.copy(cid = 1234L, durationSec = null)))
        val length = resolveCurrentVodDurationMsFromDetail(both, 1234L)
        assertNull(length)
        assertEquals(90_000L, PlaybackStartRequest(explicitMs = 90_000L).requestedPosition(length)?.positionMs)
        assertEquals(60_000L, resolveCurrentVodDurationMsFromDetail(both, first.cid))
        assertNull(resolveCurrentVodDurationMsFromDetail(both, 99L))
    }

    @Test fun singlePartUsesOnlyItsOwnLengthOrTheVideoFallback() {
        val only = detail.pages.single()
        assertNull(resolveCurrentVodDurationMsFromDetail(detail, 99L))
        val noTime = detail.copy(pages = listOf(only.copy(durationSec = null)))
        assertEquals(120_000L, resolveCurrentVodDurationMsFromDetail(noTime, only.cid))
        assertNull(resolveCurrentVodDurationMsFromDetail(noTime.copy(durationSec = Long.MAX_VALUE), only.cid))
    }

    private fun take(
        bvid: String = detail.bvid,
        aid: Long? = null,
        cid: Long? = null,
        profile: String = owner,
        source: BiliApiSource = detail.source,
    ) = slot.take(bvid, aid, cid, profile, source)

    @Test
    fun latestOfferReplacesPreviousAndCanOnlyBeConsumedOnce() {
        assertNull(take())
        slot.offer(detail, owner)
        val replacement = detail.copy(title = "更新后的标题")
        slot.offer(replacement, owner)
        assertSame(replacement, take())
        assertNull(take())
    }

    @Test
    fun competingConsumersCannotReuseOneOffer() {
        val pool = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        try {
            slot.offer(detail, owner)
            val attempts = List(8) {
                pool.submit<Boolean> {
                    start.await()
                    take() === detail
                }
            }
            start.countDown()
            assertEquals(1, attempts.count { it.get(5, TimeUnit.SECONDS) })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun expiresAtExactlyOneMinuteAndRejectsClockRollback() {
        slot.offer(detail, owner)
        now += 59_999
        assertSame(detail, take())
        slot.offer(detail, owner)
        now += 60_000
        assertNull(take())
        now--
        assertNull(take())
        slot.offer(detail, owner)
        now--
        assertNull(take())
    }

    @Test
    fun profileOrApiMismatchConsumesTheSlotWithoutSharingData() {
        for (other in listOf("mid:99", "guest")) {
            slot.offer(detail, owner)
            assertNull(take(profile = other))
            assertNull(take())
        }
        slot.offer(detail, owner)
        assertNull(take(source = BiliApiSource.APP))
        assertNull(take())
        val app = detail.copy(source = BiliApiSource.APP)
        slot.offer(app, owner)
        assertSame(app, take(source = BiliApiSource.APP))
    }

    @Test
    fun acceptsEitherVideoIdAndRequiresEverySuppliedIdToMatch() {
        slot.offer(detail, owner)
        assertSame(detail, take(bvid = "", aid = detail.aid))
        slot.offer(detail, owner)
        assertSame(detail, take(aid = detail.aid))
        slot.offer(detail, owner)
        assertNull(take(bvid = detail.bvid.uppercase(), aid = detail.aid))
        slot.offer(detail, owner)
        assertNull(take(aid = 999L))
        slot.offer(detail, owner)
        assertNull(take(bvid = "  ", cid = detail.cid))
        slot.offer(detail, owner)
        assertNull(take(bvid = "", aid = 0L))
        val withoutAid = detail.copy(aid = null)
        slot.offer(withoutAid, owner)
        assertSame(withoutAid, take())
        slot.offer(withoutAid, owner)
        assertNull(take(aid = detail.aid))
    }

    @Test
    fun acceptsPrimaryOrKnownPartCidButRejectsAnUnrelatedPart() {
        slot.offer(detail, owner)
        assertSame(detail, take(cid = detail.cid))
        slot.offer(detail, owner)
        assertSame(detail, take(cid = detail.pages.single().cid))
        slot.offer(detail, owner)
        assertNull(take(cid = 2L))
        assertNull(take(cid = detail.cid))
    }

    @Test
    fun redirectsAndIncompleteDetailsInvalidateEarlierOffers() {
        val invalid = listOf(
            detail.copy(redirectUrl = "https://example.test/episode"),
            detail.copy(bvid = " "),
            detail.copy(cid = null),
            detail.copy(cid = 0L),
            detail.copy(cid = -1L),
        )
        for (candidate in invalid) {
            slot.offer(detail, owner)
            slot.offer(candidate, owner)
            assertNull(take(bvid = "", aid = detail.aid))
        }
        val blank = detail.copy(redirectUrl = "  ")
        slot.offer(blank, owner)
        assertSame(blank, take())
    }

    @Test
    fun startupProblemsExposeOnlySafeMessagesAndAppropriateRetryActions() {
        val raw = "server-detail https://example.test/path?access_key=private-value"
        val cases = listOf(
            BiliApiException(-404, raw) to StartupProblem.GONE,
            BiliApiException(-101, raw) to StartupProblem.LOGIN,
            BiliApiException(-403, raw) to StartupProblem.DENIED,
            BiliApiException(-500, raw) to StartupProblem.OTHER,
            SocketTimeoutException(raw) to StartupProblem.TIMEOUT,
            UnknownHostException(raw) to StartupProblem.OFFLINE,
            ConnectException(raw) to StartupProblem.OFFLINE,
            IllegalStateException(raw) to StartupProblem.OTHER,
        )
        val retryable = setOf(StartupProblem.TIMEOUT, StartupProblem.OFFLINE, StartupProblem.OTHER)
        for ((error, expected) in cases) {
            val actual = StartupProblem.from(error)
            assertEquals(expected, actual)
            assertEquals(expected in retryable, actual.retry)
            assertTrue(actual.message.isNotBlank())
            for (sensitive in listOf("server-detail", "example.test", "access_key", "private-value")) {
                assertFalse(actual.message.contains(sensitive))
            }
        }
    }
}
