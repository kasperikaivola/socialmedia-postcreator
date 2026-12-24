package app.medley.engine

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.*

class EngineTest {
    // Pixels

    private fun checker(w: Int, h: Int, cell: Int, blur: Boolean = false) = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        val v = if (blur) (127 + 90 * kotlin.math.sin(x / 40.0) * kotlin.math.sin(y / 40.0)).toInt() else if ((x / cell + y / cell) % 2 == 0) 220 else 40
        (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    }

    @Test fun sharpBeatsBlurry() {
        val sharp = PixelAnalysis.analyze(checker(256, 192, 8), 256, 192)
        val soft = PixelAnalysis.analyze(checker(256, 192, 8, blur = true), 256, 192)
        assertTrue(sharp.sharpness > 0.8f && soft.sharpness < 0.18f, "sharp=${sharp.sharpness} soft=${soft.sharpness}")
    }

    @Test fun darkFramesScoreLowOnExposure() {
        val dark = PixelAnalysis.analyze(IntArray(64 * 64) { 0xFF050505.toInt() }, 64, 64)
        val mid = PixelAnalysis.analyze(IntArray(64 * 64) { 0xFF808080.toInt() }, 64, 64)
        assertTrue(dark.exposure < 0.1f && mid.exposure > 0.9f)
    }

