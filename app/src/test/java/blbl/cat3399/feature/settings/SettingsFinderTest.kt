package blbl.cat3399.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsFinderTest {
    private val theme = SettingsTarget(0, "通用设置", SettingId.ThemePreset, "主题")
    private val quality = SettingsTarget(2, "播放设置", SettingId.PlayerPreferredQn, "默认画质")
    private val speed = SettingsTarget(2, "播放设置", SettingId.PlayerSpeed, "默认播放速度")
    private val stroke = SettingsTarget(3, "弹幕设置", SettingId.DanmakuStrokeWidthPx, "描边粗细")
    private val finder = SettingsFinder(listOf(theme, quality, speed, stroke))

    @Test
    fun emptyQueryOffersOnlyAvailableFrequentDestinations() {
        assertEquals(listOf(quality, speed, theme), finder.find("  "))
    }

    @Test
    fun findsAcrossSectionsAndPrioritizesTitleMatches() {
        assertEquals(listOf(speed, quality), finder.find("播放"))
        assertEquals(listOf(stroke), finder.find("弹幕  描边"))
        assertEquals(listOf(quality), finder.find(" 默认  画质 "))
    }

    @Test
    fun acceptsEnglishSettingKeysAndDoesNotFallBackOnNoMatch() {
        assertEquals(listOf(speed), finder.find("SPEED"))
        assertTrue(finder.find("不存在的设置").isEmpty())
    }
}
