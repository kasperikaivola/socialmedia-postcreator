package app.medley.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random

data class LayoutItem(val aspect: Float, val weight: Float, val focus: NRect)

data class Cell(val item: Int, val rect: NRect)

/**
 * A canvas cut into tiles, again and again. [Split.share] is the first half's natural part of the space.
 *
 * Tiles can be given different emphasis: 1 is natural size, more grows a tile at its neighbours'
 * expense, 0 closes it completely. Whatever the values, the tiles always cover the canvas exactly.
 * Animating the emphasis therefore gives tiles that swell, shrink, open and close without gaps.
 */
sealed interface Tiling {
    data class Tile(val index: Int) : Tiling
    data class Split(val sideBySide: Boolean, val share: Float, val a: Tiling, val b: Tiling) : Tiling

    fun place(emphasis: FloatArray, area: NRect): Array<NRect> {
        val out = Array(emphasis.size) { NOWHERE }
        fill(this, emphasis, area, out)
        return out
    }

    /**
     * Partway between two states. The dividing lines travel, not the proportions, so the speed is even and
     * the canvas stays covered. [progress] is asked per dividing line; lines setting off one after another
     * read as a wave. It may overshoot 1 for a bounce.
     */
    fun between(from: FloatArray, to: FloatArray, area: NRect, progress: (Int) -> Float): Array<NRect> {
        val out = Array(from.size) { NOWHERE }
        var line = 0
        fun cut(s: Split, e: FloatArray): Float { val a = s.share * pull(s.a, e); val b = (1 - s.share) * pull(s.b, e); return if (a + b < 1e-6f) -1f else a / (a + b) }
        fun go(t: Tiling, r: NRect) {
            when (t) {
                is Tile -> out[t.index] = r
                is Split -> {
                    val a = cut(t, from); val b = cut(t, to)
                    // A closed group has no proportions of its own: it opens with those it is going to have.
                    val start = if (a < 0) b else a; val end = if (b < 0) a else b
                    val c = if (start < 0) 0.5f else (start + (end - start) * progress(line)).coerceIn(0f, 1f)
                    line++
                    if (t.sideBySide) { val x = r.left + r.width * c; go(t.a, r.copy(right = x)); go(t.b, r.copy(left = x)) }
                    else { val y = r.top + r.height * c; go(t.a, r.copy(bottom = y)); go(t.b, r.copy(top = y)) }
                }
            }
        }
        go(this, area)
        return out
    }

    companion object {
        val NOWHERE = NRect(0f, 0f, 0f, 0f)

        /**
         * How strongly a part asks for space: the average over its open tiles. Closed ones do not count, so
         * when one of a pair closes, the other takes over its room instead of the whole row shrinking.
         */
        private fun pull(t: Tiling, e: FloatArray): Float = when (t) {
            is Tile -> e[t.index]
            is Split -> {
                val a = pull(t.a, e); val b = pull(t.b, e)
                if (a <= 0f) b else if (b <= 0f) a else t.share * a + (1 - t.share) * b
            }
        }

        private fun fill(t: Tiling, e: FloatArray, r: NRect, out: Array<NRect>) {
            when (t) {
                is Tile -> out[t.index] = r
                is Split -> {
                    val a = t.share * pull(t.a, e); val b = (1 - t.share) * pull(t.b, e)
                    val cut = if (a + b < 1e-6f) 0.5f else a / (a + b)
                    if (t.sideBySide) { val x = r.left + r.width * cut; fill(t.a, e, r.copy(right = x), out); fill(t.b, e, r.copy(left = x), out) }
                    else { val y = r.top + r.height * cut; fill(t.a, e, r.copy(bottom = y), out); fill(t.b, e, r.copy(top = y), out) }
                }
            }
        }
    }
}

/**
 * Builds collage layouts around the photos instead of forcing photos into fixed templates.
 *
 * Every candidate is a slicing tree: the canvas is split into rows or columns, again and again. Each
 * split hands out space in proportion to what the pictures inside need, so cells come out close to
 * their photos' own shapes. Hundreds of random trees are scored on how little they crop, whether they
 * cut into a subject, and whether the strongest shot gets the most room. That takes a few milliseconds.
 */
object LayoutEngine {
    const val MAX_ITEMS = 9

