package blbl.cat3399.feature.video.comment

import android.view.KeyEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentImageControlsTest {
    @Test fun normalPhotosZoomByTwoAndTallScreenshotsFillWidthWithinLimit() {
        assertEquals(2f, commentImageZoom(1920, 1080, 1280, 720), 0.001f)
        assertEquals(3f, commentImageZoom(1500, 1000, 600, 1200), 0.001f)
        assertEquals(5f, commentImageZoom(1920, 1080, 10, Int.MAX_VALUE), 0.001f)
        assertEquals(1f, commentImageZoom(0, 500, 10, 10), 0.001f)
        assertEquals(1f, commentImageZoom(500, 300, -1, -1), 0.001f)
    }

    @Test fun arrowsNavigateOnlyAtFitScale() {
        assertEquals(CommentImageAction.PREVIOUS, commentImageAction(KeyEvent.KEYCODE_DPAD_LEFT, false, false))
        assertEquals(CommentImageAction.NEXT, commentImageAction(KeyEvent.KEYCODE_DPAD_RIGHT, false, false))
        assertEquals(CommentImageAction.PAN_LEFT, commentImageAction(KeyEvent.KEYCODE_DPAD_LEFT, true, false))
        assertEquals(CommentImageAction.PAN_RIGHT, commentImageAction(KeyEvent.KEYCODE_DPAD_RIGHT, true, true))
        assertEquals(CommentImageAction.PAN_DOWN, commentImageAction(KeyEvent.KEYCODE_DPAD_DOWN, true, true))
        assertEquals(CommentImageAction.CONSUME, commentImageAction(KeyEvent.KEYCODE_DPAD_UP, false, false))
    }

    @Test fun holdingOkOrBackDoesNotToggleOrExitTwice() {
        for (key in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_A)) {
            assertEquals(CommentImageAction.ACTIVATE, commentImageAction(key, true, false))
            assertEquals(CommentImageAction.CONSUME, commentImageAction(key, true, true))
        }
        for (key in listOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B)) {
            assertEquals(CommentImageAction.BACK, commentImageAction(key, false, false))
            assertEquals(CommentImageAction.CONSUME, commentImageAction(key, false, true))
        }
    }

    @Test fun explicitPageKeysWorkWhenZoomedAndVolumeIsUntouched() {
        assertEquals(CommentImageAction.PREVIOUS, commentImageAction(KeyEvent.KEYCODE_PAGE_UP, true, false))
        assertEquals(CommentImageAction.NEXT, commentImageAction(KeyEvent.KEYCODE_MEDIA_NEXT, true, false))
        assertEquals(CommentImageAction.CONSUME, commentImageAction(KeyEvent.KEYCODE_PAGE_DOWN, true, true))
        assertEquals(CommentImageAction.CONSUME, commentImageAction(KeyEvent.KEYCODE_DPAD_LEFT, false, true))
        assertNull(commentImageAction(KeyEvent.KEYCODE_VOLUME_UP, true, false))
    }

    @Test fun tappingAPictureOnlyCommentOpensImagesInsteadOfEmptyThread() {
        val item = checkNotNull(parseVideoCommentReplyItem(JSONObject().put("rpid", 12), 18, null, true, 0L))
        assertFalse(item.openPicturesOnClick(touchMode = true))
        assertTrue(item.copy(noteCvid = 2L).openPicturesOnClick(touchMode = true))
        val withPicture = item.copy(pictures = listOf(VideoCommentPicture("photo")))
        assertTrue(withPicture.openPicturesOnClick(touchMode = true))
        val withThread = withPicture.copy(replyCount = 2)
        assertFalse(withThread.openPicturesOnClick(touchMode = true))
        assertTrue(withThread.openPicturesOnClick(touchMode = false))
    }
}
