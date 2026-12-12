package blbl.cat3399.core.image

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.*
import org.junit.Test

class CoverPolicyTest {
    private val pic = "d".repeat(40) + ".jpg@480w_270h_1c.webp"
    private val url = "https://i1.hdslb.com/bfs/archive/$pic"

    @Test fun includesOnlyPublicUnsignedArtwork() {
        assertTrue(CoverPolicy.eligible(url.toHttpUrl()))
        assertTrue(CoverPolicy.eligible(url.replace("archive", "bangumi/image").toHttpUrl()))
        for (bad in listOf(
            url.replace("archive", "face"), url.replace("archive", "album"),
            url.replace("i1.", "cdn."), url.replace(".com/", ".com.invalid/"),
            url.replace("https:", "http:"), url.replace("i1.", "user:pass@i1."),
            url.replace(".com/", ".com:8080/"), url.replace(pic, "abc.jpg"),
            "$url?expires=1", "$url#fragment",
        )) assertFalse(bad, CoverPolicy.eligible(bad.toHttpUrl()))
    }

    private fun response(
        code: Int = 200, control: String = "public, max-age=30", type: String = "image/webp",
        setCookie: Boolean = false, auth: Boolean = false,
    ): Response {
        val req = Request.Builder().url(url)
        if (auth) req.header("Authorization", "test-only")
        val builder = Response.Builder().protocol(Protocol.HTTP_1_1).code(code).message("Test").request(req.build())
            .header("Content-Type", type).header("Cache-Control", control)
        if (setCookie) builder.header("Set-Cookie", "test=value")
        return builder.build()
    }

    @Test fun rejectsPrivateResponsesPersonalizationRedirectsAndFailures() {
        assertTrue(CoverPolicy.reusable(response()))
        assertFalse(CoverPolicy.reusable(response(301)))
        assertFalse(CoverPolicy.reusable(response(404)))
        assertFalse(CoverPolicy.reusable(response(type = "text/html")))
        assertFalse(CoverPolicy.reusable(response(setCookie = true)))
        assertFalse(CoverPolicy.reusable(response(auth = true)))
        for (flag in listOf("no-store", "private, max-age=600", "no-cache")) {
            assertFalse(CoverPolicy.reusable(response(control = flag)))
        }
    }
}
