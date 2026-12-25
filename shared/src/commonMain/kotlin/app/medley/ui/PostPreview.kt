package app.medley.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.medley.engine.Format
import app.medley.engine.Grade
import app.medley.engine.MediaRef
import app.medley.engine.NRect
import app.medley.engine.Page
import app.medley.engine.Post
import app.medley.engine.Scene
import app.medley.engine.SmartCrop
import app.medley.engine.TitleSpec
import app.medley.render.FittedTitle
import app.medley.render.FrameLookup
import app.medley.render.FrameStore
import app.medley.render.SOFT_PX
import app.medley.render.StillRenderer
import app.medley.render.colorFilter
import app.medley.render.drawCropped
import app.medley.render.drawMosaic
import app.medley.render.drawPage
import app.medley.render.drawReel
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Titles are laid out once, for a canvas of a fixed width, and scaled from there. The preview changes size a lot. */
@Composable
fun rememberTitle(renderer: StillRenderer, spec: TitleSpec?, format: Format): FittedTitle? =
    remember(renderer, spec, format) { spec?.let { renderer.title(it, 1080f, 1080f / format.aspect) } }

/** Frames for everything wanted, as snapshot state the draw phase can read. */
@Composable
private fun rememberFrames(wanted: List<Wanted>, refs: Map<String, MediaRef>, store: FrameStore, px: Int): FrameLookup {
    val frames = remember(wanted, store, px) { wanted.distinct().mapNotNull { k -> refs[k.item]?.let { k to store.frame(it, if (k.soft) SOFT_PX else px, k.atMs) } }.toMap() }
    // While one arrangement turns into the next, pictures of the old one may still be asked for.
    return remember(frames) { { id, at, soft -> frames[Wanted(id, at, soft)]?.value ?: if (soft) null else store.peek(id) } }
}

private data class Wanted(val item: String, val atMs: Long?, val soft: Boolean = false)

private fun Page.wanted() = cells.map { Wanted(it.item, it.atMs) } + listOfNotNull(soft?.let { Wanted(it.item, it.atMs, true) })

/** The largest box of this shape that fits. The shape is read while measuring, so it can be animated. */
fun Modifier.shaped(aspect: () -> Float) = layout { m, c ->
    val a = aspect()
    val w = min(c.maxWidth.toFloat(), c.maxHeight * a)
    val p = m.measure(Constraints.fixed(w.roundToInt().coerceAtLeast(0), (w / a).roundToInt().coerceIn(0, c.maxHeight)))
    layout(p.width, p.height) { p.place(0, 0) }
}

/** Draws for a canvas of shape [aspect], centred and cut to the real one. The two differ only while the shape changes. */
private inline fun DrawScope.filling(aspect: Float, crossinline block: DrawScope.() -> Unit) {
    val have = size.width / size.height
    if (abs(have / aspect - 1) < 0.01f) return block()
    val w = if (have > aspect) size.width else size.height * aspect; val h = w / aspect
    inset((size.width - w) / 2, (size.height - h) / 2) { block() }
}

/** How pages react to touch. Indices are cells of the page. */
class PageTouch(val onSwap: (Int, Int) -> Unit, val onPicking: (Boolean) -> Unit)

