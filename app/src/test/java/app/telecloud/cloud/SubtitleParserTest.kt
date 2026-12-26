package app.telecloud.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleParserTest {

    @Test
    fun srtParsesCuesAndStripsTags() {
        val cues = SubtitleParser.parse(
            """
            1
            00:00:01,000 --> 00:00:03,500
            Hello <i>world</i>

            2
            00:00:04,000 --> 00:00:06,250
            Second line
            continues here
            """.trimIndent(),
            "movie.srt"
        )
        assertEquals(2, cues.size)
        assertEquals(SubtitleCue(1000L, 3500L, "Hello world"), cues[0])
        assertEquals(4000L, cues[1].startMs)
        assertEquals(6250L, cues[1].endMs)
        assertEquals("Second line\ncontinues here", cues[1].text)
    }

    @Test
    fun vttParsesHeaderSettingsAndShortTimes() {
        val cues = SubtitleParser.parse(
            """
            WEBVTT

            NOTE this block is ignored

            intro
            00:01.500 --> 00:04.000 position:50% align:center
            Welcome &amp; enjoy

            01:02:03.000 --> 01:02:05.000
            Later cue
            """.trimIndent(),
            "movie.vtt"
        )
        assertEquals(2, cues.size)
        assertEquals(SubtitleCue(1500L, 4000L, "Welcome & enjoy"), cues[0])
        assertEquals(3723000L, cues[1].startMs)
    }

    @Test
    fun assParsesDialogueWithCommasAndOverrides() {
        val cues = SubtitleParser.parse(
            """
            [Script Info]
            Title: Sample

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.20,0:00:03.45,Default,,0,0,0,,{\an8}Hello, there\Nsecond line
            Comment: 0,0:00:04.00,0:00:05.00,Default,,0,0,0,,Not a cue
            """.trimIndent(),
            "movie.ass"
        )
        assertEquals(1, cues.size)
        assertEquals(1200L, cues[0].startMs)
        assertEquals(3450L, cues[0].endMs)
        assertEquals("Hello, there\nsecond line", cues[0].text)
    }

    @Test
    fun assRespectsCustomFormatOrder() {
        val cues = SubtitleParser.parse(
            """
            [Events]
            Format: Start, End, Text
            Dialogue: 0:00:02.00,0:00:04.00,Reordered
            """.trimIndent(),
            "movie.ssa"
        )
        assertEquals(listOf(SubtitleCue(2000L, 4000L, "Reordered")), cues)
    }

    @Test
    fun formatIsDetectedFromContentWithoutExtension() {
        val vtt = SubtitleParser.parse("WEBVTT\n\n00:01.000 --> 00:02.000\nHi")
        assertEquals(1, vtt.size)
        val srt = SubtitleParser.parse("1\n00:00:01,000 --> 00:00:02,000\nHi")
        assertEquals(1, srt.size)
    }

    @Test
    fun invalidAndEmptyInputGiveNoCues() {
        assertTrue(SubtitleParser.parse("", "movie.srt").isEmpty())
        assertTrue(SubtitleParser.parse("not subtitles at all", "movie.srt").isEmpty())
        // End before start is dropped.
        assertTrue(
            SubtitleParser.parse(
                "1\n00:00:05,000 --> 00:00:04,000\nBackwards", "movie.srt"
            ).isEmpty()
        )
    }

    @Test
    fun cueAtFindsActiveCueAndGaps() {
        val cues = listOf(
            SubtitleCue(1000L, 3000L, "one"),
            SubtitleCue(3000L, 5000L, "two"),
            SubtitleCue(8000L, 9000L, "three")
        )
        assertNull(SubtitleParser.cueAt(cues, 0L))
        assertEquals("one", SubtitleParser.cueAt(cues, 1000L)?.text)
        assertEquals("one", SubtitleParser.cueAt(cues, 2999L)?.text)
        assertEquals("two", SubtitleParser.cueAt(cues, 3000L)?.text)
        assertNull(SubtitleParser.cueAt(cues, 6000L))
        assertEquals("three", SubtitleParser.cueAt(cues, 8500L)?.text)
        assertNull(SubtitleParser.cueAt(emptyList(), 1000L))
    }

    @Test
    fun cueAtPrefersMostRecentlyStartedOverlap() {
        val cues = listOf(
            SubtitleCue(1000L, 6000L, "long"),
            SubtitleCue(2000L, 3000L, "short")
        )
        assertEquals("short", SubtitleParser.cueAt(cues, 2500L)?.text)
        assertEquals("long", SubtitleParser.cueAt(cues, 4000L)?.text)
    }

    @Test
    fun supportedFileNames() {
        assertTrue(SubtitleParser.isSupportedFileName("movie.en.SRT"))
        assertTrue(SubtitleParser.isSupportedFileName("movie.vtt"))
        assertTrue(!SubtitleParser.isSupportedFileName("movie.mp4"))
        assertTrue(!SubtitleParser.isSupportedFileName("movie"))
    }
}
