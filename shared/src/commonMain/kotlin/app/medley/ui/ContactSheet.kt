package app.medley.ui

import kotlinx.coroutines.delay
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.medley.engine.MediaRef
import app.medley.engine.NRect
import app.medley.engine.Skip
import app.medley.engine.SmartCrop
import app.medley.render.FrameStore
import app.medley.render.drawCropped
import app.medley.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** The picked items as frames on film. A wax pencil rings the ones the posts will use. */
@Composable
fun ContactSheet(
    items: List<MediaRef>, focus: (String) -> NRect?, used: Set<String>, skipped: Map<String, Skip>, frames: FrameStore,
    flight: Flight, onTap: (String) -> Unit, modifier: Modifier = Modifier,
) {
    // Pictures already dealt stay where they are when they scroll back into view.
    val dealt = remember { HashSet<String>() }
    val first = remember(items.size) { items.indexOfFirst { it.id !in dealt }.coerceAtLeast(0) }
    val feel = LocalFeel.current
    LazyVerticalGrid(
        GridCells.Adaptive(84.dp), modifier.background(LocalDesk.current.film).onPlaced { flight.sheet = it }, flight.grid, contentPadding = PaddingValues(5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        itemsIndexed(items, key = { _, it -> it.id }, contentType = { _, _ -> 0 }) { n, item ->
            val order = remember(item.id) { if (dealt.add(item.id)) n - first else -1 }
            Frame(n, order, item, focus(item.id), item.id in used, skipped[item.id], frames, flight, { feel.tick(); onTap(item.id) },
                Modifier.animateItem(fadeInSpec = null, placementSpec = feel.spring(0.4f, 0.85f, IntOffset.VisibilityThreshold), fadeOutSpec = null))
        }
    }
}

@Composable
private fun Frame(n: Int, order: Int, item: MediaRef, focus: NRect?, used: Boolean, skip: Skip?, frames: FrameStore, flight: Flight, onTap: () -> Unit, modifier: Modifier) {
    val image by remember(item.id) { frames.frame(item, 320) }
    val desk = LocalDesk.current
    val feel = LocalFeel.current
    // New pictures are dealt onto the film from below, one after the other.
    val dealt = remember(item.id) { Animatable(if (order >= 0 && feel.moves) 0f else 1f) }
    LaunchedEffect(item.id) { if (dealt.value < 1f) { delay(order.coerceIn(0, 24) * 26L); dealt.animateTo(1f, feel.spring(0.5f, 0.76f)) } }
    // Only a picture that had to be waited for appears softly.
    val loaded = animateFloatAsState(if (image != null) 1f else 0f, tween(260, easing = LinearOutSlowInEasing))
    // Neighbours follow each other, as if one hand were marking the sheet.
    // The mark goes when the picture leaves the film, and is drawn again when it is back.
    val marked by remember(used, item.id) { derivedStateOf { used && item.id !in flight.away } }
    val ring = animateFloatAsState(if (marked) 1f else 0f, if (feel.moves) tween(if (marked) 420 else 160, delayMillis = if (marked) n % 10 * 45 else 0, easing = FastOutSlowInEasing) else snap())
    val dim = animateFloatAsState(if (skip != null) 1f else 0f, feel.spring(0.4f))
    val label = stringResource(if (item.isVideo) Res.string.a11y_video else Res.string.a11y_photo, n + 1)
    val status = stringResource(if (used) Res.string.a11y_used else Res.string.a11y_unused)
    val source = remember { MutableInteractionSource() }
    DisposableEffect(item.id) { onDispose { flight.lifted(item.id) } }
    Box(
        modifier.aspectRatio(1f).onPlaced { flight.laid(item.id, it) }
            .graphicsLayer { val d = 1 - dealt.value; translationY = d * size.height * 1.7f; rotationZ = d * (if (n % 2 == 0) 9f else -9f); alpha = if (dealt.value == 0f) 0f else 1f }
            .squish(source, 0.92f).clipToBounds()
            .toggleable(used, source, null, role = Role.Checkbox) { onTap() }
            .semantics { contentDescription = label; stateDescription = status },
    ) {
        val pencil = remember(item.id) { PencilRing(item.id.hashCode()) }
        // All drawing happens in one node; the animations above are read here, so they never recompose.
        Canvas(Modifier.fillMaxSize()) {
            val i = image
            // While a picture is in a post, its place on the film is empty.
            val here = item.id !in flight.away
            if (!here || i == null || loaded.value < 1f) drawRect(EMPTY)
            if (here && i != null) drawCropped(i, SmartCrop.crop(i.width.toFloat() / i.height, 1f, focus ?: CENTRE), NRect.Full, 0f, null, loaded.value)
            if (dim.value > 0f) drawRect(desk.film, alpha = 0.58f * dim.value.coerceAtMost(1f))
            if (ring.value > 0f) drawPath(pencil.path(size, ring.value), desk.pencil, style = Stroke(3.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (item.isVideo) Text(clock(item.durationMs), Modifier.align(Alignment.BottomEnd).padding(4.dp).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 4.dp),
            Color.White, style = MaterialTheme.typography.labelSmall)
        val why = when (skip) {
            Skip.DUPLICATE -> Res.string.skip_duplicate; Skip.BLURRY -> Res.string.skip_blurry; Skip.OFF_TOPIC -> Res.string.skip_off_topic
            Skip.BY_USER -> Res.string.skip_user; Skip.WEAKER, null -> null
        }
        // The reason slides out from behind the upper edge, and back when it no longer holds.
        val told = remember { arrayOf(why) }
        if (why != null) told[0] = why
        told[0]?.let { reason ->
            Text(stringResource(reason), Modifier.align(Alignment.TopStart).graphicsLayer { translationY = -size.height * (1 - dim.value) }.padding(6.dp), Color.White, style = MaterialTheme.typography.labelSmall)
        }
    }
}

private val EMPTY = Color(0xFF2B3237)
private val CENTRE = NRect(0.4f, 0.4f, 0.6f, 0.6f)

internal fun clock(ms: Long): String { val s = (ms + 500) / 1000; return "${s / 60}:${(s % 60).toString().padStart(2, '0')}" }

/** A slightly wobbly loop that overshoots its start, different for every frame but stable between draws. */
private class PencilRing(seed: Int) {
    private val rnd = Random(seed)
    private val start = -2.2f + rnd.nextFloat() * 0.8f
    private val tilt = (rnd.nextFloat() - 0.5f) * 0.12f
    private val wobble = List(3) { rnd.nextFloat() * 6.28f }
    private var size = Size.Zero
    private val full = Path()
    private val part = Path()
    private val measure = PathMeasure()

    fun path(s: Size, progress: Float): Path {
        if (s != size) {
            size = s; full.reset()
            val steps = 72; val sweep = 2 * PI.toFloat() + 0.5f
            for (k in 0..steps) {
                val t = k.toFloat() / steps
                val a = start + sweep * t
                val r = 0.415f + 0.012f * sin(2 * a + wobble[0]) + 0.008f * sin(3 * a + wobble[1]) - 0.035f * t
                val x = s.width * (0.5f + r * cos(a) * 1.05f + tilt * r * sin(a)); val y = s.height * (0.5f + r * sin(a) * 0.98f)
                if (k == 0) full.moveTo(x, y) else full.lineTo(x, y)
            }
            measure.setPath(full, false)
        }
        if (progress >= 1f) return full
        part.reset()
        measure.getSegment(0f, measure.length * progress, part, true)
        return part
    }
}
