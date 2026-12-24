package app.medley.engine

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** One video's turn in a tile. [startMs] is where in the source it begins; shorter sources repeat. */
data class Turn(val item: String, val isVideo: Boolean, val aspect: Float, val focus: NRect, val fromMs: Long, val toMs: Long, val startMs: Long, val sourceMs: Long) {
    val lengthMs get() = toMs - fromMs
    val posterMs: Long? get() = if (isVideo) (startMs + min(lengthMs, sourceMs) / 2).coerceAtMost(sourceMs) else null
}

/** From [atMs], the tiles move to a new state within [moveMs] and stay there until the next pose. */
data class Pose(val atMs: Long, val moveMs: Long, val tiling: Int, val emphasis: List<Float>, val star: Int, /** 1 = no border, for a tile that has the canvas to itself. */ val bleed: Float)

/** A tile at one instant: where it is and which part of the video it shows. */
class TileView(val rect: NRect, val crop: NRect, val turn: Turn)

/**
 * A complete performance as data. [frame] says where every tile is at any time. The preview and the
 * exporter both ask it, so they always agree.
 */
data class Show(
    val aspect: Float, val durationMs: Long, val tilings: List<Tiling>, val poses: List<Pose>, val tracks: List<List<Turn>>,
    val border: Float, val gap: Float, val corners: Float, val energy: Energy,
) {
    private fun poseAt(t: Long): Int { var i = poses.lastIndex; while (i > 0 && poses[i].atMs > t) i--; return i }

    fun turn(track: Int, t: Long): Turn { val l = tracks[track]; return l.firstOrNull { t < it.toMs } ?: l.last() }

    /** The featured tile keeps growing a little while it is held, so the picture never stands still. */
    private fun held(i: Int, t: Long): FloatArray {
        val p = poses[i]; val end = poses.getOrNull(i + 1)?.atMs ?: durationMs
        val progress = ((t - p.atMs).toFloat() / max(1, end - p.atMs)).coerceIn(0f, 1f)
        return FloatArray(p.emphasis.size) { k -> p.emphasis[k] * if (k == p.star && poses.size > 1) 1f + 0.12f * progress else 1f }
    }

    private fun move(u: Float): Float {
        if (u >= 1f) return 1f
        if (u <= 0f) return 0f
        if (energy.bounce == 0f) return (0.5 - 0.5 * cos(PI * u)).toFloat()
        // A touch of ease-in: starting at full speed would look like a dropped frame.
        val soft = 0.6f * u + 0.4f * u * u * (3 - 2 * u)
        val s = energy.bounce; val v = soft - 1
        return 1 + (s + 1) * v * v * v + s * v * v
    }

    /** Every tile at time [t], null where a track is closed. Lower tracks are drawn on top. */
    fun frame(t: Long): List<TileView?> {
        val i = poseAt(t); val p = poses[i]
        val u = if (i == 0) 1f else (t - p.atMs).toFloat() / p.moveMs
        val q = if (i > 0) poses[i - 1] else p
        val now = held(i, t)
        val n = now.size
        val bleed = if (u >= 1f) p.bleed else q.bleed + (p.bleed - q.bleed) * move(u).coerceIn(0f, 1f)
        val b = border * (1 - bleed)
        // Widen the area by half a gap, then trim every tile by half a gap: equal gaps, exact border.
        val area = NRect(b - gap / 2, (b - gap / 2) * aspect, 1 - b + gap / 2, 1 - (b - gap / 2) * aspect)

        val rects: Array<NRect> = when {
            u >= 1f -> tilings[p.tiling].place(now, area)
            p.tiling == q.tiling -> {
                val spread = 0.3f
                tilings[p.tiling].between(held(i - 1, p.atMs), now, area) { line -> move((u * (1 + spread) - spread * line / n).coerceIn(0f, 1f)) }
            }
            else -> {
                val from = tilings[q.tiling].place(held(i - 1, p.atMs), area); val to = tilings[p.tiling].place(now, area)
                Array(n) { k ->
                    val m = move((u * 1.3f - 0.3f * k / n).coerceIn(0f, 1f))
                    val a = from[k]; val z = to[k]
                    when {
                        gone(a) && gone(z) -> Tiling.NOWHERE
                        gone(a) -> shrunk(z, m.coerceIn(0f, 1.1f))
                        gone(z) -> shrunk(a, 1 - m.coerceIn(0f, 1f))
                        // Lifted off the table while it travels.
                        else -> shrunk(NRect.lerp(a, z, m), 1f - 0.10f * sin(PI.toFloat() * m.coerceIn(0f, 1f)))
                    }
                }
            }
        }
        return List(n) { k ->
            val r = rects[k]
            val g = NRect(r.left + gap / 2, r.top + gap / 2 * aspect, r.right - gap / 2, r.bottom - gap / 2 * aspect)
            if (g.width < 0.004f || g.height < 0.004f * aspect) null else {
                val turn = turn(k, t)
                val shape = (g.width / g.height * aspect).coerceIn(0.02f, 50f)
                val punch = if (k == p.star && i > 0) 1f + energy.punch * (1f - u.coerceIn(0f, 1f)).pow(3) else 1f
                val drift = if (turn.isVideo) 1f else 1f + 0.10f * (t - turn.fromMs).toFloat() / max(1, turn.lengthMs)
                TileView(g, SmartCrop.zoom(SmartCrop.crop(turn.aspect, shape, turn.focus), turn.focus, punch * drift), turn)
            }
        }
    }

    /** Corner radius as a fraction of the width; square when a tile fills the canvas. */
    fun corners(t: Long): Float { val i = poseAt(t); return corners * (1 - poses[i].bleed) }

    /** Loudness of a track, 0..1: the featured video is heard and hands over with a short crossfade. */
    fun gain(track: Int, t: Long, everyone: Boolean): Float {
        if (everyone) return 1f / sqrt(tracks.size.toFloat())
        val i = poseAt(t); val p = poses[i]
        val now = if (p.star == track) 1f else 0f
        val before = if (i > 0) (if (poses[i - 1].star == track) 1f else 0f) else now
        val u = ((t - p.atMs) / 300f).coerceIn(0f, 1f)
        return before + (now - before) * u
    }

    private fun gone(r: NRect) = r.width <= gap || r.height <= gap * aspect
    private fun shrunk(r: NRect, f: Float): NRect { val w = r.width * f / 2; val h = r.height * f / 2; return NRect(r.centerX - w, r.centerY - h, r.centerX + w, r.centerY + h) }
}

