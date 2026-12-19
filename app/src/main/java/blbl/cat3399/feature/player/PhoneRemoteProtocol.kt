package blbl.cat3399.feature.player

import blbl.cat3399.core.net.LanFormServer
import blbl.cat3399.feature.search.SharedMedia

/** Strict playback, volume, and validated Bilibili media-link push commands only. */
internal sealed interface RemoteAction {
    enum class Button : RemoteAction {
        PLAY, PAUSE, PREV, NEXT, BACK10, FORWARD10, FORWARD30, REPLAY, DANMAKU,
        VOL_UP, VOL_DOWN, MUTE,
    }
    data class Seek(val permille: Int) : RemoteAction
    data class Rate(val percent: Int) : RemoteAction
    data class PushMedia(val rawText: String) : RemoteAction

    companion object {
        private const val MAX_PUSH_LENGTH = 240

        fun parse(raw: String): RemoteAction? {
            if (raw.startsWith("push:")) {
                val text = raw.removePrefix("push:").trim()
                if (text.isEmpty() || text.length > MAX_PUSH_LENGTH) return null
                return if (SharedMedia.parse(text) != null) PushMedia(text) else null
            }
            val number = raw.substringAfter(':', "").toIntOrNull()
            return when {
                raw.startsWith("seek:") && number != null && number in 0..1000 -> Seek(number)
                raw.startsWith("rate:") && number != null && number in listOf(50, 75, 100, 125, 150, 175, 200) -> Rate(number)
                else -> Button.entries.firstOrNull { it.name == raw }
            }
        }
    }
}

/** The only data sent back to an approved phone. No titles, history, user IDs, media IDs or stream URLs. */
internal data class RemoteSnapshot(
    val revision: Int,
    val positionMs: Long,
    val durationMs: Long,
    val playing: Boolean,
    val speed: Float,
    val danmaku: Boolean,
    val ready: Boolean,
) {
    fun encode() = listOf(
        "ok", revision, positionMs.coerceAtLeast(0L), durationMs.coerceAtLeast(0L),
        if (playing) 1 else 0, (speed * 100).toInt(), if (danmaku) 1 else 0, if (ready) 1 else 0,
    ).joinToString("|")
}

/** State is owned by the activity's main thread. Each scan has an independent identifier. */
internal class RemotePairing(
    private val challenge: String,
    private val now: () -> Long,
) {
    private var key: String? = null
    private var address: String? = null
    private var lastSeq = 0L
    private var lastAction: Long? = null
    private var deadline = now() + PAIR_MS
    var connected = false
        private set

    val expired get() = now() >= deadline

    fun approve(): Boolean {
        if (expired || key == null || connected) return false
        connected = true
        deadline = now() + SESSION_MS
        return true
    }

    fun handle(
        peer: String, payload: String, requestApproval: (String) -> Unit,
        snapshot: () -> RemoteSnapshot, apply: (RemoteAction) -> Unit,
    ): String {
        if (expired) return "end"
        val parts = payload.split('.', limit = 4)
        val id = parts.first()
        if (id.length != 32 || !id.all { it in '0'..'9' || it in 'a'..'f' }) return "denied"
        if (parts.size == 2 && parts[1] == "pair" && key == null) {
            key = id
            address = peer
            requestApproval(challenge)
        }
        if (key != id || peer != address) return "denied"
        if (parts.size == 2 && parts[1] == "close") return "end"
        if (!connected) return "wait|$challenge"
        if (parts.size == 2 && (parts[1] == "poll" || parts[1] == "pair")) return snapshot().encode()
        if (parts.size != 4) return "invalid"
        val sequence = parts[1].toLongOrNull() ?: return "invalid"
        val revision = parts[2].toIntOrNull() ?: return "invalid"
        val action = RemoteAction.parse(parts[3]) ?: return "invalid"
        if (sequence <= lastSeq) return "stale"
        lastSeq = sequence
        val state = snapshot()
        if (!state.ready) return "busy"
        if (state.revision != revision) return "stale"
        val time = now()
        if (lastAction?.let { time - it < 120L } == true) return "slow"
        lastAction = time
        apply(action)
        return snapshot().encode()
    }

    companion object {
        const val PAIR_MS = 120_000L
        const val SESSION_MS = 60 * 60_000L
    }
}

internal fun remoteReply(
    body: String,
    nonce: String? = null,
    finish: Boolean = false,
): LanFormServer.Reply {
    val html = nonce != null
    val bytes = body.toByteArray(Charsets.UTF_8)
    val status = if (body == "denied") "404 Not Found" else "200 OK"
    val type = if (html) "text/html" else "text/plain"
    val script = if (html) "'nonce-$nonce'" else "'none'"
    val headers = listOf(
        "HTTP/1.1 $status", "Content-Type: $type; charset=utf-8", "Content-Length: ${bytes.size}",
        "Connection: close", "Cache-Control: no-store", "Referrer-Policy: same-origin",
        "X-Content-Type-Options: nosniff", "X-Frame-Options: DENY",
        "Content-Security-Policy: default-src 'none'; base-uri 'none'; script-src $script; connect-src 'self'; style-src 'unsafe-inline'; form-action 'none'; frame-ancestors 'none'",
    ).joinToString("\r\n", postfix = "\r\n\r\n")
    return LanFormServer.Reply(headers.toByteArray(Charsets.US_ASCII) + bytes, finish)
}
