package blbl.cat3399.feature.live

import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import blbl.cat3399.core.api.BiliApi
import blbl.cat3399.core.model.LiveRoomCard
import blbl.cat3399.core.net.BiliClient
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.popup.PopupHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Request one page at a time rather than scanning every followed account for each channel key. */
internal class LiveFollowingPicker(
    private val activity: LivePlayerActivity,
    private val currentRoom: () -> Long,
    private val select: (LiveRoomCard) -> Unit,
) {
    private var job: Job? = null
    private var loadedAt = 0L
    private var owner: String? = null
    private var nextPage = 1
    private var hasMore = true
    private val rooms = mutableListOf<LiveRoomCard>()

    fun cancelPending() {
        job?.cancel()
        job = null
    }

    fun stop() {
        cancelPending()
        clear()
    }

    private fun clear() {
        rooms.clear()
        loadedAt = 0L
        nextPage = 1
        hasMore = true
    }

    fun open(step: Int = 0, loadMore: Boolean = false) {
        if (job?.isActive == true || activity.isFinishing || activity.isDestroyed) return
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (!BiliClient.cookies.hasSessData()) {
            AppToast.show(activity, "登录后可在关注的直播间之间换台")
            return
        }
        val profile = BiliClient.profileKey()
        if (profile != owner || (!loadMore && SystemClock.elapsedRealtime() - loadedAt > 60_000L)) clear()
        owner = profile
        job = activity.lifecycleScope.launch {
            val selected = currentRoom()
            val originalSize = rooms.size
            val atEnd = rooms.lastOrNull()?.roomId == selected
            if (hasMore && (rooms.isEmpty() || loadMore || (step > 0 && atEnd))) {
                try {
                    val page = BiliApi.liveFollowing(page = nextPage)
                    ensureActive()
                    if (profile != BiliClient.profileKey()) return@launch
                    val existing = rooms.mapTo(HashSet()) { it.roomId }
                    rooms.addAll(page.items.filter { it.isLive && it.roomId > 0 && existing.add(it.roomId) })
                    hasMore = page.hasMore && page.items.isNotEmpty()
                    nextPage++
                    loadedAt = SystemClock.elapsedRealtime()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    AppToast.show(activity, "关注列表加载失败，请重试")
                    return@launch
                }
            }
            if (activity.isFinishing || activity.isDestroyed || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                currentRoom() != selected || PopupHost.peek(activity)?.hasModalView() == true
            ) return@launch
            if (rooms.isEmpty() && !hasMore) {
                AppToast.show(activity, "关注的主播暂未开播")
                return@launch
            }
            val index = rooms.indexOfFirst { it.roomId == selected }
            if (step != 0 && rooms.size > (if (index >= 0) 1 else 0)) {
                val next = if (index < 0 && step < 0) rooms.lastIndex else (index + step).mod(rooms.size)
                select(rooms[next])
                return@launch
            }
            val visible = rooms.toList()
            val labels = visible.map {
                val name = it.uname.ifBlank { "房间 ${it.roomId}" }
                (if (it.roomId == selected) "正在看 · " else "") + name + "  " + it.title
            }.toMutableList()
            if (hasMore) labels.add("加载更多关注直播间")
            var more = false
            AppPopup.singleChoice(
                context = activity,
                title = "关注换台 · 正在直播",
                items = labels,
                checkedIndex = if (loadMore) originalSize.coerceAtMost(labels.lastIndex) else index.coerceAtLeast(0),
                onDismiss = {
                    if (more) activity.window.decorView.post {
                        if (profile == BiliClient.profileKey() && selected == currentRoom() &&
                            PopupHost.peek(activity)?.hasModalView() != true
                        ) open(loadMore = true)
                    }
                },
            ) { picked, _ ->
                if (profile != BiliClient.profileKey() || selected != currentRoom()) return@singleChoice
                val room = visible.getOrNull(picked)
                if (room == null) more = true else if (room.roomId != selected) select(room)
            }
        }
    }
}
