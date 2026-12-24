package app.medley.engine

import kotlin.math.max
import kotlin.math.min

/** What this phone can take. */
data class Limits(val videosAtOnce: Int = 9)

data class Plan(val brief: Brief, val selection: Selection, val posts: List<Post>)

/** Turns a request and an analysed selection into finished posts. Pure and deterministic. */
object Planner {

    fun plan(items: List<Insight>, brief: Brief, overrides: Curator.Overrides = Curator.Overrides(), limits: Limits = Limits()): Plan {
        require(items.isNotEmpty()) { "Nothing to plan with" }
        val usable = items.count { it.id !in overrides.drop }
        if (usable == 0) return Plan(brief, Curator.select(items, brief, 1, overrides, minimum = 0), emptyList())

        val kinds = resolveKinds(items.filter { it.id !in overrides.drop }, brief)
        val versions = brief.versions ?: 1
        val posts = ArrayList<Post>()
        val selections = ArrayList<Selection>()
        for (kind in kinds) {
            when (kind) {
                OutputKind.COLLAGE -> {
                    val each = (brief.maxItems ?: brief.collageItems ?: 6).coerceIn(1, LayoutEngine.MAX_ITEMS)
                    val wide = Curator.select(items, brief.copy(maxItems = null), each * versions, overrides)
                    // Enough pictures for every version to be different; otherwise vary the layout.
                    val split = versions > 1 && wide.picked.size >= max(2, each - 1) * versions
                    val one = if (split) wide else Curator.select(items, brief.copy(maxItems = null), each, overrides)
                    selections += one
                    val groups = if (split) wide.picked.chunked((wide.picked.size + versions - 1) / versions) else List(versions) { one.picked }
                    groups.forEachIndexed { v, g -> posts += collage("collage-$v", g.take(LayoutEngine.MAX_ITEMS), brief, if (split) 0 else v) }
                }
                OutputKind.CAROUSEL -> {
                    val s = Curator.select(items, brief, (brief.maxItems ?: brief.slides ?: 14).coerceIn(1, 30), overrides); selections += s
                    repeat(versions) { posts += carousel("carousel-$it", s.picked, brief, it) }
                }
                OutputKind.REEL -> {
                    val s = Curator.select(items, brief, reelLimit(brief), overrides, minimum = 1); selections += s
                    repeat(versions) { posts += reel("reel-$it", s.picked, brief, it) }
                }
                OutputKind.VIDEO_GRID -> {
                    val videos = items.filter { it.ref.isVideo || it.id in overrides.drop }
                    // One video alone is no collage, so photos join in.
                    val pool = if (brief.photosToo || videos.count { it.id !in overrides.drop } < 2) items else videos
                    val s = Curator.select(pool, brief, Choreographer.MAX_VIDEOS, overrides); selections += s
                    repeat(versions) { posts += mosaic("mosaic-$it", s.picked, brief, it, limits) }
                }
            }
        }
        // An item counts as used if any post shows it.
        val used = posts.flatMap { it.items }.toSet()
        val skipped = selections.fold(LinkedHashMap<String, Skip>()) { m, s -> s.skipped.forEach { (k, v) -> if (k !in used) m[k] = v }; m }
        return Plan(brief, Selection(items.filter { it.id in used }, skipped), posts)
    }

    private fun resolveKinds(items: List<Insight>, brief: Brief): List<OutputKind> {
        val videos = items.count { it.ref.isVideo }
        val wanted = brief.kinds.map {
            when {
                it == OutputKind.VIDEO_GRID && videos == 0 -> OutputKind.COLLAGE
                it == OutputKind.VIDEO_GRID && items.size == 1 -> OutputKind.REEL
                // "A collage" of nothing but videos should play.
                it == OutputKind.COLLAGE && videos == items.size && videos > 1 -> OutputKind.VIDEO_GRID
                else -> it
            }
        }.distinct().sorted() // Reels first, whatever order the words came in.
        if (wanted.isNotEmpty()) return wanted
        return buildList {
            if (videos > 0 || items.size >= 3 || brief.durationSec != null) add(OutputKind.REEL)
            if (videos < items.size) add(OutputKind.COLLAGE)
            if (items.size >= 5) add(OutputKind.CAROUSEL)
            if (videos >= 2) add(OutputKind.VIDEO_GRID)
        }
    }

