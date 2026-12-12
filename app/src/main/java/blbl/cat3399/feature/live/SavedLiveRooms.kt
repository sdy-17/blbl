package blbl.cat3399.feature.live

import android.content.Context
import blbl.cat3399.core.model.LiveRoomCard
import blbl.cat3399.core.net.BiliClient
import org.json.JSONArray

/** Keep the last known labels only. Opening the room always fetches its current live status and URL. */
internal data class SavedLiveRoom(
    val id: Long,
    val name: String = "",
    val title: String = "",
    val pinned: Boolean = false,
) {
    val label get() = "房间 $id" + name.ifBlank { title }.take(60).let { if (it.isBlank()) "" else " · $it" }

    fun withDetails(room: SavedLiveRoom) = copy(
        id = room.id,
        name = room.name.ifBlank { name },
        title = room.title.ifBlank { title },
    )

    companion object {
        fun from(card: LiveRoomCard) = SavedLiveRoom(card.roomId, card.uname, card.title)

        fun parseId(text: String): Long? {
            val trimmed = text.trim()
            if (trimmed.any { it !in '0'..'9' }) return null
            return trimmed.toLongOrNull()?.takeIf { it > 0L }
        }
    }
}

internal class SavedLiveRooms private constructor(val rooms: List<SavedLiveRoom>) {
    val ids: Set<Long> = rooms.mapTo(linkedSetOf()) { it.id }

    fun add(room: SavedLiveRoom): SavedLiveRooms {
        if (room.id <= 0 || room.id in ids) return this
        val items = rooms.toMutableList()
        items.add(items.indexOfFirst { !it.pinned }.takeIf { it >= 0 } ?: items.size, room.copy(pinned = false))
        return SavedLiveRooms(items)
    }

    fun remove(id: Long) = if (id in ids) SavedLiveRooms(rooms.filterNot { it.id == id }) else this

    fun pin(id: Long, pinned: Boolean): SavedLiveRooms {
        val room = rooms.firstOrNull { it.id == id } ?: return this
        if (room.pinned == pinned) return this
        val rest = remove(id)
        return if (pinned) SavedLiveRooms(listOf(room.copy(pinned = true)) + rest.rooms) else rest.add(room)
    }

    /** A short room number can resolve to an existing entry. Preserve the first position and any pin. */
    fun resolve(requested: Long, current: SavedLiveRoom): SavedLiveRooms {
        if (current.id <= 0 || (requested !in ids && current.id !in ids)) return this
        val matches = rooms.filter { it.id == requested || it.id == current.id }
        val first = matches.first()
        val merged = first.withDetails(matches.last()).withDetails(current)
        if (matches.size == 1 && merged == first) return this
        val items = rooms.filterNot { it.id == requested || it.id == current.id }.toMutableList()
        items.add(rooms.indexOf(first), merged)
        return SavedLiveRooms(items)
    }

    fun adjacent(current: Long, step: Int): SavedLiveRoom? {
        if (rooms.isEmpty() || step == 0) return null
        val index = rooms.indexOfFirst { it.id == current }
        if (index < 0) return if (step > 0) rooms.first() else rooms.last()
        if (rooms.size == 1) return null
        return rooms[(index + if (step > 0) 1 else -1).mod(rooms.size)]
    }

    fun encode(): String = JSONArray().apply {
        for (room in rooms) {
            put(JSONArray().put(room.id.toString()).put(room.name).put(room.title).put(room.pinned))
        }
    }.toString()

    companion object {
        val EMPTY = SavedLiveRooms(emptyList())
        fun decode(raw: String?): SavedLiveRooms {
            if (raw.isNullOrBlank()) return EMPTY
            val array = runCatching { JSONArray(raw) }.getOrNull() ?: return EMPTY
            val seen = HashSet<Long>()
            val rooms = buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONArray(i) ?: continue
                    val id = SavedLiveRoom.parseId(item.optString(0)) ?: continue
                    if (!seen.add(id)) continue
                    add(SavedLiveRoom(id, item.optString(1, ""), item.optString(2, ""), item.optBoolean(3, false)))
                }
            }
            return SavedLiveRooms(rooms.sortedByDescending { it.pinned })
        }
    }
}

/** All edits run on the main thread against the latest snapshot, never the popup's old list. */
internal class LiveRoomStore(
    val owner: String,
    private val currentOwner: () -> String,
    private val load: (String) -> String?,
    private val save: (String, String) -> Unit,
) {
    private val key = keyFor(owner)
    private var cachedRaw: String? = null
    private var cached = SavedLiveRooms.EMPTY

    fun active() = owner == currentOwner()

    fun read(): SavedLiveRooms {
        if (!active()) return SavedLiveRooms.EMPTY
        val raw = load(key)
        if (raw != cachedRaw) {
            cached = SavedLiveRooms.decode(raw)
            cachedRaw = raw
        }
        return cached
    }

    fun edit(change: (SavedLiveRooms) -> SavedLiveRooms): Boolean {
        val before = read()
        val next = change(before)
        if (next === before || !active()) return false
        val raw = next.encode()
        save(key, raw)
        cachedRaw = raw
        cached = next
        return true
    }

    companion object {
        private fun keyFor(owner: String) = "rooms.${owner.ifBlank { "guest" }}"

        fun from(context: Context): LiveRoomStore {
            val prefs = context.applicationContext.getSharedPreferences("live_local_rooms", Context.MODE_PRIVATE)
            return LiveRoomStore(
                owner = BiliClient.profileKey(),
                currentOwner = BiliClient::profileKey,
                load = { key -> prefs.getString(key, null) },
                save = { key, raw -> prefs.edit().putString(key, raw).apply() },
            )
        }
    }
}
