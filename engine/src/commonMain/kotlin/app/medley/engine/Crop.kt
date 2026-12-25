package app.medley.engine

import kotlin.math.max
import kotlin.math.min

object SmartCrop {
    /** Largest crop of a [srcAspect] frame with [targetAspect] that best keeps [focus] in view. */
    fun crop(srcAspect: Float, targetAspect: Float, focus: NRect): NRect {
        val w: Float; val h: Float
        if (srcAspect > targetAspect) { h = 1f; w = targetAspect / srcAspect } else { w = 1f; h = srcAspect / targetAspect }
        val left = (focus.centerX - w / 2).coerceIn(0f, max(0f, 1f - w))
        // Sit the subject slightly above centre, the way a photographer would frame it.
        val top = (focus.centerY - h * 0.46f).coerceIn(0f, max(0f, 1f - h))
        return NRect(left, top, left + w, top + h)
    }

    /** Share of the picture thrown away when showing [srcAspect] in [targetAspect]. */
    fun loss(srcAspect: Float, targetAspect: Float): Float = 1f - min(srcAspect / targetAspect, targetAspect / srcAspect)

    /** Share of the subject cut off by that crop, 0 when it fits completely. */
    fun subjectCut(srcAspect: Float, targetAspect: Float, focus: NRect): Float {
        val visW = min(1f, targetAspect / srcAspect); val visH = min(1f, srcAspect / targetAspect)
        val cutW = max(0f, focus.width - visW) / max(focus.width, 0.01f)
        val cutH = max(0f, focus.height - visH) / max(focus.height, 0.01f)
        return max(cutW, cutH)
    }

    /**
     * Where to put a picture that would lose its subject if it filled the canvas: as large as possible,
     * centred, trimmed no further than 5:4 or 4:5, or not at all if the [whole] picture is wanted.
     */
    fun window(srcAspect: Float, canvasAspect: Float, whole: Boolean = false): NRect = if (srcAspect > canvasAspect) {
        val shape = max(min(srcAspect, if (whole) 3f else 1.25f), canvasAspect); val h = canvasAspect / shape
        NRect(0f, (1f - h) / 2, 1f, (1f + h) / 2)
    } else {
        val shape = min(max(srcAspect, if (whole) 0.33f else 0.8f), canvasAspect); val w = shape / canvasAspect
        NRect((1f - w) / 2, 0f, (1f + w) / 2, 1f)
    }

    /**
     * Partway from crop [a] to crop [b], trimmed to the shape it is shown in ([shownAspect]), so a picture
     * travelling between two differently shaped places never looks stretched.
     */
    fun blend(a: NRect, b: NRect, t: Float, srcAspect: Float, shownAspect: Float): NRect {
        val c = NRect.lerp(a, b, t)
        if (c.width <= 0f || c.height <= 0f) return b
        val have = c.width * srcAspect / c.height
        val w = if (have > shownAspect) c.width * shownAspect / have else c.width
        val h = if (have > shownAspect) c.height else c.height * have / shownAspect
        return NRect(c.centerX - w / 2, c.centerY - h / 2, c.centerX + w / 2, c.centerY + h / 2)
    }

    /** Shrinks [r] around the point nearest to the focus, for a slow push-in. */
    fun zoom(r: NRect, focus: NRect, amount: Float): NRect {
        if (amount <= 1f) return r
        val w = r.width / amount; val h = r.height / amount
        val left = (focus.centerX - w / 2).coerceIn(r.left, max(r.left, r.right - w))
        val top = (focus.centerY - h / 2).coerceIn(r.top, max(r.top, r.bottom - h))
        return NRect(left, top, left + w, top + h)
    }
}
