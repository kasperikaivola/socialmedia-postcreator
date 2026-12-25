package app.medley.render

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import app.medley.engine.Grade
import app.medley.engine.MediaRef
import app.medley.engine.NRect
import app.medley.engine.Page
import app.medley.engine.PageCell
import app.medley.engine.Scene
import app.medley.engine.TitleSpec
import app.medley.platform.MediaLibrary
import app.medley.platform.PageSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.max

/**
 * Turns a tiny frame into a smooth out-of-focus one, four times its size. Stretching 40 pixels across a
 * screen shows a grid; averaging 25 slightly shifted copies first hides it. Done once per picture.
 */
fun soften(image: ImageBitmap): ImageBitmap {
    val out = ImageBitmap(image.width * 4, image.height * 4)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(out), Size(out.width.toFloat(), out.height.toFloat())) {
        var n = 1
        for (y in -2..2) for (x in -2..2) {
            val dx = x * 0.8f / image.width; val dy = y * 0.8f / image.height
            drawCropped(image, NRect(dx, dy, 1f + dx, 1f + dy), NRect.Full, 0f, null, alpha = 1f / n++)
        }
    }
    return out
}

/** Renders pages at full output size, off the main thread. */
class StillRenderer(private val resolver: FontFamily.Resolver, private val family: FontFamily) {
    // Sizes are in output pixels, so density is fixed: a post looks the same from every phone.
    private val density = Density(1f)

    /** A measurer per call: they cache internally and are not safe to share between export and UI threads. */
    fun title(spec: TitleSpec, width: Float, height: Float) =
        FittedTitle(fitTitle(TextMeasurer(resolver, LocaleList.current, density, LayoutDirection.Ltr, cacheSize = 0), family, spec, width, height), width)

    fun source(library: MediaLibrary, items: Map<String, MediaRef>): PageSource = object : PageSource {
        override suspend fun page(page: Page, grade: Grade, width: Int, height: Int) = render(page, grade, library, items, width, height)
        override suspend fun surround(clip: Scene.Clip, grade: Grade, width: Int, height: Int): ImageBitmap? {
            val s = clip.soft ?: return null
            val image = library.frame(items.getValue(s.item), SOFT_PX, s.atMs, forExport = true) ?: return null
            val soft = soften(image)
            return canvas(width, height) {
                drawSoft(soft, s.crop, grade)
                val w = clip.window
                drawRect(Color.Black, Offset(w.left * size.width, w.top * size.height), Size(w.width * size.width, w.height * size.height), blendMode = BlendMode.Clear)
            }
        }
        override fun titleLayer(title: TitleSpec, width: Int, height: Int) = canvas(width, height) {
            drawTitle(title, title(title, size.width, size.height))
        }
    }

    suspend fun render(page: Page, grade: Grade, library: MediaLibrary, items: Map<String, MediaRef>, w: Int = page.format.width, h: Int = page.format.height): ImageBitmap = withContext(Dispatchers.Default) {
        // One picture in memory at a time: nine full-size photos at once would be hundreds of megabytes.
        val soft = page.soft?.let { s -> items[s.item]?.let { library.frame(it, SOFT_PX, s.atMs, forExport = true)?.let(::soften) } }
        val out = canvas(w, h) { drawPage(page, grade, { _, _, _ -> soft }, cells = emptyList()) }
        val canvas = Canvas(out); val size = Size(w.toFloat(), h.toFloat())
        for (c in page.cells) {
            val ref = items[c.item] ?: continue
            val image = library.frame(ref, sourceSize(c, ref, w, h), c.atMs, forExport = true) ?: error("Could not open one of the pictures")
            CanvasDrawScope().draw(density, LayoutDirection.Ltr, canvas, size) { drawCropped(image, c.crop, c.rect, page.radius * w, grade.colorFilter) }
        }
        page.title?.let { t -> CanvasDrawScope().draw(density, LayoutDirection.Ltr, canvas, size) { drawTitle(t, title(t, size.width, size.height)) } }
        out
    }

    private inline fun canvas(w: Int, h: Int, crossinline block: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit): ImageBitmap {
        val image = ImageBitmap(w, h)
        CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(image), Size(w.toFloat(), h.toFloat())) { block() }
        return image
    }

    companion object {
        /** Long side to decode so the cropped part still has one source pixel per output pixel. */
        fun sourceSize(c: PageCell, ref: MediaRef, w: Int, h: Int): Int {
            val needW = c.rect.width * w / c.crop.width; val needH = c.rect.height * h / c.crop.height
            return ceil(max(needW, needH)).toInt().coerceIn(64, max(ref.width, ref.height).coerceAtLeast(64)).coerceAtMost(4096)
        }
    }
}
