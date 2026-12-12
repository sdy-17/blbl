package blbl.cat3399.feature.player

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import blbl.cat3399.R
import blbl.cat3399.core.ui.AppToast
import blbl.cat3399.core.ui.popup.AppPopup
import blbl.cat3399.core.ui.popup.PopupAction
import blbl.cat3399.core.ui.popup.PopupActionRole
import blbl.cat3399.core.ui.popup.PopupHandle
import blbl.cat3399.databinding.ItemTimeKeyBinding
import blbl.cat3399.databinding.ViewTimeJumpBinding

/** Right-aligned timecode. A short entry such as 125 is always 1 minute and 25 seconds. */
internal class TimeEntry {
    var digits = ""
        private set

    fun append(digit: Int): Boolean {
        if (digit !in 0..9 || digits.length == 6) return false
        digits += digit
        return true
    }

    fun undo() { digits = digits.dropLast(1) }
    fun clear() { digits = "" }

    fun display(): String = digits.padStart(6, '0').chunked(2).joinToString(":")

    fun targetMs(): Long? {
        val value = digits.toLongOrNull() ?: return null
        val minutes = value / 100 % 100
        val seconds = value % 100
        if (minutes > 59 || seconds > 59) return null
        return (value / 10000 * 3600 + minutes * 60 + seconds) * 1000
    }

    fun error(durationMs: Long): String? {
        if (digits.isEmpty()) return "输入时间，例如 125 表示 1 分 25 秒"
        val target = targetMs() ?: return "分和秒应在 00 到 59 之间"
        if (durationMs <= 0L) return "暂时无法取得视频时长"
        return if (target >= durationMs) "请输入早于 ${formatHms(durationMs)} 的时间" else null
    }
}

internal fun PlayerActivity.showTimeJump() {
    val engine = player ?: return
    val token = autoResumeToken
    fun duration() = engine.duration.takeIf { it > 0 } ?: currentViewDurationMs ?: 0L
    if (initialSourcePending || duration() <= 0L) {
        AppToast.show(this, "暂时无法取得视频时长")
        return
    }
    val input = TimeEntry()
    var handle: PopupHandle? = null
    lateinit var panel: ViewTimeJumpBinding
    lateinit var jump: View
    fun current() = !isFinishing && !isDestroyed && !initialSourcePending && player === engine && token == autoResumeToken
    fun render() {
        if (!current()) {
            handle?.dismiss()
            return
        }
        panel.timePreview.text = input.display()
        panel.timeStatus.text = input.error(duration()) ?: run {
            val target = input.targetMs() ?: return
            val chapter = timeline.chapters.getOrNull(ChapterNavigation.indexAt(timeline.chapters, target))
            chapter?.title?.take(30) ?: "按「跳转」确认，返回键取消"
        }
    }
    fun digit(value: Int) {
        if (input.append(value)) render() else AppToast.show(this, "最多六位，可退格修改")
    }
    val keypad = View.OnKeyListener { _, key, event ->
        val number = when (key) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> key - KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> key - KeyEvent.KEYCODE_NUMPAD_0
            KeyEvent.KEYCODE_DEL -> -1
            else -> return@OnKeyListener false
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (number < 0) {
                input.undo()
                render()
            } else digit(number)
            jump.requestFocus()
        }
        true
    }
    handle = AppPopup.custom(
        context = this,
        title = "跳到指定时间　·　总时长 " + formatHms(duration()),
        actions = listOf(
            PopupAction(PopupActionRole.NEGATIVE, "取消"),
            PopupAction(PopupActionRole.POSITIVE, "跳转", dismissOnClick = false) {
                if (!current()) {
                    handle?.dismiss()
                    return@PopupAction
                }
                val error = input.error(duration())
                if (error != null) {
                    AppToast.show(this, error)
                    panel.topKeys.getChildAt(0).requestFocus()
                    return@PopupAction
                }
                val target = input.targetMs() ?: return@PopupAction
                handle?.dismiss()
                seekToNamedPoint(target, formatHms(target))
            },
        ),
        autoFocus = false,
        onModalAttached = { root ->
            val actions = root.findViewById<ViewGroup>(R.id.actions)
            jump = actions.getChildAt(1)
            for (index in 0 until actions.childCount) actions.getChildAt(index).setOnKeyListener(keypad)
            for (column in 0 until panel.bottomKeys.childCount) panel.bottomKeys.getChildAt(column).nextFocusDownId = jump.id
            root.post { if (handle?.isShowing == true) panel.topKeys.getChildAt(0).requestFocus() }
        },
    ) { context ->
        val inflater = LayoutInflater.from(context)
        panel = ViewTimeJumpBinding.inflate(inflater)
        val rows = listOf(panel.topKeys, panel.bottomKeys)
        val keys = listOf("1", "2", "3", "4", "5", "退格", "6", "7", "8", "9", "0", "清空")
        for ((index, label) in keys.withIndex()) {
            val row = rows[index / 6]
            val key = ItemTimeKeyBinding.inflate(inflater, row, false).root
            key.text = label
            key.setOnKeyListener(keypad)
            key.setOnClickListener {
                when (index) {
                    5 -> { input.undo(); render() }
                    11 -> { input.clear(); render() }
                    else -> digit(label.toInt())
                }
            }
            row.addView(key)
        }
        render()
        panel.root
    }
}
