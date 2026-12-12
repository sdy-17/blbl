package blbl.cat3399.feature.player

import blbl.cat3399.core.api.video.VideoDetail
import blbl.cat3399.core.api.video.VideoDetailStat
import blbl.cat3399.core.api.video.VideoUgcSeason
import blbl.cat3399.core.api.video.VideoUgcSeasonEpisode
import blbl.cat3399.core.log.AppLog
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.feature.video.VideoCardVisibilityFilter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal data class PlaylistParsed(
    val items: List<PlayerPlaylistItem>,
    val uiCards: List<VideoCard>,
)

internal interface PlayerPlaylistContinuation {
    val hasMore: Boolean

    suspend fun loadNextPage(): PlaylistParsed
}

internal data class PlayerPlaylistAppendPage<Cursor>(
    val cards: List<VideoCard>,
    val nextCursor: Cursor,
    val hasMore: Boolean,
)

internal data class VideoCardPlaylistPage<Cursor>(
    val cards: List<VideoCard>,
    val nextCursor: Cursor,
    val hasMore: Boolean,
    val canAdvance: Boolean = hasMore,
)

internal fun <Cursor> buildFreshVideoCardPlaylistContinuation(
    seedCards: List<VideoCard>,
    nextCursor: Cursor,
    hasMore: Boolean,
    playlistItemFactory: (VideoCard) -> PlayerPlaylistItem,
    fetchPage: suspend (cursor: Cursor) -> VideoCardPlaylistPage<Cursor>,
): PlayerPlaylistContinuation? {
    return buildVideoCardPlaylistContinuation(
        seedCards = seedCards,
        nextCursor = nextCursor,
        hasMore = hasMore,
        playlistItemFactory = playlistItemFactory,
    ) { cursor, loadedStableKeys ->
        loadFreshVideoCardPlaylistPage(
            cursor = cursor,
            loadedStableKeys = loadedStableKeys,
            fetchPage = fetchPage,
        )
    }
}

private suspend fun <Cursor> loadFreshVideoCardPlaylistPage(
    cursor: Cursor,
    loadedStableKeys: Set<String>,
    fetchPage: suspend (cursor: Cursor) -> VideoCardPlaylistPage<Cursor>,
): PlayerPlaylistAppendPage<Cursor> {
    var currentCursor = cursor
    val visited = HashSet<Cursor>()
    while (true) {
        visited.add(currentCursor)
        val page = fetchPage(currentCursor)
        val visibleCards = VideoCardVisibilityFilter.filterVisibleFresh(page.cards, loadedStableKeys)
        val hasMore = page.hasMore && page.canAdvance && page.nextCursor !in visited
        if (visibleCards.isNotEmpty() || !hasMore || visited.size >= 3) {
            return PlayerPlaylistAppendPage(
                cards = visibleCards,
                nextCursor = page.nextCursor,
                hasMore = hasMore && visibleCards.isNotEmpty(),
            )
        }
        currentCursor = page.nextCursor
    }
}

internal fun <Cursor> buildVideoCardPlaylistContinuation(
    seedCards: List<VideoCard>,
    nextCursor: Cursor,
    hasMore: Boolean,
    playlistItemFactory: (VideoCard) -> PlayerPlaylistItem,
    fetchPage: suspend (cursor: Cursor, loadedStableKeys: Set<String>) -> PlayerPlaylistAppendPage<Cursor>,
): PlayerPlaylistContinuation? {
    if (!hasMore) return null
    return VideoCardPlaylistContinuation(
        nextCursor = nextCursor,
        hasMore = hasMore,
        loadedStableKeys = seedCards.mapTo(HashSet(seedCards.size)) { it.stableKey() },
        playlistItemFactory = playlistItemFactory,
        fetchPage = fetchPage,
    )
}

private class VideoCardPlaylistContinuation<Cursor>(
    private var nextCursor: Cursor,
    hasMore: Boolean,
    private val loadedStableKeys: HashSet<String>,
    private val playlistItemFactory: (VideoCard) -> PlayerPlaylistItem,
    private val fetchPage: suspend (cursor: Cursor, loadedStableKeys: Set<String>) -> PlayerPlaylistAppendPage<Cursor>,
) : PlayerPlaylistContinuation {
    private var endReached: Boolean = !hasMore

    override val hasMore: Boolean
        get() = !endReached

    override suspend fun loadNextPage(): PlaylistParsed {
        if (endReached) return PlaylistParsed(emptyList(), emptyList())
        val currentCursor = nextCursor
        val page = fetchPage(currentCursor, loadedStableKeys)
        nextCursor = page.nextCursor
        if (!page.hasMore || (page.cards.isEmpty() && page.nextCursor == currentCursor)) {
            endReached = true
        }
        val parsed = parseVideoCardsToPlaylistParsed(page.cards, playlistItemFactory)
        parsed.uiCards.forEach { loadedStableKeys.add(it.stableKey()) }
        return parsed
    }
}

