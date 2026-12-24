package app.medley

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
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
            shoot("1-empty", 300)
            model.add(pictures.keys.toList())
            shoot("2-table", 2500)
            model.write("An upbeat 15 second reel and a collage of the best 5 titled \"Small wonders\"")
            shoot("3-request")
            model.makePosts()
            shoot("4-reel", 2600)
            model.backToTable(); model.write("collage of 6 titled Small wonders"); shoot(null, 800)
            model.makePosts(); shoot("5-collage", 2500)
            suspend fun tap(x: Float, y: Float) { val at = Offset(x * 2, y * 2); scene.sendPointerEvent(PointerEventType.Press, at); shoot(null, 100); scene.sendPointerEvent(PointerEventType.Release, at); shoot(null, 900) }
            tap(355f, 787f); shoot("6-adjust")
            model.backToTable(); model.write("exciting video collage titled One day"); shoot(null, 800); model.makePosts(); shoot(null, 300)
            repeat(12) { shoot("7-mosaic-${(it + 10)}", 850) }
            tap(355f, 787f); shoot("8-adjust-mosaic")
            model.backToTable(); shoot(null, 900); tap(368f, 30f); shoot("9-settings")
            tap(120f, 500f); shoot("9b-settings", 600)
            scene.close()
        }
    }
}
