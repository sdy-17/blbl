package blbl.cat3399.feature.live

import android.content.Intent
import android.text.InputType
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import blbl.cat3399.R
import blbl.cat3399.core.model.LiveRoomCard
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.popup.PopupHost
import blbl.cat3399.core.ui.popup.PopupModalSizing
import blbl.cat3399.core.ui.userScaledContext
import blbl.cat3399.databinding.ItemLiveSavedRoomBinding
import blbl.cat3399.databinding.ViewLiveSavedRoomsBinding

internal fun Fragment.confirmSavingLiveRoom(room: LiveRoomCard, adapter: LiveRoomAdapter) {
    if (!isResumed || room.roomId <= 0) return
    val root = view ?: return
    val store = LiveRoomStore.from(requireContext())
    LiveSavedPicker(
        activity = requireActivity(),
        store = store,
        alive = { isResumed && view === root },
        changed = {
            val parent = parentFragment as? LiveFragment
            if (parent != null) parent.refreshSavedRooms() else adapter.updateSaved(store.read().ids)
        },
    ).confirmCard(SavedLiveRoom.from(room))
}

/** Uses the activity for popups and navigation. Only the inflated controls use a scaled context. */
internal class LiveSavedPicker(
    private val activity: ComponentActivity,
    private val store: LiveRoomStore = LiveRoomStore.from(activity),
    private val alive: () -> Boolean,
    private val changed: () -> Unit,
    private val current: () -> SavedLiveRoom? = { null },
    private val canonicalId: (Long) -> Long = { it },
    private val restoreAfterSwitch: () -> Boolean = { false },
    private val select: (SavedLiveRoom) -> Unit = { room ->
        activity.startActivity(
            Intent(activity, LivePlayerActivity::class.java)
                .putExtra(LivePlayerActivity.EXTRA_ROOM_ID, room.id)
                .putExtra(LivePlayerActivity.EXTRA_UNAME, room.name)
                .putExtra(LivePlayerActivity.EXTRA_TITLE, room.title),
        )
    },
) {
    private fun active() = !activity.isFinishing && !activity.isDestroyed &&
        activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && alive() && store.active()

    fun confirmCard(room: SavedLiveRoom) {
        if (!active() || room.id <= 0) return
        if (room.id in store.read().ids) {
            confirmRemoval(room) {}
            return
        }
        AppPopup.confirm(
            context = activity,
            title = "收藏直播间",
            message = "将「${room.label}」加入本机收藏？不会改变站内关注。",
            positiveText = "收藏",
            preferCancel = true,
            onPositive = { if (active()) save(room) },
        )
    }

    private fun save(room: SavedLiveRoom) {
        if (store.edit { it.add(room) }) {
            changed()
            AppToast.show(activity, "已加入本机收藏")
        } else if (active()) {
            AppToast.show(activity, "房间已在收藏中")
        }
    }

    private fun confirmRemoval(room: SavedLiveRoom, returnToList: (Boolean) -> Unit) {
        AppPopup.confirm(
            context = activity,
            title = "移除本机收藏",
            message = "移除「${room.label}」？不会影响直播播放和站内关注。",
            positiveText = "移除",
            preferCancel = true,
            onNegative = { if (active()) returnToList(false) },
            onPositive = {
                if (active()) {
                    if (store.edit { it.remove(canonicalId(room.id)) }) {
                        changed()
                        AppToast.show(activity, "已移除本机收藏")
                    }
                    returnToList(true)
                }
            },
        )
    }

    private fun addNumber() {
        AppPopup.input(
            context = activity,
            title = "按房间号收藏 · 打开时获取直播信息",
            initial = "",
            hint = "请输入数字房间号",
            inputType = InputType.TYPE_CLASS_NUMBER,
            positiveText = "收藏",
            validate = { text ->
                val valid = SavedLiveRoom.parseId(text) != null
                if (!valid) AppToast.show(activity, "请输入有效的正整数房间号")
                valid
            },
            onNegative = { open() },
            onPositive = { text ->
                val id = SavedLiveRoom.parseId(text)?.let(canonicalId)
                if (id != null && active()) {
                    save(current()?.takeIf { it.id == id } ?: SavedLiveRoom(id))
                    open(id)
                }
            },
        )
    }

    fun open(focusId: Long? = null) {
        if (!active()) return
        val playing = current()
        val saved = store.read()
        val rooms = saved.rooms
        val views = ViewLiveSavedRoomsBinding.inflate(LayoutInflater.from(activity.userScaledContext()))
        val host = PopupHost.from(activity)
        val canAdd = playing != null && playing.id !in saved.ids
        views.saveThis.isVisible = canAdd
        views.saveThis.setOnClickListener {
            if (!active()) return@setOnClickListener
            // Resolve short IDs against the latest room metadata if it arrived with the popup open.
            val room = current() ?: return@setOnClickListener
            save(room)
            open(room.id)
        }
        views.addNumber.setOnClickListener { if (active()) addNumber() }
        views.closeRooms.setOnClickListener { host.dismissModal() }
        views.instructions.setText(if (rooms.isEmpty()) R.string.live_saved_empty else R.string.live_saved_shortcut)
        var selected: SavedLiveRoom? = null
        var switched = false
        val requestedId = focusId?.let(canonicalId) ?: playing?.id
        val focus = rooms.indexOfFirst { it.id == requestedId }.coerceAtLeast(0)
        views.savedList.isVisible = rooms.isNotEmpty()
        views.savedList.layoutManager = LinearLayoutManager(views.root.context)
        views.savedList.adapter = SavedRoomAdapter(
            rooms = rooms,
            currentId = playing?.id,
            play = { room ->
                if (active() && selected == null) {
                    selected = room
                    host.dismissModal()
                }
            },
            pin = { room ->
                if (active()) {
                    if (store.edit { it.pin(canonicalId(room.id), !room.pinned) }) changed()
                    open(room.id)
                }
            },
            remove = { room, position ->
                if (active()) confirmRemoval(room) { removed ->
                    val rows = store.read().rooms
                    open(if (removed) rows.getOrNull(position.coerceAtMost(rows.lastIndex))?.id else room.id)
                }
            },
        )
        val owner = if (store.owner == "guest") "游客" else "当前账号"
        host.showModal(
            title = "本机收藏 · $owner · ${rooms.size} 间",
            contentView = views.root,
            cancelable = true,
            actions = emptyList(),
            autoFocus = false,
            modalSizing = PopupModalSizing(maxWidthDp = 740f),
            onModalAttached = {
                if (rooms.isNotEmpty()) views.savedList.scrollToPosition(focus)
                views.root.doOnLayout {
                    val row = views.savedList.findViewHolderForAdapterPosition(focus)?.itemView
                    val target = when {
                        canAdd && focusId == null -> views.saveThis
                        row != null -> row.findViewById<View>(R.id.play_room)
                        else -> views.closeRooms
                    }
                    if (target?.requestFocus() != true) views.closeRooms.requestFocus()
                }
            },
            onDismiss = {
                val room = selected
                if (room != null && active() && canonicalId(room.id) != current()?.id) {
                    switched = true
                    select(room)
                }
            },
            onRestoreFocus = { switched && restoreAfterSwitch() },
        )
    }
}

