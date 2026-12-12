package blbl.cat3399.feature.player

import android.os.SystemClock
import blbl.cat3399.core.api.BiliApiException
import blbl.cat3399.core.api.BiliApiSource
import blbl.cat3399.core.api.video.VideoDetail
import blbl.cat3399.core.net.BiliClient
import java.lang.ref.WeakReference
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Reuse one recent detail response, never the stream URLs or playback permissions. */
internal object PlaybackDetailHandoff {
    private val slot = DetailSlot(SystemClock::elapsedRealtime)

    fun offer(detail: VideoDetail, owner: String) {
        if (owner == BiliClient.profileKey()) slot.offer(detail, owner)
    }

    fun take(bvid: String, aid: Long?, cid: Long?): VideoDetail? = slot.take(
        bvid, aid, cid, BiliClient.profileKey(), BiliApiSource.fromPrefValue(BiliClient.prefs.apiSource),
    )
}

internal class DetailSlot(private val now: () -> Long) {
    private data class Entry(val detail: WeakReference<VideoDetail>, val owner: String, val at: Long)
    private var entry: Entry? = null

    @Synchronized fun offer(detail: VideoDetail, owner: String) {
        entry = if (detail.redirectUrl.isNullOrBlank() && detail.bvid.isNotBlank() && (detail.cid ?: 0L) > 0) {
            Entry(WeakReference(detail), owner, now())
        } else null
    }

    @Synchronized fun take(
        bvid: String, aid: Long?, cid: Long?, owner: String, source: BiliApiSource,
    ): VideoDetail? {
        val saved = entry ?: return null
        entry = null
        if (saved.owner != owner || now() - saved.at !in 0 until 60_000L) return null
        val detail = saved.detail.get() ?: return null
        if (source != detail.source) return null
        if (bvid.isBlank() && (aid ?: 0L) <= 0) return null
        if (bvid.isNotBlank() && detail.bvid != bvid) return null
        if (aid != null && detail.aid != aid) return null
        if (cid != null && detail.cid != cid && detail.pages.none { it.cid == cid }) return null
        return detail
    }
}

internal enum class StartupProblem(val message: String, val retry: Boolean) {
    GONE("当前视频已失效或暂时不可用", false),
    LOGIN("请登录后再播放这个视频", false),
    DENIED("当前账号暂无此视频的播放权限", false),
    TIMEOUT("加载超时，请检查网络后重试", true),
    OFFLINE("暂时无法连接播放服务，请检查网络后重试", true),
    OTHER("加载播放信息失败，可以重试或返回列表", true);

    companion object {
        fun from(error: Throwable): StartupProblem = when (error) {
            is BiliApiException -> when (error.apiCode) {
                -404 -> GONE
                -101 -> LOGIN
                -403 -> DENIED
                else -> OTHER
            }
            is SocketTimeoutException -> TIMEOUT
            is UnknownHostException, is java.net.ConnectException -> OFFLINE
            else -> OTHER
        }
    }
}
