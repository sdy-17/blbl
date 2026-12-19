package blbl.cat3399.core.api

import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.prefs.AppPrefs
import blbl.cat3399.feature.player.CdnHostPreference
import blbl.cat3399.feature.player.buildAiSummaryJumpRows
import blbl.cat3399.feature.player.subtitleCaptionEdgeType
import blbl.cat3399.feature.player.subtitleTextColorArgb
import blbl.cat3399.feature.video.RecommendationRules
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BiliExtrasAndCdnTest {
    @Before
    fun resetCdnState() {
        CdnHostPreference.clear()
    }

    @Test
    fun cdnHostPreferencePrioritizesGoodHostsAndPenalizesFailedOnes() {
        val hosts = listOf("bad.cdn.example", "neutral.cdn.example", "good.cdn.example")
        CdnHostPreference.recordFailure("bad.cdn.example", nowMs = 1_000L)
        CdnHostPreference.recordSuccess("good.cdn.example", nowMs = 2_000L)

        val ordered = CdnHostPreference.prioritize(hosts, hostOf = { it }, nowMs = 3_000L)
        assertEquals(listOf("good.cdn.example", "neutral.cdn.example", "bad.cdn.example"), ordered)

        // After TTL expires, original order is preserved.
        val expired = CdnHostPreference.prioritize(hosts, hostOf = { it }, nowMs = 20L * 60L * 1000L)
        assertEquals(hosts, expired)
    }

    @Test
    fun sponsorBlockCategoriesIncludesJumpscareAndNormalizesScareAlias() {
        assertTrue(SponsorBlockCategories.JUMPSCARE in SponsorBlockCategories.AUTO_SKIP_KEYS)
        assertEquals(SponsorBlockCategories.JUMPSCARE, SponsorBlockCategories.normalizeAutoSkipCategory("scare"))
        assertEquals(SponsorBlockCategories.JUMPSCARE, SponsorBlockCategories.normalizeAutoSkipCategory("jumpscare"))
    }

    @Test
    fun parseAiSummaryAndBuildJumpRowsExtractsOverviewAndTimestamps() {
        val json =
            JSONObject(
                """
                {
                  "code": 0,
                  "data": {
                    "model_result": {
                      "result_type": 2,
                      "summary": "整片总结内容",
                      "outline": [
                        {
                          "title": "开场介绍",
                          "timestamp": 15,
                          "part_outline": [
                            {"content": "背景说明", "timestamp": 25},
                            {"content": "核心演示", "timestamp": 90}
                          ]
                        }
                      ]
                    }
                  }
                }
                """.trimIndent(),
            )
        val summary = BiliExtrasApi.parseAiSummary(json)
        assertNotNull(summary)
        val rows = buildAiSummaryJumpRows(summary!!)
        assertEquals(4, rows.size)
        assertNull(rows[0].timestampMs)
        assertEquals(15_000L, rows[1].timestampMs)
        assertEquals(25_000L, rows[2].timestampMs)
        assertEquals(90_000L, rows[3].timestampMs)
    }

    @Test
    fun parseBlockedMidsAndRecommendationRulesRejectAccountBlockedCreators() {
        val json = JSONObject("""{"code":0,"data":{"list":[{"mid":1001},{"mid":2002}]}}""")
        val mids = BiliExtrasApi.parseBlockedMids(json)
        assertEquals(setOf(1001L, 2002L), mids)

        val rules = RecommendationRules(accountBlockedMids = mids)
        val blockedCard = sampleCard(ownerMid = 1001L)
        val normalCard = sampleCard(ownerMid = 3003L)
        assertFalse(rules.accepts(blockedCard))
        assertTrue(rules.accepts(normalCard))
    }

    @Test
    fun parsePopularCardsParsesValidEntriesAndNormalizesCoverProtocol() {
        val json =
            JSONObject(
                """
                {
                  "code": 0,
                  "data": {
                    "list": [
                      {
                        "bvid": "BV1Test12345",
                        "cid": 123456,
                        "aid": 789,
                        "title": "每周必看测试",
                        "pic": "http://i0.hdslb.com/test.jpg",
                        "duration": 180,
                        "pubdate": 1700000000,
                        "owner": {"mid": 42, "name": "测试UP", "face": "//i0.hdslb.com/face.jpg"},
                        "stat": {"view": 50000, "danmaku": 321}
                      }
                    ]
                  }
                }
                """.trimIndent(),
            )
        val cards = BiliExtrasApi.parsePopularCards(json)
        assertEquals(1, cards.size)
        assertEquals("https://i0.hdslb.com/test.jpg", cards[0].coverUrl)
        assertEquals("https://i0.hdslb.com/face.jpg", cards[0].ownerFace)
        assertEquals(42L, cards[0].ownerMid)
        assertEquals(50000L, cards[0].view)
    }

    @Test
    fun subtitleStyleNormalizationMapsColorsAndEdgeTypes() {
        assertEquals(AppPrefs.SUBTITLE_TEXT_COLOR_YELLOW, AppPrefs.normalizeSubtitleTextColor("YELLOW"))
        assertEquals(AppPrefs.SUBTITLE_TEXT_COLOR_WHITE, AppPrefs.normalizeSubtitleTextColor("unknown"))
        assertEquals(0xFFFFEB85.toInt(), subtitleTextColorArgb(AppPrefs.SUBTITLE_TEXT_COLOR_YELLOW))
        assertEquals(AppPrefs.SUBTITLE_EDGE_DROP_SHADOW, AppPrefs.normalizeSubtitleEdgeType("drop_shadow"))
        assertEquals(AppPrefs.SUBTITLE_EDGE_OUTLINE, AppPrefs.normalizeSubtitleEdgeType("bad"))
        assertTrue(subtitleCaptionEdgeType(AppPrefs.SUBTITLE_EDGE_NONE) == 0)
    }

    private fun sampleCard(ownerMid: Long) =
        VideoCard(
            bvid = "BV1xx411c7mD",
            cid = 1L,
            title = "测试视频",
            coverUrl = "https://example.com/a.jpg",
            durationSec = 120,
            ownerName = "UP",
            ownerFace = null,
            ownerMid = ownerMid,
            view = 1000L,
            danmaku = 10L,
            pubDate = 1700000000L,
            pubDateText = null,
        )
}
