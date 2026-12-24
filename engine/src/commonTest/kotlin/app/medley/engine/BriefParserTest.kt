package app.medley.engine

import kotlin.test.*

class BriefParserTest {
    private fun p(s: String) = BriefParser.parse(s)

    @Test fun emptyRequestLeavesEverythingOpen() = assertEquals(Brief(), p("  "))

    @Test fun reelWithLengthAndPace() {
        val b = p("Make an upbeat 15 second reel from my weekend, best 8 shots")
        assertEquals(setOf(OutputKind.REEL), b.kinds); assertEquals(15, b.durationSec)
        assertEquals(Pace.QUICK, b.pace); assertEquals(8, b.maxItems); assertNull(b.versions)
    }

    @Test fun severalCollages() {
        val b = p("3 collages of 4 photos each, black and white, square")
        assertEquals(setOf(OutputKind.COLLAGE), b.kinds); assertEquals(3, b.versions); assertEquals(4, b.maxItems)
        assertEquals(Look.MONO, b.look); assertEquals(Format.SQUARE, b.format)
    }

    @Test fun german() {
        val b = p("Ein ruhiges Video, 30 Sekunden, ohne Ton, nur Strandbilder mit dem Text \"Sylt 2026\"")
        assertEquals(setOf(OutputKind.REEL), b.kinds); assertEquals(30, b.durationSec); assertFalse(b.sound)
        assertEquals(Pace.CALM, b.pace); assertEquals("Sylt 2026", b.title); assertEquals(listOf("beach"), b.subjects)
    }

    @Test fun portuguese() {
        val b = p("Duas colagens da praia com fundo preto, sem som")
        assertEquals(setOf(OutputKind.COLLAGE), b.kinds); assertEquals(2, b.versions)
        assertEquals(Backdrop.BLACK, b.backdrop); assertEquals(listOf("beach"), b.subjects); assertFalse(b.sound)
    }

    @Test fun titleWordsAreNotInstructions() {
        val b = p("a collage titled Beach dogs")
        assertEquals("Beach dogs", b.title); assertEquals(emptyList(), b.subjects)
    }

    @Test fun negatedSubjectAndKind() {
        assertEquals(emptyList(), p("collage without food").subjects)
        assertEquals(setOf(OutputKind.COLLAGE), p("a collage, no video please").kinds)
    }

    @Test fun videosAsMaterialOrResult() {
        assertEquals(setOf(OutputKind.VIDEO_GRID), p("video collage").kinds)
        assertEquals(setOf(OutputKind.VIDEO_GRID), p("a collage of my videos side by side").kinds)
        assertEquals(setOf(OutputKind.COLLAGE, OutputKind.REEL), p("a collage and a reel").kinds)
        assertEquals(setOf(OutputKind.CAROUSEL), p("carousel for the feed").kinds)
        assertEquals(setOf(OutputKind.REEL), p("video of my dog").kinds)
    }

    @Test fun shortWordsDoNotMatchInsideOthers() {
        assertEquals(emptyList(), p("make a card for march, category seasonal").subjects)
        assertEquals(Look.NATURAL, p("switch sweet photos").look)
    }

    @Test fun modelReplyIsCheckedField() {
        val base = p("collage")
        val b = BriefAi.merge(base, "Sure! ```json\n{\"outputs\":[\"reel\",\"hologram\"],\"seconds\":9000,\"look\":\"Warm\",\"format\":\"7:2\",\"subjects\":[\"beach\",\"rm -rf\"]}\n```")!!
        assertEquals(setOf(OutputKind.REEL), b.kinds); assertEquals(180, b.durationSec); assertEquals(Look.WARM, b.look)
        assertNull(b.format); assertEquals(listOf("beach"), b.subjects)
        assertNull(BriefAi.merge(base, "I cannot help with that"))
        assertNull(BriefAi.merge(base, "{broken"))
    }

    @Test fun dynamicVideoCollages() {
        val b = p("a dynamic video collage of 9 videos, really exciting, 20 seconds")
        assertEquals(setOf(OutputKind.VIDEO_GRID), b.kinds); assertEquals(9, b.maxItems); assertEquals(Energy.BOLD, b.energy); assertEquals(20, b.durationSec)
        assertEquals(setOf(OutputKind.VIDEO_GRID), p("animierte Kollage").kinds)
        assertNull(p("make 3 videos").maxItems)
    }

    @Test fun textIsReadOnTopOfTheSettings() {
        val mine = Brief(look = Look.WARM, pace = Pace.CALM, backdrop = Backdrop.BLACK, border = 0.1f, sound = false, versions = 2)
        assertEquals(mine, BriefParser.parse("", mine))
        val b = BriefParser.parse("quick reel, black and white", mine)
        assertEquals(Look.MONO, b.look); assertEquals(Pace.QUICK, b.pace); assertEquals(Backdrop.BLACK, b.backdrop); assertEquals(0.1f, b.border); assertFalse(b.sound)
    }
}
