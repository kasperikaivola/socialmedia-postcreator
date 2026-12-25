package app.medley

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.medley.engine.Face
import app.medley.engine.NRect
import app.medley.engine.Label
import app.medley.studio.StudioModel
import app.medley.ui.MedleyApp
import kotlinx.coroutines.*
import kotlinx.coroutines.test.setMain
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.util.concurrent.Executors
import kotlin.test.Test

/**
 * Pictures of the real interface, without a phone:
 *   MEDLEY_MEDIA=/folder/with/jpgs ./gradlew :shared:jvmTest --tests '*Screenshots*'
 * writes PNGs to shared/build/screenshots. Skipped when the variable is not set.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Screenshots {
    @Test fun all() {
        val dir = System.getenv("MEDLEY_MEDIA")?.let(::File) ?: return
        val out = File("build/screenshots").apply { mkdirs() }
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val pictures = folder(dir).let { p -> p + (0..11).associate { "clip_$it" to p.values.elementAt(it) } }
        runBlocking(main) {
            val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED } }
            val library = DesktopLibrary(pictures) { i -> if ("astronaut" in i.id) i.copy(faces = listOf(Face(NRect(0.33f, 0.1f, 0.55f, 0.36f), 0.9f, 0.9f)), labels = listOf(Label("Person", 0.9f))) else i }
            val model = StudioModel(desktopPlatform(library))
            val scene = ImageComposeScene(412 * 2, 892 * 2, Density(2f), coroutineContext = main) {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) { MedleyApp(desktopPlatform(library), model = model) }
            }
            var clock = 0L
            suspend fun shoot(name: String?, ms: Int = 1500) {
                repeat(ms / 50) { clock += 50_000_000; scene.render(clock).close(); delay(8) }
                if (name != null) scene.render(clock).use { File(out, "$name.png").writeBytes(it.encodeToData(EncodedImageFormat.PNG)!!.bytes) }
            }
            /** A movement, picture by picture. */
            suspend fun film(name: String, ms: Int, count: Int = 8) {
                val shots = (0 until count).map { shoot(null, 0); repeat((ms / count / 16).coerceAtLeast(1)) { clock += 16_000_000; scene.render(clock).close(); delay(6) }; scene.render(clock).use { it.toComposeImageBitmap().toAwtImage() } }
                val w = shots[0].width / 3; val h = shots[0].height / 3
                val strip = java.awt.image.BufferedImage((w + 8) * count, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
                strip.createGraphics().run { setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR); shots.forEachIndexed { i, s -> drawImage(s, i * (w + 8), 0, w, h, null) }; dispose() }
                javax.imageio.ImageIO.write(strip, "png", File(out, "film-$name.png"))
            }
            val s2 = 2f
            suspend fun press(x: Float, y: Float) { scene.sendPointerEvent(PointerEventType.Press, Offset(x * s2, y * s2)); clock += 16_000_000; scene.render(clock).close(); delay(5); scene.sendPointerEvent(PointerEventType.Release, Offset(x * s2, y * s2)) }
            shoot("1-empty", 300)
            model.add(pictures.keys.toList())
            film("deal", 900)
            shoot("2-table", 2500)
            model.write("An upbeat 15 second reel and a collage of the best 5 titled \"Small wonders\"")
            shoot("3-request")
            press(90f, 798f); film("menu", 420); shoot(null, 400); press(300f, 300f); film("menu-back", 260, 5); shoot(null, 500)
            model.makePosts()
            film("make", 900, 10)
            shoot("4-reel", 2600)
            model.backToTable(); film("back", 800); shoot(null, 500); model.write("collage of 6 titled Small wonders"); shoot(null, 800)
            model.makePosts(); film("collage", 900, 10); shoot("5-collage", 2500)
            model.shuffle(model.state.value.posts!![0]); film("shuffle", 600); shoot(null, 600)
            suspend fun tap(x: Float, y: Float) { val at = Offset(x * 2, y * 2); scene.sendPointerEvent(PointerEventType.Press, at); shoot(null, 100); scene.sendPointerEvent(PointerEventType.Release, at); shoot(null, 900) }
            // Hold a picture and drop it on another.
            fun move(x: Float, y: Float) = scene.sendPointerEvent(PointerEventType.Move, Offset(x * s2, y * s2))
            scene.sendPointerEvent(PointerEventType.Press, Offset(100f * s2, 250f * s2)); delay(700); shoot(null, 200) // a long press is measured in real time
            for (i in 0..6) { move(100f + i * 30, 250f + i * 28); film("hold-$i", 32, 1) }
            film("hold", 200, 2); scene.sendPointerEvent(PointerEventType.Release, Offset(280f * s2, 418f * s2)); film("drop", 480)
            model.save(model.state.value.posts!![0]); film("toast", 700); shoot(null, 3200)
            press(355f, 787f); film("adjust", 560); shoot("6-adjust")
            press(171f, 567f); film("choice", 420); shoot(null, 500); press(75f, 610f); film("choice2", 420); shoot(null, 500)
            // Pull the panel down and let go in the middle.
            scene.sendPointerEvent(PointerEventType.Press, Offset(200f * s2, 408f * s2))
            for (i in 1..10) { move(200f, 408f + i * 26); shoot(null, 0); clock += 16_000_000; scene.render(clock).close(); delay(5) }
            film("pull", 32, 1); scene.sendPointerEvent(PointerEventType.Release, Offset(200f * s2, 668f * s2)); film("let-go", 480)
            press(355f, 787f); shoot(null, 900)
            model.backToTable(); model.write("exciting video collage titled One day"); shoot(null, 800); model.makePosts(); shoot(null, 300)
            repeat(12) { shoot("7-mosaic-${(it + 10)}", 850) }
            tap(355f, 787f); shoot("8-adjust-mosaic")
            model.backToTable(); shoot(null, 1200); press(368f, 30f); film("settings", 560); shoot("9-settings")
            tap(120f, 500f); shoot("9b-settings", 600)
            scene.close()
        }
    }
}
