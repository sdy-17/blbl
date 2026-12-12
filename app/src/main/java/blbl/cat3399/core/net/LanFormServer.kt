package blbl.cat3399.core.net

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Locale
import java.util.Timer
import kotlin.concurrent.schedule

/** Only bind to a private interface selected for this one explicitly requested session. */
internal class LanFormServer : Closeable {
    data class Reply(val bytes: ByteArray, val finish: Boolean = false)

    private var server: ServerSocket? = null
    private var activeClient: Socket? = null
    private var expiry: Timer? = null
    private var receiving = false
    @Volatile private var closed = false
    @Volatile private var timedOut = false
    private lateinit var form: LanForm
    private var prefix = 0

    @Synchronized
    fun start(): String {
        if (closed || server != null) throw IOException("局域网会话不可用")
        val address = NetworkInterface.getNetworkInterfaces()?.asSequence()
            ?.filter { nic ->
                val name = nic.name.lowercase(Locale.ROOT)
                LAN_NAMES.any { name.startsWith(it) } && !nic.isLoopback && nic.isUp
            }
            ?.flatMap { it.interfaceAddresses.asSequence() }
            ?.firstOrNull {
                it.address is Inet4Address && it.address.isSiteLocalAddress && it.networkPrefixLength.toInt() in 1..30
            } ?: throw IOException("未找到可用的局域网 IPv4 地址")
        val key = randomLanKey()
        prefix = address.networkPrefixLength.toInt()
        val socket = ServerSocket(0, 4, address.address)
        server = socket
        form = LanForm("${address.address.hostAddress}:${socket.localPort}", "/$key")
        scheduleClose(120_000L)
        return form.url
    }

    @Synchronized
    fun scheduleClose(delayMs: Long): Boolean {
        if (closed || server == null) return false
        expiry?.cancel()
        val timer = Timer("blbl-lan-expiry", true)
        expiry = timer
        timer.schedule(delayMs) {
            synchronized(this@LanFormServer) {
                if (expiry === timer) {
                    timedOut = true
                    this@LanFormServer.close()
                }
            }
        }
        return true
    }

    /** Run on IO. A complete request receives a single response before closing the client. */
    suspend fun serve(handler: suspend (LanForm, LanForm.Request, InetAddress) -> Reply) {
        val listener = synchronized(this) {
            if (timedOut) throw SocketTimeoutException()
            if (closed || receiving) throw IOException("局域网会话已结束或正在接收")
            receiving = true
            server ?: throw IOException("请先开始局域网会话")
        }
        try {
            while (true) {
                listener.accept().use { client ->
                    if (!samePrivateNetwork(listener.inetAddress, client.inetAddress, prefix)) return@use
                    synchronized(this) {
                        if (closed) throw IOException("局域网会话已结束")
                        activeClient = client
                    }
                    try {
                        client.soTimeout = 2_000
                        val request = try {
                            form.read(client.getInputStream().buffered())
                        } catch (_: IOException) {
                            return@use
                        }
                        if (closed) throw IOException("会话已结束")
                        val reply = handler(form, request, client.inetAddress)
                        try {
                            client.getOutputStream().write(reply.bytes)
                        } catch (_: IOException) {
                            // Do not repeat a command if the phone navigated away after submitting.
                        }
                        if (reply.finish && !closed) return
                    } finally {
                        synchronized(this) { activeClient = null }
                    }
                }
            }
        } catch (error: IOException) {
            if (timedOut) throw SocketTimeoutException()
            throw error
        } finally {
            close()
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        expiry?.cancel()
        expiry = null
        runCatching { server?.close() }
        runCatching { activeClient?.close() }
        activeClient = null
        server = null
    }

    private companion object {
        val LAN_NAMES = listOf("wlan", "wifi", "eth", "en", "ap", "br", "swlan", "rndis", "ra")
    }
}

internal fun randomLanKey(): String = ByteArray(16).also { SecureRandom().nextBytes(it) }
    .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

internal fun samePrivateNetwork(local: InetAddress, peer: InetAddress, prefix: Int): Boolean {
    if (local !is Inet4Address || peer !is Inet4Address || prefix !in 1..30) return false
    if (!local.isSiteLocalAddress || !peer.isSiteLocalAddress) return false
    val a = local.address
    val b = peer.address
    for (i in 0 until prefix) {
        val mask = 128 shr (i % 8)
        if (((a[i / 8].toInt() xor b[i / 8].toInt()) and mask) != 0) return false
    }
    return true
}

/** Handles just one request per connection, with no external resources, cookies, redirects, or request log. */
internal class LanForm(private val host: String, val path: String) {
    private val origin = "http://$host"
    val url = origin + path
    sealed interface Request
    object Show : Request
    object Reject : Request
    object Invalid : Request
    data class Submit(val text: String) : Request

    fun read(input: InputStream): Request {
        val deadline = System.nanoTime() + 5_000_000_000L
        var remaining = 8_192
        fun line(): String? {
            val text = StringBuilder()
            while (remaining-- > 0 && System.nanoTime() - deadline < 0) {
                val c = input.read()
                if (c == 13) return if (remaining-- > 0 && input.read() == 10) text.toString() else null
                if (c !in 32..126) return null
                text.append(c.toChar())
            }
            return null
        }
        val request = line()?.split(' ') ?: return Reject
        if (request.size != 3 || request[1] != path || request[2] != "HTTP/1.1") return Reject
        val headers = HashMap<String, String>()
        while (true) {
            val item = line() ?: return Reject
            if (item.isEmpty()) break
            val colon = item.indexOf(':')
            if (colon <= 0 || headers.size >= 64) return Reject
            val name = item.substring(0, colon).lowercase(Locale.ROOT)
            if (name.any { !it.isLetterOrDigit() && it != '-' && it != '_' } || headers.put(name, item.substring(colon + 1).trim()) != null) return Reject
        }
        if (headers["host"] != host || "transfer-encoding" in headers) return Reject
        if (request[0] == "GET") return if ("content-length" !in headers || headers["content-length"] == "0") Show else Reject
        if (request[0] != "POST" || headers["origin"] != origin) return Reject
        if (headers["content-type"]?.substringBefore(';')?.trim() != "application/x-www-form-urlencoded") return Reject
        val size = headers["content-length"]?.takeIf { it.all(Char::isDigit) }?.toIntOrNull() ?: return Reject
        if (size !in 3..(2 + 9 * 512)) return Reject
        val buffer = ByteArray(size)
        var offset = 0
        while (offset < size) {
            if (System.nanoTime() - deadline >= 0) return Reject
            val count = input.read(buffer, offset, size - offset)
            if (count <= 0) return Reject
            offset += count
        }
        val body = buffer.toString(Charsets.US_ASCII)
        if (!body.startsWith("q=") || '&' in body) return Reject
        val query = try {
            URLDecoder.decode(body.substring(2), "UTF-8").trim()
        } catch (_: IllegalArgumentException) {
            return Invalid
        }
        if (query.isEmpty() || query.length > 512 || query.any { it.isISOControl() || it == '\uFFFD' }) return Invalid
        return Submit(query)
    }
}
