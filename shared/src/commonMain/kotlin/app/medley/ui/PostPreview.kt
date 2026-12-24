package app.medley.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.medley.engine.MediaRef
import app.medley.engine.NRect
import app.medley.engine.Page
import app.medley.engine.PageCell
import app.medley.engine.Post
import app.medley.engine.Scene
import app.medley.engine.TitleSpec
import app.medley.engine.Grade
import app.medley.render.FrameStore
import app.medley.render.SOFT_PX
import app.medley.render.StillRenderer
import app.medley.render.drawMosaic
import app.medley.render.drawPage
import app.medley.render.drawReel

/** Titles are laid out for the pixel width they are drawn at. */
@Composable
private fun rememberTitle(renderer: StillRenderer): (TitleSpec?, Size) -> TextLayoutResult? {
    val cache = remember(renderer) { HashMap<Pair<TitleSpec, Size>, TextLayoutResult>() }
    return remember(cache) { { spec, size -> spec?.let { cache.getOrPut(it to size) { renderer.title(it, size.width, size.height) } } } }
}

/** Frames for everything in [cells], as snapshot state the draw phase can read. */
@Composable
private fun rememberFrames(wanted: List<Wanted>, refs: Map<String, MediaRef>, store: FrameStore, px: Int): Map<Wanted, State<ImageBitmap?>> =
    remember(wanted, store, px) { wanted.distinct().mapNotNull { k -> refs[k.item]?.let { k to store.frame(it, if (k.soft) SOFT_PX else px, k.atMs) } }.toMap() }

private data class Wanted(val item: String, val atMs: Long?, val soft: Boolean = false)

private fun Page.wanted() = cells.map { Wanted(it.item, it.atMs) } + listOfNotNull(soft?.let { Wanted(it.item, it.atMs, true) })

@Composable
fun PageView(page: Page, grade: Grade, refs: Map<String, MediaRef>, store: FrameStore, renderer: StillRenderer, modifier: Modifier = Modifier, onSwap: ((Int, Int) -> Unit)? = null, onPicking: (Boolean) -> Unit = {}) {
    val frames = rememberFrames(page.wanted(), refs, store, if (page.cells.size <= 2) 1080 else 640)
    val titles = rememberTitle(renderer)
    val desk = LocalDesk.current

    // When the layout changes, every picture glides from its old place to its new one.
    var from by remember { mutableStateOf(page) }
    var to by remember { mutableStateOf(page) }
    val t = remember { Animatable(1f) }
    LaunchedEffect(page) {
        if (page == to) return@LaunchedEffect
        from = if (from.format == page.format) to.copy(cells = between(from, to, t.value, refs)) else page
        to = page
        t.snapTo(0f)
        t.animateTo(1f, spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow))
    }

    var picked by remember(page) { mutableStateOf<Int?>(null) }
    val swap by rememberUpdatedState(onSwap)
    val touch = if (onSwap == null || page.cells.size < 2) Modifier else Modifier.pointerInput(page) {
        detectTapGestures { p ->
            val x = p.x / size.width; val y = p.y / size.height
            val hit = page.cells.indexOfFirst { x in it.rect.left..it.rect.right && y in it.rect.top..it.rect.bottom }
            val first = picked
            picked = when { hit < 0 || hit == first -> null; first == null -> hit; else -> { swap?.invoke(first, hit); null } }
            onPicking(picked != null)
        }
    }
    Canvas(modifier.fillMaxSize().clipToBounds().then(touch)) {
        val moving = t.value < 1f
        val shown = if (moving && to == page) to.copy(cells = between(from, to, t.value, refs)) else page
        drawPage(shown, grade, { id, at, soft -> frames[Wanted(id, at, soft)]?.value }, title = titles(page.title, size))
        picked?.let { page.cells.getOrNull(it) }?.rect?.let { r ->
            val w = 4.dp.toPx()
            drawRect(desk.pencil, Offset(r.left * size.width + w / 2, r.top * size.height + w / 2), Size(r.width * size.width - w, r.height * size.height - w), style = Stroke(w))
        }
    }
}

private fun between(a: Page, b: Page, t: Float, refs: Map<String, MediaRef>): List<PageCell> {
    val old = a.cells.associateBy { it.item }
    return b.cells.map { c ->
        val o = old[c.item] ?: return@map c
        val rect = NRect.lerp(o.rect, c.rect, t)
        val crop = NRect.lerp(o.crop, c.crop, t)
        // A blend of two crops does not have the shape of the blended cell; trim it so nothing stretches.
        val want = rect.width * b.format.aspect / rect.height
        val have = crop.width * (refs[c.item]?.aspect ?: 1f) / crop.height
        val w = if (have > want) crop.width * want / have else crop.width
        val h = if (have > want) crop.height else crop.height * have / want
        c.copy(rect = rect, crop = NRect(crop.centerX - w / 2, crop.centerY - h / 2, crop.centerX + w / 2, crop.centerY + h / 2))
    }
}

/** Plays a reel's cuts and camera moves immediately, straight from the plan, while the file is being made. */
@Composable
fun ReelView(post: Post.Reel, playing: Boolean, refs: Map<String, MediaRef>, store: FrameStore, renderer: StillRenderer, modifier: Modifier = Modifier) {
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
    val titles = rememberTitle(renderer)
    val time = rememberClock(post.scenes, post.durationMs, playing)
    Canvas(modifier.fillMaxSize().clipToBounds()) {
        drawReel(post, time.longValue, { id, at, soft -> frames[Wanted(id, at, soft)]?.value }, titles(post.title, size))
    }
}

/** Runs the choreography live: the same tiles, sizes and timing as the file being made. */
@Composable
fun MosaicView(post: Post.Mosaic, playing: Boolean, refs: Map<String, MediaRef>, store: FrameStore, renderer: StillRenderer, modifier: Modifier = Modifier) {
    val wanted = remember(post) { post.show.tracks.flatten().map { Wanted(it.item, it.posterMs) } + listOfNotNull(post.soft?.let { Wanted(it.item, it.atMs, true) }) }
    val frames = rememberFrames(wanted, refs, store, 640)
    val titles = rememberTitle(renderer)
    val time = rememberClock(post.show, post.durationMs, playing)
    Canvas(modifier.fillMaxSize().clipToBounds()) {
        drawMosaic(post, time.longValue, { id, at, soft -> frames[Wanted(id, at, soft)]?.value }, titles(post.title, size))
    }
}

/** Playback position in milliseconds, looping, advanced once per display frame. Read it only while drawing. */
@Composable
private fun rememberClock(key: Any, lengthMs: Long, playing: Boolean): MutableLongState {
    val time = remember(key) { mutableLongStateOf(0L) }
    LaunchedEffect(key, playing) {
        if (!playing) return@LaunchedEffect
        val length = lengthMs * 1_000_000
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