    /** The same post with another arrangement. [items] must hold every item the post uses. */
    fun remake(post: Post, items: Map<String, Insight>, brief: Brief, variant: Int = post.variant, limits: Limits = Limits(), use: List<String> = post.items): Post {
        val list = use.mapNotNull { items[it] }
        if (list.isEmpty()) return post
        return when (post.kind) {
            OutputKind.COLLAGE -> collage(post.id, list.take(LayoutEngine.MAX_ITEMS), brief, variant)
            OutputKind.CAROUSEL -> carousel(post.id, list, brief, variant)
            OutputKind.REEL -> reel(post.id, list, brief, variant)
            OutputKind.VIDEO_GRID -> mosaic(post.id, list, brief, variant, limits)
        }
    }

    /** Exchanges two pictures on a page and reframes both for their new place. */
    fun swap(post: Post.Stills, page: Int, a: Int, b: Int, items: Map<String, Insight>): Post.Stills {
        val p = post.pages[page]
        fun moved(from: PageCell, to: PageCell): PageCell {
            val i = items.getValue(from.item)
            return to.copy(item = from.item, crop = cropFor(i, to.rect, p.format), atMs = from.atMs)
        }
        val cells = p.cells.toMutableList()
        val ca = cells[a]; val cb = cells[b]
        cells[a] = moved(cb, ca); cells[b] = moved(ca, cb)
        return post.copy(pages = post.pages.toMutableList().also { it[page] = p.copy(cells = cells) })
    }

    // Stills

    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val BLACK = 0xFF000000.toInt()
    private const val INK = 0xFF16191C.toInt()

    private fun weight(i: Insight, brief: Brief) = 0.6f + Curator.score(i, brief)

    private fun cropFor(i: Insight, rect: NRect, format: Format) =
        SmartCrop.crop(i.ref.aspect, rect.width * format.aspect / rect.height, i.focus)

    private fun collage(id: String, items: List<Insight>, brief: Brief, variant: Int): Post.Stills {
        val format = brief.format ?: Format.PORTRAIT
        val page = page(items, format, brief, variant, brief.title)
        return Post.Stills(id, OutputKind.COLLAGE, format, brief.grade, items.map { it.id }, variant, listOf(page))
    }

    internal fun page(items: List<Insight>, format: Format, brief: Brief, variant: Int, title: String?): Page {
        val framed = brief.backdrop != Backdrop.NONE
        val best = items.maxBy { it.quality }
        val bg = background(brief, best)
        val margin = if (framed) brief.border else 0f
        val gutter = if (framed) brief.gap else 0.004f
        // Vertical distances are fractions of the height, so convert to keep margins visually equal.
        val my = margin * format.aspect; val gy = gutter * format.aspect
        val strip = if (title != null && framed && brief.titlePlace != TitlePlace.MIDDLE) 0.125f * min(1f, format.aspect / 0.8f).coerceAtLeast(0.7f) else 0f
        // A strip of its own at the top or bottom. A title in the middle lies on the pictures.
        val top = brief.titlePlace == TitlePlace.TOP; val inStrip = framed && brief.titlePlace != TitlePlace.MIDDLE
        val area = NRect(margin, my + if (top) strip else 0f, 1f - margin, 1f - my - if (top) 0f else strip)
        val areaAspect = area.width * format.aspect / area.height

        val layouts = LayoutEngine.arrange(items.map { LayoutItem(it.ref.aspect, weight(it, brief), it.focus) }, areaAspect)
        val cells = layouts[variant % layouts.size].sortedBy { it.item }.map { c ->
            fun x(v: Float) = area.left + v * area.width
            fun y(v: Float) = area.top + v * area.height
            val e = 1e-3f
            val r = NRect(
                x(c.rect.left) + if (c.rect.left > e) gutter / 2 else 0f,
                y(c.rect.top) + if (c.rect.top > e) gy / 2 else 0f,
                x(c.rect.right) - if (c.rect.right < 1 - e) gutter / 2 else 0f,
                y(c.rect.bottom) - if (c.rect.bottom < 1 - e) gy / 2 else 0f,
            )
            val i = items[c.item]
            PageCell(i.id, r, cropFor(i, r, format), i.posterMs)
        }
        val spec = title?.let {
            val side = max(margin * 1.6f, 0.03f)
            if (inStrip) TitleSpec(it, if (top) NRect(side, my * 0.6f, 1f - side, my + strip) else NRect(side, 1f - my - strip, 1f - side, 1f - my * 0.6f),
                if (luma(bg) > 140) INK else WHITE, overlay = false)
            else overlayTitle(it, brief)
        }
        return Page(format, cells, bg, if (framed) brief.corners else 0f, spec, if (brief.backdrop == Backdrop.BLUR) soft(best, format, best.posterMs) else null)
    }