@Composable
fun PageView(page: Page, grade: Grade, refs: Map<String, MediaRef>, store: FrameStore, renderer: StillRenderer, modifier: Modifier = Modifier, touch: PageTouch? = null) {
    val frames = rememberFrames(page.wanted(), refs, store, if (page.cells.size <= 2) 1080 else 640)
    val title = rememberTitle(renderer, page.title, page.format)
    val desk = LocalDesk.current
    val feel = LocalFeel.current

    // When the layout changes, every picture glides from its old place to its new one.
    var from by remember { mutableStateOf(page) }
    var to by remember { mutableStateOf(page) }
    val t = remember { Animatable(1f) }
    val hold = remember { Hold() }
    LaunchedEffect(page) {
        if (page == to) return@LaunchedEffect
        // A picture that was just dropped starts from where the finger left it.
        from = hold.applied(if (t.value < 1f) between(from, to, t.value, refs) else to)
        to = page; hold.clear()
        t.snapTo(0f)
        t.animateTo(1f, feel.spring(0.46f, 0.76f, 0.001f))
    }

    var picked by remember(page) { mutableStateOf<Int?>(null) }
    val touched by rememberUpdatedState(touch)
    val scope = rememberCoroutineScope()
    val taps = if (touch == null || page.cells.size < 2) Modifier else Modifier.pointerInput(page) {
        fun at(p: Offset) = page.cells.indexOfFirst { p.x / size.width in it.rect.left..it.rect.right && p.y / size.height in it.rect.top..it.rect.bottom }
        coroutineScope {
            // The drag listens first: letting go of a picked-up picture must not count as a tap.
            launch {
                detectDragGesturesAfterLongPress(
                    onDragStart = { p -> at(p).takeIf { it >= 0 }?.let { picked = null; feel.lift(); hold.take(it); scope.launch { hold.up.animateTo(1f, feel.spring(0.3f, 0.6f)) } } },
                    onDragEnd = { scope.launch { hold.drop(feel) { a, b -> touched?.onSwap?.invoke(a, b) } } },
                    onDragCancel = { scope.launch { hold.drop(feel, null) } },
                ) { change, by ->
                    change.consume()
                    hold.by += Offset(by.x / size.width, by.y / size.height)
                    val over = at(change.position).takeIf { it >= 0 && it != hold.cell }
                    if (over != hold.over) { hold.over = over; if (over != null) feel.tick() }
                }
            }
            launch {
                detectTapGestures { p ->
                    val hit = at(p); val first = picked
                    picked = when { hit < 0 || hit == first -> null; first == null -> { feel.tick(); hit }; else -> { feel.press(); touched?.onSwap?.invoke(first, hit); null } }
                    touched?.onPicking?.invoke(picked != null)
                }
            }
        }
    }
    Canvas(modifier.fillMaxSize().clipToBounds().then(taps)) {
        filling(page.format.aspect) {
            val shown = if (t.value < 1f) between(from, to, t.value, refs) else to
            val held = hold.cell
            if (held == null || held !in shown.cells.indices) drawPage(shown, grade, frames, title = title)
            else {
                // The held picture is lifted off the page: its place is empty and it lies on top of everything.
                val c = hold.applied(shown).cells[held]
                drawPage(shown, grade, frames, cells = shown.cells - shown.cells[held], title = title)
                hold.over?.let { shown.cells.getOrNull(it) }?.let { outline(it.rect, desk.pencil, 4.dp.toPx()) }
                frames(c.item, c.atMs, false)?.let { drawCropped(it, c.crop, c.rect, shown.radius * size.width, grade.colorFilter) }
            }
            picked?.let { shown.cells.getOrNull(it) }?.let { outline(it.rect, desk.pencil, 4.dp.toPx()) }
        }
    }
}

private fun DrawScope.outline(r: NRect, color: Color, w: Float) =
    drawRect(color, Offset(r.left * size.width + w / 2, r.top * size.height + w / 2), Size(r.width * size.width - w, r.height * size.height - w), style = Stroke(w))

/** A picture that has been picked up from the page by a long press. */
private class Hold {
    var cell by mutableStateOf<Int?>(null)
    var over by mutableStateOf<Int?>(null)
    var by by mutableStateOf(Offset.Zero)
    val up = Animatable(0f)

    fun take(i: Int) { cell = i; over = null; by = Offset.Zero }
    fun clear() { cell = null; over = null; by = Offset.Zero }

    /** Hands over to the new arrangement if it lies on another picture, otherwise it springs back into its place. */
    suspend fun drop(feel: Feel, swap: ((Int, Int) -> Unit)?) {
        val a = cell ?: return; val b = over
        over = null
        if (b != null && swap != null) { feel.press(); swap(a, b); up.snapTo(0f); return }
        val start = by; val lift = up.value
        animate(1f, 0f, animationSpec = feel.spring(0.36f, 0.75f)) { v, _ -> if (cell == a) by = start * v }
        up.snapTo(0f); if (lift >= 0f && cell == a) clear()
    }

    fun applied(p: Page): Page {
        val i = cell ?: return p
        val c = p.cells.getOrNull(i) ?: return p
        val s = 0.03f * up.value; val r = c.rect
        val moved = NRect(r.left - r.width * s + by.x, r.top - r.height * s + by.y, r.right + r.width * s + by.x, r.bottom + r.height * s + by.y)
        return p.copy(cells = p.cells.mapIndexed { k, x -> if (k == i) c.copy(rect = moved) else x })
    }
}

