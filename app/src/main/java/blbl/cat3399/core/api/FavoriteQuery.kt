package blbl.cat3399.core.api

enum class FavoriteOrder(val apiValue: String, val label: String) {
    SAVED("mtime", "最近收藏"), PUBLISHED("pubtime", "最新投稿"), VIEWS("view", "最多播放")
}

/** Capture the complete folder query for the grid and any player continuing from it. */
data class FavoriteQuery(
    val keyword: String = "",
    val order: FavoriteOrder = FavoriteOrder.SAVED,
) {
    internal fun parameters(mediaId: Long, page: Int, pageSize: Int): Map<String, String> = buildMap {
        put("media_id", mediaId.toString())
        put("pn", page.coerceAtLeast(1).toString())
        put("ps", pageSize.coerceIn(1, 20).toString())
        put("platform", "web")
        if (keyword.isNotBlank()) {
            put("keyword", keyword.trim())
            put("type", "0")
        }
        if (order != FavoriteOrder.SAVED) put("order", order.apiValue)
    }
}
