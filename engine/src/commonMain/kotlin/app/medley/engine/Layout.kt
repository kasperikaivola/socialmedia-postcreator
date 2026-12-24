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
 * Builds collage layouts around the photos instead of forcing photos into fixed templates.
 *
 * Every candidate is a slicing tree: the canvas is split into rows or columns, again and again. Each
 * split hands out space in proportion to what the pictures inside need, so cells come out close to
 * their photos' own shapes. Hundreds of random trees are scored on how little they crop, whether they
 * cut into a subject, and whether the strongest shot gets the most room. That takes a few milliseconds.
 */
object LayoutEngine {
    const val MAX_ITEMS = 9

    private sealed interface Node { val aspect: Float }
    private class Leaf(val item: Int, override val aspect: Float) : Node
    private class Split(val sideBySide: Boolean, val a: Node, val b: Node) : Node {
        override val aspect = if (sideBySide) a.aspect + b.aspect else 1f / (1f / a.aspect + 1f / b.aspect)
    }

    /** Returns distinct layouts, best first. */
    fun arrange(items: List<LayoutItem>, canvasAspect: Float, limit: Int = 8, seed: Int = 7): List<List<Cell>> {
        require(items.isNotEmpty() && items.size <= MAX_ITEMS) { "Collages take 1 to $MAX_ITEMS items, got ${items.size}" }
        if (items.size == 1) return listOf(listOf(Cell(0, NRect.Full)))
        val random = Random(seed)
        val totalWeight = items.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1e-3f)
        val rounds = 250 + items.size * 130
        val order = items.indices.toMutableList()
        val best = HashMap<String, Pair<Float, List<Cell>>>()
        repeat(rounds) {
            order.shuffle(random)
            val tree = grow(items, order, 0, order.size, random, random.nextBoolean())
            val cells = ArrayList<Cell>(items.size)
            place(tree, NRect.Full, cells)
            val cost = cost(items, cells, canvasAspect, totalWeight)
            val key = signature(cells)
            val previous = best[key]
            if (previous == null || cost < previous.first) best[key] = cost to cells
        }
        return best.values.sortedBy { it.first }.take(limit).map { it.second }
    }

    private fun grow(items: List<LayoutItem>, order: List<Int>, from: Int, to: Int, rnd: Random, sideBySide: Boolean): Node {
        if (to - from == 1) return Leaf(order[from], items[order[from]].aspect.coerceIn(0.3f, 3.2f))
        val mid = rnd.nextInt(from + 1, to)
        // Alternating directions gives a varied grid; occasionally repeating one gives clean rows.
        val next = if (rnd.nextFloat() < 0.8f) !sideBySide else sideBySide
        return Split(sideBySide, grow(items, order, from, mid, rnd, next), grow(items, order, mid, to, rnd, next))
    }

    private fun place(node: Node, r: NRect, out: MutableList<Cell>) {
        when (node) {
            is Leaf -> out += Cell(node.item, r)
            is Split -> if (node.sideBySide) {
                val x = r.left + r.width * node.a.aspect / (node.a.aspect + node.b.aspect)
                place(node.a, r.copy(right = x), out); place(node.b, r.copy(left = x), out)
            } else {
                val ha = 1f / node.a.aspect; val hb = 1f / node.b.aspect
                val y = r.top + r.height * ha / (ha + hb)
                place(node.a, r.copy(bottom = y), out); place(node.b, r.copy(top = y), out)
            }
        }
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