/**
 * Stages a video collage. A full performance opens on one video filling the canvas, unfolds tile by
 * tile, then hands the spotlight around while the arrangement keeps changing, and ends with everyone
 * together. Tile sizes follow from how many videos there are; if there are more than fit at once,
 * tiles close and reopen with the next video, so each one gets its moment.
 */
object Choreographer {
    const val MAX_AT_ONCE = 12
    const val MAX_VIDEOS = 30

    /** [items] in telling order. Uses as many as the length allows; read back which from the result. */
    fun stage(items: List<Insight>, brief: Brief, aspect: Float, variant: Int, maxAtOnce: Int): Show {
        require(items.isNotEmpty()) { "Nothing to stage" }
        val still = brief.movement == Movement.STILL
        val step = when (brief.pace) { Pace.CALM -> 2500L; Pace.STEADY -> 1500L; Pace.QUICK -> 1000L }
        val moveMs = when (brief.energy) { Energy.GENTLE -> step * 6 / 10; Energy.LIVELY -> min(700L, step * 5 / 10); Energy.BOLD -> min(560L, step * 45 / 100) }

        val atOnce = min(min(items.size, brief.onScreen ?: 9), min(maxAtOnce, MAX_AT_ONCE)).coerceAtLeast(1)
        // Tiles that swap at the same time: enough to get through everyone, never so many that the picture falls apart.
        val swaps = max(1, atOnce / 3)
        val opening = if (brief.movement == Movement.MIX || brief.movement == Movement.UNFOLD) ceil(kotlin.math.log2(atOnce.toFloat())).toInt() + 1 else 1
        val natural = run {
            val waiting = items.size - atOnce
            val middle = max(min(atOnce, 6), 2 * ceil(waiting.toFloat() / swaps).toInt() + 2)
            (if (still) 8000L else step * (opening + middle + 1)).coerceIn(6000L, max(brief.pace.capMs, 6000L))
        }
        val duration = brief.durationSec?.let { it * 1000L } ?: if (still) min(natural, items.filter { it.ref.isVideo }.minOfOrNull { it.ref.durationMs }?.coerceAtLeast(3000) ?: natural) else natural
        val count = if (still || atOnce == 1) 1 else max(1, (duration / step).toInt())

        val rnd = Random(variant * 7919 + items.size)
        val ranked = items.sortedByDescending { Curator.score(it, brief) }.let { r -> if (r.size < 2) r else { val k = variant % min(3, r.size); r.drop(k) + r.take(k) } }
        // The strongest go on first; the rest wait in telling order.
        val cast = items.filter { it in ranked.take(atOnce) }
        val waiting = ArrayDeque(items.filter { it !in cast })
        val rank = cast.indices.sortedBy { ranked.indexOf(cast[it]) }

        val area = aspect
        val tilings = LayoutEngine.tilings(cast.map { LayoutItem(it.ref.aspect, 1f, it.focus) }, area, limit = 6, seed = 7 + variant)
        val n = cast.size
        val turns = List(n) { arrayListOf<Pair<Insight, Long>>() }
        cast.forEachIndexed { k, i -> turns[k] += i to 0L }

        fun readable(r: NRect, room: Float) = min(r.width, r.height / aspect) >= room && r.width / r.height * aspect in 0.33f..3.2f
        val poses = ArrayList<Pose>()
        var tiling = variant % tilings.size
        fun pose(e: FloatArray, star: Int, bleed: Float = 0f) { poses += Pose(poses.size * step, moveMs, tiling, e.toList(), star, bleed) }
        fun featured(open: Set<Int>, stars: List<Int>): FloatArray {
            val e = FloatArray(n) { if (it in open) 0.85f + 0.3f * rnd.nextFloat() else 0f }
            // As large as the energy asks, but no neighbour squeezed until it is unrecognisable.
            var size = brief.energy.star * sqrt(max(1f, open.size / 4f))
            val room = when { open.size <= 3 -> 0.26f; open.size <= 6 -> 0.18f; else -> 0.13f }
            while (true) {
                stars.forEachIndexed { r, s -> e[s] = if (r == 0) size else max(1f, size * 0.55f) }
                val rects = tilings[tiling].place(e, NRect.Full)
                if (size <= 1.35f || open.all { readable(rects[it], room) }) return e
                size *= 0.9f
            }
        }
        /** Of all arrangements, the one that shows this group best: natural sizes, few extreme shapes. */
        fun suits(t: Int, open: Set<Int>): Float {
            val rects = tilings[t].place(FloatArray(n) { if (it in open) 1f else 0f }, NRect.Full)
            return open.sumOf { SmartCrop.loss(cast[it].ref.aspect, rects[it].width / rects[it].height * aspect).toDouble() }.toFloat()
        }

        if (count == 1) pose(FloatArray(n) { 1f }, rank[0], if (n == 1) 1f else 0f)
        else {
            val everyone = cast.indices.toSet()
            // Opening
            val steps = if (opening <= 1 || count < 4) 0 else min(opening, if (brief.movement == Movement.UNFOLD) count - 1 else max(2, count / 3))
            var open = everyone
            // Unfold in the arrangement that treats the half-open stages best, not just the final one.
            if (steps > 2) tiling = tilings.indices.sortedBy { t -> (1 until steps).sumOf { j -> suits(t, rank.take(stageSize(n, j, steps)).toSet()).toDouble() } }[variant % min(2, tilings.size)]
            for (j in 0 until steps) {
                val visible = stageSize(n, j, steps)
                open = rank.take(visible).toSet()
                val newest = rank[visible - 1]
                pose(if (visible == 1) FloatArray(n) { if (it == rank[0]) 1f else 0f } else featured(open, listOf(newest)), if (visible == 1) rank[0] else newest, if (visible == 1) 1f else 0f)
            }
            // Spotlight, swaps and changes of arrangement
            val last = count - 1
            val seen = HashMap<Int, Int>().apply { poses.forEach { put(it.star, (this[it.star] ?: 0) + 1) } }
            val since = IntArray(n)
            var closed = emptyList<Int>()
            var middle = 0
            while (poses.size < last) {
                val left = last - poses.size
                // Reopen what closed in the last pose, with a new video in the spotlight.
                val fresh = closed
                val stars = if (fresh.isNotEmpty()) fresh.take(2) else {
                    val previous = poses.lastOrNull()?.star
                    val by = rank.filter { it != previous }.ifEmpty { rank }.sortedBy { seen[it] ?: 0 }
                    if (n >= 7) by.take(2) else by.take(1)
                }
                stars.forEach { seen[it] = (seen[it] ?: 0) + 1 }
                // Nobody leaves in the first pose: they would never have been seen.
                closed = if (waiting.isEmpty() || left < 2 || poses.isEmpty()) emptyList() else {
                    // Spread the remaining videos over the poses that are left, one to close and one to reopen each.
                    val need = ceil(waiting.size / max(1f, (left - 1) / 2f)).toInt().coerceIn(1, min(swaps, n - 1))
                    cast.indices.filter { it !in stars && it !in fresh }.sortedBy { since[it] }.take(min(need, waiting.size))
                }
                val change = tilings.size > 1 && n > 2 && when (brief.movement) { Movement.SHUFFLE -> poses.isNotEmpty(); Movement.MIX -> middle % 3 == 2; else -> false }
                val visible = everyone - closed.toSet()
                // One of the arrangements that show this group best, not always the same one.
                if (change) tiling = (tilings.indices - tiling).sortedBy { suits(it, visible) }.let { it[middle % min(3, it.size)] }
                pose(featured(visible, stars), stars[0])
                val at = poses.last().atMs + moveMs
                for (k in closed) { turns[k] += waiting.removeFirst() to at; since[k] = poses.size; seen[k] = 0 }
                middle++
            }
            // Finale
            if (brief.movement == Movement.UNFOLD && n > 1) pose(FloatArray(n) { if (it == rank.last()) 1f else 0f }, rank.last(), 1f)
            else pose(FloatArray(n) { 1f }, rank[0])
        }

        val tracks = turns.map { list ->
            list.mapIndexed { i, (item, from) ->
                val to = list.getOrNull(i + 1)?.second ?: duration
                val length = to - from; val source = item.ref.durationMs
                val middle = item.moments.firstOrNull()?.middleMs ?: (source / 2)
                Turn(item.id, item.ref.isVideo, item.ref.aspect, item.focus, from, to, (middle - length / 2).coerceIn(0, max(0, source - length)), source)
            }
        }
        val framed = brief.backdrop != Backdrop.NONE
        return Show(aspect, duration, tilings, poses, tracks, if (framed) brief.border * 0.6f else 0f, if (framed) brief.gap * 0.8f else 0.004f, if (framed) brief.corners * 1.6f else 0f, brief.energy)
    }

    private fun stageSize(n: Int, step: Int, steps: Int) = n.toFloat().pow(step / (steps - 1f)).roundToInt().coerceIn(1, n)
}
