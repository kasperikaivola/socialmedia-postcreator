package app.medley.render

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import app.medley.engine.Grade
import app.medley.engine.Motion
import app.medley.engine.NRect
import app.medley.engine.Page
import app.medley.engine.PageCell
import app.medley.engine.Post
import app.medley.engine.Scene
import app.medley.engine.TitleSpec
import kotlin.concurrent.Volatile
import kotlin.math.min

/*
 * The one place that turns posts into pixels. The preview on screen and the exported file both come
 * through here, at different sizes, on Android and later on iOS. What you see is what gets posted.
 */

/** Filters are built once per grade, not once per tile and frame. Replaced as a whole, so any thread may read. */
@Volatile private var filters: Map<Grade, ColorFilter?> = emptyMap()
val Grade.colorFilter: ColorFilter? get() {
    val known = filters
    if (this in known) return known[this]
    val made = matrix?.let { ColorFilter.colorMatrix(ColorMatrix(it)) }
    filters = (if (known.size > 40) emptyMap() else known) + (this to made)
    return made
}

/** Looks up the bitmap for an item at a moment (null for photos). Soft frames are a few dozen pixels wide. */
typealias FrameLookup = (item: String, atMs: Long?, soft: Boolean) -> ImageBitmap?

/** Long side of the tiny copy that becomes an out-of-focus background when stretched. */
const val SOFT_PX = 40

fun DrawScope.drawPage(page: Page, grade: Grade, frames: FrameLookup, cells: List<PageCell> = page.cells, title: FittedTitle? = null) {
    drawRect(Color(page.backgroundArgb))
    page.soft?.let { s -> frames(s.item, s.atMs, true)?.let { drawSoft(it, s.crop, grade) } }
    val radius = page.radius * size.width
    for (c in cells) {
        val image = frames(c.item, c.atMs, false)
        if (image == null) drawRoundRect(PLACEHOLDER, Offset(c.rect.left * size.width, c.rect.top * size.height),
            Size(c.rect.width * size.width, c.rect.height * size.height), CornerRadius(radius))
        else drawCropped(image, c.crop, c.rect, radius, grade.colorFilter)
    }
    if (title != null && page.title != null) drawTitle(page.title!!, title)
}

private val PLACEHOLDER = Color(0xFF9AA3AA)

/**
 * Draws part of an image into part of the canvas. The rounded shape is filled with the image as a
 * shader: corners are antialiased, positions are sub-pixel (integer rects make slow zooms jitter),
 * and there is no clip layer, so it stays cheap in an animation.
 */
fun DrawScope.drawCropped(image: ImageBitmap, crop: NRect, dst: NRect, radiusPx: Float, filter: ColorFilter?, alpha: Float = 1f) {
    val cw = crop.width * image.width; val ch = crop.height * image.height
    if (cw <= 0f || ch <= 0f) return
    val sx = dst.width * size.width / cw; val sy = dst.height * size.height / ch
    withTransform({
        translate(dst.left * size.width, dst.top * size.height)
        scale(sx, sy, Offset.Zero)
        translate(-crop.left * image.width, -crop.top * image.height)
    }) {
        val at = Offset(crop.left * image.width, crop.top * image.height)
        if (radiusPx > 0f) drawRoundRect(ShaderBrush(ImageShader(image)), at, Size(cw, ch), CornerRadius(radiusPx / sx, radiusPx / sy), alpha = alpha, colorFilter = filter)
        else drawRect(ShaderBrush(ImageShader(image)), at, Size(cw, ch), alpha = alpha, colorFilter = filter)
    }
}

/** Stretched and dimmed, so it reads as surroundings and not as a second picture. */
fun DrawScope.drawSoft(image: ImageBitmap, crop: NRect, grade: Grade) {
    drawCropped(image, crop, NRect.Full, 0f, grade.colorFilter)
    drawRect(Color.Black, alpha = 0.42f)
}

/** One moment of a reel. Video clips show their representative frame until the real video is ready. */
fun DrawScope.drawReel(post: Post.Reel, timeMs: Long, frames: FrameLookup, title: FittedTitle?) {
    val (index, t) = post.at(timeMs)
    val scene = post.scenes[index]
    drawRect(Color.Black)
    scale(Motion.scale(scene, t)) {
        when (scene) {
            is Scene.Photo -> frames(scene.item, null, false)?.let { drawCropped(it, Motion.photoCrop(scene, t), NRect.Full, 0f, post.grade.colorFilter) }
            is Scene.Clip -> {
                scene.soft?.let { s -> frames(s.item, s.atMs, true)?.let { drawSoft(it, s.crop, post.grade) } }
                frames(scene.item, scene.startMs + scene.holdMs / 2, false)?.let { drawCropped(it, scene.crop, scene.window, 0f, post.grade.colorFilter) }
            }
            is Scene.Spread -> drawPage(scene.page, post.grade, frames)
        }
    }
    val light = Motion.brightness(scene, t)
    if (light < 1f) drawRect(Color.Black, alpha = 1f - light)
    if ((index == 0 || post.titleStays) && title != null && post.title != null) drawTitle(post.title!!, title)
}

