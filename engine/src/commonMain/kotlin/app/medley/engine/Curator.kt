package app.medley.engine

import kotlin.math.abs

enum class Skip { DUPLICATE, BLURRY, OFF_TOPIC, WEAKER, BY_USER }

/** Which items made it, in telling order, and why the others did not. */
data class Selection(val picked: List<Insight>, val skipped: Map<String, Skip>)

object Curator {

    /** The user's own taps: always win over any score. */
    data class Overrides(val keep: Set<String> = emptySet(), val drop: Set<String> = emptySet())

    fun select(items: List<Insight>, brief: Brief, limit: Int, overrides: Overrides = Overrides(), minimum: Int = 2): Selection {
        val skipped = LinkedHashMap<String, Skip>()
        val position = items.withIndex().associate { (i, it) -> it.id to i }
        var pool = items.filter { if (it.id in overrides.drop) { skipped[it.id] = Skip.BY_USER; false } else true }

        fun drop(list: List<Insight>, why: Skip, keepAtLeast: Int, test: (Insight) -> Boolean): List<Insight> {
            val out = list.filter { it.id !in overrides.keep && test(it) }.sortedBy { it.quality }
                .take((list.size - keepAtLeast).coerceAtLeast(0))
            out.forEach { skipped[it.id] = why }
            val gone = out.mapTo(HashSet()) { it.id }
            return list.filter { it.id !in gone }
        }

        if (brief.subjects.isNotEmpty()) {
            val matching = pool.count { Subjects.match(brief.subjects, it.labels) > 0f }
            // Only filter when the phone actually recognised the subject; otherwise use everything.
            if (matching >= minimum) pool = drop(pool, Skip.OFF_TOPIC, minimum) { Subjects.match(brief.subjects, it.labels) == 0f }
        }
        if (brief.similar != Similar.KEEP_ALL) {
            val twins = duplicates(pool, overrides.keep, copiesOnly = brief.similar == Similar.SKIP_COPIES)
            pool = drop(pool, Skip.DUPLICATE, minimum) { it.id in twins }
        }
        if (brief.skipBlurry) pool = drop(pool, Skip.BLURRY, minimum) { it.isBlurry && !it.ref.isVideo }

        val cap = (brief.maxItems ?: limit).coerceAtMost(limit).coerceAtLeast(overrides.keep.count { k -> pool.any { it.id == k } }).coerceAtLeast(1)
        if (pool.size > cap) {
            val chosen = diverse(pool, cap, brief, overrides.keep)
            val ids = chosen.mapTo(HashSet()) { it.id }
            pool.filter { it.id !in ids }.forEach { skipped[it.id] = Skip.WEAKER }
            pool = chosen
        }
        return Selection(sort(pool, brief, position), skipped)
    }

    fun score(i: Insight, brief: Brief): Float {
        val subject = Subjects.match(brief.subjects, i.labels)
        val people = if (brief.peopleFirst && i.faces.isNotEmpty()) 0.35f else 0f
        return i.quality + 0.4f * subject + people + if (i.ref.isVideo) 0.05f else 0f
    }

    /** Ids of shots that repeat a better one. */
    private fun duplicates(items: List<Insight>, keep: Set<String>, copiesOnly: Boolean): Set<String> {
        val best = items.sortedWith(compareByDescending<Insight> { it.id in keep }.thenByDescending { it.quality })
        val kept = ArrayList<Insight>()
        val out = HashSet<String>()
        for (i in best) {
            if (i.id !in keep && kept.any { isTwin(it, i, copiesOnly) }) out += i.id else kept += i
        }
        return out
    }

    private fun isTwin(a: Insight, b: Insight, copiesOnly: Boolean): Boolean {
        if (a.ref.kind != b.ref.kind) return false
        val d = PixelAnalysis.hashDistance(a.pixels.hash, b.pixels.hash)
        val ta = a.ref.takenAtMs; val tb = b.ref.takenAtMs
        val burst = ta != null && tb != null && abs(ta - tb) < 20_000
        return d <= (if (copiesOnly) 2 else 4) || (!copiesOnly && burst && d <= 14)
    }

    /** Picks strong shots that differ from each other, so one good scene cannot fill the whole post. */
    private fun diverse(pool: List<Insight>, count: Int, brief: Brief, keep: Set<String>): List<Insight> {
        val left = pool.sortedByDescending { score(it, brief) }.toMutableList()
        val out = ArrayList<Insight>()
        left.filter { it.id in keep }.forEach { out += it; left -= it }
        while (out.size < count && left.isNotEmpty()) {
            val next = left.maxBy { c -> score(c, brief) - 0.45f * (out.maxOfOrNull { similarity(it, c) } ?: 0f) }
            out += next; left -= next
        }
        return out
    }

    internal fun similarity(a: Insight, b: Insight): Float {
        val shape = (1f - PixelAnalysis.hashDistance(a.pixels.hash, b.pixels.hash) / 32f).coerceIn(0f, 1f)
        val ca = a.pixels.dominantArgb; val cb = b.pixels.dominantArgb
        val color = 1f - (abs((ca shr 16 and 255) - (cb shr 16 and 255)) + abs((ca shr 8 and 255) - (cb shr 8 and 255)) + abs((ca and 255) - (cb and 255))) / 765f
        val la = a.labels.mapTo(HashSet()) { it.text }; val lb = b.labels.mapTo(HashSet()) { it.text }
        val topic = if (la.isEmpty() || lb.isEmpty()) 0f else la.intersect(lb).size.toFloat() / la.union(lb).size
        val ta = a.ref.takenAtMs; val tb = b.ref.takenAtMs
        val time = if (ta == null || tb == null) 0f else 1f / (1f + abs(ta - tb) / 600_000f)
        return 0.35f * shape + 0.15f * color + 0.3f * topic + 0.2f * time
    }

    private fun sort(items: List<Insight>, brief: Brief, position: Map<String, Int>): List<Insight> = when (brief.order) {
        Order.AS_PICKED -> items.sortedBy { position[it.id] }
        Order.BEST_FIRST -> items.sortedByDescending { score(it, brief) }
        // Items without a date keep their picked position relative to each other, after dated ones.
        Order.BY_TIME, null -> items.sortedWith(compareBy({ it.ref.takenAtMs ?: Long.MAX_VALUE }, { position[it.id] }))
    }
}
