package blbl.cat3399.core.net

import java.io.IOException
import okhttp3.ResponseBody

/** Applies to the decoded HTTP body too, including gzip and chunked responses. */
internal fun ResponseBody.readLimited(maxBytes: Int): ByteArray {
    require(maxBytes > 0)
    val size = contentLength()
    if (size > maxBytes) throw IOException("Response exceeds size limit")
    val source = source()
    if (source.request(maxBytes.toLong() + 1)) throw IOException("Response exceeds size limit")
    val bytes = source.readByteArray()
    if (size >= 0 && size != bytes.size.toLong()) throw IOException("Incomplete response")
    return bytes
}
