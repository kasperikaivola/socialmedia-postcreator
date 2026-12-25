package app.medley.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.medley.engine.Format
import app.medley.engine.Look
import app.medley.engine.OutputKind
import app.medley.engine.Pace
import app.medley.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.min

/** What every button is made of. [paint] draws its face; it runs in the draw phase, so it may read animated values. */
@Composable
private fun Plate(onClick: () -> Unit, modifier: Modifier, enabled: Boolean, height: Dp, pad: Dp, paint: DrawScope.() -> Unit, content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier.squish(source).clip(ButtonShape).drawBehind(paint).clickable(source, ripple(), enabled, role = Role.Button, onClick = onClick).heightIn(min = height).padding(horizontal = pad),
        Alignment.Center,
    ) { content() }
}

private fun DrawScope.edge(color: Color) {
    val w = 1.dp.toPx()
    drawRoundRect(color, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(ButtonCorner.toPx()), Stroke(w))
}

/** What a main button is busy with. A null [done] means nobody can tell how long it takes. */
class Work(val done: Float? = null)

/** While it works, the button itself is the progress bar. */
@Composable
fun MainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, work: Work? = null) {
    val desk = LocalDesk.current
    val feel = LocalFeel.current
    val on = animateFloatAsState(if (enabled && work == null) 1f else 0f, feel.spring(0.4f))
    val done = animateFloatAsState(work?.done ?: 0f, if (work?.done == null) feel.spring(0.2f) else feel.spring(0.7f))
    val sweep = remember { Animatable(0f) }
    val searching = work != null && work.done == null
    LaunchedEffect(searching, feel) {
        sweep.snapTo(0f)
        if (searching && feel.moves) sweep.animateTo(1f, infiniteRepeatable(tween(1100, easing = LinearEasing)))
    }
    Plate(onClick, modifier, enabled && work == null, 52.dp, 20.dp, {
        drawRect(lerp(desk.line, desk.ink, on.value))
        val filled = lerp(desk.line, desk.ink, 0.26f)
        if (done.value > 0f && on.value < 1f) drawRect(filled, size = Size(size.width * done.value, size.height), alpha = 1 - on.value)
        if (sweep.value > 0f) { val x = size.width * (1.6f * sweep.value - 0.6f); drawRect(Brush.horizontalGradient(listOf(Color.Transparent, filled, Color.Transparent), x, x + size.width * 0.6f)) }
    }) {
        Rolling(text, contentAlignment = Alignment.Center) { BasicText(it, style = MaterialTheme.typography.labelLarge, color = { lerp(if (work != null) desk.ink else desk.quiet, desk.panel, on.value) }) }
    }
}

@Composable
fun SideButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val desk = LocalDesk.current
    val on = animateFloatAsState(if (enabled) 1f else 0f, LocalFeel.current.spring(0.4f))
    Plate(onClick, modifier, enabled, 52.dp, 16.dp, { edge(desk.line) }) { BasicText(text, style = MaterialTheme.typography.labelLarge, color = { lerp(desk.quiet, desk.ink, on.value) }) }
}

@Composable
fun SmallButton(text: String, onClick: () -> Unit) {
    val desk = LocalDesk.current
    Plate(onClick, Modifier, true, 44.dp, 14.dp, { edge(desk.line) }) { Text(text, color = desk.ink, style = MaterialTheme.typography.labelLarge) }
}

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) =
    Plate(onClick, modifier, true, 48.dp, 12.dp, {}) { Rolling(text, contentAlignment = Alignment.Center) { Text(it, color = LocalDesk.current.ink, style = MaterialTheme.typography.labelLarge) } }

/** A setting shown as "name value"; tapping it opens the choices. */
@Composable
fun <T> Setting(name: String, value: String, chosen: (T) -> Boolean, options: List<Pair<T, String>>, onPick: (T) -> Unit, modifier: Modifier = Modifier) {
    val desk = LocalDesk.current
    val feel = LocalFeel.current
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Plate({ feel.press(); open = true }, Modifier, true, 44.dp, 14.dp, { edge(desk.line) }) {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(name, color = desk.quiet, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                Rolling(value) { Text(it, color = desk.ink, style = MaterialTheme.typography.labelLarge.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize), maxLines = 1) }
            }
        }
        GrowingMenu(open, { open = false }) {
            options.forEach { (v, label) ->
                Row(Modifier.fillMaxWidth().clickable { feel.tick(); open = false; onPick(v) }.semantics { selected = chosen(v) }.heightIn(min = 48.dp).padding(horizontal = 16.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), desk.ink, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                    Box(Modifier.size(16.dp).drawBehind { if (chosen(v)) drawCheck(desk.ink, 1f) })
                }
            }
        }
    }
}

