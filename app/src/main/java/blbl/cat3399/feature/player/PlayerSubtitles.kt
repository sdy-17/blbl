@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package blbl.cat3399.feature.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.api.video.VideoDetail
import blbl.cat3399.core.api.video.VideoSubtitle
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.feature.player.engine.BlblPlayerEngine
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class SubtitleRequest(
    val media: SubtitleMedia,
    val timeline: PlaybackTimeline,
    val engine: BlblPlayerEngine?,
    val token: Int,
    val language: String,
) {
    fun matches(other: SubtitleRequest): Boolean =
        engine === other.engine && timeline === other.timeline && token == other.token &&
            media == other.media && language == other.language

    fun isCurrent(activity: PlayerActivity): Boolean =
        !activity.isDestroyed && !activity.isFinishing && matches(activity.subtitleRequest())
}

internal fun PlayerActivity.subtitleRequest(bvid: String = currentBvid, cid: Long = currentCid) = SubtitleRequest(
    SubtitleMedia(BiliClient.profileKey(), BiliClient.prefs.apiSource, bvid, cid),
    timeline, player, autoResumeToken, resolvedSubtitleLangCode(),
)

internal data class PreparedSubtitles(
    val items: List<SubtitleItem>,
    val config: MediaItem.SubtitleConfiguration?,
    val retryable: Boolean = false,
    val request: SubtitleRequest? = null,
    val document: SubtitleDocument? = null,
    val needsLogin: Boolean = false,
)

internal fun PlayerActivity.applyPreparedSubtitles(prepared: PreparedSubtitles): Boolean {
    if (prepared.request?.isCurrent(this) == false) return false
    subtitleItems = prepared.items
    subtitleConfig = prepared.config
    subtitleAvailabilityKnown = !prepared.retryable
    subtitleAvailable = prepared.config != null
    binding.danmakuView.invalidate()
    return true
}

internal fun selectSubtitle(items: List<SubtitleItem>, language: String): SubtitleItem? {
    if (language.isBlank() || language.equals("auto", ignoreCase = true)) return items.firstOrNull()
    return items.firstOrNull { it.lan.equals(language, ignoreCase = true) } ?: items.firstOrNull()
}

private fun List<VideoSubtitle>.usableTracks(): List<SubtitleItem> = mapNotNull {
    if (it.url.isBlank()) return@mapNotNull null
    val url = normalizeUrl(it.url).toHttpUrlOrNull() ?: return@mapNotNull null
    val language = it.language.trim().ifBlank { "unknown" }
    SubtitleItem(language, it.languageDoc.trim().ifBlank { language }, url.toString())
}.distinctBy { it.lan.lowercase() }

internal data class SubtitleTracks(
    val items: List<SubtitleItem>,
    val retryable: Boolean = false,
    val needsLogin: Boolean = false,
)

private suspend fun <T> trySubtitleSource(block: suspend () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    // CDN exceptions can contain the full signed URL. Never log the exception or response here.
    null
}

internal class SubtitleRepository {
    private val lock = Mutex()
    private val cache = SubtitleCache()
    private var catalog: Pair<SubtitleMedia, SubtitleTracks>? = null
    private var refreshLinks = false

    suspend fun tracks(
        request: SubtitleRequest,
        detail: VideoDetail,
        aid: Long?,
    ): SubtitleTracks = lock.withLock {
        val media = request.media
        catalog?.takeIf { it.first == media && !refreshLinks }?.let { return@withLock it.second }
        val info = trySubtitleSource {
            // The usual path shares the timeline request. Refresh a failed signed URL only on retry.
            if (refreshLinks || (catalog != null && catalog?.first != media)) {
                BiliApi.videoPlayerInfo(media.bvid, media.cid)
            } else {
                request.timeline.info(media.bvid, media.cid)
            }
        }
        var items = info?.subtitles.orEmpty().usableTracks()
        var retryable = info == null
        val archive = aid?.takeIf { it > 0L } ?: detail.aid?.takeIf { it > 0L }
        if (items.isEmpty() && archive != null) {
            val dm = trySubtitleSource { BiliApi.dmViewSubtitles(aid = archive, cid = media.cid) }
            items = dm.orEmpty().usableTracks()
            if (dm == null) retryable = true
        }
        // The archive's legacy field belongs to its default part, not every episode in the archive.
        if (items.isEmpty() && (detail.cid ?: detail.pages.firstOrNull()?.cid) == media.cid) {
            items = detail.subtitles.usableTracks()
        }
        val result = SubtitleTracks(items, items.isEmpty() && retryable, items.isEmpty() && info?.needLoginSubtitle == true)
        if (!result.retryable) {
            catalog = media to result
            refreshLinks = false
        }
        result
    }

    suspend fun document(directory: File, media: SubtitleMedia, item: SubtitleItem): SubtitleDocument? {
        val document = trySubtitleSource {
            cache.load(directory, media, item) { url, limit ->
                val bytes = BiliClient.getBytes(url, maxBytes = limit)
                check(BiliClient.profileKey() == media.profile && BiliClient.prefs.apiSource == media.source)
                bytes
            }
        }
        if (document == null) lock.withLock {
            if (catalog?.first == media && catalog?.second?.items?.contains(item) == true) refreshLinks = true
        }
        return document
    }
}

internal suspend fun PlayerActivity.prepareSubtitleConfig(
    detail: VideoDetail,
    bvid: String,
    cid: Long,
    aid: Long?,
    trace: PlayerActivity.PlaybackTrace?,
    request: SubtitleRequest = subtitleRequest(bvid, cid),
    language: String = request.language,
): PreparedSubtitles {
    val repository = subtitleBrowser.repository
    trace?.log("subtitle:items:start")
    val tracks = withContext(Dispatchers.IO) { repository.tracks(request, detail, aid) }
    trace?.log("subtitle:items:done", "count=${tracks.items.size}")
    val chosen = selectSubtitle(tracks.items, language)
    if (chosen == null || !request.isCurrent(this)) {
        return PreparedSubtitles(tracks.items, null, tracks.retryable, request, needsLogin = tracks.needsLogin)
    }
    val document = withContext(Dispatchers.IO) {
        repository.document(File(cacheDir, "subtitle-v1"), request.media, chosen)
    }
    currentCoroutineContext().ensureActive()
    if (document == null || !request.isCurrent(this)) {
        return PreparedSubtitles(tracks.items, null, retryable = true, request = request)
    }
    trace?.log("subtitle:ready", "cues=${document.cues.size}")
    val config = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(document.file))
        .setMimeType(MimeTypes.TEXT_VTT)
        .setLanguage(chosen.lan)
        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        .build()
    return PreparedSubtitles(tracks.items, config, request = request, document = document)
}
