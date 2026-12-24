package app.medley.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What can be measured from the pixels alone, without any ML model. */
data class PixelStats(
    val sharpness: Float,
    val exposure: Float,
    val colorfulness: Float,
    val hash: Long,
    val dominantArgb: Int,
    val salient: NRect,
)

/**
 * Cheap image measurements on a small ARGB buffer (about 256 px on the long side).
 * Single pass where possible and no allocation per pixel: roughly a millisecond or two per photo on a phone.
 */
object PixelAnalysis {

    fun analyze(argb: IntArray, width: Int, height: Int): PixelStats {
        require(width >= 9 && height >= 9 && argb.size >= width * height) { "Image too small: ${width}x$height" }
        val n = width * height
        val luma = IntArray(n)
        var lumaSum = 0L
        var dark = 0; var bright = 0
        var rgSum = 0.0; var ybSum = 0.0; var rgSq = 0.0; var ybSq = 0.0
        val bins = FloatArray(512); val binR = FloatArray(512); val binG = FloatArray(512); val binB = FloatArray(512)

        for (i in 0 until n) {
            val p = argb[i]
            val r = p shr 16 and 0xFF; val g = p shr 8 and 0xFF; val b = p and 0xFF
            val y = (r * 54 + g * 183 + b * 19) shr 8
            luma[i] = y
            lumaSum += y
            if (y < 12) dark++ else if (y > 246) bright++
            val rg = (r - g).toDouble(); val yb = (r + g) * 0.5 - b
            rgSum += rg; ybSum += yb; rgSq += rg * rg; ybSq += yb * yb
            val sat = max(r, max(g, b)) - min(r, min(g, b))
            val bin = (r shr 5 shl 6) or (g shr 5 shl 3) or (b shr 5)
            val w = 1f + sat / 24f
            bins[bin] += w; binR[bin] += r * w; binG[bin] += g * w; binB[bin] += b * w
        }

        val mean = lumaSum.toFloat() / n
        val clipped = (dark + bright).toFloat() / n
        val meanPenalty = when {
            mean < 70 -> (70 - mean) / 70f
            mean > 195 -> (mean - 195) / 60f
            else -> 0f
        }
        val exposure = (1f - meanPenalty - max(0f, clipped - 0.05f) * 1.2f).coerceIn(0f, 1f)

        val rgMean = rgSum / n; val ybMean = ybSum / n
        val sigma = sqrt(max(0.0, rgSq / n - rgMean * rgMean + ybSq / n - ybMean * ybMean))
        val colorfulness = ((sigma + 0.3 * sqrt(rgMean * rgMean + ybMean * ybMean)) / 90.0).toFloat().coerceIn(0f, 1f)

        val top = bins.indices.maxBy { bins[it] }
        val dominant = (0xFF shl 24) or
            ((binR[top] / bins[top]).toInt() shl 16) or
            ((binG[top] / bins[top]).toInt() shl 8) or
            (binB[top] / bins[top]).toInt()

        return PixelStats(
            sharpness = sharpness(luma, width, height),
            exposure = exposure,
            colorfulness = colorfulness,
            hash = differenceHash(luma, width, height),
            dominantArgb = dominant,
            salient = salientRegion(argb, luma, width, height),
        )
    }

    /**
     * Variance of the Laplacian per tile, taking the sharp end of the distribution. A portrait with a
     * blurred background is a sharp photo; averaging over the whole frame would wrongly punish it.
     */
    private fun sharpness(luma: IntArray, w: Int, h: Int): Float {
        val tiles = 8
        val scores = FloatArray(tiles * tiles)
        for (ty in 0 until tiles) for (tx in 0 until tiles) {
            val x0 = max(1, tx * w / tiles); val x1 = min(w - 1, (tx + 1) * w / tiles)
            val y0 = max(1, ty * h / tiles); val y1 = min(h - 1, (ty + 1) * h / tiles)
            var sum = 0L; var sq = 0L; var c = 0
            for (y in y0 until y1) {
                var i = y * w + x0
                for (x in x0 until x1) {
                    val l = 4 * luma[i] - luma[i - 1] - luma[i + 1] - luma[i - w] - luma[i + w]
                    sum += l; sq += l.toLong() * l; c++; i++
                }
            }
            if (c > 0) {
                val m = sum.toFloat() / c
                scores[ty * tiles + tx] = sq.toFloat() / c - m * m
            }
        }
        scores.sort()
        val v = scores[(scores.size * 0.85f).toInt()]
        return v / (v + 220f)
    }

    /** 64-bit dHash: robust to scaling, recompression and small exposure changes. */
    private fun differenceHash(luma: IntArray, w: Int, h: Int): Long {
        val small = IntArray(9 * 8)
        for (gy in 0 until 8) for (gx in 0 until 9) {
            val x0 = gx * w / 9; val x1 = max(x0 + 1, (gx + 1) * w / 9)
            val y0 = gy * h / 8; val y1 = max(y0 + 1, (gy + 1) * h / 8)
            var s = 0L
            for (y in y0 until y1) for (x in x0 until x1) s += luma[y * w + x]
            small[gy * 9 + gx] = (s / ((x1 - x0) * (y1 - y0))).toInt()
        }
        var hash = 0L
        for (y in 0 until 8) for (x in 0 until 8) {
            hash = (hash shl 1) or (if (small[y * 9 + x] > small[y * 9 + x + 1]) 1L else 0L)
        }
        return hash
    }