    /** Returns distinct layouts, best first. */
    fun arrange(items: List<LayoutItem>, canvasAspect: Float, limit: Int = 8, seed: Int = 7): List<List<Cell>> {
        require(items.isNotEmpty() && items.size <= MAX_ITEMS) { "Collages take 1 to $MAX_ITEMS items, got ${items.size}" }
        return search(items, canvasAspect, limit, seed).map { it.second }
    }

    /** The same search, returning the trees themselves so a video collage can resize them over time. */
    fun tilings(items: List<LayoutItem>, canvasAspect: Float, limit: Int = 8, seed: Int = 7): List<Tiling> =
        search(items, canvasAspect, limit, seed).map { it.first }

    private fun search(items: List<LayoutItem>, canvasAspect: Float, limit: Int, seed: Int): List<Pair<Tiling, List<Cell>>> {
        if (items.size == 1) return listOf(Tiling.Tile(0) to listOf(Cell(0, NRect.Full)))
        val random = Random(seed)
        val totalWeight = items.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1e-3f)
        val rounds = 250 + items.size * 130
        val order = items.indices.toMutableList()
        val best = HashMap<String, Triple<Float, Tiling, List<Cell>>>()
        val even = FloatArray(items.size) { 1f }
        repeat(rounds) {
            order.shuffle(random)
            val tree = grow(items, order, 0, order.size, random, random.nextBoolean()).first
            val rects = tree.place(even, NRect.Full)
            val cells = items.indices.map { Cell(it, rects[it]) }
            val cost = cost(items, cells, canvasAspect, totalWeight)
            val key = signature(cells)
            val previous = best[key]
            if (previous == null || cost < previous.first) best[key] = Triple(cost, tree, cells)
        }
        return best.values.sortedBy { it.first }.take(limit).map { it.second to it.third }
    }

    /** Returns a tree and the shape it would have if nothing were cropped. */
    private fun grow(items: List<LayoutItem>, order: List<Int>, from: Int, to: Int, rnd: Random, sideBySide: Boolean): Pair<Tiling, Float> {
        if (to - from == 1) return Tiling.Tile(order[from]) to items[order[from]].aspect.coerceIn(0.3f, 3.2f)
        val mid = rnd.nextInt(from + 1, to)
        // Alternating directions gives a varied grid; occasionally repeating one gives clean rows.
        val next = if (rnd.nextFloat() < 0.8f) !sideBySide else sideBySide
        val (a, aa) = grow(items, order, from, mid, rnd, next); val (b, ab) = grow(items, order, mid, to, rnd, next)
        return if (sideBySide) Tiling.Split(true, aa / (aa + ab), a, b) to aa + ab
        else { val ha = 1f / aa; val hb = 1f / ab; Tiling.Split(false, ha / (ha + hb), a, b) to 1f / (ha + hb) }
    }

    private fun cost(items: List<LayoutItem>, cells: List<Cell>, canvasAspect: Float, totalWeight: Float): Float {
        var cost = 0f
        val n = cells.size
        for (c in cells) {
            val item = items[c.item]
            val aspect = c.rect.width * canvasAspect / c.rect.height
            cost += SmartCrop.loss(item.aspect, aspect).pow(1.5f) * 2.0f / n
            cost += SmartCrop.subjectCut(item.aspect, aspect, item.focus) * 3.5f / n
            val share = c.rect.area * n
            val wanted = (item.weight / totalWeight) * n
            cost += abs(share - wanted) * 0.55f / n
            if (share < 0.4f) cost += (0.4f - share) * 2f
            val stretched = max(aspect, 1f / aspect)
            if (stretched > 2.1f) cost += (stretched - 2.1f) * 0.5f
            val shortSide = min(c.rect.width, c.rect.height / canvasAspect)
            if (shortSide < 0.2f) cost += (0.2f - shortSide) * 5f
        }
        return cost
    }

    /**
     * Two layouts count as the same if their cells line up, whichever photo is where, also in a mirror:
     * a shuffle that only flips the picture feels like nothing happened.
     */
    private fun signature(cells: List<Cell>): String {
        fun side(a: Float, b: Float, flip: Boolean): String {
            val lo = ((if (flip) 1 - b else a) * 7).roundToInt(); val hi = ((if (flip) 1 - a else b) * 7).roundToInt()
            return "$lo-$hi"
        }
        return listOf(false to false, true to false, false to true, true to true).minOf { (fx, fy) ->
            cells.map { side(it.rect.left, it.rect.right, fx) + "," + side(it.rect.top, it.rect.bottom, fy) }.sorted().joinToString("|")
        }
    }
}
