package blbl.cat3399.feature.player.engine

import blbl.cat3399.core.api.video.VideoMediaRequestProfile
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.feature.player.DashAudioKind
import blbl.cat3399.feature.player.DashSegmentBase
import blbl.cat3399.feature.player.DashTrackInfo
import blbl.cat3399.feature.player.Playable
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InputStream
import java.io.IOException
import kotlin.coroutines.resume

/** Normalizes Web/App DASH metadata before it enters the player engine. */
internal object DashPlaybackCatalogResolver {
    suspend fun resolve(playable: Playable.Dash, includeAlternatives: Boolean = true): Playable.Dash {
        val normalized = playable.copy(audioTrackInfo = normalizeAudioTrackInfo(playable.audioTrackInfo, playable.audioKind))
        val missingVideos = normalized.videoRepresentations.count { it.videoTrackInfo.segmentBase == null }
        val missingAudio = normalized.audioTrackInfo.segmentBase == null
        if (missingVideos == 0 && !missingAudio) return normalized

        val startedAtMs = android.os.SystemClock.elapsedRealtime()
        val resolved = resolveIndexes(normalized, includeAlternatives, ::probeCandidates)
        AppLog.i(
            "QualitySwitch",
            "catalog normalized missingVideo=$missingVideos resolvedVideo=${resolved.videoRepresentations.count { it.videoTrackInfo.segmentBase != null }} " +
                "missingAudio=$missingAudio resolvedAudio=${resolved.audioTrackInfo.segmentBase != null} " +
                "costMs=${android.os.SystemClock.elapsedRealtime() - startedAtMs}",
        )
        return resolved
    }

    internal suspend fun resolveIndexes(
        playable: Playable.Dash,
        includeAlternatives: Boolean,
        probe: suspend (List<String>, VideoMediaRequestProfile) -> DashSegmentBase?,
    ): Playable.Dash = coroutineScope {
        val semaphore = Semaphore(MAX_CONCURRENT_PROBES)
        fun probeTrack(urls: List<String>, profile: VideoMediaRequestProfile, timeoutMs: Long) =
            async(start = CoroutineStart.UNDISPATCHED) {
                // Include time spent waiting for a permit and trying alternate URLs in the budget.
                withTimeoutOrNull(timeoutMs) {
                    semaphore.withPermit { probe(urls, profile) }
                }
            }

        val selected = playable.videoRepresentations.firstOrNull {
            it.qn == playable.qn && it.codecid == playable.codecid && it.videoUrl == playable.videoUrl
        }
        val videoProbe = if (playable.videoTrackInfo.segmentBase == null) {
            probeTrack(playable.videoUrlCandidates, playable.videoMediaRequestProfile, SELECTED_PROBE_MS)
        } else null
        val audioProbe = if (playable.audioTrackInfo.segmentBase == null) {
            probeTrack(playable.audioUrlCandidates, playable.audioMediaRequestProfile, SELECTED_PROBE_MS)
        } else null

        // The Ijk manifest only consumes the selected pair. Exo can fall back to a normal
        // source if another representation is not ready in time for seamless switching.
        val alternatives = playable.videoRepresentations.map { video ->
            if (!includeAlternatives || video === selected || video.videoTrackInfo.segmentBase != null) null
            else probeTrack(video.videoUrlCandidates, video.videoMediaRequestProfile, ALTERNATIVE_PROBE_MS)
        }
        val selectedInfo = playable.videoTrackInfo.let { it.copy(segmentBase = it.segmentBase ?: videoProbe?.await()) }
        val audioInfo = playable.audioTrackInfo.let { it.copy(segmentBase = it.segmentBase ?: audioProbe?.await()) }
        val videos = playable.videoRepresentations.mapIndexed { index, video ->
            if (video === selected) video.copy(videoTrackInfo = selectedInfo)
            else {
                val result = alternatives[index]?.await()
                if (result == null) video else video.copy(videoTrackInfo = video.videoTrackInfo.copy(segmentBase = result))
            }
        }
        playable.copy(videoRepresentations = videos, videoTrackInfo = selectedInfo, audioTrackInfo = audioInfo)
    }

