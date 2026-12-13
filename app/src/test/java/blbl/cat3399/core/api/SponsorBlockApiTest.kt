package blbl.cat3399.core.api

import blbl.cat3399.core.prefs.AppPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SponsorBlockApiTest {
    @Test
    fun candidateServerBaseUrls_should_include_fallbacks_for_default_and_promote_preferred() {
        val defaultList =
            SponsorBlockApi.candidateServerBaseUrls(
                configuredBaseUrl = AppPrefs.DEFAULT_PLAYER_AUTO_SKIP_SERVER_BASE_URL,
                forSubmit = false,
            )
        assertEquals(
            listOf(
                "https://bsb.prts.cc",
                "https://bsb.mugendaimewtype.com",
                "https://eo.bsb.9612306.xyz",
                "https://bili.vps-hz2-ali.wzjer.com",
            ),
            defaultList,
        )

        val promoted =
            SponsorBlockApi.candidateServerBaseUrls(
                configuredBaseUrl = AppPrefs.DEFAULT_PLAYER_AUTO_SKIP_SERVER_BASE_URL,
                forSubmit = false,
                preferredDefault = "https://eo.bsb.9612306.xyz",
            )
        assertEquals("https://eo.bsb.9612306.xyz", promoted.first())
        assertEquals(defaultList.toSet(), promoted.toSet())
    }

    @Test
    fun candidateServerBaseUrls_should_use_read_write_primaries_for_submit() {
        val submitList =
            SponsorBlockApi.candidateServerBaseUrls(
                configuredBaseUrl = AppPrefs.DEFAULT_PLAYER_AUTO_SKIP_SERVER_BASE_URL,
                forSubmit = true,
            )
        assertEquals(
            listOf("https://bsb.prts.cc", "https://bsb.mugendaimewtype.com"),
            submitList,
        )
    }

    @Test
    fun candidateServerBaseUrls_should_not_fallback_when_custom_server_is_configured() {
        assertEquals(
            listOf("http://192.168.1.10:8080"),
            SponsorBlockApi.candidateServerBaseUrls("http://192.168.1.10:8080/", forSubmit = false),
        )
        assertEquals(
            listOf("http://192.168.1.10:8080"),
            SponsorBlockApi.candidateServerBaseUrls("http://192.168.1.10:8080/", forSubmit = true),
        )
    }

    @Test
    fun candidateServerBaseUrls_should_migrate_retired_bsbsb_to_default_chain() {
        val migrated = SponsorBlockApi.candidateServerBaseUrls("https://bsbsb.top", forSubmit = false)
        assertEquals("https://bsb.prts.cc", migrated.first())
        assertTrue(migrated.size > 1)
    }

    @Test
    fun isHtmlErrorBody_and_isRetryableHttpCode_should_classify_dead_and_overloaded_nodes() {
        assertTrue(SponsorBlockApi.isHtmlErrorBody("<html><head><title>404 Not Found</title></head></html>"))
        assertTrue(SponsorBlockApi.isHtmlErrorBody("  <!DOCTYPE html><html></html>"))
        assertFalse(SponsorBlockApi.isHtmlErrorBody("Not Found"))
        assertFalse(SponsorBlockApi.isHtmlErrorBody("[]"))
        assertFalse(SponsorBlockApi.isHtmlErrorBody(""))

        assertTrue(SponsorBlockApi.isRetryableHttpCode(429))
        assertTrue(SponsorBlockApi.isRetryableHttpCode(500))
        assertTrue(SponsorBlockApi.isRetryableHttpCode(502))
        assertTrue(SponsorBlockApi.isRetryableHttpCode(504))
        assertFalse(SponsorBlockApi.isRetryableHttpCode(400))
        assertFalse(SponsorBlockApi.isRetryableHttpCode(404))
    }

    @Test
    fun parseSkipSegments_should_parse_re_bsb_response_and_empty_array() {
        val raw =
            """[{"cid":"44349000859","category":"sponsor","actionType":"skip","segment":[70.766,122.601],"UUID":"cdbfe1848cd376e17f0f9fdf513be5bd95d52b467df780ce8c68b4f8ff4a186b7","videoDuration":151,"locked":0,"votes":0,"description":""}]"""
        val segments = SponsorBlockApi.parseSkipSegments(raw)
        assertEquals(1, segments.size)
        val first = segments.first()
        assertEquals(44349000859L, first.cid)
        assertEquals("sponsor", first.category)
        assertEquals("skip", first.actionType)
        assertEquals(70_766L, first.startMs)
        assertEquals(122_601L, first.endMs)
        assertEquals(emptyList<SponsorBlockApi.Segment>(), SponsorBlockApi.parseSkipSegments("[]"))
    }
}
