package app.medley

import android.Manifest
import android.content.ContentUris
import android.os.Build
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import android.util.Log
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.medley.android.AndroidMediaLibrary
import app.medley.android.Media3Exporter
import app.medley.android.androidPlatform
import app.medley.engine.*
import app.medley.platform.OutputFile
import app.medley.platform.RenderState
import app.medley.render.StillRenderer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.time.measureTimedValue

/**
 * Runs the real pipeline on a phone: gallery access, ML Kit, Media3 and the hardware encoder.
 * Put a few photos and videos into Pictures/MedleyTest first; see README. Results land in the
 * app's external files folder so they can be pulled and looked at.
 */
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val platform = androidPlatform(context)
    // Emulators without a GPU need minutes for what a phone does in seconds.
    private val exporter = Media3Exporter(context, AndroidMediaLibrary(context), stallMs = 600_000)
    /** Pass -e width 540 to save time on an emulator. */
    private val export = ExportPrefs(videoWidth = InstrumentationRegistry.getArguments().getString("width")?.toInt() ?: 1080)
    private val out = context.getExternalFilesDir("results")!!
    private lateinit var insights: List<Insight>
    private val refs get() = insights.associate { it.id to it.ref }
    private val renderer = StillRenderer(createFontFamilyResolver(context), FontFamily.Default)

    @Before fun load() = runBlocking {
        val media = if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO) else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        media.forEach { InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, it) }
        val ids = ArrayList<String>()
        context.contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.MIME_TYPE),
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("%MedleyTest%"), MediaStore.MediaColumns.DISPLAY_NAME)?.use { c ->
            while (c.moveToNext()) {
                val home = if (c.getString(1).startsWith("video")) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                ids += ContentUris.withAppendedId(home, c.getLong(0)).toString()
            }
        }
        assumeTrue("No test media in Pictures/MedleyTest", ids.size >= 4)
        insights = known ?: run {
            val (found, time) = measureTimedValue { platform.library.describe(ids).map { platform.library.inspect(it) } }
            log("Analysed ${found.size} items in $time")
            found.forEach { log("${it.ref.kind} ${it.ref.width}x${it.ref.height} ${it.ref.durationMs}ms at=${it.ref.takenAtMs} q=${it.quality} faces=${it.faces.size} ${it.labels.take(4).map(Label::text)} focus=${it.focus} moments=${it.moments.size}") }
            found
        }.also { known = it }
    }

    @Test fun a_collage() = runBlocking {
        val post = plan(Brief(setOf(OutputKind.COLLAGE), title = "Small wonders", backdrop = Backdrop.TINT)) as Post.Stills
        val (image, time) = measureTimedValue { renderer.render(post.pages[0], post.grade, platform.library, refs) }
        log("Collage rendered in $time")
        platform.outbox.writeImage(image, "collage", 95).keep("collage.jpg")
    }

    @Test fun b_reel() = runBlocking { check(plan(Brief(setOf(OutputKind.REEL), durationSec = 7, pace = Pace.QUICK, look = Look.WARM, title = "Small wonders")), "reel", sound = true) }

    @Test fun c_calmSilentSquareReel() = runBlocking { check(plan(Brief(setOf(OutputKind.REEL), format = Format.SQUARE, durationSec = 5, pace = Pace.CALM, look = Look.MONO, sound = false)), "calm", sound = false) }

    /** Opens on one video, unfolds, changes stars and arrangement. Sound follows the star. */
    @Test fun d_videoCollage() = runBlocking {
        insights = insights.filter { it.ref.isVideo }
        check(plan(Brief(setOf(OutputKind.VIDEO_GRID), durationSec = 8, pace = Pace.QUICK, energy = Energy.BOLD, title = "One day")), "collage", sound = true)
    }

    /** More videos than tiles, so they take turns; a repeated short clip; colours; a blurred background; no sound. */
    @Test fun d_videoCollageTakingTurns() = runBlocking {
        insights = insights.filter { it.ref.isVideo }
        check(plan(Brief(setOf(OutputKind.VIDEO_GRID), format = Format.SQUARE, durationSec = 7, pace = Pace.QUICK, movement = Movement.SHUFFLE, onScreen = 3, look = Look.VIVID, backdrop = Backdrop.BLUR, corners = 0.03f, border = 0.06f, sound = false)), "turns", sound = false)
    }

    @Test fun e_photosOnlyReelHasNoSoundTrack() = runBlocking {
        insights = insights.filter { !it.ref.isVideo }
        check(plan(Brief(setOf(OutputKind.REEL), durationSec = 3, pace = Pace.QUICK)), "photos", sound = false)
    }

    private fun plan(b: Brief) = Planner.plan(insights, b).posts.first()

    private suspend fun check(post: Post, name: String, sound: Boolean) {
        val wanted = when (post) { is Post.Reel -> { post.scenes.forEach { log("  $it") }; post.durationMs }; is Post.Mosaic -> { post.show.tracks.forEach { log("  track $it") }; post.show.poses.forEach { log("  $it") }; post.durationMs }; else -> error("not a video") }
        val (end, time) = measureTimedValue { exporter.render(post, refs, renderer.source(platform.library, refs), export).first { it !is RenderState.Working } }
        assertTrue("$end", end is RenderState.Done)
        val file = (end as RenderState.Done).file
        log("$name: ${wanted}ms of video in $time, ${File(file.path).length() / 1024} KB")
        MediaMetadataRetriever().use { r ->
            r.setDataSource(file.path)
            val turned = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: "0").toInt() % 180 != 0
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt(); val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt()
            assertEquals(post.format.aspect, if (turned) h.toFloat() / w else w.toFloat() / h, 0.01f)
            log("$name: encoded at ${w}x$h, rotated=$turned")
            assertTrue("Lost resolution: ${w}x$h", minOf(w, h) >= minOf(export.videoSize(post.format).first, export.videoSize(post.format).second))
            val length = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
            assertTrue("length $length, wanted $wanted", abs(length - wanted) < 150)
        }
        val x = MediaExtractor().apply { setDataSource(file.path) }
        val tracks = (0 until x.trackCount).map { x.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!! }; x.release()
        assertTrue("$tracks", "video/avc" in tracks); assertEquals("$tracks", sound, tracks.any { it.startsWith("audio/") })
        file.keep("$name.mp4")
    }

    private fun OutputFile.keep(name: String) { File(path).copyTo(File(out, name), overwrite = true) }
    private fun log(s: String) { Log.i("MedleyTest", s) }

    private companion object { var known: List<Insight>? = null }
}
