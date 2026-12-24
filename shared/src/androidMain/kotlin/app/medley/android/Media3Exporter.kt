@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.medley.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaCodecList
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.net.toUri
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.Size
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import app.medley.engine.Format
import app.medley.engine.Look
import app.medley.engine.MediaRef
import app.medley.engine.Motion
import app.medley.engine.NRect
import app.medley.engine.PageCell
import app.medley.engine.Post
import app.medley.engine.Scene
import app.medley.platform.OutputFile
import app.medley.platform.PageSource
import app.medley.platform.RenderState
import app.medley.platform.VideoExporter
import app.medley.render.StillRenderer
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

private const val FPS = 30

/**
 * Turns a planned post into an MP4 with Media3 Transformer. Decoding, effects and encoding all run on
 * the phone's video hardware and GPU; frames never pass through the CPU. The output is what Instagram
 * asks for: H.264 with AAC, 30 fps, 1080 px wide.
 */
class Media3Exporter(
    private val context: Context,
    private val library: AndroidMediaLibrary,
    /** Give up when nothing has been written for this long. */
    private val stallMs: Long = 60_000,
) : VideoExporter {

    override fun render(post: Post, items: Map<String, MediaRef>, pages: PageSource): Flow<RenderState> = callbackFlow {
        trySend(RenderState.Working(0f))
        val out = File(Outputs.dir(context), "${post.id}-${System.nanoTime()}.mp4")
        // Transformer wants one thread with a looper. Its own thread keeps the UI thread free.
        val thread = HandlerThread("export").apply { start() }
        val exportThread = Handler(thread.looper).asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val stills = StillLoader(scope)
        var transformer: Transformer? = null
        var finished = false

        launch(exportThread) {
            try {
                val composition = when (post) {
                    is Post.Reel -> reel(post, items, pages, stills)
                    is Post.VideoGrid -> grid(post, items, pages, stills)
                    is Post.Stills -> error("Stills are not videos")
                }
                val t = Transformer.Builder(context)
                    .setLooper(thread.looper)
                    .setMaxDelayBetweenMuxerSamplesMs(stallMs)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setPortraitEncodingEnabled(encodesUpright(post.format))
                    .setAssetLoaderFactory(DefaultAssetLoaderFactory(context, stills))
                    .setEncoderFactory(DefaultEncoderFactory.Builder(context).setEnableFallback(true)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate(post.format)).build()).build())
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(c: Composition, r: ExportResult) { finished = true; trySend(RenderState.Done(OutputFile(out.path, true))); close() }
                        override fun onError(c: Composition, r: ExportResult, e: ExportException) {
                            Log.e("Medley", "Export failed: ${e.errorCodeName}", e)
                            trySend(RenderState.Failed(e.errorCodeName, tooSlow = e.errorCode == ExportException.ERROR_CODE_MUXING_TIMEOUT)); close()
                        }
                    }).build()
                transformer = t
                t.start(composition, out.path)
                val holder = ProgressHolder()
                while (isActive) {
                    delay(120)
                    if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) trySend(RenderState.Working(holder.progress / 100f))
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                Log.e("Medley", "Export failed", e)
                trySend(RenderState.Failed(e.message ?: e.javaClass.simpleName)); close()
            }
        }
        awaitClose {
            Handler(thread.looper).post {
                if (!finished) { transformer?.cancel(); out.delete() }
                scope.cancel()
                thread.quitSafely()
            }
        }
    }.conflate().flowOn(Dispatchers.Default)

    /**
     * Some encoders only take 1920x1080 lying down. Asked for an upright frame they would fall back to a
     * much smaller one, so for those the video is encoded sideways and marked as rotated instead.
     */
    private fun encodesUpright(f: Format): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { c ->
        c.isEncoder && MimeTypes.VIDEO_H264 in c.supportedTypes &&
            c.getCapabilitiesForType(MimeTypes.VIDEO_H264).videoCapabilities?.areSizeAndRateSupported(f.width, f.height, FPS.toDouble()) == true
    }

    /** Generous for the size: Instagram compresses again, so the upload should have detail to spare. */
    private fun bitrate(f: Format) = (f.width * f.height * 5.5f).roundToInt()

    private fun cover(b: Bitmap): Effect = OverlayEffect(listOf(BitmapOverlay.createStaticBitmapOverlay(b)))

    private suspend fun reel(post: Post.Reel, items: Map<String, MediaRef>, pages: PageSource, stills: StillLoader): Composition {
        val f = post.format
        val withSound = post.sound && post.scenes.any { it is Scene.Clip }
        val edited = post.scenes.mapIndexed { i, scene ->
            val clock = SceneClock()
            val effects = buildList<Effect> {
                add(CropTo(f.width, f.height) { val t = clock.ms(it); View(cropOf(scene, t), Motion.scale(scene, t), (scene as? Scene.Clip)?.window ?: NRect.Full) })
                // Spreads arrive with their look already painted by the still renderer.
                val look = if (scene is Scene.Spread) Look.NATURAL else post.look
                val fade = scene.entrance.fades
                if (look.matrix != null || (fade && (scene as? Scene.Clip)?.soft == null)) add(Tone(look) { if ((scene as? Scene.Clip)?.soft == null) Motion.brightness(scene, clock.ms(it)) else 1f })
                if (scene is Scene.Clip) pages.surround(scene, post.look, f.width, f.height)?.let { add(cover(it.asAndroidBitmap())); if (fade) add(Tone(Look.NATURAL) { t -> Motion.brightness(scene, clock.ms(t)) }) }
                if (i == 0) post.title?.let { t -> add(cover(pages.titleLayer(t, f.width, f.height).asAndroidBitmap())) }
            }
            when (scene) {
                is Scene.Clip -> clip(items.getValue(scene.item), scene.startMs, scene.holdMs, mute = !withSound, effects)
                is Scene.Photo -> {
                    val ref = items.getValue(scene.item)
                    // Sharp enough for the closest point of the zoom.
                    val tight = if (scene.from.width < scene.to.width) scene.from else scene.to
                    val side = StillRenderer.sourceSize(PageCell(scene.item, NRect.Full, tight), ref, f.width, f.height)
                    still(stills.register { checkNotNull(library.bitmap(ref, side.coerceAtMost(3200), null, forExport = true)) { "Could not open a photo" } }, scene.holdMs, effects)
                }
                is Scene.Spread -> still(stills.register { pages.page(scene.page, post.look).asAndroidBitmap() }, scene.holdMs, effects)
            }
        }
        val sequence = if (withSound) EditedMediaItemSequence.withAudioAndVideoFrom(edited) else EditedMediaItemSequence.withVideoFrom(edited)
        return Composition.Builder(sequence).setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL).build()
    }

    private fun cropOf(s: Scene, t: Long): NRect = when (s) {
        is Scene.Photo -> Motion.photoCrop(s, t)
        is Scene.Clip -> s.crop
        is Scene.Spread -> NRect.Full
    }

    /**
     * Each video is its own sequence, scaled to its cell. Everything that stands still (background,
     * photos, title) is one image underneath, so a phone only decodes as many videos as really move.
     */
    private fun grid(post: Post.VideoGrid, items: Map<String, MediaRef>, pages: PageSource, stills: StillLoader): Composition {
        val f = post.format
        // Sound from several clips at once is noise; keep the one with the largest cell.
        val loudest = post.clips.maxBy { it.rect.area }
        fun even(v: Float) = max(2, (v / 2).roundToInt() * 2)
        val sequences = post.clips.map { c ->
            val effects = buildList<Effect> {
                add(CropTo(even(c.rect.width * f.width), even(c.rect.height * f.height)) { View(c.crop) })
                if (post.look.matrix != null) add(Tone(post.look) { 1f })
            }
            val sound = post.sound && c === loudest
            val item = clip(items.getValue(c.item), c.atMs ?: 0, post.durationMs, mute = !sound, effects)
            if (sound) EditedMediaItemSequence.withAudioAndVideoFrom(listOf(item)) else EditedMediaItemSequence.withVideoFrom(listOf(item))
        }
        val moving = post.clips.mapTo(HashSet()) { it.item }
        val base = post.backdrop.copy(cells = post.backdrop.cells.filter { it.item !in moving })
        val backdrop = EditedMediaItemSequence.withVideoFrom(listOf(
            still(stills.register { pages.page(base, post.look).asAndroidBitmap() }, post.durationMs, listOf(CropTo(f.width, f.height) { View(NRect.Full) }))))
        val places = post.clips.map { c -> StaticOverlaySettings.Builder().setBackgroundFrameAnchor(2 * c.rect.centerX - 1, 1 - 2 * c.rect.centerY).build() } +
            StaticOverlaySettings.Builder().build()
        return Composition.Builder(sequences + backdrop)
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .setVideoCompositorSettings(object : VideoCompositorSettings {
                override fun getOutputSize(inputSizes: List<Size>) = Size(f.width, f.height)
                override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings = places[inputId]
            }).build()
    }

    private fun clip(ref: MediaRef, startMs: Long, holdMs: Long, mute: Boolean, effects: List<Effect>): EditedMediaItem {
        val item = MediaItem.Builder().setUri(ref.id.toUri()).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs((startMs + holdMs).coerceAtMost(ref.durationMs)).build()).build()
        // 60 fps sources are thinned before the effects run, which halves the GPU work.
        val video = listOf<Effect>(FrameDropEffect.createDefaultFrameDropEffect(FPS.toFloat())) + effects
        return EditedMediaItem.Builder(item).setRemoveAudio(mute).setEffects(Effects(emptyList(), video)).build()
    }

    private fun still(uri: Uri, holdMs: Long, effects: List<Effect>): EditedMediaItem {
        val item = MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.IMAGE_JPEG).setImageDurationMs(holdMs).build()
        return EditedMediaItem.Builder(item).setDurationUs(holdMs * 1000).setFrameRate(FPS).setEffects(Effects(emptyList(), effects)).build()
    }
}

