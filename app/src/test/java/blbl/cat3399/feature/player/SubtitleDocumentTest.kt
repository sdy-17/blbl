package blbl.cat3399.feature.player

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubtitleDocumentTest {
    @get:Rule val folder = TemporaryFolder()

    private val media = SubtitleMedia("mid:7", "web", "BVabc", 42L)
    private val item = SubtitleItem("zh-CN", "简体中文", "https://example.test/track?token=secret")
    private val valid = """{"data":{"body":[
        {"from":0.125,"to":1,"content":"A < B & C > D"},
        {"from":3601.009,"to":3602.15,"content":"视频\n内容"}
    ]}}""".toByteArray()

    @Test
    fun cuesAreChronologicalAndInvalidTimestampsOrEmptyLinesAreIgnored() {
        val cues = parseSubtitleCues(JSONArray("""[
            {"from":3,"to":4,"content":"  ending "},
            {"from":-1,"to":2,"content":"before start"},
            {"from":"NaN","to":2,"content":"bad"},
            {"from":4,"to":3,"content":"reversed"},
            {"from":2.0001,"to":2.0002,"content":"rounded away"},
            {"from":1,"to":2,"content":null},
            {"from":2,"to":3,"content":"   "},
            {"from":0.125,"to":1.999,"content":"first\nline"}
        ]"""))
        assertEquals(listOf(SubtitleCue(125L, 1999L, "first line"), SubtitleCue(3000L, 4000L, "ending")), cues)
        assertTrue(buildWebVtt(cues).contains("00:00:00.125 --> 00:00:01.999\nfirst line"))
        assertTrue(buildWebVtt(emptyList()).isEmpty())
    }

    @Test
    fun searchIsLiteralAndKeepsRepeatedLinesAtTheirOwnTimestamps() {
        val cues = listOf(
            SubtitleCue(100L, 200L, "UP 主 [ABC]"),
            SubtitleCue(350L, 500L, "普通字幕"),
            SubtitleCue(500L, 850L, "UP 主 [ABC]"),
        )
        assertSame(cues, cues.searchSubtitles("  "))
        assertEquals(listOf(cues.first(), cues.last()), cues.searchSubtitles(" [aBc] "))
        assertEquals(listOf(cues[1]), cues.searchSubtitles("通字"))
        assertTrue(cues.searchSubtitles(".*").isEmpty())
        assertEquals(-1, emptyList<SubtitleCue>().subtitleIndexAt(0))
        assertEquals(0, cues.subtitleIndexAt(0))
        assertEquals(0, cues.subtitleIndexAt(199))
        assertEquals(1, cues.subtitleIndexAt(200))
        assertEquals(2, cues.subtitleIndexAt(500))
        assertEquals(2, cues.subtitleIndexAt(999))
    }

    @Test
    fun filesAreIsolatedByMediaAccountSourceLanguageAndSubtitleRevision() {
        val name = media.fileName(item)
        assertTrue(name.matches(Regex("[0-9a-f]{64}\\.vtt")))
        assertNotEquals(name, media.copy(profile = "guest").fileName(item))
        assertNotEquals(name, media.copy(source = "app").fileName(item))
        assertNotEquals(name, media.copy(bvid = "BVother").fileName(item))
        assertNotEquals(name, media.copy(cid = 43L).fileName(item))
        val english = item.copy(lan = "en")
        assertNotEquals(name, media.fileName(english))
        assertNotEquals(name, media.fileName(item.copy(url = item.url + "2")))
        val languages = listOf(item, english)
        assertSame(english, selectSubtitle(languages, "EN"))
        assertSame(item, selectSubtitle(languages, "auto"))
        assertSame(item, selectSubtitle(languages, "missing"))
    }

    @Test
    fun staleLoadsAndClicksCannotFollowThePlayerAcrossMediaOrLanguageChanges() {
        val snapshot = SubtitleRequest(media, PlaybackTimeline(), null, 7, "auto")
        assertTrue(snapshot.matches(snapshot.copy()))
        assertFalse(snapshot.matches(snapshot.copy(timeline = PlaybackTimeline())))
        assertFalse(snapshot.matches(snapshot.copy(token = 8)))
        assertFalse(snapshot.matches(snapshot.copy(language = "en")))
        assertFalse(snapshot.matches(snapshot.copy(media = media.copy(profile = "guest"))))
        assertFalse(snapshot.matches(snapshot.copy(media = media.copy(cid = 43L))))
        assertFalse(snapshot.matches(snapshot.copy(media = media.copy(source = "app"))))
    }

    @Test
    fun simultaneousPlaybackAndSearchShareOneDownloadAndDiskRestoresExactCues() = runTest {
        val directory = folder.newFolder()
        val cache = SubtitleCache()
        var calls = 0
        suspend fun load() = cache.load(directory, media, item) { url, maxBytes ->
            assertEquals(item.url, url)
            assertEquals(2 * 1024 * 1024, maxBytes)
            calls++
            yield()
            valid
        }
        val first = async { load() }
        val second = async { load() }
        val document = first.await()
        assertSame(document, second.await())
        assertEquals(1, calls)
        val text = document.file.readText()
        assertTrue(text.contains("A &lt; B &amp; C &gt; D"))
        assertTrue(text.contains("01:00:01.009 --> 01:00:02.150"))
        val cold = SubtitleCache().load(directory, media, item) { _, _ -> error("Unexpected download") }
        assertEquals(document, cold)
        assertEquals("视频 内容", cold.cues.last().text)
    }

    @Test
    fun expiredFilesTruncationAndExternalCacheClearsRecoverOnNextRead() = runTest {
        val directory = folder.newFolder()
        var calls = 0
        val cache = SubtitleCache()
        suspend fun load(store: SubtitleCache) = store.load(directory, media, item) { _, _ ->
            calls++
            valid
        }
        val document = load(cache)
        assertTrue(document.file.setLastModified(System.currentTimeMillis() - 13 * 60 * 60 * 1000L))
        assertEquals(document, load(cache))
        document.file.writeText(document.file.readText().substringBefore("01:00:01.009"))
        assertEquals(document, load(SubtitleCache()))
        assertTrue(document.file.delete())
        assertEquals(document, load(cache))
        assertEquals(4, calls)
    }

    @Test
    fun cancelledOversizedAndMalformedResponsesLeaveNoCacheEntry() = runTest {
        val directory = folder.newFolder()
        val cache = SubtitleCache()
        val started = CompletableDeferred<Unit>()
        val download = async {
            cache.load(directory, media, item) { _, _ ->
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        download.cancelAndJoin()
        for (invalid in listOf(
            ByteArray(MAX_SUBTITLE_BYTES + 1),
            "<html>error</html>".toByteArray(),
            """{"body":[]}""".toByteArray(),
            """{"body":[{"from":1,"to":0,"content":"bad"}]}""".toByteArray(),
        )) {
            assertTrue(runCatching { cache.load(directory, media, item) { _, _ -> invalid } }.isFailure)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        }
        val body = """{"body":[{"from":1,"to":2,"content":"recovered"}]}""".toByteArray()
        assertEquals("recovered", cache.load(directory, media, item) { _, _ -> body }.cues.single().text)
    }

    @Test
    fun diskCacheCapsFilesAndKeepsLatestTrack() = runTest {
        val directory = folder.newFolder()
        val cache = SubtitleCache()
        repeat(26) {
            cache.load(directory, media.copy(cid = it.toLong() + 1), item) { _, _ -> valid }
        }
        assertTrue(directory.listFiles().orEmpty().size <= 24)
        assertTrue(File(directory, media.copy(cid = 26).fileName(item)).isFile)
        assertFalse(directory.listFiles().orEmpty().any { it.extension == "tmp" })
    }
}