internal fun parseVideoCardsToPlaylistParsed(
    cards: List<VideoCard>,
    playlistItemFactory: (VideoCard) -> PlayerPlaylistItem,
): PlaylistParsed {
    if (cards.isEmpty()) return PlaylistParsed(emptyList(), emptyList())
    val items = ArrayList<PlayerPlaylistItem>(cards.size)
    val uiCards = ArrayList<VideoCard>(cards.size)
    for (card in cards) {
        val item = playlistItemFactory(card)
        val hasArchiveId = item.bvid.isNotBlank() || (item.aid ?: 0L) > 0L
        if (!hasArchiveId) continue
        items.add(item)
        uiCards.add(card)
    }
    return PlaylistParsed(items = items, uiCards = uiCards)
}

internal fun parseUgcSeasonPlaylistFromDetailWithUiCards(ugcSeason: VideoUgcSeason): PlaylistParsed {
    val cap = ugcSeason.epCount?.coerceAtLeast(0) ?: 0
    val outItems = ArrayList<PlayerPlaylistItem>(cap)
    val outCards = ArrayList<VideoCard>(cap)

    for (section in ugcSeason.sections) {
        for (episode in section.episodes) {
            if (episode.bvid.isBlank()) continue
            val rawTitle = episode.title?.trim()?.takeIf { it.isNotBlank() }
            outItems.add(
                PlayerPlaylistItem(
                    bvid = episode.bvid,
                    cid = episode.cid,
                    aid = episode.aid,
                    title = rawTitle,
                ),
            )

            outCards.add(
                VideoCard(
                    bvid = episode.bvid,
                    cid = episode.cid,
                    aid = episode.aid,
                    title = rawTitle ?: "视频 ${outItems.size}",
                    coverUrl = episode.coverUrl.orEmpty(),
                    durationSec = episode.durationSec ?: 0,
                    ownerName = episode.owner?.name.orEmpty(),
                    ownerFace = episode.owner?.avatarUrl,
                    ownerMid = episode.owner?.mid?.takeIf { it > 0L },
                    view = statCount(episode.stat, "view"),
                    danmaku = statCount(episode.stat, "danmaku"),
                    pubDate = episode.pubDateSec,
                    pubDateText = null,
                ),
            )
        }
    }

    return PlaylistParsed(items = outItems, uiCards = outCards)
}

internal fun parseMultiPagePlaylistFromDetailWithUiCards(detail: VideoDetail, bvid: String, aid: Long?): PlaylistParsed {
    if (detail.pages.size <= 1) return PlaylistParsed(emptyList(), emptyList())

    val outItems = ArrayList<PlayerPlaylistItem>(detail.pages.size)
    val outCards = ArrayList<VideoCard>(detail.pages.size)
    val owner = detail.owner

    for ((index, pageObj) in detail.pages.withIndex()) {
        val page = pageObj.page.takeIf { it > 0 } ?: (index + 1)
        val part = pageObj.title?.trim().orEmpty()
        val title =
            if (part.isBlank()) {
                "P$page"
            } else {
                "P$page $part"
            }
        outItems.add(
            PlayerPlaylistItem(
                bvid = bvid,
                cid = pageObj.cid,
                aid = aid,
                title = title,
            ),
        )
        outCards.add(
            VideoCard(
                bvid = bvid,
                cid = pageObj.cid,
                aid = aid,
                title = title,
                coverUrl = detail.coverUrl.orEmpty(),
                durationSec = pageObj.durationSec ?: 0,
                ownerName = owner?.name.orEmpty(),
                ownerFace = owner?.avatarUrl,
                ownerMid = owner?.mid?.takeIf { it > 0L },
                view = statCount(detail.stat, "view"),
                danmaku = statCount(detail.stat, "danmaku"),
                pubDate = detail.pubDateSec,
                pubDateText = null,
            ),
        )
    }

    return PlaylistParsed(items = outItems, uiCards = outCards)
}

private fun statCount(stat: VideoDetailStat, key: String): Long? =
    when (key) {
        "view" -> stat.view
        "danmaku" -> stat.danmaku
        else -> null
    }

internal fun pickPlaylistIndexForCurrentMedia(
    list: List<PlayerPlaylistItem>,
    bvid: String,
    aid: Long?,
    cid: Long?,
    epId: Long? = null,
): Int {
    val episode = epId?.takeIf { it > 0 }
    val part = cid?.takeIf { it > 0 }
    if (episode != null) {
        val byEpisode = list.indexOfFirst { it.epId == episode }
        if (byEpisode >= 0) return byEpisode
    }
    fun PlayerPlaylistItem.acceptsEpisode() = episode == null || (this.epId ?: 0L) <= 0L || this.epId == episode
    if (part != null) {
        val byCid = list.indexOfFirst { it.cid == part && it.acceptsEpisode() }
        if (byCid >= 0) return byCid
    }
    // A page-level card may omit cid. A different known cid is a different part.
    fun PlayerPlaylistItem.canMatchArchive() = acceptsEpisode() && (part == null || (this.cid ?: 0L) <= 0L)
    if (aid != null && aid > 0) {
        val byAid = list.indexOfFirst { it.aid == aid && it.canMatchArchive() }
        if (byAid >= 0) return byAid
    }
    val safeBvid = bvid.trim()
    return if (safeBvid.isEmpty()) -1 else list.indexOfFirst { it.bvid == safeBvid && it.canMatchArchive() }
}