    private fun normalizeAudioTrackInfo(trackInfo: DashTrackInfo, audioKind: DashAudioKind): DashTrackInfo {
        val normalizedMimeType = trackInfo.mimeType?.trim()?.takeIf(String::isNotEmpty) ?: "audio/mp4"
        val normalizedCodecs =
            trackInfo.codecs?.trim()?.takeIf(String::isNotEmpty)
                ?: when (audioKind) {
                    DashAudioKind.NORMAL -> "mp4a.40.2"
                    DashAudioKind.DOLBY -> "ec-3"
                    DashAudioKind.FLAC -> "fLaC"
                }
        return trackInfo.copy(mimeType = normalizedMimeType, codecs = normalizedCodecs)
    }

    private suspend fun probeCandidates(
        candidates: List<String>,
        profile: VideoMediaRequestProfile,
    ): DashSegmentBase? {
        val client =
            when (profile) {
                VideoMediaRequestProfile.WEB -> BiliClient.cdnOkHttp
                VideoMediaRequestProfile.APP -> BiliClient.appCdnOkHttp
            }
        candidates.asSequence().map(String::trim).filter(String::isNotBlank).forEach { url ->
            PROBE_BYTE_LIMITS.forEach { byteLimit ->
                probeUrl(client = client, url = url, byteLimit = byteLimit)?.let { return it }
            }
        }
        return null
    }

    private suspend fun probeUrl(client: OkHttpClient, url: String, byteLimit: Int): DashSegmentBase? {
        val request = try {
            Request.Builder()
                .url(url)
                .header("Range", "bytes=0-${byteLimit - 1}")
                .header("Accept-Encoding", "identity")
                .get()
                .build()
        } catch (_: IllegalArgumentException) {
            return null
        }
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            if (!it.isSuccessful) return@use null
                            val body = it.body ?: return@use null
                            parseSegmentBase(readAtMost(body.byteStream(), byteLimit))
                        }
                    } catch (_: IOException) {
                        null
                    }
                    continuation.resume(result)
                }
            })
        }
    }

    private fun readAtMost(input: InputStream, limit: Int): ByteArray {
        val output = ByteArray(limit)
        var offset = 0
        while (offset < limit) {
            val read = input.read(output, offset, limit - offset)
            if (read <= 0) break
            offset += read
        }
        return output.copyOf(offset)
    }

    internal fun parseSegmentBase(bytes: ByteArray): DashSegmentBase? {
        var offset = 0L
        while (offset + 8L <= bytes.size.toLong()) {
            val base = offset.toInt()
            val size32 = readUInt32(bytes, base)
            val type = String(bytes, base + 4, 4, Charsets.US_ASCII)
            val headerSize: Long
            val boxSize: Long
            when (size32) {
                0L -> return null
                1L -> {
                    if (offset + 16L > bytes.size.toLong()) return null
                    headerSize = 16L
                    boxSize = readUInt64(bytes, base + 8)
                }
                else -> {
                    headerSize = 8L
                    boxSize = size32
                }
            }
            if (boxSize < headerSize) return null
            val boxEnd = offset + boxSize
            if (type == "sidx") {
                if (offset <= 0L || boxEnd > bytes.size.toLong()) return null
                return DashSegmentBase(
                    initialization = "0-${offset - 1L}",
                    indexRange = "$offset-${boxEnd - 1L}",
                )
            }
            if (boxEnd <= offset) return null
            offset = boxEnd
        }
        return null
    }

    private fun readUInt32(bytes: ByteArray, offset: Int): Long {
        if (offset < 0 || offset + 4 > bytes.size) return -1L
        return ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)
    }

    private fun readUInt64(bytes: ByteArray, offset: Int): Long {
        if (offset < 0 || offset + 8 > bytes.size) return -1L
        var value = 0L
        repeat(8) { index ->
            val byte = bytes[offset + index].toLong() and 0xFFL
            if (value > (Long.MAX_VALUE ushr 8)) return -1L
            value = (value shl 8) or byte
        }
        return value
    }

    private val PROBE_BYTE_LIMITS = intArrayOf(64 * 1024, 256 * 1024)
    private const val MAX_CONCURRENT_PROBES = 4
    private const val SELECTED_PROBE_MS = 700L
    private const val ALTERNATIVE_PROBE_MS = 200L
}
