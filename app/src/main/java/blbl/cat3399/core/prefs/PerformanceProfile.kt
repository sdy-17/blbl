package blbl.cat3399.core.prefs

import android.content.Context
import blbl.cat3399.core.ui.popup.AppPopup

/** Image quality remains individually adjustable after selecting a preset. */
enum class PerformanceProfile(
    val label: String,
    private val description: String,
    private val imageQuality: String,
    private val previewMiB: Int,
    private val poolMiB: Int,
    private val heapDivisor: Int,
    internal val liveBatchMs: Long,
    internal val liveHistory: Int,
) {
    SMOOTH("流畅", "小图 · 精简弹幕动效 · 小缓存", "small", 4, 6, 24, 80, 500),
    BALANCED("均衡", "中图 · 标准弹幕 · 适中缓存", "medium", 12, 18, 12, 50, 1200),
    DETAILED("精致", "大图 · 更快显示弹幕 · 较大缓存", "large", 24, 50, 8, 32, 2000),
    ;

    internal fun imagePixelLimit(heapBytes: Long): Long =
        minOf(previewMiB * MIB, heapBytes / 12).coerceAtLeast(MIB) / 4

    internal fun danmakuPoolLimit(heapBytes: Long): Long =
        minOf(poolMiB * MIB, heapBytes / heapDivisor).coerceAtLeast(MIB)

    companion object {
        private const val MIB = 1024L * 1024L
        private const val KEY = "performance_profile"

        private fun prefs(context: Context) =
            context.applicationContext.getSharedPreferences("blbl_prefs", Context.MODE_PRIVATE)

        fun current(context: Context): PerformanceProfile {
            val name = prefs(context).getString(KEY, null)
            return entries.firstOrNull { it.name == name } ?: BALANCED
        }

        fun show(context: Context, onChanged: () -> Unit = {}) {
            AppPopup.singleChoice(
                context = context,
                title = "性能档位",
                items = entries.map { "${it.label}   ${it.description}" },
                checkedIndex = current(context).ordinal,
            ) { index, _ ->
                val profile = entries[index]
                prefs(context).edit()
                    .putString(KEY, profile.name)
                    .putString("image_quality", profile.imageQuality)
                    .apply()
                onChanged()
            }
        }
    }
}
