package app.medley

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.medley.engine.*
import app.medley.platform.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min

/** A stand-in for the phone: pictures from memory or a folder, no ML, no video. */
class DesktopLibrary(private val pictures: Map<String, BufferedImage>, private val extra: (Insight) -> Insight = { it }) : MediaLibrary {
    override suspend fun describe(ids: List<String>) = ids.mapNotNull { id -> pictures[id]?.let { MediaRef(id, if ("clip" in id) MediaKind.VIDEO else MediaKind.PHOTO, it.width, it.height, if ("clip" in id) 9000L else 0L) } }
    override suspend fun frame(item: MediaRef, maxSide: Int, atMs: Long?, forExport: Boolean): ImageBitmap? = withContext(Dispatchers.Default) { scaled(pictures.getValue(item.id), maxSide).toComposeImageBitmap() }
    override suspend fun inspect(item: MediaRef): Insight = withContext(Dispatchers.Default) {
        val s = scaled(pictures.getValue(item.id), 256)
        extra(Insight(item, PixelAnalysis.analyze(s.getRGB(0, 0, s.width, s.height, null, 0, s.width), s.width, s.height),
            moments = if (item.isVideo) listOf(Moment(1000, 6000, 1f)) else emptyList()))
    }
    private fun scaled(i: BufferedImage, side: Int): BufferedImage {
        val f = min(1.0, side.toDouble() / max(i.width, i.height)); val w = (i.width * f).toInt(); val h = (i.height * f).toInt()
        return BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).also { o -> o.createGraphics().apply { setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC); drawImage(i, 0, 0, w, h, null); dispose() } }
    }
}

fun ImageBitmap.savePng(f: File) { f.parentFile.mkdirs(); f.writeBytes(Image.makeFromBitmap(asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)!!.bytes) }

fun folder(dir: File): Map<String, BufferedImage> = dir.listFiles()!!.filter { it.extension == "jpg" }.sorted().associate { it.nameWithoutExtension to ImageIO.read(it) }

class RecordingOutbox : Outbox {
    val saved = mutableListOf<OutputFile>()
    override suspend fun writeImage(image: ImageBitmap, name: String, quality: Int) = OutputFile(name, false)
    override suspend fun saveToGallery(files: List<OutputFile>) { saved += files }
    override fun share(files: List<OutputFile>) {}
}

fun desktopPlatform(library: MediaLibrary, outbox: Outbox = RecordingOutbox(), model: LanguageModel = NoModel, video: RenderState = RenderState.Working(0.4f)) = Platform(
    library, object : VideoExporter { override fun render(post: Post, items: Map<String, MediaRef>, pages: PageSource, export: ExportPrefs): Flow<RenderState> = flowOf(video) },
    outbox, model, NoModel, MemorySettings(),
    object : PlatformUi {
        @Composable override fun rememberPicker(onPicked: (List<String>) -> Unit): () -> Unit = {}
        @Composable override fun Video(file: OutputFile, muted: Boolean, playing: Boolean, time: MutableLongState, onShown: () -> Unit, modifier: Modifier) { Box(modifier.background(Color.DarkGray)); LaunchedEffect(Unit) { onShown() } }
    },
)

class MemorySettings(private var text: String? = null) : SettingsStore {
    override fun loadPrefs() = Prefs.decode(text)
    override fun savePrefs(prefs: Prefs) { text = prefs.encode() }
    override fun loadCloud() = CloudSettings()
    override fun saveCloud(settings: CloudSettings) {}
}

object NoModel : LanguageModel { override suspend fun isAvailable() = false; override suspend fun reply(prompt: String): String? = null }
