package app.medley.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.medley.engine.*
import app.medley.resources.*
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** A group of settings that opens and closes. Closed, it says what is set inside. */
@Composable
fun Section(title: String, summary: String, startOpen: Boolean = false, content: @Composable () -> Unit) {
    var open by remember { mutableStateOf(startOpen) }
    val desk = LocalDesk.current
    val feel = LocalFeel.current
    val turn = animateFloatAsState(if (open) 1f else 0f, feel.spring(0.4f, 0.7f))
    Column(Modifier.fillMaxWidth().clip(ButtonShape).background(desk.panel)) {
        Row(Modifier.fillMaxWidth().clickable { open = !open; feel.press() }.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                Appear(!open && summary.isNotEmpty()) { Text(summary, color = desk.quiet, style = MaterialTheme.typography.bodyMedium, maxLines = 2) }
            }
            // The arrow folds over in the middle instead of spinning.
            Canvas(Modifier.size(12.dp)) {
                val lift = size.height * 0.25f * (1 - 2 * turn.value); val m = size.height / 2; val w = 2.dp.toPx()
                val tip = Offset(size.width / 2, m + lift)
                drawLine(desk.quiet, Offset(0f, m - lift), tip, w, StrokeCap.Round); drawLine(desk.quiet, tip, Offset(size.width, m - lift), w, StrokeCap.Round)
            }
        }
        Appear(open) { Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 9.dp)) { content() } }
    }
}

/** Every control brings its own distance, so one that appears later pushes the rest apart without a jump. */
fun Modifier.control() = fillMaxWidth().padding(vertical = 9.dp)

