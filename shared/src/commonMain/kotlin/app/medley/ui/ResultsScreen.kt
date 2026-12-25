package app.medley.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import app.medley.engine.OutputKind
import app.medley.engine.Post
import app.medley.platform.BackGesture
import app.medley.platform.PlatformUi
import app.medley.platform.RenderState
import app.medley.render.StillRenderer
import app.medley.resources.*
import app.medley.studio.StudioModel
import app.medley.studio.StudioState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** The panel with the settings of one post. It follows the finger and keeps its speed when let go. */
@Stable
private class Drawer(private val feel: Feel) {
    var open by mutableStateOf(false)
        private set
    val at = Animatable(0f)
    var height = 1f

    suspend fun go(to: Boolean, speed: Float = at.velocity) {
        open = to
        // Its contents are composed before it moves.
        if (to && at.value == 0f) withFrameNanos { }
        at.animateTo(if (to) 1f else 0f, feel.spring(0.42f, if (to) 0.86f else 1f, 0.001f), speed)
    }

    /** Pulled by [px], downwards positive. */
    suspend fun pull(px: Float) = at.snapTo((at.value - px / height).coerceIn(0f, 1f))

    suspend fun letGo(pxPerSecond: Float) {
        val speed = -pxPerSecond / height
        val to = if (abs(speed) > 1f) speed > 0 else at.value > 0.55f
        if (to != open) feel.settle()
        go(to, speed)
    }
}

