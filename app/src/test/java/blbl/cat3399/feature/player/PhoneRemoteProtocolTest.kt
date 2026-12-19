package blbl.cat3399.feature.player

import blbl.cat3399.core.net.LanForm
import org.junit.Assert.*
import org.junit.Test

class PhoneRemoteProtocolTest {
    private var now = 500L
    private val pairing = RemotePairing("0102") { now }
    private val key = "a".repeat(32)
    private val host = "192.168.1.30:5000"
    private val peer = "192.168.1.40"
    private var revision = 1
    private var ready = true
    private val approvals = mutableListOf<String>()
    private val sent = mutableListOf<RemoteAction>()

    private fun request(command: String, id: String = key, address: String = peer): String =
        pairing.handle(address, "$id.$command", { approvals.add(it) },
            { RemoteSnapshot(revision, 6000, 90000, true, 1.5f, false, ready) },
            { sent.add(it) })

    private fun approve() {
        assertEquals("wait|0102", request("pair"))
        assertTrue(pairing.approve())
        assertFalse(pairing.approve())
    }

    @Test fun neitherScanNorFirstRequestCanControlTheTv() {
        assertFalse(pairing.approve())
        assertEquals("denied", request("poll"))
        assertEquals("denied", request("1.1.PLAY"))
        assertEquals("wait|0102", request("pair"))
        assertEquals("wait|0102", request("pair"))
        assertEquals("wait|0102", request("1.1.PLAY"))
        assertEquals(listOf("0102"), approvals)
        assertTrue(sent.isEmpty())
    }

    @Test fun rejectsOtherBrowsersEvenOnTheSamePhone() {
        approve()
        assertEquals("denied", request("poll", "b".repeat(32)))
        assertEquals("denied", request("1.1.NEXT", address = "192.168.1.41"))
        assertEquals("denied", request("close", "b".repeat(32)))
        assertEquals("ok|1|6000|90000|1|150|0|1", request("poll"))
        assertEquals("end", request("close"))
        assertTrue(sent.isEmpty())
    }

    @Test fun rejectsDuplicateRapidBlockedAndStaleCommands() {
        approve()
        assertTrue(request("1.1.PAUSE").startsWith("ok|"))
        assertEquals("stale", request("1.1.PAUSE"))
        assertEquals("slow", request("2.1.PLAY"))
        now += 125
        revision++
        assertEquals("stale", request("3.1.NEXT"))
        ready = false
        assertEquals("busy", request("4.2.PLAY"))
        ready = true
        assertEquals("stale", request("4.2.PLAY"))
        assertTrue(request("5.2.seek:777").startsWith("ok|"))
        assertEquals(listOf(RemoteAction.Button.PAUSE, RemoteAction.Seek(777)), sent)
    }

    @Test fun timeoutsCannotBeRenewedByPollingOrApprovingAgain() {
        assertEquals("wait|0102", request("pair"))
        now += RemotePairing.PAIR_MS
        assertFalse(pairing.approve())
        assertEquals("end", request("poll"))
        assertTrue(sent.isEmpty())
    }

    @Test fun activeControlExpiresAfterOneHour() {
        approve()
        now += RemotePairing.SESSION_MS - 1
        assertTrue(request("1.1.rate:125").startsWith("ok"))
        now++
        assertEquals("end", request("2.1.PREV"))
        assertEquals(listOf(RemoteAction.Rate(125)), sent)
    }

    @Test fun commandsAreLimitedToPlaybackAndSafeRanges() {
        for (s in listOf("seek:1001", "seek:-1", "seek:1:3", "rate:900", "rate:bad", "open:link", "push:https://evil.example/x", "push:", "LOGIN", "KEYCODE_BACK")) {
            assertNull(s, RemoteAction.parse(s))
        }
        assertEquals(RemoteAction.Seek(1000), RemoteAction.parse("seek:1000"))
        assertEquals(RemoteAction.Seek(0), RemoteAction.parse("seek:0"))
        assertEquals(RemoteAction.Rate(175), RemoteAction.parse("rate:175"))
        assertEquals(RemoteAction.Button.VOL_UP, RemoteAction.parse("VOL_UP"))
        assertEquals(RemoteAction.Button.VOL_DOWN, RemoteAction.parse("VOL_DOWN"))
        assertEquals(RemoteAction.Button.MUTE, RemoteAction.parse("MUTE"))
        assertEquals(RemoteAction.PushMedia("BV1N2CHzYEkK"), RemoteAction.parse("push:BV1N2CHzYEkK"))
        assertEquals(RemoteAction.PushMedia("https://b23.tv/abc123"), RemoteAction.parse("push:https://b23.tv/abc123"))
    }

    @Test fun browserFormAndProtocolInteroperateWithoutCookiesOrEchoes() {
        val form = LanForm(host, "/test")
        val body = "q=$key.1.1.rate%3A125"
        val parsed = form.read(("POST /test HTTP/1.1\r\nHost: $host\r\nOrigin: http://$host\r\n" +
            "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: ${body.length}\r\n\r\n$body").byteInputStream())
        val text = (parsed as LanForm.Submit).text
        assertEquals("$key.1.1.rate:125", text)
        approve()
        val reply = remoteReply(request(text.removePrefix("$key."))).bytes.toString(Charsets.UTF_8)
        assertTrue(reply.contains("Cache-Control: no-store"))
        assertTrue(reply.contains("frame-ancestors 'none'"))
        assertFalse(reply.contains(key))
        assertFalse(reply.contains("Set-Cookie"))
        assertEquals(RemoteAction.Rate(125), sent.single())
    }
}
