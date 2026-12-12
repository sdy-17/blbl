package blbl.cat3399.core.net

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Dns
import okhttp3.Response
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        runCatching { cancel() }
    }
    enqueue(object : okhttp3.Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { response.close() }
        }
    })
}

/**
 * Consume the body on the OkHttp dispatcher. Retain cancellation until the last byte, including
 * the period after headers arrive where a caller may already have recycled its image view.
 */
internal suspend fun <T> Call.awaitBody(read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : okhttp3.Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!continuation.isActive) return
                        read(it)
                    }
                }
                if (continuation.isActive) continuation.resumeWith(result)
            }
        })
    }

fun ipv4OnlyDns(ipv4OnlyEnabled: () -> Boolean): Dns =
    object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val host = hostname.trim()
            if (host.isBlank()) throw UnknownHostException("hostname is blank")

            val addresses = Dns.SYSTEM.lookup(host)
            if (!ipv4OnlyEnabled()) return addresses

            val ipv4 = ArrayList<InetAddress>(addresses.size)
            for (address in addresses) {
                if (address is Inet4Address) ipv4.add(address)
            }
            if (ipv4.isNotEmpty()) return ipv4
            throw UnknownHostException("No IPv4 address for $host")
        }
    }