/** One moment of a video collage. Videos show a still from their turn until the real file is ready. */
fun DrawScope.drawMosaic(post: Post.Mosaic, timeMs: Long, frames: FrameLookup, title: FittedTitle?) {
    drawRect(Color(post.backgroundArgb))
    post.soft?.let { s -> frames(s.item, s.atMs, true)?.let { drawSoft(it, s.crop, post.grade) } }
    val tiles = post.show.frame(timeMs)
    val radius = post.show.corners(timeMs) * size.width
    for (k in tiles.indices.reversed()) {
        val t = tiles[k] ?: continue
        val image = frames(t.turn.item, t.turn.posterMs, false)
        if (image != null) drawCropped(image, t.crop, t.rect, min(radius, min(t.rect.width * size.width, t.rect.height * size.height) / 2), post.grade.colorFilter)
        else drawRect(PLACEHOLDER, Offset(t.rect.left * size.width, t.rect.top * size.height), Size(t.rect.width * size.width, t.rect.height * size.height))
    }
    val shown = titleAlpha(post, timeMs)
    if (shown > 0f && title != null && post.title != null) drawTitle(post.title!!, title, shown)
}

fun titleAlpha(post: Post.Mosaic, timeMs: Long): Float = if (post.titleMs >= post.durationMs) 1f else ((post.titleMs - timeMs) / 350f).coerceIn(0f, 1f)

/** A title laid out for a canvas [width] pixels wide. It can be drawn at any other size without being laid out again. */
class FittedTitle(val layout: TextLayoutResult, val width: Float)

/** [entry] below 1 is a title still on its way in, which happens on screen only, never in a file. */
fun DrawScope.drawTitle(spec: TitleSpec, title: FittedTitle, alpha: Float = 1f, entry: Float = 1f) {
    if (entry < 1f) { if (entry > 0f) translate(top = (1 - entry) * size.height * 0.035f) { drawTitle(spec, title, alpha * entry) }; return }
    if (spec.overlay && spec.band) {
        // Just enough shade behind the words to read them on a bright sky.
        val top = (spec.rect.top - 0.16f) * size.height
        drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.45f to Color.Black.copy(alpha = 0.38f), 0.75f to Color.Black.copy(alpha = 0.38f), 1f to Color.Transparent,
            startY = top, endY = (spec.rect.bottom + 0.14f).coerceAtMost(1f) * size.height),
            Offset(0f, top), Size(size.width, (spec.rect.bottom + 0.14f).coerceAtMost(1f) * size.height - top), alpha = alpha)
    }
    val k = size.width / title.width
    val y = spec.rect.top * size.height + (spec.rect.height * size.height - title.layout.size.height * k) / 2
    withTransform({ translate(spec.rect.left * size.width, y); scale(k, k, Offset.Zero) }) {
        drawText(title.layout, Color(spec.argb), Offset.Zero, alpha = alpha,
            shadow = if (spec.overlay && !spec.band) Shadow(Color.Black.copy(alpha = 0.75f * alpha), Offset(0f, title.width * 0.003f), title.width * 0.028f) else null)
    }
}

/** Largest size at which the title fits its box on at most two lines. */
fun fitTitle(measurer: TextMeasurer, family: FontFamily, spec: TitleSpec, width: Float, height: Float): TextLayoutResult {
    val boxW = (spec.rect.width * width).toInt().coerceAtLeast(1); val boxH = spec.rect.height * height
    fun measure(px: Float) = measurer.measure(
        spec.text,
        TextStyle(fontFamily = family, fontWeight = FontWeight.ExtraBold, fontSize = px.sp, lineHeight = (px * 1.02f).sp, letterSpacing = (-0.02f * px).sp,
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)),
        overflow = TextOverflow.Ellipsis, maxLines = 2, constraints = Constraints(maxWidth = boxW),
    )
    var lo = width * 0.03f; var hi = width * 0.105f
    var best = measure(lo)
    repeat(7) {
        val mid = (lo + hi) / 2
        val r = measure(mid)
        // A word split across lines counts as not fitting.
        val splitsWord = r.lineCount == 2 && r.getLineEnd(0) < spec.text.length && spec.text[r.getLineEnd(0) - 1] != ' '
        if (!r.hasVisualOverflow && r.size.height <= boxH && !splitsWord) { best = r; lo = mid } else hi = mid
    }
    return best
}