@Composable
private fun Name(text: String, value: String? = null, help: String? = null) {
    val desk = LocalDesk.current
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            if (value != null) Text(value, color = desk.quiet, style = MaterialTheme.typography.bodyLarge)
        }
        if (help != null) Rolling(help) { Text(it, color = desk.quiet, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
fun Toggle(name: String, on: Boolean, help: String? = null, onChange: (Boolean) -> Unit) {
    val feel = LocalFeel.current
    val source = remember { MutableInteractionSource() }
    Row(Modifier.control().toggleable(on, source, null, role = Role.Switch) { feel.flip(it); onChange(it) }.heightIn(min = 48.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Name(name, help = help) }
        Flip(on, source)
    }
}

/** The knob stretches while it is held and slides across on a spring. */
@Composable
private fun Flip(on: Boolean, source: MutableInteractionSource) {
    val desk = LocalDesk.current
    val feel = LocalFeel.current
    val held by source.collectIsPressedAsState()
    val at = animateFloatAsState(if (on) 1f else 0f, feel.spring(0.34f, 0.72f))
    val wide = animateFloatAsState(if (held) 1f else 0f, feel.spring(0.25f, 0.8f))
    Canvas(Modifier.size(50.dp, 30.dp)) {
        val f = at.value.coerceIn(0f, 1f); val r = CornerRadius(size.height / 2)
        drawRoundRect(lerp(desk.line, desk.ink, f), cornerRadius = r)
        val pad = 4.dp.toPx(); val h = size.height - 2 * pad; val w = h + 6.dp.toPx() * wide.value
        drawRoundRect(desk.panel, Offset(pad + (size.width - 2 * pad - w) * at.value, pad), Size(w, h), CornerRadius(h / 2))
    }
}

/** All choices in view, one tap each. The mark slides from the old choice to the new one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Choice(name: String, options: List<Pair<T, String>>, chosen: Set<T>, help: String? = null, many: Boolean = false, onPick: (T) -> Unit) {
    val feel = LocalFeel.current
    Column(Modifier.control(), Arrangement.spacedBy(8.dp)) {
        Name(name, help = help)
        val places = remember(options.size) { mutableStateMapOf<Int, Rect>() }
        val mark = remember(options.size) { Mark() }
        val index = if (many) -1 else options.indexOfFirst { it.first in chosen }
        if (!many) LaunchedEffect(index, places, feel) { snapshotFlow { places[index] }.collectLatest { if (it != null) mark.moveTo(it, feel) } }
        val desk = LocalDesk.current
        FlowRow(
            (if (many) Modifier else Modifier.selectableGroup()).drawBehind {
                if (many) return@drawBehind
                val r = mark.rect ?: places[index] ?: return@drawBehind
                drawRoundRect(desk.ink, r.topLeft, r.size, CornerRadius(ButtonCorner.toPx()))
            }, Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp),
        ) {
            options.forEachIndexed { n, (v, label) ->
                val on = v in chosen
                val source = remember { MutableInteractionSource() }
                val fill = animateFloatAsState(if (many && on) 1f else 0f, feel.spring(0.34f, 0.8f))
                val covered = {
                    val r = places[n]
                    (if (many) fill.value else if (mark.rect == null) (if (n == index) 1f else 0f) else if (r != null) mark.covers(r) else 0f).coerceIn(0f, 1f)
                }
                val touch = if (many) Modifier.toggleable(on, source, ripple(), role = Role.Checkbox) { feel.flip(!on); onPick(v) }
                else Modifier.selectable(on, source, ripple(), role = Role.RadioButton) { if (!on) feel.tick(); onPick(v) }
                Box(
                    Modifier.onPlaced { places[n] = it.boundsInParent() }.squish(source).clip(ButtonShape).drawBehind {
                        val w = 1.dp.toPx()
                        drawRoundRect(desk.line, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(ButtonCorner.toPx()), Stroke(w), alpha = 1 - covered())
                        val f = fill.value
                        if (f > 0f) { val i = Offset(size.width, size.height) * (0.5f * (1 - f)); drawRoundRect(desk.ink, i, Size(size.width * f, size.height * f), CornerRadius(ButtonCorner.toPx())) }
                    }.then(touch).heightIn(min = 44.dp).padding(horizontal = 14.dp),
                    Alignment.Center,
                ) {
                    BasicText(label, style = MaterialTheme.typography.bodyMedium, color = { lerp(desk.ink, desk.panel, covered()) })
                }
            }
        }
    }
}

/** The mark behind the chosen option. Its leading edge runs ahead, so it stretches a little on the way. */
private class Mark {
    private val a = Animatable(Offset.Zero, Offset.VectorConverter)
    private val b = Animatable(Offset.Zero, Offset.VectorConverter)
    private var placed by mutableStateOf(false)
    val rect: Rect? get() = if (placed) Rect(a.value, b.value) else null

    suspend fun moveTo(r: Rect, feel: Feel) = coroutineScope {
        if (!placed) { a.snapTo(r.topLeft); b.snapTo(r.bottomRight); placed = true; return@coroutineScope }
        val forward = r.top > a.targetValue.y + 1f || (r.top > a.targetValue.y - 1f && r.left > a.targetValue.x)
        launch { a.animateTo(r.topLeft, feel.spring(if (forward) 0.42f else 0.3f, 0.86f)) }
        launch { b.animateTo(r.bottomRight, feel.spring(if (forward) 0.3f else 0.42f, 0.86f)) }
    }

    fun covers(r: Rect): Float {
        val m = rect ?: return 0f
        val w = min(m.right, r.right) - max(m.left, r.left); val h = min(m.bottom, r.bottom) - max(m.top, r.top)
        return if (w <= 0f || h <= 0f) 0f else w * h / (r.width * r.height)
    }
}

/** Moves freely under the finger and reports a value when it has actually changed. */
@Composable
fun Amount(name: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, text: @Composable (Float) -> String, help: String? = null, onChange: (Float) -> Unit) {
    val desk = LocalDesk.current
    val feel = LocalFeel.current
    Column(Modifier.control()) {
        Name(name, text(value), help)
        Slider(value.coerceIn(range), { v -> if (v != value) { feel.fineTick(); onChange(v) } }, Modifier.semantics { contentDescription = name }, valueRange = range, steps = steps,
            colors = SliderDefaults.colors(thumbColor = desk.ink, activeTrackColor = desk.ink, inactiveTrackColor = desk.line, activeTickColor = desk.ink, inactiveTickColor = desk.line))
    }
}

@Composable private fun percent(v: Float) = stringResource(Res.string.percent, (v * 100).roundToInt())

/** A slider whose lowest position means "decide for me". */
@Composable
private fun AutoAmount(name: String, value: Int?, range: IntRange, help: String? = null, onChange: (Int?) -> Unit) {
    val auto = stringResource(Res.string.auto)
    Amount(name, (value ?: (range.first - 1)).toFloat(), (range.first - 1).toFloat()..range.last.toFloat(), range.last - range.first,
        { v -> if (v.roundToInt() < range.first) auto else stringResource(Res.string.number, v.roundToInt()) }, help) { v -> onChange(v.roundToInt().takeIf { it >= range.first }) }
}

private val LENGTHS = listOf(null, 7, 10, 15, 20, 30, 45, 60, 90)

@Composable
fun LengthChoice(b: Brief, onChange: (Brief) -> Unit) = Choice(stringResource(Res.string.set_length),
    LENGTHS.map { it to (it?.let { s -> stringResource(Res.string.seconds, s) } ?: stringResource(Res.string.auto)) }, setOf(b.durationSec)) { onChange(b.copy(durationSec = it)) }

@Composable
fun ShapeChoice(b: Brief, onChange: (Brief) -> Unit, help: String?, auto: Boolean) = Choice(stringResource(Res.string.set_shape),
    (if (auto) listOf<Pair<Format?, String>>(null to stringResource(Res.string.auto)) else emptyList()) + Format.entries.map { it to stringResource(it.text) }, setOf(b.format), help) { onChange(b.copy(format = it)) }

@Composable
fun ChoosingControls(b: Brief, onChange: (Brief) -> Unit) {
    Choice(stringResource(Res.string.set_similar), listOf(Similar.SKIP_SIMILAR to stringResource(Res.string.similar_similar), Similar.SKIP_COPIES to stringResource(Res.string.similar_copies),
        Similar.KEEP_ALL to stringResource(Res.string.similar_all)), setOf(b.similar)) { onChange(b.copy(similar = it)) }
    Toggle(stringResource(Res.string.set_blurry), b.skipBlurry) { onChange(b.copy(skipBlurry = it)) }
    Toggle(stringResource(Res.string.set_people), b.peopleFirst) { onChange(b.copy(peopleFirst = it)) }
    OrderChoice(b, onChange)
    AutoAmount(stringResource(Res.string.set_collage_items), b.collageItems, 2..9) { onChange(b.copy(collageItems = it)) }
    AutoAmount(stringResource(Res.string.set_slides), b.slides, 2..20) { onChange(b.copy(slides = it)) }
}

@Composable
fun OrderChoice(b: Brief, onChange: (Brief) -> Unit) = Choice(stringResource(Res.string.set_order), listOf(null to stringResource(Res.string.order_auto), Order.BY_TIME to stringResource(Res.string.order_time),
    Order.BEST_FIRST to stringResource(Res.string.order_best), Order.AS_PICKED to stringResource(Res.string.order_picked)), setOf(b.order)) { onChange(b.copy(order = it)) }

/** [frame] shows the settings for borders and gaps, which full-screen reels do not have. */
@Composable
fun StyleControls(b: Brief, frame: Boolean, onChange: (Brief) -> Unit) {
    Choice(stringResource(Res.string.set_look), lookOptions(), setOf(b.look)) { onChange(b.copy(look = it)) }
    Appear(b.look != Look.NATURAL) { Amount(stringResource(Res.string.set_strength), b.lookStrength, 0f..1f, 19, { percent(it) }) { onChange(b.copy(lookStrength = it)) } }
    if (!frame) return
    Choice(stringResource(Res.string.set_background), listOf(Backdrop.WHITE to stringResource(Res.string.bg_white), Backdrop.BLACK to stringResource(Res.string.bg_black), Backdrop.TINT to stringResource(Res.string.bg_tint),
        Backdrop.BLUR to stringResource(Res.string.bg_blur), Backdrop.NONE to stringResource(Res.string.bg_none)), setOf(b.backdrop)) { onChange(b.copy(backdrop = it)) }
    Appear(b.backdrop != Backdrop.NONE) {
        Amount(stringResource(Res.string.set_border), b.border, 0f..0.1f, 19, { percent(it * 10) }) { onChange(b.copy(border = it)) }
        Amount(stringResource(Res.string.set_gap), b.gap, 0f..0.05f, 19, { percent(it * 20) }) { onChange(b.copy(gap = it)) }
        Amount(stringResource(Res.string.set_corners), b.corners, 0f..0.08f, 19, { percent(it / 0.08f) }) { onChange(b.copy(corners = it)) }
    }
}

@Composable
fun TitleControls(b: Brief, video: Boolean, onChange: (Brief) -> Unit) {
    var text by remember { mutableStateOf(b.title.orEmpty()) }
    OutlinedTextField(text, { text = it.take(60); onChange(b.copy(title = text.trim().ifEmpty { null })) }, Modifier.control(), label = { Text(stringResource(Res.string.set_title)) }, singleLine = true, shape = ButtonShape)
    TitlePlacement(b, video, onChange)
}

@Composable
fun TitlePlacement(b: Brief, video: Boolean, onChange: (Brief) -> Unit) {
    Choice(stringResource(Res.string.set_title_place), listOf(TitlePlace.TOP to stringResource(Res.string.place_top), TitlePlace.MIDDLE to stringResource(Res.string.place_middle),
        TitlePlace.BOTTOM to stringResource(Res.string.place_bottom)), setOf(b.titlePlace)) { onChange(b.copy(titlePlace = it)) }
    if (video) Toggle(stringResource(Res.string.set_title_stays), b.titleStays) { onChange(b.copy(titleStays = it)) }
}

@Composable
fun PaceChoice(b: Brief, onChange: (Brief) -> Unit) = Choice(stringResource(Res.string.set_pace), Pace.entries.map { it to stringResource(it.text) }, setOf(b.pace)) { onChange(b.copy(pace = it)) }

@Composable
fun SoundToggle(b: Brief, onChange: (Brief) -> Unit) = Toggle(stringResource(Res.string.set_sound), b.sound) { onChange(b.copy(sound = it)) }

@Composable
fun ReelControls(b: Brief, onChange: (Brief) -> Unit) {
    Choice(stringResource(Res.string.set_cuts), listOf(Cuts.AUTO to stringResource(Res.string.cuts_auto), Cuts.HARD to stringResource(Res.string.cuts_hard), Cuts.PUNCH to stringResource(Res.string.cuts_punch),
        Cuts.FADE to stringResource(Res.string.cuts_fade)), setOf(b.cuts)) { onChange(b.copy(cuts = it)) }
    Choice(stringResource(Res.string.set_camera), listOf(Camera.STILL to stringResource(Res.string.camera_still), Camera.GENTLE to stringResource(Res.string.camera_gentle),
        Camera.STRONG to stringResource(Res.string.camera_strong)), setOf(b.camera)) { onChange(b.copy(camera = it)) }
    FitChoice(b, onChange)
}

@Composable
fun FitChoice(b: Brief, onChange: (Brief) -> Unit) = Choice(stringResource(Res.string.set_fit), listOf(Fit.AUTO to stringResource(Res.string.fit_auto), Fit.FILL to stringResource(Res.string.fit_fill),
    Fit.WHOLE to stringResource(Res.string.fit_whole)), setOf(b.fit)) { onChange(b.copy(fit = it)) }

@Composable
fun MosaicControls(b: Brief, onChange: (Brief) -> Unit) {
    Choice(stringResource(Res.string.set_movement), listOf(Movement.MIX to stringResource(Res.string.move_mix), Movement.SPOTLIGHT to stringResource(Res.string.move_spotlight),
        Movement.UNFOLD to stringResource(Res.string.move_unfold), Movement.SHUFFLE to stringResource(Res.string.move_shuffle), Movement.STILL to stringResource(Res.string.move_still)), setOf(b.movement),
        stringResource(when (b.movement) {
            Movement.MIX -> Res.string.move_mix_help; Movement.SPOTLIGHT -> Res.string.move_spotlight_help; Movement.UNFOLD -> Res.string.move_unfold_help
            Movement.SHUFFLE -> Res.string.move_shuffle_help; Movement.STILL -> Res.string.move_still_help
        })) { onChange(b.copy(movement = it)) }
    Appear(b.movement != Movement.STILL) { Choice(stringResource(Res.string.set_energy), listOf(Energy.GENTLE to stringResource(Res.string.energy_gentle), Energy.LIVELY to stringResource(Res.string.energy_lively),
        Energy.BOLD to stringResource(Res.string.energy_bold)), setOf(b.energy)) { onChange(b.copy(energy = it)) } }
    AutoAmount(stringResource(Res.string.set_on_screen), b.onScreen, 2..Choreographer.MAX_AT_ONCE, stringResource(Res.string.set_on_screen_help)) { onChange(b.copy(onScreen = it)) }
    Appear(b.sound) { Choice(stringResource(Res.string.set_collage_sound), listOf(CollageSound.STAR to stringResource(Res.string.sound_star), CollageSound.ALL to stringResource(Res.string.sound_all)),
        setOf(b.collageSound)) { onChange(b.copy(collageSound = it)) } }
}

@Composable
fun ExportControls(e: ExportPrefs, onChange: (ExportPrefs) -> Unit) {
    val video = listOf(720, 1080, 1440); val photo = listOf(1080, 1440, 2160)
    Choice(stringResource(Res.string.set_video_size), video.map { it to stringResource(Res.string.size_value, it) }, setOf(e.videoWidth), stringResource(Res.string.set_size_help)) { onChange(e.copy(videoWidth = it)) }
    Choice(stringResource(Res.string.set_quality), listOf(VideoQuality.SMALL to stringResource(Res.string.quality_small), VideoQuality.STANDARD to stringResource(Res.string.quality_standard),
        VideoQuality.HIGH to stringResource(Res.string.quality_high)), setOf(e.quality)) { onChange(e.copy(quality = it)) }
    Choice(stringResource(Res.string.set_fps), listOf(30, 60).map { it to stringResource(Res.string.number, it) }, setOf(e.fps), stringResource(Res.string.set_fps_help)) { onChange(e.copy(fps = it)) }
    Toggle(stringResource(Res.string.set_hevc), e.hevc, stringResource(Res.string.set_hevc_help)) { onChange(e.copy(hevc = it)) }
    Choice(stringResource(Res.string.set_photo_size), photo.map { it to stringResource(Res.string.size_value, it) }, setOf(e.photoWidth)) { onChange(e.copy(photoWidth = it)) }
    Amount(stringResource(Res.string.set_jpeg), e.jpegQuality.toFloat(), 70f..100f, 5, { stringResource(Res.string.percent, it.roundToInt()) }) { onChange(e.copy(jpegQuality = it.roundToInt())) }
}
