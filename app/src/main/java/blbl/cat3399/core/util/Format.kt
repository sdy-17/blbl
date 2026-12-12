package blbl.cat3399.core.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object Format {
    private val sdfHmChina =
        object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.CHINA)
        }

    private val sdfYmdChina =
        object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        }

    private val sdfYMdChina =
        object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy.M.d", Locale.CHINA)
        }

    private fun sdfHm(): SimpleDateFormat =
        sdfHmChina.get()
            ?: SimpleDateFormat("HH:mm", Locale.CHINA).also { sdfHmChina.set(it) }

    private fun sdfYmd(): SimpleDateFormat =
        sdfYmdChina.get()
            ?: SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).also { sdfYmdChina.set(it) }

    private fun sdfYMd(): SimpleDateFormat =
        sdfYMdChina.get()
            ?: SimpleDateFormat("yyyy.M.d", Locale.CHINA).also { sdfYMdChina.set(it) }

    fun duration(sec: Int): String = timecode(sec.toLong(), padMinutes = true)

    fun clock(sec: Long): String = timecode(sec, padMinutes = false)

    /** No Formatter or locale lookup on the player tick and card binding paths. */
    fun timecode(sec: Long, padMinutes: Boolean): String {
        val safe = sec.coerceAtLeast(0L)
        val hours = safe / 3600L
        val minutes = safe / 60L % 60L
        val seconds = safe % 60L
        return buildString(8) {
            if (hours > 0) append(hours).append(':')
            if ((padMinutes || hours > 0) && minutes < 10) append('0')
            append(minutes).append(':')
            if (seconds < 10) append('0')
            append(seconds)
        }
    }

    fun count(n: Long?): String {
        val value = n ?: return "-"
        val unit = when {
            value >= 100_000_000L -> 100_000_000L
            value >= 10_000L -> 10_000L
            else -> return value.toString()
        }
        val step = unit / 10
        val tenths = value / step + if (value % step >= step / 2) 1 else 0
        if (unit == 10_000L && tenths >= 100_000L) return "1.0亿"
        return buildString {
            append(tenths / 10).append('.').append(tenths % 10)
            append(if (unit == 10_000L) '万' else '亿')
        }
    }

    fun timeText(epochSec: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (epochSec <= 0) return "-"
        val whenMs = epochSec * 1000

        val now = Calendar.getInstance().apply { timeInMillis = nowMs }
        val then = Calendar.getInstance().apply { timeInMillis = whenMs }

        val sameDay =
            now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
                now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)

        return if (sameDay) {
            "今天 ${sdfHm().format(Date(whenMs))}"
        } else {
            sdfYmd().format(Date(whenMs))
        }
    }

    fun pubDateText(epochSec: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (epochSec <= 0) return ""
        val whenMs = epochSec * 1000
        val diffMs = nowMs - whenMs
        if (diffMs < 0) {
            return sdfYMd().format(Date(whenMs))
        }

        val minuteMs = 60_000L
        val hourMs = 3_600_000L
        val dayMs = 86_400_000L

        return when {
            diffMs < minuteMs -> {
                val sec = maxOf(1, diffMs / 1000)
                "${sec}秒前"
            }
            diffMs < hourMs -> {
                val min = maxOf(1, diffMs / minuteMs)
                "${min}分钟前"
            }
            diffMs < dayMs -> {
                val hour = maxOf(1, diffMs / hourMs)
                "${hour}小时前"
            }
            diffMs < 3 * dayMs -> {
                val day = maxOf(1, diffMs / dayMs)
                "${day}天前"
            }
            else -> {
                sdfYMd().format(Date(whenMs))
            }
        }
    }
}
