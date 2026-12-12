package blbl.cat3399.feature.video.comment

import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import blbl.cat3399.R
import blbl.cat3399.core.image.ImageLoader
import blbl.cat3399.core.ui.FocusReturn

internal data class VideoCommentImageViewerViews(
    val container: View,
    val image: VideoCommentImageView,
    val previous: View,
    val next: View,
)

internal class VideoCommentImageViewerController(
    private val views: VideoCommentImageViewerViews,
    private val currentFocusProvider: () -> View?,
    private val fallbackFocusProvider: () -> View?,
) {
    private val focusReturn = FocusReturn()
    private var pictures: List<VideoCommentPicture> = emptyList()
    private var index: Int = 0
    private var closingKey: Int? = null
    private val status: TextView = views.container.findViewById(R.id.tv_comment_image_status)

    init {
        views.container.visibility = View.GONE
        ImageLoader.loadInto(views.image, null)
        views.image.resetViewport()

        views.container.setOnClickListener {
            if (!isVisible()) return@setOnClickListener
            close()
        }

        // Keep a single keyboard target, even when opening a thumbnail in touch mode.
        views.container.isFocusableInTouchMode = true
        views.container.contentDescription = views.container.context.getString(R.string.comment_viewer_close)
        views.previous.setOnClickListener { if (isVisible() && !views.image.isZoomed()) previous() }
        views.next.setOnClickListener { if (isVisible() && !views.image.isZoomed()) next() }
        views.image.setOnClickListener {
            if (!isVisible()) return@setOnClickListener
            if (views.image.hasImage()) views.image.toggleDpadZoom() else render()
        }
        views.image.onBlankAreaTap = { close() }
        views.image.onImageStateChanged = { if (isVisible()) updateNavigationUi() }
    }

    fun isVisible(): Boolean = views.container.visibility == View.VISIBLE

    fun open(pictures: List<VideoCommentPicture>, startIndex: Int = 0): Boolean {
        val safePictures =
            pictures.mapNotNull { picture ->
                val url = picture.url.trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
                if (url == picture.url) picture else picture.copy(url = url)
            }
        if (safePictures.isEmpty()) return false

        this.pictures = safePictures
        index = startIndex.coerceIn(0, safePictures.lastIndex)
        if (!isVisible()) focusReturn.capture(currentFocusProvider())

        views.container.visibility = View.VISIBLE
        views.container.bringToFront()
        views.container.invalidate()
        views.container.requestLayout()
        views.container.requestFocus()
        render()
        return true
    }

    fun close(restoreFocus: Boolean = true) {
        if (!isVisible()) return

        views.container.visibility = View.GONE
        ImageLoader.loadInto(views.image, null)
        views.image.resetViewport()
        pictures = emptyList()
        index = 0

        if (!restoreFocus) {
            focusReturn.clear()
            return
        }

        focusReturn.restoreAndClear(fallback = fallbackFocusProvider(), postOnFail = false)
    }

    fun handleBack(): Boolean {
        if (!isVisible()) return false
        if (views.image.isZoomed()) views.image.resetViewport() else close()
        return true
    }

    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // The player dispatches global shortcuts even after the viewer has been hidden.
        if (closingKey == event.keyCode) {
            if (event.action == KeyEvent.ACTION_UP) {
                closingKey = null
                return true
            }
            if (event.repeatCount > 0) return true
            closingKey = null
        }
        if (!isVisible()) return false
        val action = commentImageAction(event.keyCode, views.image.isZoomed(), event.repeatCount > 0) ?: return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        when (action) {
            CommentImageAction.BACK -> {
                handleBack()
                if (!isVisible()) closingKey = event.keyCode
            }
            CommentImageAction.ACTIVATE -> views.image.performClick()
            CommentImageAction.PREVIOUS -> previous()
            CommentImageAction.NEXT -> next()
            CommentImageAction.PAN_LEFT -> views.image.panLeft()
            CommentImageAction.PAN_RIGHT -> views.image.panRight()
            CommentImageAction.PAN_UP -> views.image.panUp()
            CommentImageAction.PAN_DOWN -> views.image.panDown()
            CommentImageAction.CONSUME -> Unit
        }
        return true
    }

    private fun render() {
        val currentPictures = pictures
        if (currentPictures.isEmpty()) {
            close()
            return
        }

        val idx = index.coerceIn(0, currentPictures.lastIndex)
        index = idx
        val picture = currentPictures[idx]
        views.image.resetViewport()
        ImageLoader.loadInto(views.image, picture.url)
        updateNavigationUi()
    }

    private fun previous() {
        if (pictures.size <= 1) return
        if (index <= 0) return
        index -= 1
        render()
    }

    private fun next() {
        if (pictures.size <= 1) return
        if (index >= pictures.lastIndex) return
        index += 1
        render()
    }

    private fun updateNavigationUi() {
        if (pictures.isEmpty()) return
        val zoomed = views.image.isZoomed()
        val hasPrevious = !zoomed && index > 0
        val hasNext = !zoomed && index < pictures.lastIndex
        views.previous.visibility = if (hasPrevious) View.VISIBLE else View.GONE
        views.next.visibility = if (hasNext) View.VISIBLE else View.GONE
        views.image.onNavigatePrevious = if (hasPrevious) ::previous else null
        views.image.onNavigateNext = if (hasNext) ::next else null
        val hint = status.context.getString(
            when {
                !views.image.hasImage() -> R.string.comment_viewer_retry
                zoomed -> R.string.comment_viewer_pan
                pictures.size > 1 -> R.string.comment_viewer_gallery
                else -> R.string.comment_viewer_zoom
            },
        )
        val text = status.context.getString(R.string.comment_viewer_page, index + 1, pictures.size, hint)
        if (status.text != text) {
            status.text = text
            views.image.contentDescription = status.context.getString(
                R.string.comment_viewer_description, index + 1, pictures.size, hint,
            )
        }
    }
}