    /** Clear of the areas Instagram covers with its own buttons and caption. */
    private fun overlayTitle(text: String, brief: Brief) = TitleSpec(text, when (brief.titlePlace) {
        TitlePlace.TOP -> NRect(0.08f, 0.14f, 0.92f, 0.32f)
        TitlePlace.MIDDLE -> NRect(0.08f, 0.40f, 0.92f, 0.60f)
        TitlePlace.BOTTOM -> NRect(0.08f, 0.60f, 0.84f, 0.78f)
    }, WHITE, overlay = true)

    private fun background(brief: Brief, best: Insight) = when (brief.backdrop) {
        Backdrop.WHITE -> WHITE
        // A blurred picture covers it; black only decides that the title is white.
        Backdrop.BLACK, Backdrop.NONE, Backdrop.BLUR -> BLACK
        Backdrop.TINT -> tint(best.pixels.dominantArgb, 0.72f)
    }

    private fun carousel(id: String, items: List<Insight>, brief: Brief, variant: Int): Post.Stills {
        val format = brief.format ?: Format.PORTRAIT
        val units = pairUp(withHook(items, brief, variant), format, brief.fit, maxGroup = 2)
        val pages = units.take(20).mapIndexed { n, u ->
            // One picture per slide fills it; two share a framed page.
            val b = if (u.size == 1 && fits(u[0], format, brief.fit)) brief.copy(backdrop = Backdrop.NONE) else brief
            page(u, format, b, variant, if (n == 0) brief.title else null)
        }
        return Post.Stills(id, OutputKind.CAROUSEL, format, brief.grade, items.map { it.id }, variant, pages)
    }

    private fun tint(argb: Int, towardsWhite: Float): Int {
        fun c(shift: Int): Int { val v = argb shr shift and 0xFF; return (v + (255 - v) * towardsWhite).toInt() }
        return (0xFF shl 24) or (c(16) shl 16) or (c(8) shl 8) or c(0)
    }

    private fun luma(argb: Int) = ((argb shr 16 and 0xFF) * 54 + (argb shr 8 and 0xFF) * 183 + (argb and 0xFF) * 19) shr 8

    // Sequencing

    /** Opens on the strongest shot, then keeps the given order. Other variants open on the runners-up. */
    private fun withHook(items: List<Insight>, brief: Brief, variant: Int): List<Insight> {
        if (items.size < 3 || (brief.order != null && variant == 0)) return items
        val ranked = items.sortedByDescending { Curator.score(it, brief) }
        val hook = ranked[variant % min(4, ranked.size)]
        return listOf(hook) + items.filter { it !== hook }
    }

    private fun fits(i: Insight, format: Format, fit: Fit): Boolean {
        val a = i.ref.aspect
        if (fit == Fit.FILL) return true
        if (fit == Fit.WHOLE) return SmartCrop.loss(a, format.aspect) < 0.03f
        return SmartCrop.subjectCut(a, format.aspect, i.focus) < 0.2f && SmartCrop.loss(a, format.aspect) < 0.5f
    }