private class SavedRoomAdapter(
    private val rooms: List<SavedLiveRoom>,
    private val currentId: Long?,
    private val play: (SavedLiveRoom) -> Unit,
    private val pin: (SavedLiveRoom) -> Unit,
    private val remove: (SavedLiveRoom, Int) -> Unit,
) : RecyclerView.Adapter<SavedRoomAdapter.Row>() {
    class Row(val views: ItemLiveSavedRoomBinding) : RecyclerView.ViewHolder(views.root)

    override fun getItemCount() = rooms.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row =
        Row(ItemLiveSavedRoomBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Row, position: Int) {
        val room = rooms[position]
        with(holder.views) {
            val context = root.context
            val title = room.name.ifBlank { room.title }.ifBlank { context.getString(R.string.live_room_numbered, room.id) }
            roomName.text = if (room.id == currentId) context.getString(R.string.live_room_playing, title) else title
            roomCaption.text = when {
                room.name.isBlank() && room.title.isBlank() -> "打开时获取直播信息"
                room.name.isBlank() || room.title.isBlank() -> "房间号 ${room.id}"
                else -> "房间号 ${room.id} · ${room.title}"
            }
            playRoom.setOnClickListener { play(room) }
            pinRoom.isActivated = room.pinned
            pinRoom.setText(if (room.pinned) R.string.live_saved_unpin else R.string.live_saved_pin)
            pinRoom.setOnClickListener { pin(room) }
            removeRoom.setOnClickListener {
                val index = holder.bindingAdapterPosition
                if (index != RecyclerView.NO_POSITION) remove(room, index)
            }
            // Keep left/right inside the row even when the title is very short or the font is large.
            val buttons = listOf(playRoom, pinRoom, removeRoom)
            buttons.forEachIndexed { index, button ->
                button.setOnKeyListener { _, code, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> buttons.getOrNull(index - 1)?.requestFocus() ?: true
                        KeyEvent.KEYCODE_DPAD_RIGHT -> buttons.getOrNull(index + 1)?.requestFocus() ?: true
                        KeyEvent.KEYCODE_DPAD_DOWN -> holder.bindingAdapterPosition == rooms.lastIndex
                        else -> false
                    }
                }
            }
        }
    }
}