/** Time since the scene's first frame. Media3 passes positions on its own timeline, so the first one seen is zero. */
private class SceneClock {
    private var startUs = Long.MIN_VALUE
    fun ms(us: Long): Long { if (startUs == Long.MIN_VALUE || us < startUs) startUs = us; return (us - startUs) / 1000 }
}

/** Shows [crop] of the source in [window] of the canvas, then scales around the canvas centre. */
private data class View(val crop: NRect, val scale: Float = 1f, val window: NRect = NRect.Full)

/** Crop, scale and camera movement in a single GPU pass, output at exactly [width] x [height]. */
private class CropTo(private val width: Int, private val height: Int, private val view: (Long) -> View) : MatrixTransformation {
    private val m = Matrix()
    override fun configure(inputWidth: Int, inputHeight: Int) = Size(width, height)
    override fun getMatrix(presentationTimeUs: Long): Matrix {
        val (crop, scale, window) = view(presentationTimeUs)
        m.reset()
        // Texture space runs from -1 to 1 with y pointing up.
        m.postTranslate(1 - 2 * crop.centerX, 2 * crop.centerY - 1)
        m.postScale(window.width / crop.width, window.height / crop.height)
        m.postTranslate(2 * window.centerX - 1, 1 - 2 * window.centerY)
        m.postScale(scale, scale)
        return m
    }
}

