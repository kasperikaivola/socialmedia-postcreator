package app.medley.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import app.medley.engine.Face
import app.medley.engine.Insight
import app.medley.engine.Label
import app.medley.engine.MediaKind
import app.medley.engine.MediaRef
import app.medley.engine.Moment
import app.medley.engine.MomentFinder
import app.medley.engine.PixelAnalysis
import app.medley.engine.PixelStats
import app.medley.platform.MediaLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val TAG = "Medley"

class AndroidMediaLibrary(private val context: Context) : MediaLibrary {
    private val resolver get() = context.contentResolver
    private val vision = MlKitVision(context)

    /**
     * Decoding is limited to a few threads: more would only fight over the CPU with the UI, and
     * video frames go through a hardware decoder that takes one job at a time on many phones.
     */
    private val images = Dispatchers.IO.limitedParallelism(4)
    private val videoFrames = Dispatchers.IO.limitedParallelism(2)

    override suspend fun describe(ids: List<String>): List<MediaRef> = coroutineScope {
        ids.map { async(images) { attempt("read $it") { describe(it) } } }.awaitAll().filterNotNull()
    }

    private fun describe(id: String): MediaRef? {
        val uri = id.toUri()
        val type = resolver.getType(uri).orEmpty()
        return if (type.startsWith("video/")) MediaMetadataRetriever().use { r ->
            r.setDataSource(context, uri)
            fun n(key: Int) = r.extractMetadata(key)?.toLongOrNull()
            val w = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: return null
            val h = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: return null
            val turned = (n(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0L) % 180 != 0L
            val ms = n(MediaMetadataRetriever.METADATA_KEY_DURATION)?.takeIf { it > 200 } ?: return null
            MediaRef(id, MediaKind.VIDEO, if (turned) h else w, if (turned) w else h, ms, videoDate(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)))
        } else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            if (o.outWidth <= 0 || o.outHeight <= 0) return null
            val exif = attempt("exif") { resolver.openInputStream(uri)?.use(::ExifInterface) }
            val turned = exif != null && exif.rotationDegrees % 180 != 0
            MediaRef(id, MediaKind.PHOTO, if (turned) o.outHeight else o.outWidth, if (turned) o.outWidth else o.outHeight,
                takenAtMs = photoDate(exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)))
        }
    }

    override suspend fun frame(item: MediaRef, maxSide: Int, atMs: Long?, forExport: Boolean): ImageBitmap? = bitmap(item, maxSide, atMs, forExport)?.asImageBitmap()

    suspend fun bitmap(item: MediaRef, maxSide: Int, atMs: Long?, forExport: Boolean): Bitmap? = if (item.isVideo) withContext(videoFrames) {
        attempt("video frame") {
            if (!forExport && maxSide <= 320 && atMs == null) attempt("thumbnail") { resolver.loadThumbnail(item.id.toUri(), Size(maxSide, maxSide), null) }?.let { return@attempt it }
            MediaMetadataRetriever().use { it.setDataSource(context, item.id.toUri()); it.frame(item, atMs ?: (item.durationMs / 3), maxSide, exact = forExport) }
        }
    } else withContext(images) {
        attempt("photo") {
            // The system keeps thumbnails ready; that is much faster than decoding a 50 megapixel file.
            if (!forExport && maxSide <= 320) attempt("thumbnail") { resolver.loadThumbnail(item.id.toUri(), Size(maxSide, maxSide), null) }?.let { return@attempt it }
            decode(item.id.toUri(), maxSide, forExport)
        }
    }

    private fun decode(uri: Uri, maxSide: Int, software: Boolean): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { d, info, _ ->
            val scale = min(1f, maxSide.toFloat() / max(info.size.width, info.size.height))
            d.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
            // On screen, hardware bitmaps live in graphics memory and need no upload during a frame.
            d.allocator = if (software) ImageDecoder.ALLOCATOR_SOFTWARE else ImageDecoder.ALLOCATOR_HARDWARE
            d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }

    private fun MediaMetadataRetriever.frame(item: MediaRef, atMs: Long, maxSide: Int, exact: Boolean): Bitmap? {
        val scale = min(1f, maxSide.toFloat() / max(item.width, item.height))
        val w = (item.width * scale).roundToInt().coerceAtLeast(16); val h = (item.height * scale).roundToInt().coerceAtLeast(16)
        // Some decoders cannot deliver an exact frame, or time out trying. The nearest key frame always works.
        return (if (exact) getScaledFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST, w, h) else null)
            ?: getScaledFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
            ?: getFrameAtTime(0)
    }

    // Analysis

    override suspend fun inspect(item: MediaRef): Insight = (if (item.isVideo) inspectVideo(item) else inspectPhoto(item))
        // An item nobody can analyse is still an item the user chose: treat it as average.
        ?: Insight(item, PixelStats(0.5f, 0.6f, 0.4f, item.id.hashCode() * -7046029254386353131L, 0xFF808890.toInt(), CENTRE),
            moments = if (item.isVideo) listOf(Moment(0, item.durationMs, 0.4f)) else emptyList())

    private suspend fun inspectPhoto(item: MediaRef): Insight? {
        val b = bitmap(item, 640, null, forExport = true) ?: return null
        val pixels = withContext(Dispatchers.Default) { stats(b) }
        val (faces, labels) = coroutineScope { val f = async { vision.faces(b) }; val l = async { vision.labels(b) }; f.await() to l.await() }
        return Insight(item, pixels, faces, labels)
    }

    private suspend fun inspectVideo(item: MediaRef): Insight? {
        val count = (item.durationMs / 1500).toInt().coerceIn(3, 12)
        val shots = withContext(videoFrames) {
            attempt("sample video") {
                MediaMetadataRetriever().use { r ->
                    r.setDataSource(context, item.id.toUri())
                    List(count) { i -> val at = item.durationMs * (2 * i + 1) / (2 * count); r.frame(item, at, 480, exact = false)?.let { at to it } }.filterNotNull()
                }
            }
        }
        if (shots.isNullOrEmpty()) return null
        val stats = withContext(Dispatchers.Default) { shots.map { (at, b) -> at to stats(b) } }
        val samples = shots.mapIndexed { i, (at, b) -> MomentFinder.Sample(at, stats[i].second, vision.faces(b).isNotEmpty()) }
        val moments = MomentFinder.find(item.durationMs, samples)
        // The frame from the middle of the best moment speaks for the whole video.
        val middle = moments.firstOrNull()?.middleMs ?: 0
        val best = shots.indices.minBy { kotlin.math.abs(shots[it].first - middle) }
        return Insight(item, stats[best].second, vision.faces(shots[best].second), vision.labels(shots[best].second), moments)
    }

    private fun stats(b: Bitmap): PixelStats {
        val soft = if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false)
        val scale = min(1f, 256f / max(soft.width, soft.height))
        val w = (soft.width * scale).roundToInt().coerceAtLeast(9); val h = (soft.height * scale).roundToInt().coerceAtLeast(9)
        val small = Bitmap.createScaledBitmap(soft, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        return PixelAnalysis.analyze(px, w, h)
    }

    private inline fun <T> attempt(what: String, block: () -> T?): T? = try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) {
        Log.w(TAG, "Could not $what: ${e.message}"); null
    } catch (e: OutOfMemoryError) { Log.w(TAG, "Out of memory: $what"); null }

    private fun photoDate(s: String?): Long? = s?.let { runCatching { SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).parse(it)?.time }.getOrNull() }

    /** Videos store UTC, photos local time. Phones without a set clock write 1904 or 1970; ignore those. */
    private fun videoDate(s: String?): Long? = s?.let {
        runCatching { SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(it.take(15))?.time }.getOrNull()
    }?.takeIf { it > 946_684_800_000L }

    private companion object { val CENTRE = app.medley.engine.NRect(0.3f, 0.3f, 0.7f, 0.7f) }
}