    /**
     * Pictures that would lose too much when filling the canvas alone share it with a neighbour
     * of the same kind instead. Landscape shots in a vertical reel are the usual case.
     */
    private fun pairUp(items: List<Insight>, format: Format, fit: Fit, maxGroup: Int): List<List<Insight>> {
        val out = ArrayList<List<Insight>>()
        val left = ArrayDeque(items)
        while (left.isNotEmpty()) {
            val first = left.removeFirst()
            if (first.ref.isVideo || fits(first, format, fit)) { out += listOf(first); continue }
            val group = arrayListOf(first)
            // Look only a little ahead so the story stays in order.
            var i = 0; var seen = 0
            while (i < left.size && seen < 4 && group.size < maxGroup) {
                val c = left[i]
                if (!c.ref.isVideo && !fits(c, format, fit)) { group += c; left.removeAt(i) } else i++
                seen++
            }
            out += group
        }
        return out
    }

    // Reel

    private const val STEP = 500L

    private fun reelLimit(b: Brief) = b.durationSec?.let { (it * 1000L / (b.pace.photoMs / 2)).toInt().coerceIn(3, 40) } ?: 24

    private class Beat(val items: List<Insight>, val clip: Moment?, var hold: Long, val min: Long, val max: Long, val score: Float)

    private fun reel(id: String, items: List<Insight>, brief: Brief, variant: Int): Post.Reel {
        val format = brief.format ?: Format.STORY
        val pace = brief.pace

        fun clipUnit(i: Insight, m: Moment): Beat {
            val room = min(m.lengthMs, i.ref.durationMs).coerceAtLeast(300)
            return Beat(listOf(i), m, min(pace.clipMs, room), min(1500, room), min(8000, room), Curator.score(i, brief))
        }

        val units = ArrayList<Beat>()
        for (g in pairUp(withHook(items, brief, variant), format, brief.fit, maxGroup = 3)) {
            val i = g[0]
            units += if (i.ref.isVideo) clipUnit(i, i.moments.firstOrNull() ?: Moment(0, i.ref.durationMs, 0f))
            else {
                val hold = if (g.size == 1) pace.photoMs else (pace.photoMs * 3 / 2) / STEP * STEP
                Beat(g, null, hold, 1000, 8000, g.maxOf { Curator.score(it, brief) })
            }
        }

        // Few items: show further good moments of the same videos before stretching anything.
        val goal = brief.durationSec?.let { it * 1000L } ?: min(12_000L, pace.capMs)
        var round = 1
        while (units.sumOf { it.hold } < goal && round < 6) {
            var added = false
            for (i in items) {
                if (units.sumOf { it.hold } >= goal) break
                val m = i.moments.getOrNull(round) ?: continue
                val at = units.indexOfLast { it.items[0].id == i.id && it.clip != null && (it.clip.startMs < m.startMs || it === units[0]) }
                units.add(if (at < 0) units.size else at + 1, clipUnit(i, m)); added = true
            }
            if (!added) break
            round++
        }
        fit(units, exact = brief.durationSec?.let { it * 1000L }, cap = pace.capMs)

        val scenes = units.mapIndexed { n, u ->
            val fades = brief.cuts == Cuts.FADE || (brief.cuts == Cuts.AUTO && pace == Pace.CALM)
            val entrance = when {
                fades -> when { units.size == 1 -> Entrance.CUT; n == 0 -> Entrance.FADE_OUT; n == units.lastIndex -> Entrance.FADE_IN; else -> Entrance.FADE }
                n == 0 || brief.cuts == Cuts.HARD -> Entrance.CUT
                brief.cuts == Cuts.PUNCH -> Entrance.PUNCH
                pace == Pace.QUICK -> if (n % 2 == 1) Entrance.PUNCH else Entrance.CUT
                else -> if (u.items.size > 1) Entrance.PUNCH else Entrance.CUT
            }
            val i = u.items[0]
            when {
                u.clip != null -> {
                    val latest = max(0L, i.ref.durationMs - u.hold)
                    val start = (u.clip.middleMs - u.hold / 2).coerceIn(0, latest)
                    val fills = when (brief.fit) {
                        Fit.FILL -> true
                        Fit.WHOLE -> SmartCrop.loss(i.ref.aspect, format.aspect) < 0.03f
                        Fit.AUTO -> SmartCrop.subjectCut(i.ref.aspect, format.aspect, i.focus) < 0.25f
                    }
                    val window = if (fills) NRect.Full else SmartCrop.window(i.ref.aspect, format.aspect, whole = brief.fit == Fit.WHOLE)
                    Scene.Clip(i.id, start, cropFor(i, window, format), window, if (fills) null else soft(i, format, start + u.hold / 2), u.hold, entrance)
                }
                u.items.size == 1 && fits(i, format, brief.fit) -> {
                    val wide = SmartCrop.crop(i.ref.aspect, format.aspect, i.focus)
                    val close = SmartCrop.zoom(wide, i.focus, 1f + (brief.camera.zoom - 1f) * if (pace == Pace.QUICK) 0.7f else 1.2f)
                    val pushIn = (n + variant) % 2 == 0
                    Scene.Photo(i.id, if (pushIn) wide else close, if (pushIn) close else wide, u.hold, entrance)
                }
                else -> {
                    // A white page flashing between full-bleed shots is harsh; reels use a deep tint of the pictures.
                    val p = page(u.items, format, brief.copy(backdrop = Backdrop.NONE, title = null), variant, null)
                    val a = u.items.maxBy { it.quality }.pixels.dominantArgb
                    val deep = (0xFF shl 24) or ((a shr 16 and 0xFF) / 5 shl 16) or ((a shr 8 and 0xFF) / 5 shl 8) or ((a and 0xFF) / 5)
                    Scene.Spread(if (u.items.size == 1) windowed(p, i, brief.fit) else p.copy(backgroundArgb = deep), 1f + (brief.camera.zoom - 1f) / 2, u.hold, entrance)
                }
            }
        }
        return Post.Reel(id, format, brief.grade, items.map { it.id }, variant, scenes, brief.sound, brief.title?.let { overlayTitle(it, brief) }, brief.titleStays)
    }