    @Test fun findsAnOffCentreSubject() {
        val w = 240; val h = 160; val rnd = Random(1)
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (x in 150..200 && y in 40..110) (0xFF shl 24) or ((200 + rnd.nextInt(50)) shl 16) or (rnd.nextInt(80) shl 8) else 0xFF88AACC.toInt()
        }
        val f = PixelAnalysis.analyze(px, w, h).salient
        assertTrue(abs(f.centerX - 175f / w) < 0.08f && abs(f.centerY - 75f / h) < 0.1f, "$f")
        val crop = SmartCrop.crop(w.toFloat() / h, 9f / 16, f)
        assertTrue(crop.left < 150f / w + 0.02f && crop.right > 200f / w - 0.02f, "$crop")
    }

    @Test fun hashSurvivesBrightnessChange() {
        val rnd = Random(3); val base = IntArray(128 * 128) { i -> val v = 60 + (i % 128) / 2 + (i / 128) / 3 + rnd.nextInt(6); (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        val lighter = IntArray(base.size) { i -> val v = (base[i] and 0xFF) + 20; (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        assertTrue(PixelAnalysis.hashDistance(PixelAnalysis.analyze(base, 128, 128).hash, PixelAnalysis.analyze(lighter, 128, 128).hash) <= 2)
    }

    // Layout

    @Test fun layoutsTileTheCanvas() {
        val rnd = Random(5)
        for (n in 1..9) for (canvas in listOf(0.5625f, 0.8f, 1f, 1.91f)) {
            val items = List(n) { LayoutItem(listOf(0.5625f, 0.75f, 1f, 1.33f, 1.78f).random(rnd), 0.5f + rnd.nextFloat(), NRect(0.3f, 0.3f, 0.7f, 0.7f)) }
            val all = LayoutEngine.arrange(items, canvas)
            assertTrue(all.isNotEmpty())
            for (cells in all) {
                assertEquals(items.indices.toSet(), cells.map { it.item }.toSet())
                assertEquals(1f, cells.sumOf { it.rect.area.toDouble() }.toFloat(), 1e-3f)
                assertTrue(cells.all { it.rect.width > 0.05f && it.rect.height > 0.05f }, "n=$n canvas=$canvas $cells")
            }
        }
    }

    @Test fun shufflingNeverJustMirrors() {
        val items = List(6) { LayoutItem(listOf(1.5f, 1.33f, 0.75f)[it % 3], 1f, NRect(0.3f, 0.3f, 0.7f, 0.7f)) }
        fun shape(c: List<Cell>, fx: Boolean) = c.map { val l = (it.rect.left * 20).toInt(); val r = (it.rect.right * 20).toInt(); if (fx) 20 - r to 20 - l else l to r }.toSet() to c.map { (it.rect.top * 20).toInt() }.sorted()
        val all = LayoutEngine.arrange(items, 0.8f)
        for (i in all.indices) for (j in 0 until i) assertNotEquals(shape(all[i], true), shape(all[j], false))
    }

    @Test fun matchingShapesAreHardlyCropped() {
        // Two landscape shots belong on top of each other in a portrait canvas.
        val items = List(2) { LayoutItem(1.5f, 1f, NRect(0.2f, 0.2f, 0.8f, 0.8f)) }
        val best = LayoutEngine.arrange(items, 0.8f).first()
        assertTrue(best.all { it.rect.width > 0.99f }, "$best")
    }

    @Test fun strongestPhotoGetsMostSpace() {
        val items = List(5) { LayoutItem(1f, if (it == 2) 2.2f else 0.8f, NRect(0.3f, 0.3f, 0.7f, 0.7f)) }
        val best = LayoutEngine.arrange(items, 0.8f).first()
        assertEquals(2, best.maxBy { it.rect.area }.item)
    }

    // Selection

    @Test fun burstKeepsTheSharpestShot() {
        val h = 0x0F0F_3C3C_5A5A_1234L
        val s = Curator.select(listOf(photo("a", hash = h, sharp = 0.5f, at = 1000), photo("b", hash = h xor 0b111, sharp = 0.9f, at = 1500),
            photo("c", at = 2_000_000), photo("d", at = 3_000_000)), Brief(), 9)
        assertEquals(listOf("b", "c", "d"), s.picked.map { it.id }); assertEquals(Skip.DUPLICATE, s.skipped["a"])
    }

    @Test fun neverThrowsAwayTheLastPhotos() {
        val h = 42L
        val s = Curator.select(List(3) { photo("p$it", hash = h, sharp = 0.05f) }, Brief(), 9)
        assertEquals(2, s.picked.size)
    }

    @Test fun subjectFilterOnlyAppliesWhenRecognised() {
        val items = listOf(photo("a", labels = listOf("Beach")), photo("b", labels = listOf("Sand")), photo("c", labels = listOf("Cat")))
        assertEquals(setOf("a", "b"), Curator.select(items, Brief(subjects = listOf("beach")), 9).picked.map { it.id }.toSet())
        assertEquals(3, Curator.select(items, Brief(subjects = listOf("snow")), 9).picked.size)
    }

    @Test fun userTapsWin() {
        val items = List(12) { photo("p$it", sharp = if (it == 0) 0.01f else 0.8f) }
        val s = Curator.select(items, Brief(maxItems = 4), 9, Curator.Overrides(keep = setOf("p0"), drop = setOf("p1")))
        assertTrue(s.picked.any { it.id == "p0" }); assertEquals(Skip.BY_USER, s.skipped["p1"]); assertEquals(4, s.picked.size)
    }

    // Planning

    @Test fun reelHitsTheRequestedLength() {
        for (sec in listOf(5, 12, 15, 30, 60)) for (pace in Pace.entries) {
            val items = List(10) { photo("p$it", at = it * 1_000_000L) } + List(4) { video("v$it", at = it * 1_500_000L) }
            val r = Planner.plan(items, Brief(setOf(OutputKind.REEL), durationSec = sec, pace = pace)).posts.single() as Post.Reel
            assertEquals(sec * 1000L, r.durationMs, "$sec s, $pace")
            assertTrue(r.scenes.all { it.holdMs >= 1000 })
        }
    }

    @Test fun clipsStayInsideTheirVideo() {
        val items = listOf(video("a", ms = 1200), video("b", ms = 3000), video("c", ms = 60_000), photo("p"))
        for (pace in Pace.entries) for (sec in listOf(null, 8, 40)) {
            val r = Planner.plan(items, Brief(setOf(OutputKind.REEL), pace = pace, durationSec = sec)).posts.single() as Post.Reel
            r.scenes.filterIsInstance<Scene.Clip>().forEach { c ->
                val d = items.first { it.id == c.item }.ref.durationMs
                assertTrue(c.startMs >= 0 && c.startMs + c.holdMs <= d, "$c in $d")
            }
        }
    }

    @Test fun aClipThatWouldLoseItsSubjectIsShownInAWindow() {
        val wide = video("w", 1920, 1080).let { it.copy(pixels = it.pixels.copy(salient = NRect(0.2f, 0.2f, 0.8f, 0.8f))) }
        val c = (Planner.plan(listOf(wide, video("t")), Brief(setOf(OutputKind.REEL), order = Order.AS_PICKED)).posts.single() as Post.Reel).scenes.filterIsInstance<Scene.Clip>()
        val w = c.first { it.item == "w" }
        assertTrue(w.window.height < 0.5f && w.crop.width > 0.69f && w.soft != null)
        assertEquals(w.window.width * 0.5625f / w.window.height, w.crop.width * (1920f / 1080) / w.crop.height, 0.01f)
        assertTrue(c.filter { it.item == "t" }.all { it.window == NRect.Full && it.soft == null })
        assertTrue(Format.entries.all { f -> listOf(0.4f, 0.75f, 1f, 1.78f, 3f).all { a -> SmartCrop.window(a, f.aspect).let { it.left >= 0 && it.right <= 1 && it.top >= 0 && it.bottom <= 1 && it.area > 0.2f } } })
    }

    @Test fun landscapePhotosShareAVerticalFrame() {
        val items = List(6) { photo("l$it", 4000, 3000, at = it * 1000_000L) }
        val r = Planner.plan(items, Brief(setOf(OutputKind.REEL))).posts.single() as Post.Reel
        assertTrue(r.scenes.all { it is Scene.Spread }); assertEquals(2, r.scenes.size)
        assertEquals(items.map { it.id }.toSet(), r.scenes.flatMap { it.itemIds }.toSet())
    }

    @Test fun calmReelsFadeBetweenScenesButNotAtTheEnds() {
        val r = Planner.plan(List(4) { photo("p$it") }, Brief(setOf(OutputKind.REEL), pace = Pace.CALM)).posts.single() as Post.Reel
        val first = r.scenes.first(); val last = r.scenes.last()
        assertEquals(1f, Motion.brightness(first, 0)); assertTrue(Motion.brightness(first, first.holdMs - 10) < 0.1f)
        assertTrue(Motion.brightness(last, 0) < 0.1f); assertEquals(1f, Motion.brightness(last, last.holdMs - 10))
    }

    @Test fun surpriseMeGivesAMix() {
        val items = List(7) { photo("p$it") } + List(2) { video("v$it") }
        assertEquals(OutputKind.entries.toSet(), Planner.plan(items, Brief()).posts.map { it.kind }.toSet())
    }

    @Test fun versionsUseDifferentPhotosWhenThereAreEnough() {
        val items = List(12) { photo("p$it", at = it * 1_000_000L) }
        val posts = Planner.plan(items, Brief(setOf(OutputKind.COLLAGE), versions = 3, maxItems = 4)).posts
        assertEquals(12, posts.flatMap { it.items }.toSet().size)
        val few = Planner.plan(items.take(4), Brief(setOf(OutputKind.COLLAGE), versions = 3, maxItems = 4)).posts.map { it as Post.Stills }
        assertEquals(3, few.map { p -> p.pages[0].cells.map { it.rect } }.toSet().size)
    }

    @Test fun cropsAlwaysMatchTheirCells() {
        val shapes = listOf(4000 to 3000, 3000 to 4000, 1080 to 1920, 1920 to 1080, 2000 to 2000, 6000 to 1500)
        for (f in Format.entries) for (b in Backdrop.entries) for (n in 1..9) {
            val items = List(n) { val (w, h) = shapes[it % shapes.size]; photo("p$it", w, h) }
            val page = (Planner.plan(items, Brief(setOf(OutputKind.COLLAGE), format = f, backdrop = b, maxItems = n, title = "Hello")).posts[0] as Post.Stills).pages[0]
            for (c in page.cells) {
                val i = items.first { it.id == c.item }
                val shown = c.crop.width * i.ref.aspect / c.crop.height
                assertEquals(c.rect.width * f.aspect / c.rect.height, shown, shown * 0.01f, "$f $b $n")
                assertTrue(c.crop.left >= -1e-4 && c.crop.right <= 1.0001f && c.crop.top >= -1e-4 && c.crop.bottom <= 1.0001f)
            }
        }
    }

    @Test fun swapReframesBothPictures() {
        val items = listOf(photo("a", 4000, 3000), photo("b", 3000, 4000), photo("c", 2000, 2000)); val map = items.associateBy { it.id }
        val post = Planner.plan(items, Brief(setOf(OutputKind.COLLAGE))).posts[0] as Post.Stills
        val s = Planner.swap(post, 0, 0, 1, map)
        assertEquals(post.pages[0].cells[0].item, s.pages[0].cells[1].item)
        assertEquals(post.pages[0].cells[0].rect, s.pages[0].cells[0].rect)
        assertEquals(post, Planner.swap(s, 0, 0, 1, map))
    }

    @Test fun oddSelectionsNeverCrash() {
        val rnd = Random(11)
        repeat(300) { round ->
            val items = List(1 + rnd.nextInt(25)) { i ->
                if (rnd.nextFloat() < 0.35f) video("v$round-$i", 640 + rnd.nextInt(3000), 480 + rnd.nextInt(3000), 150L + rnd.nextInt(40_000), rnd.nextLong(1L shl 40))
                else photo("p$round-$i", 300 + rnd.nextInt(6000), 300 + rnd.nextInt(6000), rnd.nextFloat(), at = if (rnd.nextBoolean()) rnd.nextLong(1L shl 40) else null)
            }
            val brief = Brief(kinds = OutputKind.entries.filter { rnd.nextFloat() < 0.4f }.toSet(), format = Format.entries.randomOrNull(rnd).takeIf { rnd.nextBoolean() },
                versions = (1 + rnd.nextInt(4)).takeIf { rnd.nextBoolean() }, maxItems = (1 + rnd.nextInt(12)).takeIf { rnd.nextBoolean() },
                durationSec = (3 + rnd.nextInt(90)).takeIf { rnd.nextBoolean() }, pace = Pace.entries.random(rnd), order = Order.entries.random(rnd).takeIf { rnd.nextBoolean() },
                backdrop = Backdrop.entries.random(rnd), title = "Hi".takeIf { rnd.nextBoolean() }, titlePlace = TitlePlace.entries.random(rnd), fit = Fit.entries.random(rnd), cuts = Cuts.entries.random(rnd),
                camera = Camera.entries.random(rnd), movement = Movement.entries.random(rnd), energy = Energy.entries.random(rnd), similar = Similar.entries.random(rnd), photosToo = rnd.nextBoolean(),
                onScreen = (2 + rnd.nextInt(9)).takeIf { rnd.nextBoolean() }, border = rnd.nextFloat() * 0.1f, gap = rnd.nextFloat() * 0.05f, corners = rnd.nextFloat() * 0.1f)
            val drop = items.filter { rnd.nextFloat() < 0.1f }.map { it.id }.toSet()
            val plan = Planner.plan(items, brief, Curator.Overrides(drop = drop))
            val map = items.associateBy { it.id }
            plan.posts.forEach { p ->
                assertTrue(p.items.none { it in drop })
                Planner.remake(p, map, brief, p.variant + 1)
                if (p is Post.Reel) { assertTrue(p.scenes.isNotEmpty()); p.at(0); p.at(p.durationMs + 5) }
                if (p is Post.Mosaic) for (t in 0..p.durationMs step 100) assertTrue(p.show.frame(t).any { it != null })
            }
        }
    }

    @Test fun planningIsFast() {
        val items = List(60) { photo("p$it", if (it % 2 == 0) 4000 else 3000, 3500) }
        repeat(20) { Planner.plan(items, Brief()) } // warm up
        val t = kotlin.time.measureTime { repeat(10) { Planner.plan(items, Brief()) } } / 10
        println("Planning 60 items: $t")
        assertTrue(t.inWholeMilliseconds < 150, "$t")
    }
}
