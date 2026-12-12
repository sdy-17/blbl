package blbl.cat3399.feature.video

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import blbl.cat3399.R
import blbl.cat3399.core.ui.ThemeColor

/** One static draw pass for the visible rows. No per-cell views, images or animation timer. */
class FeedSkeleton(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ThemeColor.resolve(context, R.attr.blblOnPageBackdrop, android.R.color.white)
    }
    private val dp = resources.displayMetrics.density
    private val margin = resources.getDimension(R.dimen.video_card_margin)
    private val titleHeight = resources.getDimension(R.dimen.video_card_title_text_size)
    var posterCovers = false
    var columns: Int = 1
        set(value) {
            val next = value.coerceIn(1, 6)
            if (field == next) return
            field = next
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val gap = 8f * dp
        val step = (width - 2 * gap) / columns
        val cardWidth = step - 2 * margin
        if (cardWidth <= 0f) return
        val coverHeight = if (posterCovers) cardWidth * 17 / 12 else cardWidth * 9 / 16
        val radius = 12f * dp
        var y = gap + margin
        while (y < height) {
            for (i in 0 until columns) {
                val x = gap + margin + step * i
                val line = y + coverHeight + 10 * dp
                paint.alpha = 20
                canvas.drawRoundRect(x, y, x + cardWidth, y + coverHeight, radius, radius, paint)
                paint.alpha = 28
                canvas.drawRoundRect(x, line, x + cardWidth * .81f, line + titleHeight * .7f, gap, gap, paint)
                paint.alpha = 16
                canvas.drawRoundRect(x, line + titleHeight, x + cardWidth * .46f, line + titleHeight * 1.55f, gap, gap, paint)
            }
            y += coverHeight + 3 * titleHeight + 2 * margin + gap
        }
    }
}
