package app.medley.ui

import app.medley.render.drawTitle
import app.medley.render.StillRenderer
import app.medley.engine.Grade
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.runtime.State
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LongState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.LayoutCoordinates
import app.medley.engine.Landing
import app.medley.engine.Landings
import app.medley.engine.MediaRef
import app.medley.engine.NRect
import app.medley.engine.Post
import app.medley.engine.SmartCrop
import app.medley.render.FrameStore
import app.medley.render.SOFT_PX
import app.medley.render.colorFilter
import app.medley.render.drawCropped
import app.medley.render.drawSoft
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * The way between the contact sheet and the posts. The chosen pictures leave their places on the film and land
 * in the post; going back they return. One number, [t], drives everything on both screens, so the movement can
 * be caught, turned around, or led by the back gesture at any point.
 */
@Stable
class Flight(startThere: Boolean) {
    /** 0: all pictures lie on the film. 1: the post is complete. */
    val t = Animatable(if (startThere) 1f else 0f)

    /** The post on screen, where it is, and which moment of it shows. Set by the results screen. */
    var post by mutableStateOf<Post?>(null)
    var card by mutableStateOf<Rect?>(null)
    var time: LongState = mutableLongStateOf(0)
    var slide = 0

    var root: LayoutCoordinates? = null
    var sheet: LayoutCoordinates? = null
    private val frames = HashMap<String, LayoutCoordinates>()
    val grid = LazyGridState()

    val landed by derivedStateOf { t.value == 1f && !t.isRunning }
    val onFilm by derivedStateOf { t.value == 0f && !t.isRunning }

    /** Pictures that are not on the film right now. */
    val away: Set<String> by derivedStateOf { if (onFilm) emptySet() else post?.items?.toSet().orEmpty() }

    fun laid(id: String, at: LayoutCoordinates) { frames[id] = at }
    fun lifted(id: String) { frames -= id }

    /** The film before it slid away. */
    var film: Rect? = null
        private set

    suspend fun go(feel: Feel) {
        if (onFilm) film = root?.let { r -> sheet?.takeIf { it.isAttached }?.let { r.localBoundingBoxOf(it, false) } }
        // The new screen is composed and measured before anything moves, so its first frame costs no motion.
        snapshotFlow { card }.filterNotNull().first()
        withFrameNanos { }
        t.animateTo(1f, feel.spring(0.6f, 0.82f, 0.001f))
    }

    suspend fun back(feel: Feel) { t.animateTo(0f, feel.spring(0.5f, 0.9f, 0.001f)); post = null; card = null }

    /**
     * Where a picture lies on the film, on screen, with the film in its place. Frames that are scrolled away
     * come from beyond the nearest edge.
     */
    fun place(id: String, order: List<String>): Rect? {
        val root = root ?: return null
        val sheet = sheet?.takeIf { it.isAttached } ?: return null
        val film = film ?: root.localBoundingBoxOf(sheet, false).translate(0f, -root.size.height * leaving(t.value))
        frames[id]?.takeIf { it.isAttached }?.let { return sheet.localBoundingBoxOf(it, false).translate(film.topLeft) }
        val seen = grid.layoutInfo.visibleItemsInfo
        val side = seen.firstOrNull()?.size?.width?.toFloat() ?: (film.width / 4)
        val n = order.indexOf(id); val columns = max(1, (film.width / side).toInt())
        val y = if (n < (seen.firstOrNull()?.index ?: 0)) -side * 1.2f else root.size.height.toFloat()
        return Rect(Offset(film.left + n.mod(columns) * film.width / columns, y), Size(side, side))
    }

    companion object {
        /** How far the film and the request have slid away, and how far the results' controls have come in. */
        fun leaving(t: Float) = phase(t, 0f, 0.72f).let { it * it * (3 - 2 * it) }
        fun arriving(t: Float) = phase(t, 0.35f, 0.98f).let { 1 - (1 - it) * (1 - it) }
    }
}