    /** A lone picture that must not be cropped hard, on an out-of-focus copy of itself. */
    private fun windowed(p: Page, i: Insight, fit: Fit): Page {
        val r = SmartCrop.window(i.ref.aspect, p.format.aspect, whole = fit == Fit.WHOLE)
        return p.copy(cells = listOf(PageCell(i.id, r, cropFor(i, r, p.format), i.posterMs)), soft = soft(i, p.format, i.posterMs))
    }

    private fun soft(i: Insight, format: Format, atMs: Long?) = PageCell(i.id, NRect.Full, cropFor(i, NRect.Full, format), atMs)

    /**
     * Brings the total to [exact] (or under [cap]) in half-second steps. At 120 bpm a step is one beat,
     * so cuts land on the beat of most tracks people add in Instagram.
     */
    private fun fit(units: MutableList<Beat>, exact: Long?, cap: Long) {
        fun total() = units.sumOf { it.hold }
        val limit = exact ?: cap
        while (total() > limit) {
            val shrink = units.filter { it.hold - STEP >= it.min }.maxByOrNull { it.hold.toFloat() / it.min }
            if (shrink != null) { shrink.hold -= STEP; continue }
            if (units.size <= 1) { units[0].hold = max(300, min(units[0].hold, limit)); break }
            units -= units.drop(1).minBy { it.score }
        }
        if (exact == null) return
        while (total() < exact) {
            val missing = exact - total()
            val grow = units.filter { it.hold < it.max }.minByOrNull { it.hold } ?: break
            grow.hold += min(min(STEP, missing), grow.max - grow.hold)
        }
    }

    // Video collage

    private fun mosaic(id: String, items: List<Insight>, brief: Brief, variant: Int, limits: Limits): Post.Mosaic {
        val format = brief.format ?: Format.STORY
        val show = Choreographer.stage(items, brief, format.aspect, variant, limits.videosAtOnce)
        val shown = show.tracks.flatten().mapTo(LinkedHashSet()) { it.item }
        val best = items.filter { it.id in shown }.maxBy { it.quality }
        return Post.Mosaic(id, format, brief.grade, items.map { it.id }.filter { it in shown }, variant, show, background(brief, best),
            if (brief.backdrop == Backdrop.BLUR) soft(best, format, best.posterMs) else null, brief.title?.let { overlayTitle(it, brief).copy(band = false) },
            if (brief.titleStays) show.durationMs else min(3000L, show.durationMs), brief.sound, brief.collageSound == CollageSound.ALL)
    }
}
