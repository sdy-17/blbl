package blbl.cat3399.feature.my

import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.core.model.HistoryEntry
import blbl.cat3399.core.model.LiveRoomCard
import blbl.cat3399.core.model.VideoCard
import blbl.cat3399.core.ui.stableRowId
import blbl.cat3399.core.ui.replaceRows
import blbl.cat3399.feature.live.LiveRoomAdapter
import blbl.cat3399.feature.video.VideoCardActionDelegate
import blbl.cat3399.feature.video.VideoCardAdapter

internal class HistoryAdapter(
    private val onVideoClick: (VideoCard, Int) -> Unit,
    private val onLiveClick: (LiveRoomCard) -> Unit,
    actionDelegate: VideoCardActionDelegate?,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private val items = ArrayList<HistoryEntry>()
    private val videos = ArrayList<VideoCard>()
    private var childPositions = IntArray(0)
    private val videoRows = ArrayList<Int>()
    private val videoPositions = HashMap<String, Int>()
    private var syncingChildren = false
    private var roomCount = 0
    private val videoAdapter =
        VideoCardAdapter(
            onClick = { card, _ -> videoIndex(card)?.let { onVideoClick(card, it) } },
            actionDelegate = actionDelegate,
        )
    private val liveAdapter = LiveRoomAdapter { _, room -> onLiveClick(room) }

    init {
        setHasStableIds(true)
        videoAdapter.registerAdapterDataObserver(
            object : RecyclerView.AdapterDataObserver() {
                override fun onItemRangeChanged(
                    positionStart: Int,
                    itemCount: Int,
                    payload: Any?,
                ) {
                    if (!syncingChildren) notifyVideoRangeChanged(positionStart, itemCount, payload)
                }
            },
        )
    }

    fun submit(list: List<HistoryEntry>) {
        replaceRows(items, list, onReplaced = ::syncChildren) { it.stableKey() }
    }

    fun append(list: List<HistoryEntry>) {
        if (list.isEmpty()) return
        val start = items.size
        items.addAll(list)
        val firstVideo = videos.size
        val newRooms = ArrayList<LiveRoomCard>()
        childPositions = childPositions.copyOf(items.size)
        for ((index, entry) in list.withIndex()) {
            childPositions[start + index] = when (entry) {
                is HistoryEntry.Video -> addVideo(entry.card, start + index)
                is HistoryEntry.Live -> (roomCount++).also { newRooms.add(entry.card) }
            }
        }
        videoAdapter.append(videos.subList(firstVideo, videos.size))
        liveAdapter.append(newRooms)
        notifyItemRangeInserted(start, list.size)
    }

    fun videoSnapshot(): List<VideoCard> = videos.toList()

    fun videoPosition(card: VideoCard): Int? = videoIndex(card)

    fun keyAt(position: Int): String? = items.getOrNull(position)?.stableKey()

    fun indexOfKey(key: String): Int = items.indexOfFirst { it.stableKey() == key }

    fun removeByStableKey(stableKey: String): Int {
        val index = items.indexOfFirst { it.stableKey() == stableKey }
        if (index < 0) return -1
        items.removeAt(index)
        syncChildren()
        notifyItemRemoved(index)
        return index
    }

    override fun getItemId(position: Int): Long = items[position].stableKey().stableRowId()

    override fun getItemViewType(position: Int): Int =
        when (items[position]) {
            is HistoryEntry.Video -> VIEW_TYPE_VIDEO
            is HistoryEntry.Live -> VIEW_TYPE_LIVE
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            VIEW_TYPE_VIDEO -> videoAdapter.onCreateViewHolder(parent, 0)
            VIEW_TYPE_LIVE -> liveAdapter.onCreateViewHolder(parent, 0)
            else -> error("unknown_history_view_type_$viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (items[position]) {
            is HistoryEntry.Video -> videoAdapter.onBindViewHolder(holder as VideoCardAdapter.Vh, childPositions[position])
            is HistoryEntry.Live -> liveAdapter.onBindViewHolder(holder as LiveRoomAdapter.Vh, childPositions[position])
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (holder is VideoCardAdapter.Vh && payloads.isNotEmpty()) {
            videoAdapter.onBindViewHolder(holder, childPositions[position], payloads)
        } else {
            onBindViewHolder(holder, position)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is VideoCardAdapter.Vh) videoAdapter.onViewRecycled(holder)
        if (holder is LiveRoomAdapter.Vh) liveAdapter.onViewRecycled(holder)
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int = items.size

    private fun syncChildren() {
        videos.clear()
        videoRows.clear()
        videoPositions.clear()
        val rooms = ArrayList<LiveRoomCard>()
        childPositions = IntArray(items.size) { index ->
            when (val entry = items[index]) {
                is HistoryEntry.Video -> addVideo(entry.card, index)
                is HistoryEntry.Live -> rooms.size.also { rooms.add(entry.card) }
            }
        }
        roomCount = rooms.size
        syncingChildren = true
        try {
            videoAdapter.submit(videos)
            liveAdapter.submit(rooms)
        } finally {
            syncingChildren = false
        }
    }

    private fun addVideo(card: VideoCard, row: Int): Int {
        val position = videos.size
        videos.add(card)
        videoRows.add(row)
        videoPositions[card.stableKey()] = position
        return position
    }

    private fun videoIndex(card: VideoCard): Int? =
        videoPositions[card.stableKey()]?.takeIf { index ->
            val current = videos[index]
            current.cid == card.cid && current.epId == card.epId
        }

    private fun notifyVideoRangeChanged(
        positionStart: Int,
        itemCount: Int,
        payload: Any?,
    ) {
        repeat(itemCount) { offset ->
            videoRows.getOrNull(positionStart + offset)?.let { notifyItemChanged(it, payload) }
        }
    }

    private companion object {
        const val VIEW_TYPE_VIDEO = 1
        const val VIEW_TYPE_LIVE = 2
    }
}
