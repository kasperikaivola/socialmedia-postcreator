package app.medley.engine

import kotlin.math.PI
import kotlin.math.cos

/** One picture in a page. [rect] is its place on the canvas, [crop] the part of the picture shown there. */
data class PageCell(val item: String, val rect: NRect, val crop: NRect, val atMs: Long? = null)

/** [overlay] titles sit on the picture; others have their own strip of background. */
data class TitleSpec(val text: String, val rect: NRect, val argb: Int, val overlay: Boolean, /** Shade a band behind the text; otherwise the letters cast a shadow. */ val band: Boolean = true)

/** A finished still, as data. Sizes in [radius] are fractions of the canvas width. */
data class Page(
    val format: Format,
    val cells: List<PageCell>,
    val backgroundArgb: Int,
    val radius: Float,
    val title: TitleSpec? = null,
    /** A picture spread out of focus behind everything, instead of the plain background. */
    val soft: PageCell? = null,
)

/** How a scene begins and ends. A reel neither opens nor closes on black, hence the one-sided fades. */
enum class Entrance(val fadesIn: Boolean = false, val fadesOut: Boolean = false) {
    CUT, PUNCH, FADE(true, true), FADE_IN(fadesIn = true), FADE_OUT(fadesOut = true);

    val fades get() = fadesIn || fadesOut
}

sealed interface Scene {
    val holdMs: Long
    val entrance: Entrance
    val itemIds: List<String>

    data class Photo(val item: String, val from: NRect, val to: NRect, override val holdMs: Long, override val entrance: Entrance) : Scene {
        override val itemIds get() = listOf(item)
    }

    /** [window] is where the clip sits on the canvas; around it, [soft] shows the same moment out of focus. */
    data class Clip(val item: String, val startMs: Long, val crop: NRect, val window: NRect, val soft: PageCell?, override val holdMs: Long, override val entrance: Entrance) : Scene {
        override val itemIds get() = listOf(item)
    }

    /** Several pictures on screen together. [zoom] is how far the page pushes in over its hold. */
    data class Spread(val page: Page, val zoom: Float, override val holdMs: Long, override val entrance: Entrance) : Scene {
        override val itemIds get() = page.cells.map { it.item }
    }
}

sealed interface Post {
    val id: String
    val kind: OutputKind
    val format: Format
    val grade: Grade
    val items: List<String>
    val variant: Int

    /** A collage (one page) or a carousel (several). */
    data class Stills(
        override val id: String, override val kind: OutputKind, override val format: Format, override val grade: Grade,
        override val items: List<String>, override val variant: Int, val pages: List<Page>,
    ) : Post

    data class Reel(
        override val id: String, override val format: Format, override val grade: Grade,
        override val items: List<String>, override val variant: Int,
        val scenes: List<Scene>, val sound: Boolean, val title: TitleSpec?, val titleStays: Boolean = false,
    ) : Post {
        override val kind get() = OutputKind.REEL
        val durationMs: Long get() = scenes.sumOf { it.holdMs }

        /** Scene index and time inside that scene. */
        fun at(timeMs: Long): Pair<Int, Long> {
            var t = timeMs.coerceIn(0, durationMs - 1)
            scenes.forEachIndexed { i, s -> if (t < s.holdMs) return i to t; t -= s.holdMs }
            return scenes.lastIndex to scenes.last().holdMs
        }
    }

    /** A moving video collage; see [Choreographer]. */
    data class Mosaic(
        override val id: String, override val format: Format, override val grade: Grade,
        override val items: List<String>, override val variant: Int,
        val show: Show, val backgroundArgb: Int, val soft: PageCell?, val title: TitleSpec?, val titleMs: Long, val sound: Boolean, val everyone: Boolean,
    ) : Post {
        override val kind get() = OutputKind.VIDEO_GRID
        val durationMs get() = show.durationMs
    }
}

/** Movement curves shared by the live preview and the video exporter, so both show the same thing. */
object Motion {
    const val PUNCH_MS = 260L
    const val FADE_MS = 280L

    private fun ease(t: Float) = (0.5 - 0.5 * cos(PI * t.coerceIn(0f, 1f))).toFloat()

    fun photoCrop(s: Scene.Photo, timeMs: Long): NRect = NRect.lerp(s.from, s.to, ease(timeMs.toFloat() / s.holdMs))

    /** Extra scale around the centre: the slow push of a spread, and the quick settle of a punch entrance. */
    fun scale(s: Scene, timeMs: Long): Float {
        val slow = if (s is Scene.Spread) 1f + (s.zoom - 1f) * ease(timeMs.toFloat() / s.holdMs) else 1f
        if (s.entrance != Entrance.PUNCH || timeMs >= PUNCH_MS) return slow
        val left = 1f - timeMs.toFloat() / PUNCH_MS
        return slow * (1f + 0.14f * left * left * left)
    }

    /** 1 = fully visible, 0 = black. */
    fun brightness(s: Scene, timeMs: Long): Float {
        if (!s.entrance.fades) return 1f
        val sinceStart = if (s.entrance.fadesIn) timeMs else FADE_MS
        val untilEnd = if (s.entrance.fadesOut) s.holdMs - timeMs else FADE_MS
        val edge = minOf(sinceStart, untilEnd).coerceAtLeast(0)
        return (edge.toFloat() / FADE_MS).coerceIn(0f, 1f)
    }
}
