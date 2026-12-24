package app.medley.engine

import kotlin.math.max
import kotlin.math.min

/** Rectangle in 0..1 coordinates, origin top-left. */
data class NRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2f
    val centerY get() = (top + bottom) / 2f
    val area get() = max(0f, width) * max(0f, height)

    fun union(o: NRect) = NRect(min(left, o.left), min(top, o.top), max(right, o.right), max(bottom, o.bottom))

    fun clamped() = NRect(left.coerceIn(0f, 1f), top.coerceIn(0f, 1f), right.coerceIn(0f, 1f), bottom.coerceIn(0f, 1f))

    fun inflate(dx: Float, dy: Float) = NRect(left - dx, top - dy, right + dx, bottom + dy).clamped()

    companion object {
        val Full = NRect(0f, 0f, 1f, 1f)
        fun lerp(a: NRect, b: NRect, t: Float) = NRect(
            a.left + (b.left - a.left) * t,
            a.top + (b.top - a.top) * t,
            a.right + (b.right - a.right) * t,
            a.bottom + (b.bottom - a.bottom) * t,
        )
    }
}

enum class MediaKind { PHOTO, VIDEO }

/** A gallery item as the user picked it. [width] and [height] are upright (rotation applied). */
data class MediaRef(
    val id: String,
    val kind: MediaKind,
    val width: Int,
    val height: Int,
    val durationMs: Long = 0,
    val takenAtMs: Long? = null,
) {
    val aspect: Float get() = if (height > 0) width.toFloat() / height else 1f
    val isVideo get() = kind == MediaKind.VIDEO
}

data class Face(val box: NRect, val smile: Float? = null, val eyesOpen: Float? = null)

data class Label(val text: String, val confidence: Float)

/** A stretch of a video worth using. */
data class Moment(val startMs: Long, val endMs: Long, val score: Float) {
    val lengthMs get() = endMs - startMs
    val middleMs get() = (startMs + endMs) / 2
}

/** Everything the planner knows about one item. Computed on the phone, held in memory only. */
data class Insight(
    val ref: MediaRef,
    val pixels: PixelStats,
    val faces: List<Face> = emptyList(),
    val labels: List<Label> = emptyList(),
    val moments: List<Moment> = emptyList(),
) {
    val id get() = ref.id

    /** The part of the frame that must survive cropping. */
    val focus: NRect = if (faces.isEmpty()) pixels.salient else {
        // Ignore background faces: anything much smaller than the largest one.
        val largest = faces.maxOf { it.box.area }
        faces.filter { it.box.area >= largest * 0.2f }
            .map { it.box.inflate(it.box.width * 0.25f, it.box.height * 0.35f) }
            .reduce(NRect::union)
    }

    val quality: Float = run {
        val base = 0.45f * pixels.sharpness + 0.35f * pixels.exposure + 0.20f * pixels.colorfulness
        val face = faces.maxByOrNull { it.box.area }?.let {
            0.06f + 0.08f * (it.smile ?: 0.5f) + 0.10f * ((it.eyesOpen ?: 0.7f) - 0.7f)
        } ?: 0f
        (base + face).coerceIn(0f, 1f)
    }

    val isBlurry get() = pixels.sharpness < 0.18f

    /** Frame that represents a video when it is used as a still. */
    val posterMs: Long? get() = if (ref.isVideo) moments.firstOrNull()?.middleMs ?: (ref.durationMs / 2) else null
}

/** Instagram-ready canvases. All dimensions are even, as video encoders require. */
enum class Format(val width: Int, val height: Int, val label: String) {
    STORY(1080, 1920, "9:16"),
    TALL(1080, 1440, "3:4"),
    PORTRAIT(1080, 1350, "4:5"),
    SQUARE(1080, 1080, "1:1"),
    WIDE(1080, 566, "1.91:1");

    val aspect: Float get() = width.toFloat() / height
}

enum class OutputKind { REEL, COLLAGE, CAROUSEL, VIDEO_GRID }

enum class Pace(val photoMs: Long, val clipMs: Long, val capMs: Long) {
    CALM(3000, 5000, 45_000),
    STEADY(2000, 3000, 30_000),
    QUICK(1000, 2000, 15_000),
}

enum class Order { BY_TIME, BEST_FIRST, AS_PICKED }

enum class Backdrop { WHITE, BLACK, TINT, NONE }

/**
 * Colour treatment, as a row-major 4x5 matrix with offsets in 0..255.
 * One definition feeds the still renderer, the live preview and the video shader, so they always match.
 */
enum class Look(val matrix: FloatArray?) {
    NATURAL(null),
    WARM(floatArrayOf(
        1.08f, 0.02f, 0.00f, 0f, 4f,
        0.01f, 1.02f, 0.00f, 0f, 1f,
        0.00f, 0.00f, 0.90f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f)),
    COOL(floatArrayOf(
        0.93f, 0.00f, 0.02f, 0f, 0f,
        0.00f, 1.01f, 0.01f, 0f, 1f,
        0.00f, 0.03f, 1.08f, 0f, 4f,
        0f, 0f, 0f, 1f, 0f)),
    VIVID(saturate(1.28f, contrast = 1.05f)),
    FADED(floatArrayOf(
        0.80f, 0.06f, 0.02f, 0f, 26f,
        0.03f, 0.82f, 0.03f, 0f, 24f,
        0.03f, 0.07f, 0.76f, 0f, 28f,
        0f, 0f, 0f, 1f, 0f)),
    MONO(saturate(0f, contrast = 1.08f));
}

private fun saturate(s: Float, contrast: Float): FloatArray {
    val r = 0.2126f * (1 - s); val g = 0.7152f * (1 - s); val b = 0.0722f * (1 - s)
    val o = 127.5f * (1 - contrast)
    return floatArrayOf(
        (r + s) * contrast, g * contrast, b * contrast, 0f, o,
        r * contrast, (g + s) * contrast, b * contrast, 0f, o,
        r * contrast, g * contrast, (b + s) * contrast, 0f, o,
        0f, 0f, 0f, 1f, 0f,
    )
}
