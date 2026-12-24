package app.medley.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.medley.engine.OutputKind
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import kotlinx.coroutines.delay
import app.medley.engine.Post
import app.medley.platform.PlatformUi
import app.medley.platform.RenderState
import app.medley.render.StillRenderer
import app.medley.resources.*
import app.medley.studio.StudioModel
import app.medley.studio.StudioState
import org.jetbrains.compose.resources.stringResource

@Composable
fun ResultsScreen(s: StudioState, model: StudioModel, renderer: StillRenderer, ui: PlatformUi, onBackHandler: @Composable (Boolean, () -> Unit) -> Unit, openSettings: () -> Unit) {
    // Holds on to the posts while the screen fades out after going back.
    val last = remember { arrayOf(s.posts) }
    if (s.posts != null) last[0] = s.posts
    val posts = last[0] ?: return
    val desk = LocalDesk.current
    val pager = rememberPagerState { posts.size }
    val refs = remember(s.items) { s.items.associateBy { it.id } }
    val current = posts[pager.currentPage.coerceIn(posts.indices)]
    // Only the post the user has settled on is rendered; flicking past costs nothing.
    val settled = posts[pager.settledPage.coerceIn(posts.indices)]
    LaunchedEffect(settled, s.saving, s.renders[settled.id] == null) {
        // Wait for the finger to rest: every change while adjusting would start the video over.
        delay(500)
        model.show(settled)
    }
    var adjusting by remember { mutableStateOf(false) }
    onBackHandler(true) { if (adjusting) adjusting = false else model.backToTable() }
    val controls by animateFloatAsState(if (adjusting) 1f else 0f, spring(stiffness = Spring.StiffnessMediumLow))

    Column(Modifier.fillMaxSize().background(desk.table).windowInsetsPadding(WindowInsets.safeDrawing)) {
        if (!adjusting) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            QuietButton(stringResource(Res.string.back), model::backToTable)
            Spacer(Modifier.weight(1f))
            QuietButton(stringResource(Res.string.settings), openSettings)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.Bottom) {
            Text(headline(current), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (posts.size > 1) Text(stringResource(Res.string.position, pager.currentPage + 1, posts.size), color = desk.quiet, style = MaterialTheme.typography.bodyMedium)
        }
        HorizontalPager(pager, Modifier.weight(1f).padding(top = 12.dp), userScrollEnabled = !adjusting, contentPadding = PaddingValues(horizontal = 28.dp), pageSpacing = 14.dp,
            key = { posts.getOrNull(it)?.id ?: it }) { n ->
            val post = posts.getOrNull(n) ?: return@HorizontalPager
            PostCard(post, n == pager.settledPage, s.renders[post.id], refs, model, renderer, ui)
        }
        if (controls > 0.01f) Box(Modifier.fillMaxWidth().weight(1.35f * controls)) {
            AdjustPanel(current, s, model, { adjusting = false })
        }
        if (adjusting) return@Column
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
            QuietButton(stringResource(Res.string.shuffle), { model.shuffle(current) })
            Spacer(Modifier.weight(1f))
            val b = s.briefs[current.id] ?: s.brief
            Setting(stringResource(Res.string.chip_shape), current.format.label, formatOptions(), { model.adjust(current, b.copy(format = it)) })
            SmallButton(stringResource(Res.string.adjust), { adjusting = true })
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp), Arrangement.spacedBy(10.dp)) {
            SideButton(stringResource(Res.string.share), { model.share(current) }, Modifier.weight(0.7f), enabled = !s.saving)
            MainButton(stringResource(if (s.saving) Res.string.saving else Res.string.save), { model.save(current) }, Modifier.weight(1.3f), enabled = !s.saving)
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
private fun PostCard(post: Post, active: Boolean, render: RenderState?, refs: Map<String, app.medley.engine.MediaRef>, model: StudioModel, renderer: StillRenderer, ui: PlatformUi) {
    val desk = LocalDesk.current
    val label = stringResource(Res.string.a11y_post)
    var muted by remember(post.id) { mutableStateOf(true) }
    var picking by remember(post) { mutableStateOf(false) }
    val slides = rememberPagerState { (post as? Post.Stills)?.pages?.size ?: 1 }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            Box(Modifier.aspectRatio(post.format.aspect).semantics { contentDescription = label }) {
                when (post) {
                    is Post.Stills ->
                        if (post.pages.size > 1) SlidesView(post, slides, refs, model.frames, renderer)
                        else PageView(post.pages[0], post.grade, refs, model.frames, renderer, onSwap = { a, b -> model.swap(post, 0, a, b) }, onPicking = { picking = it })
                    else -> {
                        val done = (render as? RenderState.Done)?.file
                        Crossfade(done.takeIf { active }) { file ->
                            if (file != null) ui.Video(file, muted, Modifier.fillMaxSize().clickable { muted = !muted })
                            else if (post is Post.Reel) ReelView(post, active, refs, model.frames, renderer)
                            else MosaicView(post as Post.Mosaic, active, refs, model.frames, renderer)
                        }
                        if (render is RenderState.Working && active) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().heightIn(min = 4.dp).drawBehind {
                            drawRect(desk.film, alpha = 0.4f); drawRect(desk.panel, Offset.Zero, Size(size.width * render.progress, size.height))
                        })
                    }
                }
            }
        }
        val sound = when (post) { is Post.Reel -> post.sound; is Post.Mosaic -> post.sound; else -> false } && post.items.any { refs[it]?.isVideo == true }
        val hint = when {
            post is Post.Stills && post.pages.size > 1 -> stringResource(Res.string.hint_slide, slides.currentPage + 1, post.pages.size)
            post is Post.Stills -> if (post.pages[0].cells.size < 2) "" else stringResource(if (picking) Res.string.hint_swap_second else Res.string.hint_swap)
            render is RenderState.Failed -> stringResource(if (render.tooSlow) Res.string.video_slow else Res.string.video_failed)
            render is RenderState.Done -> stringResource(if (!sound) Res.string.hint_silent else if (muted) Res.string.hint_sound_on else Res.string.hint_sound_off)
            else -> stringResource(Res.string.hint_making, (((render as? RenderState.Working)?.progress ?: 0f) * 100).toInt())
        }
        Row(Modifier.heightIn(min = 40.dp).padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(hint, Modifier.weight(1f, fill = false), color = desk.quiet, style = MaterialTheme.typography.bodyMedium)
            if (render is RenderState.Failed) QuietButton(stringResource(Res.string.retry), { model.retry(post) })
        }
    }
}