    /**
     * Where the subject probably is: cells with detail that also differ in colour from the frame's
     * border, weighted towards the centre. Used only when no face was found.
     */
    private fun salientRegion(argb: IntArray, luma: IntArray, w: Int, h: Int): NRect {
        val g = 16
        val detail = FloatArray(g * g)
        val cr = FloatArray(g * g); val cg = FloatArray(g * g); val cb = FloatArray(g * g)
        for (cy in 0 until g) for (cx in 0 until g) {
            val x0 = cx * w / g; val x1 = max(x0 + 1, min(w - 1, (cx + 1) * w / g))
            val y0 = cy * h / g; val y1 = max(y0 + 1, min(h - 1, (cy + 1) * h / g))
            var e = 0L; var r = 0L; var gg = 0L; var b = 0L; var c = 0
            for (y in y0 until y1) for (x in x0 until x1) {
                val i = y * w + x
                e += abs(luma[i + 1] - luma[i]) + abs(luma[i + w] - luma[i])
                val p = argb[i]
                r += p shr 16 and 0xFF; gg += p shr 8 and 0xFF; b += p and 0xFF; c++
            }
            val k = cy * g + cx
            detail[k] = e.toFloat() / c
            cr[k] = r.toFloat() / c; cg[k] = gg.toFloat() / c; cb[k] = b.toFloat() / c
        }
        var br = 0f; var bg = 0f; var bb = 0f; var bn = 0
        for (k in 0 until g * g) {
            val x = k % g; val y = k / g
            if (x == 0 || y == 0 || x == g - 1 || y == g - 1) { br += cr[k]; bg += cg[k]; bb += cb[k]; bn++ }
        }
        br /= bn; bg /= bn; bb /= bn

        val maxDetail = detail.max().coerceAtLeast(1f)
        val score = FloatArray(g * g)
        for (k in 0 until g * g) {
            val x = (k % g + 0.5f) / g - 0.5f; val y = (k / g + 0.5f) / g - 0.5f
            val dist = (abs(cr[k] - br) + abs(cg[k] - bg) + abs(cb[k] - bb)) / 255f
            score[k] = (0.45f * detail[k] / maxDetail + dist) * (1f - 1.1f * (x * x + y * y))
        }
        // Keep only the strongest third: background texture should not drag the centre around.
        val cut = score.sortedArray()[(g * g * 0.67f).toInt()]
        var sw = 0f; var mx = 0f; var my = 0f
        for (k in score.indices) {
            val s = max(0f, score[k] - cut); score[k] = s
            sw += s; mx += s * (k % g + 0.5f); my += s * (k / g + 0.5f)
        }
        if (sw < 1e-4f) return NRect(0.3f, 0.3f, 0.7f, 0.7f)
        mx /= sw; my /= sw
        var vx = 0f; var vy = 0f
        for (k in score.indices) {
            val dx = k % g + 0.5f - mx; val dy = k / g + 0.5f - my
            vx += score[k] * dx * dx; vy += score[k] * dy * dy
        }
        val hx = (sqrt(vx / sw) * 1.2f).coerceIn(1.5f, 6f); val hy = (sqrt(vy / sw) * 1.2f).coerceIn(1.5f, 6f)
        return NRect((mx - hx) / g, (my - hy) / g, (mx + hx) / g, (my + hy) / g).clamped()
    }

    fun hashDistance(a: Long, b: Long): Int = (a xor b).countOneBits()
}

/** Turns evenly spaced frame samples of a video into the stretches worth keeping. */
object MomentFinder {
    data class Sample(val atMs: Long, val stats: PixelStats, val hasFace: Boolean)

    fun find(durationMs: Long, samples: List<Sample>, windowMs: Long = 5000): List<Moment> {
        if (durationMs <= 0) return emptyList()
        if (samples.size < 3 || durationMs <= windowMs) {
            return listOf(Moment(0, durationMs, samples.map(::scoreOf).averageOr(0.5f)))
        }
        val scores = samples.map(::scoreOf)
        // Change between neighbours: some motion is interesting, a full scene change means a cut or shake.
        val motion = samples.zipWithNext { a, b -> PixelAnalysis.hashDistance(a.stats.hash, b.stats.hash) / 64f }
        val candidates = samples.indices.map { i ->
            val start = (samples[i].atMs - windowMs / 2).coerceIn(0, durationMs - windowMs)
            val end = start + windowMs
            val inside = samples.indices.filter { samples[it].atMs in start..end }.ifEmpty { listOf(i) }
            val m = inside.filter { it < motion.size }.map { motion[it] }.averageOr(0.1f)
            val liveliness = if (m < 0.35f) m * 0.6f else 0.21f - (m - 0.35f)
            Moment(start, end, inside.map { scores[it] }.averageOr(0f) + liveliness)
        }.sortedByDescending { it.score }
        val kept = mutableListOf<Moment>()
        for (c in candidates) {
            if (kept.none { c.startMs < it.endMs && it.startMs < c.endMs }) kept += c
            if (kept.size == 6) break
        }
        return kept
    }

    private fun scoreOf(s: Sample) =
        0.5f * s.stats.sharpness + 0.3f * s.stats.exposure + 0.1f * s.stats.colorfulness + if (s.hasFace) 0.15f else 0f

    private fun List<Float>.averageOr(default: Float) = if (isEmpty()) default else sum() / size
}
