package blbl.cat3399.feature.player

import android.view.KeyEvent
import blbl.cat3399.core.api.video.VideoChapter
import blbl.cat3399.core.prefs.PlaybackShortcutIndex
import blbl.cat3399.core.prefs.PlaybackTool
import blbl.cat3399.core.prefs.PlayerCustomShortcut
import blbl.cat3399.core.prefs.PlayerCustomShortcutAction
import blbl.cat3399.core.prefs.PlayerCustomShortcutTrigger
import blbl.cat3399.core.prefs.PlayerCustomShortcutsStore
import org.junit.Assert.*
import org.junit.Test

class PlaybackToolsTest {
    @Test
    fun channelAndCaptionsHaveDefaultsWhenNoCustomBindingIsActive() {
        assertEquals(PlayerCustomShortcutAction.PlayNext, defaultVodRemoteAction(KeyEvent.KEYCODE_CHANNEL_UP))
        assertEquals(PlayerCustomShortcutAction.PlayPrevious, defaultVodRemoteAction(KeyEvent.KEYCODE_CHANNEL_DOWN))
        assertEquals(defaultVodRemoteAction(KeyEvent.KEYCODE_MEDIA_NEXT), defaultVodRemoteAction(KeyEvent.KEYCODE_CHANNEL_UP))
        assertEquals(defaultVodRemoteAction(KeyEvent.KEYCODE_MEDIA_PREVIOUS), defaultVodRemoteAction(KeyEvent.KEYCODE_CHANNEL_DOWN))
        assertEquals(PlayerCustomShortcutAction.ToggleSubtitles, defaultVodRemoteAction(KeyEvent.KEYCODE_CAPTIONS))
        assertNull(defaultVodRemoteAction(KeyEvent.KEYCODE_DPAD_RIGHT))
    }

    @Test
    fun groupPickerKeepsEachActionReachableInOneShortList() {
        val groups = ShortcutGroup.entries.map { PlayerCustomShortcutCatalog.optionsFor(it) }
        assertTrue(groups.all { it.size in 1..11 })
        assertEquals(PlayerCustomShortcutCatalog.actionOptions().sortedBy { it.type }, groups.flatten().sortedBy { it.type })
        assertEquals(ShortcutGroup.NAVIGATION, PlayerCustomShortcutCatalog.groupFor(PlaybackTool.NEXT_CHAPTER.key))
        assertEquals(ShortcutGroup.LIVE, PlayerCustomShortcutCatalog.groupFor(PlaybackTool.LIVE_AUDIO.key))
        assertEquals(ShortcutGroup.TEXT, PlayerCustomShortcutCatalog.groupFor(PlaybackTool.DANMAKU.key))
        assertEquals(ShortcutGroup.PLAY, PlayerCustomShortcutCatalog.groupFor(null))
    }

    @Test
    fun everyNewActionCanBeChosenAndRestored() {
        val options = PlayerCustomShortcutCatalog.actionOptions()
        assertEquals(options.size, options.map { it.type }.distinct().size)
        val tools = PlaybackTool.entries.map { tool ->
            val action = PlayerCustomShortcutAction.Tool(tool)
            assertEquals(action, PlayerCustomShortcutCatalog.createAction(tool.key))
            assertEquals(tool.title, options.single { it.type == tool.key }.label)
            assertEquals(tool.title, PlayerCustomShortcutCatalog.actionLabel(action))
            assertEquals(!tool.liveOnly, supportsVodShortcut(action))
            action
        }
        val actions = tools + PlayerCustomShortcutAction.seekSteps.map { PlayerCustomShortcutAction.SeekBy(it) }
        val bindings = actions.mapIndexed { i, action ->
            PlayerCustomShortcut(200 + i / 2, PlayerCustomShortcutTrigger.entries[i % 2], action)
        }
        val serialized = PlayerCustomShortcutsStore.serialize(bindings)
        assertEquals(bindings, PlayerCustomShortcutsStore.parse(serialized))
    }

    @Test
    fun malformedOrUnsupportedBindingsDoNotInterceptKeys() {
        val raw = """{"v":2,"items":[
            {"k":131,"t":"short","a":"seek_by","p":{"seconds":0}},
            {"k":132,"t":"short","a":"seek_by","p":{"seconds":-999}},
            {"k":133,"t":"long","a":"unknown_tool"},
            {"k":4,"t":"short","a":"sleep_timer"},
            {"k":23,"t":"short","a":"open_chapters"}
        ]}"""
        assertTrue(PlayerCustomShortcutsStore.parse(raw).isEmpty())
        val legacy = PlayerCustomShortcutsStore.parse("""[{"k":131,"a":"show_osd"}]""").single()
        assertEquals(PlayerCustomShortcutTrigger.SHORT_PRESS, legacy.trigger)
        assertEquals(PlayerCustomShortcutAction.ShowOsd, legacy.action)
    }

    @Test
    fun keyIndexDecodesOnlyOnChangeAndDropsRemovedBindings() {
        var calls = 0
        val index = PlaybackShortcutIndex { raw -> calls++; PlayerCustomShortcutsStore.parse(raw) }
        val first = PlayerCustomShortcut(131, action = PlayerCustomShortcutAction.SeekBy(-5))
        val second = PlayerCustomShortcut(131, PlayerCustomShortcutTrigger.LONG_PRESS, PlayerCustomShortcutAction.SeekBy(30))
        val raw = PlayerCustomShortcutsStore.serialize(listOf(first, second))
        repeat(200) {
            assertEquals(listOf(first, second), index.forKey(raw, 131))
            assertTrue(index.forKey(raw, 132).isEmpty())
        }
        assertEquals(1, calls)
        val updated = PlayerCustomShortcutsStore.serialize(listOf(second))
        assertEquals(listOf(second), index.forKey(updated, 131))
        assertEquals(2, calls)
        assertTrue(index.forKey(null, 131).isEmpty())
        assertTrue(index.forKey("bad json", 131).isEmpty())
        assertTrue(index.all("bad json").isEmpty())
        assertEquals(3, calls)
    }

    @Test
    fun seekStaysInsideVideoWithoutOverflowOrAccidentalEnd() {
        assertEquals(0L, relativeSeekTarget(2_000, -10, 90_000))
        assertEquals(21_000L, relativeSeekTarget(11_000, 10, 90_000))
        assertEquals(89_999L, relativeSeekTarget(60_000, 30, 90_000))
        assertEquals(0L, relativeSeekTarget(-1, 5, 1))
        assertEquals(Long.MAX_VALUE - 1, relativeSeekTarget(Long.MAX_VALUE - 10, 90, Long.MAX_VALUE))
        assertNull(relativeSeekTarget(0, 5, -1))
        assertNull(relativeSeekTarget(0, Int.MAX_VALUE, 50_000))
    }

    @Test
    fun chapterKeysRespectFirstLastAndCurrentStart() {
        val chapters = listOf(VideoChapter(5_000, "开场"), VideoChapter(15_000, "正文"))
        assertNull(adjacentChapter(emptyList(), 0, true))
        assertEquals(chapters[0], adjacentChapter(chapters, 0, true))
        assertNull(adjacentChapter(chapters, 5_000, false))
        assertEquals(chapters[1], adjacentChapter(chapters, 14_999, true))
        assertEquals(chapters[0], adjacentChapter(chapters, 15_000, false))
        assertNull(adjacentChapter(chapters, 99_999, true))
    }
}
