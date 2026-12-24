package app.medley.engine

import kotlin.math.abs
import kotlin.math.min
import kotlin.random.Random
import kotlin.test.*

class ChoreographerTest {
    private fun clips(n: Int, seed: Int = 1): List<Insight> { val r = Random(seed); return List(n) { val (w, h) = listOf(1080 to 1920, 1920 to 1080, 1080 to 1080, 1080 to 1920)[r.nextInt(4)]; video("v$it", w, h, 5000L + r.nextInt(20_000), it * 100_000L) } }
    private fun show(n: Int, b: Brief = Brief(), format: Format = Format.STORY, variant: Int = 0, limit: Int = 12) = Choreographer.stage(clips(n), b, format.aspect, variant, limit)
    private fun everyBrief(test: (Brief) -> Unit) = Movement.entries.forEach { m -> Energy.entries.forEach { e -> Pace.entries.forEach { p -> test(Brief(movement = m, energy = e, pace = p)) } } }

    @Test fun tilesAlwaysCoverTheCanvasExactlyWhenResizing() {
        val items = List(7) { LayoutItem(listOf(0.56f, 1.78f, 1f)[it % 3], 1f, NRect(0.3f, 0.3f, 0.7f, 0.7f)) }
        val rnd = Random(2)
        for (t in LayoutEngine.tilings(items, 0.5625f)) repeat(200) {
            val e = FloatArray(7) { if (rnd.nextFloat() < 0.3f) 0f else rnd.nextFloat() * 5 }.also { a -> if (a.all { it == 0f }) a[0] = 1f }
            val r = t.place(e, NRect.Full)
            assertEquals(1f, r.sumOf { it.area.toDouble() }.toFloat(), 1e-3f)
            e.indices.forEach { if (e[it] == 0f) assertTrue(r[it].area < 1e-4f) }
            val f = FloatArray(7) { if (rnd.nextFloat() < 0.3f) 0f else rnd.nextFloat() * 5 }.also { a -> if (a.all { it == 0f }) a[0] = 1f }
            assertEquals(1f, t.between(e, f, NRect.Full) { rnd.nextFloat() * 1.1f }.sumOf { it.area.toDouble() }.toFloat(), 1e-3f)
            t.between(e, f, NRect.Full) { 1f }.zip(t.place(f, NRect.Full)).forEachIndexed { k, (a, b) -> if (f[k] > 0f) assertEquals(b.area, a.area, 1e-3f) }
        }
    }

    @Test fun everyVideoAppearsHoweverMany() {
        for (n in listOf(2, 3, 5, 9, 10, 14, 20)) everyBrief { b ->
            if (b.movement != Movement.STILL) {
                val s = show(n, b)
                assertEquals(n, s.tracks.flatten().map { it.item }.toSet().size, "$n videos, $b, ${s.durationMs} ms, ${s.poses.size} poses")
            }
        }
    }

    @Test fun everyTurnIsReallySeen() {
        for (n in listOf(3, 7, 12, 18)) for (limit in listOf(3, 6, 9)) everyBrief { b ->
            if (b.movement == Movement.STILL) return@everyBrief
            val s = show(n, b, limit = limit); val seen = HashMap<String, Long>()
            for (t in 0 until s.durationMs step 50) s.frame(t).filterNotNull().forEach { if (min(it.rect.width, it.rect.height / s.aspect) > 0.08f) seen[it.turn.item] = (seen[it.turn.item] ?: 0) + 50 }
            s.tracks.flatten().forEach { assertTrue((seen[it.item] ?: 0) >= 450, "$n videos, $limit at once, ${b.movement} ${b.pace} ${b.energy}: ${it.item} seen ${seen[it.item]} ms") }
        }
    }

    @Test fun moreVideosMeanSmallerTiles() {
        fun typical(n: Int): Float { val s = show(n, Brief(movement = Movement.SPOTLIGHT)); return s.frame(s.durationMs - 1).filterNotNull().map { it.rect.area }.average().toFloat() }
        val sizes = listOf(2, 4, 6, 9).map(::typical)
        assertEquals(sizes.sortedDescending(), sizes)
        assertEquals(9, show(9).frame(show(9).durationMs - 1).count { it != null })
        assertEquals(12, show(16, Brief(onScreen = 12)).tracks.size)
    }

    @Test fun neverMoreAtOnceThanThePhoneCanPlay() {
        val s = show(14, limit = 5)
        assertEquals(5, s.tracks.size); assertEquals(14, s.tracks.flatten().map { it.item }.toSet().size)
    }