/** Draws the pictures while they are on their way. Everything here is read while drawing; nothing recomposes. */
@Composable
fun FlightLayer(f: Flight, items: List<MediaRef>, focus: (String) -> NRect?, store: FrameStore, renderer: StillRenderer) {
    val post = f.post
    if (post == null || f.landed || f.onFilm) return
    val refs = remember(items) { items.associateBy { it.id } }
    val order = remember(items) { items.map { it.id } }
    // The moment is held still while the pictures fly.
    val scene = remember(post) {
        val time = f.time.longValue
        val landings = Landings.of(post, time, f.slide)
        val shown = landings.mapTo(HashSet()) { it.item }
        // What the post shows later gathers underneath, like a pile being squared up.
        val pile = post.items.filter { it !in shown }.take(14).map { Landing(it, null, NRect.Full, NRect.Full, 0f) }
        (pile + landings).mapNotNull { l ->
            val ref = refs[l.item] ?: return@mapNotNull null
            Flying(l, l.item in shown, f.place(l.item, order), store.frame(ref, if (l.item !in shown) 320 else if (landings.size <= 2) 1080 else 640, l.atMs))
        }
    }
    val (colour, blurred) = remember(post) { Landings.backing(post, f.time.longValue, f.slide) }
    val soft = remember(post) { blurred?.let { s -> refs[s.item]?.let { store.frame(it, SOFT_PX, s.atMs) } } }
    val title = remember(post) { Landings.title(post, f.time.longValue, f.slide) }
    val words = rememberTitle(renderer, title, post.format)
    val filled = scene.any { it.top && it.at.rect.let { r -> r.left <= 0f && r.top <= 0f && r.right >= 1f && r.bottom >= 1f } }
    Canvas(Modifier.fillMaxSize()) {
        val card = f.card ?: return@Canvas
        val t = f.t.value
        val centre = scene.mapNotNull { it.from }.ifEmpty { listOf(card) }.let { all -> Offset(all.map { it.center.x }.average().toFloat(), all.map { it.center.y }.average().toFloat().coerceIn(0f, size.height)) }
        // Close to the film, pictures at its edge are cut off by it, just as they lie there.
        val open = phase(t, 0f, 0.16f) * size.height
        val film = f.film ?: Rect(0f, 0f, size.width, size.height)
        clipRect(0f, film.top - open, size.width, film.bottom + open) {
            for (k in scene.indices) if (!scene[k].top) fly(scene[k], k, scene.size, t, card, post.grade, focus)
            // The paper unrolls from the middle of where the pictures lay.
            val paper = lerp(Rect(centre, 0f), card, phase(t, 0f, 0.9f).let { 1 - (1 - it) * (1 - it) })
            if (!filled && paper.width > 1f && paper.height > 1f) inside(paper) {
                drawRect(Color(colour))
                soft?.value?.let { drawSoft(it, blurred!!.crop, post.grade) }
            }
            for (k in scene.indices) if (scene[k].top) fly(scene[k], k, scene.size, t, card, post.grade, focus)
        }
        // The words come last, once the pictures are nearly in place.
        if (title != null && words != null) inside(card) { drawTitle(title, words, 1f, phase(t, 0.8f, 1f)) }
    }
}

/** One picture on its way. [top] ones are part of what shows; the others gather underneath. */
private class Flying(val at: Landing, val top: Boolean, val from: Rect?, val image: State<ImageBitmap?>)

private inline fun DrawScope.inside(r: Rect, crossinline block: DrawScope.() -> Unit) = inset(r.left, r.top, size.width - r.right, size.height - r.bottom) { block() }

private fun DrawScope.fly(x: Flying, k: Int, count: Int, t: Float, card: Rect, grade: Grade, focus: (String) -> NRect?) {
    val image = x.image.value ?: return
    val l = x.at.rect
    val p = Landings.turn(t, k, count); val q = p.coerceIn(0f, 1f)
    val end = Rect(card.left + l.left * card.width, card.top + l.top * card.height, card.left + l.right * card.width, card.top + l.bottom * card.height)
    val start = x.from ?: end
    // The pile stays a little smaller, so nothing of it peeks out from under the picture on top.
    val goal = if (x.top) end else end.deflate(end.width * 0.03f)
    val r = lerp(start, goal, p)
    if (r.width < 1f || r.height < 1f) return
    val aspect = image.width.toFloat() / image.height
    val subject = focus(x.at.item) ?: NRect(0.4f, 0.4f, 0.6f, 0.6f)
    val landed = if (x.top) x.at.crop else SmartCrop.crop(aspect, end.width / end.height, subject)
    val crop = SmartCrop.blend(SmartCrop.crop(aspect, start.width / start.height, subject), landed, q, aspect, r.width / r.height)
    // In the air a picture is a little nearer and a little askew.
    val air = sin(PI.toFloat() * q)
    withTransform({ rotate((if (k % 2 == 0) 3.5f else -3.5f) * air, r.center); scale(1 + 0.05f * air, 1 + 0.05f * air, r.center) }) {
        drawCropped(image, crop, NRect(r.left / size.width, r.top / size.height, r.right / size.width, r.bottom / size.height),
            x.at.radius * card.width * q, grade.copy(strength = grade.strength * (q * 12).toInt() / 12f).colorFilter)
    }
}
