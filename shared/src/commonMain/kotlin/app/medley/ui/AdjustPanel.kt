package app.medley.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.medley.engine.Brief
import app.medley.engine.NRect
import app.medley.engine.OutputKind
import app.medley.engine.Post
import app.medley.engine.SmartCrop
import app.medley.render.drawCropped
import app.medley.resources.*
import app.medley.studio.StudioModel
import app.medley.studio.StudioState
import org.jetbrains.compose.resources.stringResource

/** Every setting that matters for one post, right below its live preview. */
@Composable
fun AdjustPanel(post: Post, s: StudioState, model: StudioModel, onDone: () -> Unit) {
    val desk = LocalDesk.current
    // The shape in use is shown as chosen, even if it was picked automatically.
    val b = (s.briefs[post.id] ?: s.brief).let { if (it.format == null) it.copy(format = post.format) else it }
    fun set(n: Brief) = model.adjust(post, n)
    val video = post !is Post.Stills
    Column(Modifier.fillMaxSize().background(desk.table)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            QuietButton(stringResource(Res.string.adjust_default), { model.keepAsDefault(post) })
            Spacer(Modifier.weight(1f))
            QuietButton(stringResource(Res.string.adjust_done), onDone)
        }
        key(post.id) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 24.dp), Arrangement.spacedBy(8.dp)) {
                when (post.kind) {
                    OutputKind.VIDEO_GRID -> Section(stringResource(Res.string.sec_mosaic), "", startOpen = true) { MosaicControls(b, ::set); PaceChoice(b, ::set); LengthChoice(b, ::set); SoundToggle(b, ::set) }
                    OutputKind.REEL -> Section(stringResource(Res.string.sec_reel), "", startOpen = true) { PaceChoice(b, ::set); LengthChoice(b, ::set); ReelControls(b, ::set); OrderChoice(b, ::set); SoundToggle(b, ::set) }
                    else -> {}
                }
                Section(stringResource(Res.string.sec_style), stringResource(b.look.text), startOpen = !video) { StyleControls(b, frame = post.kind != OutputKind.REEL, ::set) }
                Section(stringResource(Res.string.sec_title), b.title.orEmpty()) { TitleControls(b, video, ::set) }
                Section(stringResource(Res.string.set_shape), post.format.label) {
                    ShapeChoice(b, ::set, null, auto = false)
                    if (post.kind == OutputKind.CAROUSEL) { FitChoice(b, ::set); OrderChoice(b, ::set) }
                }
                Section(stringResource(Res.string.sec_pictures), stringResource(Res.string.position, post.items.size, s.items.size)) { Pictures(post, s, model) }
            }
        }
    }
}

@Composable
private fun Pictures(post: Post, s: StudioState, model: StudioModel) {
    val desk = LocalDesk.current
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 2.dp)) {
        itemsIndexed(s.items, key = { _, it -> it.id }) { n, item ->
            val image by remember(item.id) { model.frames.frame(item, 320) }
            val on = item.id in post.items
            val label = stringResource(if (item.isVideo) Res.string.a11y_video else Res.string.a11y_photo, n + 1)
            Canvas(Modifier.size(72.dp).toggleable(on, role = Role.Checkbox) { model.useInPost(post, item.id) }.semantics { contentDescription = label }) {
                image?.let { drawCropped(it, SmartCrop.crop(it.width.toFloat() / it.height, 1f, s.insights[item.id]?.focus ?: NRect.Full), NRect.Full, 0f, null) } ?: drawRect(desk.film)
                if (on) { val w = 3.dp.toPx(); drawRect(desk.pencil, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w)) } else drawRect(Color.Black, alpha = 0.55f)
            }
        }
    }
}