/** The post's look and any fade, as one colour matrix. */
private class Tone(look: Look, private val light: (Long) -> Float) : RgbMatrix {
    private val base: FloatArray = look.matrix ?: floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
    private val out = FloatArray(16)
    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
        val k = light(presentationTimeUs)
        for (row in 0..2) {
            for (col in 0..2) out[col * 4 + row] = base[row * 5 + col] * k
            out[12 + row] = base[row * 5 + 4] / 255f * k
        }
        out[15] = 1f
        return out
    }
}

/** Hands decoded pictures and rendered pages straight to Media3, one at a time, with no temporary files. */
private class StillLoader(private val scope: CoroutineScope) : BitmapLoader {
    private val sources = ConcurrentHashMap<String, suspend () -> Bitmap>()

    fun register(load: suspend () -> Bitmap): Uri { val key = sources.size.toString(); sources[key] = load; return "medley://still/$key".toUri() }

    override fun supportsMimeType(mimeType: String) = mimeType == MimeTypes.IMAGE_JPEG
    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = throw UnsupportedOperationException()
    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val future = com.google.common.util.concurrent.SettableFuture.create<Bitmap>()
        scope.launch {
            try { future.set(sources.getValue(uri.lastPathSegment!!).invoke()) } catch (e: Throwable) { future.setException(e) }
        }
        return future
    }
}