    @Test fun movementIsContinuousAndInsideTheCanvas() {
        for (n in listOf(2, 4, 7, 9, 13)) everyBrief { b ->
            for (f in listOf(Format.STORY, Format.SQUARE)) {
                val s = show(n, b, f, variant = 1)
                var before = s.frame(0)
                for (t in 0 until s.durationMs step 16) {
                    val now = s.frame(t)
                    now.forEachIndexed { k, v ->
                        if (v == null) return@forEachIndexed
                        assertTrue(v.rect.left > -0.15f && v.rect.right < 1.15f && v.rect.top > -0.15f && v.rect.bottom < 1.15f, "$n $b t=$t ${v.rect}")
                        assertTrue(v.crop.left > -1e-3f && v.crop.right < 1.001f && v.crop.top > -1e-3f && v.crop.bottom < 1.001f)
                        val p = before[k] ?: return@forEachIndexed
                        assertTrue(abs(p.rect.centerX - v.rect.centerX) < 0.14f && abs(p.rect.width - v.rect.width) < 0.17f, "Jump: $n ${b.movement} ${b.energy} ${b.pace} t=$t ${p.rect} -> ${v.rect}")
                    }
                    before = now
                }
            }
        }
    }

    @Test fun videosSwapOnlyWhileTheirTileIsClosed() {
        for (n in listOf(8, 12, 20)) everyBrief { b ->
            val s = show(n, b, limit = 6)
            s.tracks.forEachIndexed { k, turns -> turns.drop(1).forEach { assertNull(s.frame(it.fromMs)[k], "$n $b track $k at ${it.fromMs}") } }
        }
    }

    @Test fun turnsFillTheWholeShowAndStayInTheirSource() {
        for (n in listOf(3, 11, 18)) everyBrief { b ->
            val s = show(n, b)
            for (turns in s.tracks) {
                assertEquals(0, turns.first().fromMs); assertEquals(s.durationMs, turns.last().toMs)
                turns.zipWithNext { a, z -> assertEquals(a.toMs, z.fromMs) }
                turns.forEach { assertTrue(it.lengthMs > 300 && it.startMs >= 0 && it.startMs + min(it.lengthMs, it.sourceMs) <= it.sourceMs, "$it") }
            }
        }
    }

    @Test fun noVisibleTileIsTooSmallToRead() {
        for (n in listOf(2, 3, 4, 6, 9)) for (e in Energy.entries) for (m in Movement.entries) for (limit in listOf(3, 9)) for (f in listOf(Format.STORY, Format.SQUARE)) {
            val s = show(n, Brief(energy = e, movement = m), f, limit = limit)
            for ((i, p) in s.poses.withIndex()) {
                val settled = min(p.atMs + p.moveMs + 1, (s.poses.getOrNull(i + 1)?.atMs ?: s.durationMs) - 1)
                s.frame(settled).filterNotNull().forEach { assertTrue(min(it.rect.width, it.rect.height / s.aspect) > 0.07f, "$n $e $m $limit $f pose $i ${it.rect}") }
            }
        }
    }

    @Test fun opensOnOneVideoAndEndsTogether() {
        val s = show(6)
        assertEquals(1, s.frame(0).count { it != null }); assertTrue(s.frame(0).filterNotNull().single().rect.area > 0.98f)
        assertEquals(6, s.frame(s.durationMs - 1).count { it != null })
        assertTrue(s.poses.map { it.star }.toSet().size >= 4)
    }

    @Test fun requestedLengthIsExact() {
        for (sec in listOf(3, 7, 15, 60)) for (n in listOf(2, 9, 25)) assertEquals(sec * 1000L, show(n, Brief(durationSec = sec)).durationMs)
    }

    @Test fun soundFollowsTheStar() {
        val s = show(5)
        for (t in 0 until s.durationMs step 50) { val sum = s.tracks.indices.sumOf { s.gain(it, t, false).toDouble() }; assertTrue(sum in 0.99..1.01, "$sum at $t") }
    }

    @Test fun shufflesDiffer() = assertNotEquals(show(6, variant = 0), show(6, variant = 1))

    @Test fun plannerUsesItForCollagesOfVideos() {
        val items = clips(8)
        val p = Planner.plan(items, BriefParser.parse("an exciting collage of my videos"))
        val m = p.posts.single() as Post.Mosaic
        assertEquals(8, m.items.size); assertEquals(Energy.BOLD, m.show.energy)
        assertTrue(Planner.plan(items, Brief(setOf(OutputKind.COLLAGE))).posts.single() is Post.Mosaic)
        // One video among photos: photos join in.
        val mixed = Planner.plan(listOf(video("v")) + List(4) { photo("p$it") }, Brief(setOf(OutputKind.VIDEO_GRID))).posts.single() as Post.Mosaic
        assertEquals(5, mixed.items.size)
    }

    @Test fun framesAreCheapToCompute() {
        val s = show(12, Brief(onScreen = 12)); repeat(2000) { s.frame(it * 7L % s.durationMs) }
        val t = kotlin.time.measureTime { repeat(1000) { s.frame(it * 13L % s.durationMs) } } / 1000
        println("One frame of 12 tiles: $t"); assertTrue(t.inWholeMicroseconds < 300)
    }
}
