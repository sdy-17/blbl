package blbl.cat3399.feature.video.comment

internal class VideoCommentRootPagingState {
    var page: Int = 1
        private set
    var totalCount: Int = -1
        private set
    var endReached: Boolean = false
        private set

    val items: ArrayList<VideoCommentItem> = ArrayList()
    private val seen = HashSet<Long>()

    fun reset() {
        page = 1
        totalCount = -1
        endReached = false
        items.clear()
        seen.clear()
    }

    fun beginReload() {
        reset()
    }

    fun replace(pageData: VideoCommentRootPage) {
        totalCount = pageData.totalCount
        items.clear()
        seen.clear()
        items.addAll(pageData.items.filter { seen.add(it.rpid) })
        endReached =
            pageData.items.isEmpty() ||
                (totalCount >= 0 && items.size >= totalCount)
    }

    fun append(nextPage: Int, pageData: VideoCommentRootPage): List<VideoCommentItem> {
        if (endReached || nextPage != page + 1) return emptyList()
        totalCount = pageData.totalCount
        page = nextPage
        val fresh = pageData.items.filter { seen.add(it.rpid) }
        items.addAll(fresh)
        endReached = pageData.items.isEmpty() || (totalCount >= 0 && items.size >= totalCount)
        return fresh
    }
}

internal class VideoCommentThreadPagingState {
    var rootRpid: Long = 0L
        private set
    var returnFocusRpid: Long = 0L
        private set
    var page: Int = 1
        private set
    var totalCount: Int = -1
        private set
    var endReached: Boolean = false
        private set

    val items: ArrayList<VideoCommentItem> = ArrayList()
    private val seen = HashSet<Long>()

    fun reset() {
        rootRpid = 0L
        returnFocusRpid = 0L
        page = 1
        totalCount = -1
        endReached = false
        items.clear()
        seen.clear()
    }

    fun open(rootRpid: Long) {
        this.rootRpid = rootRpid
        returnFocusRpid = rootRpid
    }

    fun clearRoot() {
        rootRpid = 0L
    }

    fun consumeReturnFocusRpid(): Long {
        val result = returnFocusRpid
        returnFocusRpid = 0L
        return result
    }

    fun beginReload() {
        page = 1
        totalCount = -1
        endReached = false
        items.clear()
        seen.clear()
    }

    fun replace(pageData: VideoCommentThreadPage) {
        totalCount = pageData.totalCount
        items.clear()
        seen.clear()
        pageData.rootItem?.let {
            items.add(it)
            seen.add(it.rpid)
        }
        items.addAll(pageData.replies.filter { seen.add(it.rpid) })

        val loadedReplies = loadedReplyCount()
        endReached =
            pageData.replies.isEmpty() ||
                (totalCount >= 0 && loadedReplies >= totalCount)
    }

    fun append(nextPage: Int, replies: List<VideoCommentItem>): List<VideoCommentItem> {
        if (endReached || nextPage != page + 1) return emptyList()
        page = nextPage
        val fresh = replies.filter { seen.add(it.rpid) }
        items.addAll(fresh)
        endReached = replies.isEmpty() || (totalCount >= 0 && loadedReplyCount() >= totalCount)
        return fresh
    }

    private fun loadedReplyCount(): Int {
        val rootCount = if (items.firstOrNull()?.isThreadRoot == true) 1 else 0
        return (items.size - rootCount).coerceAtLeast(0)
    }
}