internal fun PlayerActivity.playingIndexIn(items: List<PlayerPlaylistItem>): Int =
    pickPlaylistIndexForCurrentMedia(items, currentBvid, currentAid, currentCid, currentEpId)

internal fun isMultiPagePlaylist(list: List<PlayerPlaylistItem>, currentBvid: String): Boolean {
    if (list.size < 2) return false
    val bvid = currentBvid.trim().takeIf { it.isNotBlank() } ?: return false
    return list.all { it.bvid == bvid && (it.cid ?: 0L) > 0L }
}

internal data class PlayerPlaylist(
    var items: List<PlayerPlaylistItem>,
    var uiCards: List<VideoCard>,
    val source: String?,
    val createdAtMs: Long,
    var index: Int,
    var continuation: PlayerPlaylistContinuation? = null,
)

internal object PlayerPlaylistStore {
    private const val MAX_PLAYLISTS = 30

    private val store = ConcurrentHashMap<String, PlayerPlaylist>()
    private val order = ArrayDeque<String>()
    private val lock = Any()
    private val owners = mutableMapOf<String, Int>()

    fun put(
        items: List<PlayerPlaylistItem>,
        index: Int,
        source: String? = null,
        uiCards: List<VideoCard> = emptyList(),
        continuation: PlayerPlaylistContinuation? = null,
    ): String {
        val outItems = ArrayList<PlayerPlaylistItem>(items.size)
        val outCards = ArrayList<VideoCard>(items.size)
        val hasCards = uiCards.isNotEmpty()

        for (i in items.indices) {
            val item = items[i]
            val hasArchiveId = item.bvid.isNotBlank() || (item.aid ?: 0L) > 0L
            if (!hasArchiveId) continue
            outItems.add(item)
            if (hasCards) {
                val card = uiCards.getOrNull(i)
                if (card != null) {
                    outCards.add(card)
                } else {
                    val fallbackTitle =
                        item.title?.trim()?.takeIf { it.isNotBlank() }
                            ?: "视频 ${outItems.size}"
                    outCards.add(
                        VideoCard(
                            bvid = item.bvid,
                            cid = item.cid,
                            aid = item.aid,
                            epId = item.epId,
                            seasonId = item.seasonId,
                            title = fallbackTitle,
                            coverUrl = "",
                            durationSec = 0,
                            ownerName = "",
                            ownerFace = null,
                            ownerMid = null,
                            view = null,
                            danmaku = null,
                            pubDate = null,
                            pubDateText = null,
                        ),
                    )
                }
            }
        }

        val safeIndex = index.coerceIn(0, (outItems.size - 1).coerceAtLeast(0))
        val token = UUID.randomUUID().toString()
        val playlist =
            PlayerPlaylist(
                items = outItems,
                uiCards = if (hasCards) outCards else emptyList(),
                source = source,
                createdAtMs = System.currentTimeMillis(),
                index = safeIndex,
                continuation = continuation,
            )
        synchronized(lock) {
            store[token] = playlist
            order.addLast(token)
            trimLocked()
        }
        AppLog.d(
            "PlayerPlaylistStore",
            "put size=${outItems.size} cards=${if (hasCards) outCards.size else 0} idx=$safeIndex source=${source.orEmpty()} token=${token.take(8)}",
        )
        return token
    }

    /** Detail and nested players can use the same token at the same time. */
    fun acquire(token: String): PlayerPlaylist? = synchronized(lock) {
        val playlist = store[token] ?: return null
        owners[token] = (owners[token] ?: 0) + 1
        playlist
    }

    fun updateIndex(token: String, index: Int) {
        if (token.isBlank()) return
        val p = store[token] ?: return
        p.index = index.coerceIn(0, (p.items.size - 1).coerceAtLeast(0))
    }

    fun sync(
        token: String,
        items: List<PlayerPlaylistItem>,
        uiCards: List<VideoCard>,
        continuation: PlayerPlaylistContinuation?,
    ) {
        if (token.isBlank()) return
        val p = store[token] ?: return
        p.items = items
        p.uiCards = uiCards
        p.continuation = continuation
        p.index = p.index.coerceIn(0, (p.items.size - 1).coerceAtLeast(0))
    }

    fun release(token: String, transferring: Boolean) {
        synchronized(lock) {
            val count = owners[token] ?: return
            if (count > 1) {
                owners[token] = count - 1
                return
            }
            owners.remove(token)
            if (!transferring) {
                store.remove(token)
                order.remove(token)
            }
        }
    }

    private fun trimLocked() {
        while (order.size > MAX_PLAYLISTS) {
            val oldest = order.firstOrNull { it != order.last() && it !in owners } ?: order.first()
            order.remove(oldest)
            owners.remove(oldest)
            store.remove(oldest)
        }
    }
}