fun DrawScope.drawCheck(color: Color, shown: Float) {
    val a = Offset(size.width * 0.08f, size.height * 0.55f); val b = Offset(size.width * 0.38f, size.height * 0.84f); val c = Offset(size.width * 0.94f, size.height * 0.2f)
    val first = phase(shown, 0f, 0.35f); val second = phase(shown, 0.35f, 1f); val w = size.minDimension * 0.14f
    if (first > 0f) drawLine(color, a, a + (b - a) * first, w, StrokeCap.Round)
    if (second > 0f) drawLine(color, b, b + (c - b) * second, w, StrokeCap.Round)
}

/**
 * Grows out of the button that opened it and shrinks back into it. The outline spreads while the lines stay
 * where they are and are uncovered.
 */
@Composable
private fun GrowingMenu(open: Boolean, onClose: () -> Unit, content: @Composable () -> Unit) {
    val feel = LocalFeel.current
    val desk = LocalDesk.current
    val t = remember { Animatable(0f) }
    LaunchedEffect(open) { if (open) t.animateTo(1f, feel.spring(0.36f, 0.8f, 0.002f)) else t.animateTo(0f, feel.spring(0.2f, 1f, 0.01f)) }
    val visible by remember { derivedStateOf { t.value > 0f } }
    if (!open && !visible) return
    var origin by remember { mutableStateOf(Offset.Zero) }
    val place = remember { MenuPlace { origin = it } }
    Popup(place, onClose, PopupProperties(focusable = open)) {
        // The margin leaves room for the shadow and for the small overshoot.
        Box(Modifier.padding(MenuMargin)) {
            Column(
                Modifier.graphicsLayer {
                    val v = t.value.coerceAtLeast(0f)
                    transformOrigin = TransformOrigin((origin.x - MenuMargin.toPx()) / size.width, ((origin.y - MenuMargin.toPx()) / size.height).coerceIn(0f, 1f))
                    scaleX = 0.9f + 0.1f * v; scaleY = scaleX
                    shape = Spreading(v.coerceAtMost(1f), transformOrigin); clip = true; shadowElevation = 10.dp.toPx() * v.coerceAtMost(1f)
                }.drawBehind { drawRect(desk.panel) }.widthIn(min = 170.dp, max = 300.dp).width(IntrinsicSize.Max).heightIn(max = 430.dp).verticalScroll(rememberScrollState()).padding(vertical = 6.dp),
            ) { content() }
        }
    }
}

private val MenuMargin = 14.dp

/** The outline of something that spreads from one point to its full size. */
private data class Spreading(val t: Float, val from: TransformOrigin) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val x = size.width * from.pivotFractionX.coerceIn(0f, 1f); val y = size.height * from.pivotFractionY
        val r = Rect(x * (1 - t), y * (1 - t), x + (size.width - x) * t, y + (size.height - y) * t)
        return Outline.Rounded(RoundRect(r, CornerRadius(min(with(density) { 14.dp.toPx() }, min(r.width, r.height) / 2))))
    }
}

/** Below the button, or above it if there is no room. Reports where the button is, seen from the menu. */
private class MenuPlace(private val onPlaced: (Offset) -> Unit) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        // The margin around the menu overlaps the button, so the menu itself starts right at its edge.
        val tuck = anchorBounds.height / 5
        val below = anchorBounds.bottom - tuck; val above = anchorBounds.top - popupContentSize.height + tuck
        val y = if (below + popupContentSize.height <= windowSize.height || above < 0) below.coerceAtMost((windowSize.height - popupContentSize.height).coerceAtLeast(0)) else above
        val x = (anchorBounds.left - tuck).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        onPlaced(Offset(anchorBounds.center.x - x.toFloat(), anchorBounds.center.y - y.toFloat()))
        return IntOffset(x, y)
    }
}

val OutputKind.text: StringResource get() = when (this) {
    OutputKind.REEL -> Res.string.kind_reel; OutputKind.COLLAGE -> Res.string.kind_collage
    OutputKind.CAROUSEL -> Res.string.kind_carousel; OutputKind.VIDEO_GRID -> Res.string.kind_grid
}
val Look.text: StringResource get() = when (this) {
    Look.NATURAL -> Res.string.look_natural; Look.WARM -> Res.string.look_warm; Look.COOL -> Res.string.look_cool
    Look.VIVID -> Res.string.look_vivid; Look.FADED -> Res.string.look_faded; Look.MONO -> Res.string.look_mono
}
val Pace.text: StringResource get() = when (this) {
    Pace.CALM -> Res.string.pace_calm; Pace.STEADY -> Res.string.pace_steady; Pace.QUICK -> Res.string.pace_quick
}
val Format.text: StringResource get() = when (this) {
    Format.STORY -> Res.string.shape_story; Format.TALL -> Res.string.shape_tall; Format.PORTRAIT -> Res.string.shape_portrait
    Format.SQUARE -> Res.string.shape_square; Format.WIDE -> Res.string.shape_wide
}

@Composable
fun lookOptions() = Look.entries.map { it to stringResource(it.text) }

@Composable
fun formatOptions() = Format.entries.map { it to stringResource(it.text) }