@Composable
fun ResultsScreen(posts: List<Post>, s: StudioState, model: StudioModel, renderer: StillRenderer, ui: PlatformUi, flight: Flight, covered: Boolean, onBack: BackGesture, openSettings: () -> Unit) {
    val desk = LocalDesk.current
    val feel = LocalFeel.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState { posts.size }
    val refs = remember(s.items) { s.items.associateBy { it.id } }
    val current = posts[pager.currentPage.coerceIn(posts.indices)]
    // Only the post the user has settled on is rendered; flicking past costs nothing.
    val settled = posts[pager.settledPage.coerceIn(posts.indices)]
    SideEffect { if (s.posts != null) flight.post = settled }
    LaunchedEffect(settled, s.saving, s.renders[settled.id] == null, s.posts == null) {
        // Wait for the finger to rest: every change while adjusting would start the video over.
        delay(500)
        snapshotFlow { flight.landed }.first { it }
        if (s.posts != null) model.show(settled)
    }
    val drawer = remember(feel) { Drawer(feel) }
    onBack(s.posts != null && !covered && !drawer.open, { p -> scope.launch { if (p != null) flight.t.snapTo(1 - 0.3f * p) else flight.t.animateTo(1f, feel.spring(0.4f)) } }, model::backToTable)
    onBack(s.posts != null && !covered && drawer.open, { p -> scope.launch { if (p != null) drawer.at.snapTo(1 - 0.25f * p) else drawer.go(true) } }, { scope.launch { drawer.go(false) } })

    val grip = Modifier.draggable(rememberDraggableState { d -> scope.launch { drawer.pull(d) } }, Orientation.Vertical, onDragStopped = { v -> scope.launch { drawer.letGo(v) } })
    val scroll = remember(drawer) {
        object : NestedScrollConnection {
            // Pulling further down at the top of the list takes the whole panel along, and pushing back up returns it first.
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y >= 0 || drawer.at.value >= 1f) return Offset.Zero
                scope.launch { drawer.pull(available.y) }
                return Offset(0f, available.y)
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y <= 0) return Offset.Zero
                scope.launch { drawer.pull(available.y) }
                return Offset(0f, available.y)
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (drawer.at.value >= 1f) return Velocity.Zero
                scope.launch { drawer.letGo(available.y) }
                return available
            }
        }
    }
    val panelIn by remember(drawer) { derivedStateOf { drawer.open || drawer.at.value > 0f } }
    val density = LocalDensity.current
    val top = WindowInsets.safeDrawing.getTop(density); val bottom = WindowInsets.safeDrawing.getBottom(density)

    // Everything on this screen moves by being placed elsewhere; only the preview is measured again on the way.
    Layout({
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).graphicsLayer { translationY = -(size.height + top) * (1 - Flight.arriving(flight.t.value)) }) {
            QuietButton(stringResource(Res.string.back), model::backToTable)
            Spacer(Modifier.weight(1f))
            QuietButton(stringResource(Res.string.settings), openSettings)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).graphicsLayer { translationY = -(size.height * 3 + top) * (1 - Flight.arriving(flight.t.value)) }, verticalAlignment = Alignment.Bottom) {
            val title = headline(current); val page = pager.currentPage
            val forward: (Pair<Int, String>, Pair<Int, String>) -> Boolean = { a, b -> b.first >= a.first }
            Rolling(page to title, Modifier.weight(1f), forward) { Text(it.second, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleLarge) }
            if (posts.size > 1) Rolling(page to stringResource(Res.string.position, page + 1, posts.size), up = forward) { Text(it.second, color = desk.quiet, style = MaterialTheme.typography.bodyMedium) }
        }
        HorizontalPager(pager, Modifier.padding(top = 12.dp), userScrollEnabled = !drawer.open, contentPadding = PaddingValues(horizontal = 28.dp), pageSpacing = 14.dp,
            flingBehavior = PagerDefaults.flingBehavior(pager, snapAnimationSpec = feel.spring(0.42f, 0.9f)), key = { posts.getOrNull(it)?.id ?: it }) { n ->
            val post = posts.getOrNull(n) ?: return@HorizontalPager
            Box(Modifier.graphicsLayer {
                // Neighbours stand a little further back, and come in from the side once the pictures land.
                val off = (n - pager.currentPage) - pager.currentPageOffsetFraction
                val k = 1 - 0.09f * abs(off).coerceAtMost(1f)
                scaleX = k; scaleY = k; transformOrigin = TransformOrigin(if (off > 0) 0f else if (off < 0) 1f else 0.5f, 0.5f)
                if (n != pager.settledPage) translationX = (1 - Flight.arriving(flight.t.value)) * size.width * (if (off < 0) -0.3f else 0.3f)
            }) { PostCard(post, n == pager.settledPage, s.renders[post.id], refs, model, renderer, ui, flight, covered) }
        }
        Box { if (panelIn) AdjustPanel(current, s, model, grip, scroll) { scope.launch { drawer.go(false) } } }
        Column(Modifier.fillMaxWidth().then(grip).graphicsLayer { translationY = (size.height + bottom) * (1 - Flight.arriving(flight.t.value)) }) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                QuietButton(stringResource(Res.string.shuffle), { feel.press(); model.shuffle(current) })
                Spacer(Modifier.weight(1f))
                val b = s.briefs[current.id] ?: s.brief
                Setting(stringResource(Res.string.chip_shape), current.format.label, { it == current.format }, formatOptions(), { model.adjust(current, b.copy(format = it)) })
                SmallButton(stringResource(Res.string.adjust), { feel.press(); scope.launch { drawer.go(true) } })
            }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp), Arrangement.spacedBy(10.dp)) {
                SideButton(stringResource(Res.string.share), { model.share(current) }, Modifier.weight(0.7f), enabled = !s.saving)
                MainButton(stringResource(if (s.saving) Res.string.saving else Res.string.save), { feel.press(); model.save(current) }, Modifier.weight(1.3f),
                    work = if (s.saving) Work((s.renders[current.id] as? RenderState.Working)?.progress) else null)
            }
        }
    }, Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) { parts, c ->
        val (header, headline, pages, panel, bar) = parts
        val w = c.maxWidth; val h = c.maxHeight; val p = drawer.at.value
        val free = Constraints(maxWidth = w)
        val headerP = header.measure(free); val headlineP = headline.measure(free); val barP = bar.measure(free)
        val panelP = panel.measure(Constraints.fixed(w, (h * 0.56f).roundToInt()))
        drawer.height = panelP.height + bottom.toFloat()
        fun mix(a: Int, b: Int) = (a + (b - a) * p).roundToInt()
        val cardTop = mix(headerP.height, 0) + headlineP.height
        val cardBottom = mix(h - barP.height, h - panelP.height)
        val pagesP = pages.measure(Constraints.fixed(w, (cardBottom - cardTop).coerceAtLeast(0)))
        layout(w, h) {
            pagesP.place(0, cardTop)
            headerP.place(0, -((headerP.height + top) * p).roundToInt())
            headlineP.place(0, mix(headerP.height, 0))
            barP.place(0, h - barP.height + ((barP.height + bottom) * p).roundToInt())
            panelP.place(0, h - panelP.height + ((panelP.height + bottom) * (1 - p)).roundToInt())
        }
    }
}

@Composable
private fun headline(p: Post): String = when (p) {
    is Post.Reel -> stringResource(Res.string.title_reel, ((p.durationMs + 500) / 1000).toInt())
    is Post.Mosaic -> stringResource(Res.string.title_grid, ((p.durationMs + 500) / 1000).toInt())
    is Post.Stills -> if (p.kind == OutputKind.CAROUSEL) stringResource(Res.string.title_carousel, p.pages.size) else stringResource(Res.string.title_collage, p.items.size)
}

