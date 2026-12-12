package blbl.cat3399.feature.video.comment

import android.view.KeyEvent

internal const val COMMENT_MAX_ZOOM = 5f

// A portrait screenshot should use the available width without decoding a larger bitmap.
internal fun commentImageZoom(viewWidth: Int, viewHeight: Int, imageWidth: Int, imageHeight: Int): Float {
    if (viewWidth <= 0 || viewHeight <= 0 || imageWidth <= 0 || imageHeight <= 0) return 1f
    val fitWidth = (viewWidth.toFloat() / viewHeight) * (imageHeight.toFloat() / imageWidth)
    return fitWidth.coerceIn(2f, COMMENT_MAX_ZOOM)
}

internal enum class CommentImageAction {
    ACTIVATE, BACK, PREVIOUS, NEXT, PAN_LEFT, PAN_RIGHT, PAN_UP, PAN_DOWN, CONSUME,
}

/** Only panning repeats. A held OK or page key must not toggle zoom or fetch the whole gallery. */
internal fun commentImageAction(keyCode: Int, zoomed: Boolean, repeating: Boolean): CommentImageAction? {
    val action = when (keyCode) {
        KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> CommentImageAction.BACK
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_SPACE -> CommentImageAction.ACTIVATE
        KeyEvent.KEYCODE_DPAD_LEFT -> if (zoomed) CommentImageAction.PAN_LEFT else CommentImageAction.PREVIOUS
        KeyEvent.KEYCODE_DPAD_RIGHT -> if (zoomed) CommentImageAction.PAN_RIGHT else CommentImageAction.NEXT
        KeyEvent.KEYCODE_DPAD_UP -> if (zoomed) CommentImageAction.PAN_UP else CommentImageAction.CONSUME
        KeyEvent.KEYCODE_DPAD_DOWN -> if (zoomed) CommentImageAction.PAN_DOWN else CommentImageAction.CONSUME
        KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> CommentImageAction.PREVIOUS
        KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT -> CommentImageAction.NEXT
        KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS, KeyEvent.KEYCODE_INFO,
        KeyEvent.KEYCODE_GUIDE -> CommentImageAction.CONSUME
        else -> return null
    }
    if (!repeating) return action
    return when (action) {
        CommentImageAction.PAN_LEFT, CommentImageAction.PAN_RIGHT,
        CommentImageAction.PAN_UP, CommentImageAction.PAN_DOWN -> action
        else -> CommentImageAction.CONSUME
    }
}

/** Thumbnails go directly to their picture. A tap on the body can open replies when available. */
internal fun VideoCommentItem.openPicturesOnClick(touchMode: Boolean): Boolean =
    (pictures.isNotEmpty() || noteCvid > 0L) && (!touchMode || replyCount == 0)