private fun between(a: Page, b: Page, t: Float, refs: Map<String, MediaRef>): Page {
    val old = a.cells.associateBy { it.item }
    return b.copy(
        cells = b.cells.map { c ->
            // A picture that was not there before grows from the middle of its place.
            val o = old[c.item] ?: c.copy(rect = NRect(c.rect.centerX - 0.001f, c.rect.centerY - 0.001f, c.rect.centerX + 0.001f, c.rect.centerY + 0.001f))
            val rect = NRect.lerp(o.rect, c.rect, t)
            if (rect.width <= 0f || rect.height <= 0f) return@map c
            c.copy(rect = rect, crop = SmartCrop.blend(o.crop, c.crop, t.coerceIn(0f, 1f), refs[c.item]?.aspect ?: 1f, rect.width * b.format.aspect / rect.height))
        } + a.cells.filter { o -> t < 1f && b.cells.none { it.item == o.item } }.map { o ->
            // One that has been taken out shrinks away.
            val k = 0.5f * t.coerceAtLeast(0f)
            o.copy(rect = NRect(o.rect.left + o.rect.width * k, o.rect.top + o.rect.height * k, o.rect.right - o.rect.width * k, o.rect.bottom - o.rect.height * k))
        }.filter { it.rect.width > 0.002f && it.rect.height > 0.002f },
        backgroundArgb = lerp(Color(a.backgroundArgb), Color(b.backgroundArgb), t.coerceIn(0f, 1f)).toArgb(),
        radius = (a.radius + (b.radius - a.radius) * t).coerceAtLeast(0f),
    )
}

/** Plays a reel's cuts and camera moves immediately, straight from the plan, while the file is being made. */
@Composable
fun ReelView(post: Post.Reel, time: LongState, refs: Map<String, MediaRef>, store: FrameStore, renderer: StillRenderer, modifier: Modifier = Modifier) {
    val wanted = remember(post) {
        post.scenes.flatMap { s ->
            when (s) {
                is Scene.Photo -> listOf(Wanted(s.item, null))
                is Scene.Clip -> listOfNotNull(Wanted(s.item, s.startMs + s.holdMs / 2), s.soft?.let { Wanted(it.item, it.atMs, true) })
                is Scene.Spread -> s.page.wanted()
            }
        }
    }
    val frames = rememberFrames(wanted, refs, store, 640)
    val title = rememberTitle(renderer, post.title, post.format)
    Canvas(modifier.fillMaxSize().clipToBounds()) { filling(post.format.aspect) { drawReel(post, time.longValue, frames, title) } }
}

/** Runs the choreography live: the same tiles, sizes and timing as the file being made. */
@Composable
fun MosaicView(post: Post.Mosaic, time: LongState, refs: Map<String, MediaRef>, store: FrameStore, renderer: StillRenderer, modifier: Modifier = Modifier) {
    val wanted = remember(post) { post.show.tracks.flatten().map { Wanted(it.item, it.posterMs) } + listOfNotNull(post.soft?.let { Wanted(it.item, it.atMs, true) }) }
    val frames = rememberFrames(wanted, refs, store, 640)
    val title = rememberTitle(renderer, post.title, post.format)
    Canvas(modifier.fillMaxSize().clipToBounds()) { filling(post.format.aspect) { drawMosaic(post, time.longValue, frames, title) } }
}

/** Playback position in milliseconds, looping, advanced once per display frame. Read it only while drawing. */
@Composable
fun rememberClock(post: Post, playing: Boolean): MutableLongState {
    val length = when (post) { is Post.Reel -> post.durationMs; is Post.Mosaic -> post.durationMs; is Post.Stills -> 0L } * 1_000_000
    // Starts over when the cutting changes, but not when only the colours do.
    val key: Any = when (post) { is Post.Reel -> post.scenes; is Post.Mosaic -> post.show; is Post.Stills -> post.id }
    val time = remember(key) { mutableLongStateOf(0L) }
    LaunchedEffect(key, playing) {
        if (!playing || length <= 0) return@LaunchedEffect
        val start = withFrameNanos { it } - time.longValue * 1_000_000
        while (true) withFrameNanos { time.longValue = (it - start).mod(length) / 1_000_000 }
    }
    return time
}

@Composable
fun SlidesView(post: Post.Stills, pager: PagerState, refs: Map<String, MediaRef>, store: FrameStore, renderer: StillRenderer, modifier: Modifier = Modifier) {
    HorizontalPager(pager, modifier.fillMaxSize(), beyondViewportPageCount = 1) { n ->
        post.pages.getOrNull(n)?.let { PageView(it, post.grade, refs, store, renderer) }
    }
}
