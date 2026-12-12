package blbl.cat3399.feature.search

import blbl.cat3399.core.net.LanForm
import blbl.cat3399.core.net.samePrivateNetwork
import java.net.InetAddress
import java.net.URLEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneInputFormTest {
    private val host = "192.168.1.13:8181"
    private val form = LanForm(host, "/test-key")

    private fun post(
        body: String,
        origin: String = "http://$host",
        path: String = "/test-key",
        size: Int = body.length,
        extra: String = "",
    ) = form.read(
        ("POST $path HTTP/1.1\r\nHost: $host\r\nOrigin: $origin\r\n" +
            "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: $size\r\n$extra\r\n$body")
            .byteInputStream(),
    )

    @Test fun acceptsSameOriginUtf8AndNeverEchoesText() {
        val query = "搜索 电影 https://www.bilibili.com/video/BV123?a=1&b=2"
        val result = post("q=" + URLEncoder.encode(query, "UTF-8"))
        assertEquals(LanForm.Submit(query), result)
        val response = form.response(result).toString(Charsets.UTF_8)
        assertTrue(response.contains("Cache-Control: no-store"))
        assertFalse(response.contains(query))
        assertFalse(response.contains("<form"))
        assertEquals(LanForm.Show, form.read("GET /test-key HTTP/1.1\r\nHost: $host\r\n\r\n".byteInputStream()))
    }

    @Test fun maxLengthUtf8SearchIncludesTheFormFieldName() {
        val text = "中".repeat(512)
        val body = "q=" + URLEncoder.encode(text, "UTF-8")
        assertEquals(LanForm.Submit(text), post(body))
        assertEquals(LanForm.Reject, post(body + "%E4%B8%AD"))
    }

    @Test fun rejectsUnknownOriginsPathsAndAmbiguousOrTruncatedBodies() {
        assertEquals(LanForm.Reject, post("q=test", origin = "http://192.168.1.14"))
        assertEquals(LanForm.Reject, post("q=test", path = "/other"))
        assertEquals(LanForm.Reject, post("q=test", extra = "Host: $host\r\n"))
        assertEquals(LanForm.Reject, post("q=test", extra = "Transfer-Encoding: chunked\r\n"))
        assertEquals(LanForm.Reject, post("q=test", size = 99))
        assertEquals(LanForm.Reject, post("q=a&q=b"))
        assertEquals(LanForm.Reject, post("q=" + "x".repeat(5000)))
        assertEquals(LanForm.Reject, post("q=x", extra = "X-Test: " + "x".repeat(8192) + "\r\n"))
        assertEquals(LanForm.Invalid, post("q=" + "x".repeat(513)))
        assertEquals(LanForm.Invalid, post("q=+++"))
        assertEquals(LanForm.Invalid, post("q=a%00b"))
        assertEquals(LanForm.Invalid, post("q=%ff"))
        assertEquals(LanForm.Invalid, post("q=%xyz"))
    }

    @Test fun checksActualSubnetIncludingNonByteAlignedPrefixes() {
        fun local(last: Int) = InetAddress.getByAddress(byteArrayOf(10, 1, 1, last.toByte()))
        assertTrue(samePrivateNetwork(local(129), local(200), 25))
        assertFalse(samePrivateNetwork(local(129), local(100), 25))
        assertFalse(samePrivateNetwork(local(129), local(200), 0))
        assertFalse(samePrivateNetwork(local(10), InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)), 1))
    }
}
