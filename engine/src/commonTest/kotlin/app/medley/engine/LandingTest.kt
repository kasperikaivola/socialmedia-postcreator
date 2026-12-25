package app.medley.engine

import kotlin.math.abs
import kotlin.test.*

class LandingTest {
    private val items = List(6) { photo("p$it", if (it % 2 == 0) 4000 else 3000, if (it % 2 == 0) 3000 else 4000) } + List(3) { video("v$it") }

    @Test fun everyKindOfPostHasPlacesAtAnyMoment() {
        for (k in OutputKind.entries) for (p in Planner.plan(items, Brief(setOf(k), title = "Hi")).posts) for (t in listOf(0L, 700, 2600, 9000, 60_000)) {
            val l = Landings.of(p, t)
            assertTrue(l.isNotEmpty() && l.all { it.item in p.items && it.rect.width > 0 }, "$k at $t")
            for (x in l) {
                val src = items.first { it.id == x.item }.ref.aspect
                val shown = x.rect.width * p.format.aspect / x.rect.height
                assertEquals(shown, x.crop.width * src / x.crop.height, shown * 0.02f, "$k at $t")
            }
        }
    }

    @Test fun picturesSetOffInTurnAndAllArrive() {
        for (n in listOf(1, 2, 9)) {
            assertTrue((0 until n).all { Landings.turn(0f, it, n) == 0f && abs(Landings.turn(1f, it, n) - 1f) < 1e-4f })
            for (t in listOf(0.2f, 0.5f, 0.8f)) assertTrue((1 until n).all { Landings.turn(t, it, n) <= Landings.turn(t, it - 1, n) })
        }
        assertTrue(Landings.turn(1.05f, 0, 5) in 1f..1.05f) // the bounce survives
    }

    @Test fun travellingPicturesAreNeverStretched() {
        val a = SmartCrop.crop(1.5f, 1f, NRect(0.6f, 0.2f, 0.9f, 0.6f)); val b = SmartCrop.crop(1.5f, 0.5625f, NRect(0.6f, 0.2f, 0.9f, 0.6f))
        for (i in 0..20) {
            val t = i / 20f; val shown = 1f + (0.5625f - 1f) * t
            val c = SmartCrop.blend(a, b, t, 1.5f, shown)
            assertEquals(shown, c.width * 1.5f / c.height, 1e-3f); assertTrue(c.left >= -1e-4f && c.right <= 1.0001f && c.top >= -1e-4f && c.bottom <= 1.0001f)
        }
    }
}