@Composable
private fun PostCard(post: Post, active: Boolean, render: RenderState?, refs: Map<String, app.medley.engine.MediaRef>, model: StudioModel, renderer: StillRenderer, ui: PlatformUi, flight: Flight, covered: Boolean) {
    val desk = LocalDesk.current
    val feel = LocalFeel.current
    val label = stringResource(Res.string.a11y_post)
    var muted by remember(post.id) { mutableStateOf(true) }
    var picking by remember(post) { mutableStateOf(false) }
    val slides = rememberPagerState { (post as? Post.Stills)?.pages?.size ?: 1 }
    val playing = active && !covered && flight.landed
    val time = rememberClock(post, playing && render !is RenderState.Done)
    if (active) SideEffect { flight.time = time; flight.slide = slides.currentPage }
    val shape = animateFloatAsState(post.format.aspect, feel.spring(0.46f, 0.8f, 0.0005f))

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            Box(Modifier.shaped { shape.value }
                .onGloballyPositioned { at -> if (active) flight.root?.takeIf { it.isAttached }?.let { flight.card = it.localBoundingBoxOf(at, false) } }
                // While the pictures are on their way, the flight layer draws them.
                .graphicsLayer { alpha = if (active && !flight.landed) 0f else 1f }
                .semantics { contentDescription = label }) {
                when (post) {
                    is Post.Stills ->
                        if (post.pages.size > 1) SlidesView(post, slides, refs, model.frames, renderer)
                        else PageView(post.pages[0], post.grade, refs, model.frames, renderer, touch = PageTouch({ a, b -> model.swap(post, 0, a, b) }, { picking = it }))
                    else -> {
                        val file = (render as? RenderState.Done)?.file?.takeIf { active }
                        var live by remember(file) { mutableStateOf(false) }
                        if (file != null) ui.Video(file, muted, playing, time, { live = true }, Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { feel.tick(); muted = !muted })
                        // The preview stays on top until the video behind it really shows a picture, so nothing blinks.
                        if (!live) { if (post is Post.Reel) ReelView(post, time, refs, model.frames, renderer) else MosaicView(post as Post.Mosaic, time, refs, model.frames, renderer) }
                        Progress((render as? RenderState.Working)?.progress, render is RenderState.Done, active, Modifier.align(Alignment.BottomStart))
                    }
                }
            }
        }
        val sound = when (post) { is Post.Reel -> post.sound; is Post.Mosaic -> post.sound; else -> false } && post.items.any { refs[it]?.isVideo == true }
        val percent = (((render as? RenderState.Working)?.progress ?: 0f) * 100).toInt()
        // The kind of hint decides whether it rolls; a rising percentage only counts up.
        val (kind, hint) = when {
            post is Post.Stills && post.pages.size > 1 -> 0 to stringResource(Res.string.hint_slide, slides.currentPage + 1, post.pages.size)
            post is Post.Stills -> if (post.pages[0].cells.size < 2) 1 to "" else if (picking) 2 to stringResource(Res.string.hint_swap_second) else 3 to stringResource(Res.string.hint_swap)
            render is RenderState.Failed -> 4 to stringResource(if (render.tooSlow) Res.string.video_slow else Res.string.video_failed)
            render is RenderState.Done -> if (!sound) 5 to stringResource(Res.string.hint_silent) else if (muted) 6 to stringResource(Res.string.hint_sound_on) else 7 to stringResource(Res.string.hint_sound_off)
            else -> 8 to stringResource(Res.string.hint_making, percent)
        }
        val texts = remember { HashMap<Int, String>() }.also { it[kind] = hint }
        Row(Modifier.heightIn(min = 40.dp).padding(top = 6.dp).graphicsLayer { alpha = Flight.arriving(flight.t.value) }, verticalAlignment = Alignment.CenterVertically) {
            Rolling(kind, Modifier.weight(1f, fill = false), contentAlignment = Alignment.Center) { k -> Text(if (k == kind) hint else texts[k].orEmpty(), color = desk.quiet, style = MaterialTheme.typography.bodyMedium) }
            if (render is RenderState.Failed) QuietButton(stringResource(Res.string.retry), { feel.press(); model.retry(post) })
        }
    }
}

/** A line along the lower edge that fills up, and sinks away when the video is ready. */
@Composable
private fun Progress(value: Float?, done: Boolean, active: Boolean, modifier: Modifier) {
    val desk = LocalDesk.current
    val feel = LocalFeel.current
    val shown = animateFloatAsState(if (value != null && active) 1f else 0f, feel.spring(0.4f))
    val at = animateFloatAsState(value ?: if (done) 1f else 0f, feel.spring(0.8f))
    Canvas(modifier.fillMaxWidth().height(4.dp)) {
        if (shown.value <= 0f) return@Canvas
        translate(top = size.height * (1 - shown.value)) {
            clipRect(bottom = size.height * shown.value) {
                drawRect(desk.film, alpha = 0.4f); drawRect(desk.panel, Offset.Zero, Size(size.width * at.value, size.height))
            }
        }
    }
}
