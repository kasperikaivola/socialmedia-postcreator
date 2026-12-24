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
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.GainProcessor
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.Clock
import androidx.media3.common.util.Size
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import app.medley.engine.ExportPrefs
import app.medley.engine.Grade
import app.medley.engine.MediaRef
import app.medley.engine.Motion
import app.medley.engine.NRect
import app.medley.engine.Page
import app.medley.engine.PageCell
import app.medley.engine.Post
import app.medley.engine.Scene
import app.medley.engine.Show
import app.medley.engine.TileView
import app.medley.platform.OutputFile
import app.medley.platform.PageSource
import app.medley.platform.RenderState
import app.medley.platform.VideoExporter
import app.medley.render.StillRenderer
import app.medley.render.titleAlpha
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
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

/**
 * Turns a planned post into an MP4 with Media3 Transformer. Decoding, effects and encoding all run on
 * the phone's video hardware and GPU; frames never pass through the CPU. The output is what Instagram
 * asks for: H.264 with AAC, 30 fps, 1080 px wide, unless the user has chosen otherwise.
 */
class Media3Exporter(
    private val context: Context,
    private val library: AndroidMediaLibrary,
    /** Give up when nothing has been written for this long. */
    private val stallMs: Long = 120_000,
) : VideoExporter {

    override fun render(post: Post, items: Map<String, MediaRef>, pages: PageSource, export: ExportPrefs): Flow<RenderState> = callbackFlow {
        trySend(RenderState.Working(0f))
        val out = File(Outputs.dir(context), "${post.id}-${System.nanoTime()}.mp4")
        // Transformer wants one thread with a looper. Its own thread keeps the UI thread free.
        val thread = HandlerThread("export").apply { start() }
        val exportThread = Handler(thread.looper).asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val stills = StillLoader(scope)
        val (w, h) = export.videoSize(post.format)
        val codec = if (export.hevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264
        var transformer: Transformer? = null
        var finished = false

        launch(exportThread) {
            try {
                val composition = when (post) {
                    is Post.Reel -> reel(post, items, pages, stills, w, h, export.fps)
                    is Post.Mosaic -> mosaic(post, items, pages, stills, w, h, export.fps)
                    is Post.Stills -> error("Stills are not videos")
                }
                val t = Transformer.Builder(context)
                    .setLooper(thread.looper)
                    .setMaxDelayBetweenMuxerSamplesMs(stallMs)
                    .setVideoMimeType(codec)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setPortraitEncodingEnabled(encodesUpright(codec, w, h, export.fps))
                    .setAssetLoaderFactory(DefaultAssetLoaderFactory(context, DefaultDecoderFactory.Builder(context).setEnableDecoderFallback(true).build(), Clock.DEFAULT, null, stills))
                    .setEncoderFactory(DefaultEncoderFactory.Builder(context).setEnableFallback(true)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(export.bitrate(w, h)).build()).build())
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
    private fun encodesUpright(codec: String, w: Int, h: Int, fps: Int): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { c ->
        c.isEncoder && codec in c.supportedTypes &&
            c.getCapabilitiesForType(codec).videoCapabilities?.areSizeAndRateSupported(w, h, fps.toDouble()) == true
    }

    private fun cover(b: Bitmap): Effect = OverlayEffect(listOf(BitmapOverlay.createStaticBitmapOverlay(b)))

    private suspend fun reel(post: Post.Reel, items: Map<String, MediaRef>, pages: PageSource, stills: StillLoader, w: Int, h: Int, fps: Int): Composition {
        val withSound = post.sound && post.scenes.any { it is Scene.Clip }
        val edited = post.scenes.mapIndexed { i, scene ->
            val clock = SceneClock()
            val effects = buildList<Effect> {
                add(CropTo(w, h) { val t = clock.ms(it); View(cropOf(scene, t), Motion.scale(scene, t), (scene as? Scene.Clip)?.window ?: NRect.Full) })
                // Spreads arrive with their look already painted by the still renderer.
                val grade = if (scene is Scene.Spread) Grade.None else post.grade
                val fade = scene.entrance.fades
                if (grade.matrix != null || (fade && (scene as? Scene.Clip)?.soft == null)) add(Tone(grade) { if ((scene as? Scene.Clip)?.soft == null) Motion.brightness(scene, clock.ms(it)) else 1f })
                if (scene is Scene.Clip) pages.surround(scene, post.grade, w, h)?.let { add(cover(it.asAndroidBitmap())); if (fade) add(Tone(Grade.None) { t -> Motion.brightness(scene, clock.ms(t)) }) }
                if (i == 0 || post.titleStays) post.title?.let { t -> add(cover(pages.titleLayer(t, w, h).asAndroidBitmap())) }
            }
            when (scene) {
                is Scene.Clip -> clip(items.getValue(scene.item), scene.startMs, scene.holdMs, mute = !withSound, fps, effects)
                is Scene.Photo -> {
                    val ref = items.getValue(scene.item)
                    // Sharp enough for the closest point of the zoom.
                    val tight = if (scene.from.width < scene.to.width) scene.from else scene.to
                    val side = StillRenderer.sourceSize(PageCell(scene.item, NRect.Full, tight), ref, w, h)
                    still(stills.register { checkNotNull(library.bitmap(ref, side.coerceAtMost(3200), null, forExport = true)) { "Could not open a photo" } }, scene.holdMs, fps, effects)
                }
                is Scene.Spread -> still(stills.register { pages.page(scene.page, post.grade, w, h).asAndroidBitmap() }, scene.holdMs, fps, effects)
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
     * Every track of the collage is its own sequence of videos. The GPU crops each video to its tile and
     * the compositor puts the tiles in place, frame by frame, following the choreography. The background
     * lies underneath; on top is an invisible still that only sets the pace: the compositor makes one
     * output frame per frame of its first input, so movement stays even whatever the videos' own frame rates.
     */
    private suspend fun mosaic(post: Post.Mosaic, items: Map<String, MediaRef>, pages: PageSource, stills: StillLoader, w: Int, h: Int, fps: Int): Composition {
        val show = post.show
        val stage = Stage(show)
        val blank = still(stills.register { Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888) }, show.durationMs, fps, emptyList())

        val tiles = show.tracks.mapIndexed { k, turns ->
            val views = (0 until show.durationMs step 33).mapNotNull { t -> stage.tile(k, t) }
            // Room for the tile at its largest.
            val tw = even((views.maxOfOrNull { it.rect.width } ?: 0.1f) * w).coerceAtMost(w); val th = even((views.maxOfOrNull { it.rect.height } ?: 0.1f) * h).coerceAtMost(h)
            val heard = post.sound && turns.any { it.isVideo } && (post.everyone || show.poses.any { it.star == k })
            val edited = turns.flatMap { turn ->
                val ref = items.getValue(turn.item)
                val mine = views.filter { it.turn === turn }
                // Source pixels per output pixel at the tightest moment, with some to spare for clean scaling.
                val need = 1.5f * (mine.maxOfOrNull { max(it.rect.width * w / (it.crop.width * ref.width), it.rect.height * h / (it.crop.height * ref.height)) } ?: 1f)
                fun effects(from: Long) = buildList<Effect> {
                    val clock = SceneClock()
                    add(Shrink(need))
                    if (post.grade.matrix != null) add(Tone(post.grade) { 1f })
                    if (turn.isVideo) add(FrameDropEffect.createDefaultFrameDropEffect(fps.toFloat()))
                    add(TileEffect(tw, th) { us -> val t = from + clock.ms(us); stage.tile(k, t)?.let { TileShape(it.crop, it.rect.width * w, it.rect.height * h, show.corners(t) * w) } })
                }
                if (!turn.isVideo) {
                    val side = (max(ref.width, ref.height) * need).toInt().coerceIn(64, 2400)
                    listOf(still(stills.register { checkNotNull(library.bitmap(ref, side, null, forExport = true)) { "Could not open a photo" } }, turn.lengthMs, fps, effects(turn.fromMs)))
                } else buildList {
                    // A video shorter than its turn starts again.
                    var at = turn.fromMs; var start = turn.startMs
                    while (at < turn.toMs) {
                        var piece = min(turn.toMs - at, max(1, ref.durationMs - start))
                        // Never leave a sliver too short to hold a frame.
                        if (turn.toMs - at - piece in 1..99 && piece > 200) piece -= 100
                        val from = at
                        val gain = if (heard) listOf<AudioProcessor>(GainProcessor(TrackGain { ms -> show.gain(k, from + ms, post.everyone) })) else emptyList()
                        add(clip(ref, start, piece, mute = !heard, fps, effects(from), gain))
                        at += piece; start = 0
                    }
                }
            }
            tw to th to if (heard) EditedMediaItemSequence.withAudioAndVideoFrom(edited) else EditedMediaItemSequence.withVideoFrom(edited)
        }
        val base = Page(post.format, emptyList(), post.backgroundArgb, 0f, soft = post.soft)
        val backdrop = still(stills.register { pages.page(base, post.grade, w, h).asAndroidBitmap() }, show.durationMs, fps, listOf(CropTo(w, h) { View(NRect.Full) }))
        val hidden = StaticOverlaySettings.Builder().setAlphaScale(0f).build(); val whole = StaticOverlaySettings.Builder().build()
        val title = post.title?.let { spec ->
            val layer = pages.titleLayer(spec, w, h).asAndroidBitmap()
            OverlayEffect(listOf(object : BitmapOverlay() {
                override fun getBitmap(presentationTimeUs: Long) = layer
                override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = StaticOverlaySettings.Builder().setAlphaScale(titleAlpha(post, presentationTimeUs / 1000)).build()
            }))
        }
        val sequences = listOf(EditedMediaItemSequence.withVideoFrom(listOf(blank))) + tiles.map { it.second } + EditedMediaItemSequence.withVideoFrom(listOf(backdrop))
        return Composition.Builder(sequences)
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .setEffects(Effects(emptyList(), listOfNotNull(title)))
            .setVideoCompositorSettings(object : VideoCompositorSettings {
                override fun getOutputSize(inputSizes: List<Size>) = Size(w, h)
                override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
                    if (inputId == 0) return hidden
                    if (inputId > tiles.size) return whole
                    val r = stage.tile(inputId - 1, presentationTimeUs / 1000)?.rect ?: return hidden
                    val (tw, th) = tiles[inputId - 1].first
                    return StaticOverlaySettings.Builder().setScale(r.width * w / tw, r.height * h / th).setBackgroundFrameAnchor(2 * r.centerX - 1, 1 - 2 * r.centerY).build()
                }
            }).build()
    }

    private fun even(v: Float) = max(2, ceil(v / 2).toInt() * 2)

    private fun clip(ref: MediaRef, startMs: Long, holdMs: Long, mute: Boolean, fps: Int, effects: List<Effect>, audio: List<AudioProcessor> = emptyList()): EditedMediaItem {
        val item = MediaItem.Builder().setUri(ref.id.toUri()).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs((startMs + holdMs).coerceAtMost(ref.durationMs)).build()).build()
        // The first effect also reads the decoder's output, so it must be the one that shrinks the picture.
        // Surplus frames of faster sources are dropped right after.
        val video = if (effects.any { it is FrameDropEffect }) effects else effects.take(1) + FrameDropEffect.createDefaultFrameDropEffect(fps.toFloat()) + effects.drop(1)
        return EditedMediaItem.Builder(item).setRemoveAudio(mute).setEffects(Effects(audio, video)).build()
    }

    private fun still(uri: Uri, holdMs: Long, fps: Int, effects: List<Effect>): EditedMediaItem {
        val item = MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.IMAGE_JPEG).setImageDurationMs(holdMs).build()
        return EditedMediaItem.Builder(item).setDurationUs(holdMs * 1000).setFrameRate(fps).setEffects(Effects(emptyList(), effects)).build()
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

/** The post's colours and any fade, as one colour matrix. */
private class Tone(grade: Grade, private val light: (Long) -> Float) : RgbMatrix {
    private val base: FloatArray = grade.matrix ?: floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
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

/** Remembers the last computed instant: the compositor asks for every tile of the same frame in turn. */
private class Stage(private val show: Show) {
    private var at = -1L
    private var tiles: List<TileView?> = emptyList()
    @Synchronized fun tile(track: Int, ms: Long): TileView? {
        val t = ms.coerceIn(0, show.durationMs - 1)
        if (t != at) { tiles = show.frame(t); at = t }
        return tiles[track]
    }
}

/**
 * Volume over time for one clip, worked out once per millisecond. It stays a hair below 1, because at
 * exactly 1 Media3 insists on being told in advance how long that will last.
 */
private class TrackGain(private val gain: (Long) -> Float) : GainProcessor.GainProvider {
    private var at = -1L
    private var value = 0f
    override fun getGainFactorAtSamplePosition(samplePosition: Long, sampleRate: Int): Float {
        val ms = samplePosition * 1000 / sampleRate
        if (ms != at) { at = ms; value = gain(ms).coerceIn(0f, 0.9999f) }
        return value
    }
    override fun isUnityUntil(samplePosition: Long, sampleRate: Int) = C.TIME_UNSET
}

/** Scales the source down to what the tile can show, in the same pass that reads the decoder. A 4K source never becomes a 4K texture. */
private class Shrink(private val factor: Float) : MatrixTransformation {
    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val f = factor.coerceAtMost(1f)
        return Size(max(2, (inputWidth * f).roundToInt()), max(2, (inputHeight * f).roundToInt()))
    }
    override fun getMatrix(presentationTimeUs: Long) = Matrix()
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
