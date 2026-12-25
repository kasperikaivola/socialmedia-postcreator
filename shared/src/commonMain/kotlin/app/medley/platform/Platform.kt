package app.medley.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableLongState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import app.medley.engine.Insight
import app.medley.engine.Limits
import app.medley.engine.Prefs
import app.medley.engine.ExportPrefs
import app.medley.engine.Grade
import app.medley.engine.MediaRef
import app.medley.engine.Page
import app.medley.engine.Post
import app.medley.engine.Scene
import app.medley.engine.TitleSpec
import kotlinx.coroutines.flow.Flow

/**
 * Everything the app needs from the operating system. Android implements it in androidMain. An iPhone
 * version implements the same seven pieces with Vision, AVFoundation and PhotosUI; see docs/IOS.md.
 */
class Platform(
    val library: MediaLibrary,
    val videos: VideoExporter,
    val outbox: Outbox,
    val onDeviceModel: LanguageModel,
    val cloudModel: LanguageModel,
    val settings: SettingsStore,
    val ui: PlatformUi,
    /** Asked off the main thread: looking up the phone's decoders takes a moment. */
    val limits: () -> Limits = { Limits() },
)

interface MediaLibrary {
    /** Reads size, length and date. Items that cannot be opened are left out. */
    suspend fun describe(ids: List<String>): List<MediaRef>

    /**
     * A decoded frame, upright and in sRGB, no larger than [maxSide]. With [forExport] the bitmap must be
     * readable by the CPU and frame-accurate; otherwise the platform may pick whatever draws fastest.
     */
    suspend fun frame(item: MediaRef, maxSide: Int, atMs: Long?, forExport: Boolean = false): ImageBitmap?

    suspend fun inspect(item: MediaRef): Insight
}

sealed interface RenderState {
    data class Working(val progress: Float) : RenderState
    data class Done(val file: OutputFile) : RenderState
    /** [reason] is for the log. [tooSlow] means trying again may well work. */
    data class Failed(val reason: String, val tooSlow: Boolean = false) : RenderState
}

data class OutputFile(val path: String, val isVideo: Boolean)

/** Draws still pages for the exporter, with the same code as the on-screen preview. */
interface PageSource {
    suspend fun page(page: Page, grade: Grade, width: Int, height: Int): ImageBitmap

    /** For a clip that does not fill the canvas: everything around it, with a transparent hole where the clip shows. */
    suspend fun surround(clip: Scene.Clip, grade: Grade, width: Int, height: Int): ImageBitmap?

    /** The title alone on a transparent canvas, to lay over moving pictures. */
    fun titleLayer(title: TitleSpec, width: Int, height: Int): ImageBitmap
}

interface VideoExporter {
    /** Cancelling the collector cancels the export. */
    fun render(post: Post, items: Map<String, MediaRef>, pages: PageSource, export: ExportPrefs): Flow<RenderState>
}

interface Outbox {
    suspend fun writeImage(image: ImageBitmap, name: String, quality: Int): OutputFile
    suspend fun saveToGallery(files: List<OutputFile>)
    fun share(files: List<OutputFile>)
}

interface LanguageModel {
    suspend fun isAvailable(): Boolean

    /** The model's raw answer, or null if it could not answer. */
    suspend fun reply(prompt: String): String?
}

data class CloudSettings(val enabled: Boolean = false, val endpoint: String = "", val model: String = "", val key: String = "") {
    val isComplete get() = enabled && endpoint.startsWith("https://") && model.isNotBlank()
}

interface SettingsStore {
    fun loadPrefs(): Prefs
    fun savePrefs(prefs: Prefs)
    fun loadCloud(): CloudSettings
    fun saveCloud(settings: CloudSettings)
}

interface PlatformUi {
    /** Returns a function that opens the system's own photo picker. */
    @Composable fun rememberPicker(onPicked: (List<String>) -> Unit): () -> Unit

    /**
     * Plays [file] in a loop. [time] is the position in milliseconds: playback starts from it and then keeps
     * it up to date. [onShown] is called once the first picture is really on screen.
     */
    @Composable fun Video(file: OutputFile, muted: Boolean, playing: Boolean, time: MutableLongState, onShown: () -> Unit, modifier: Modifier)
}

/**
 * The system's way back. While the user is still pulling, the function in the middle gets the progress from 0 to 1,
 * and null if they let go without going back. Systems without such a gesture only ever call the last one.
 */
typealias BackGesture = @Composable (enabled: Boolean, onProgress: (Float?) -> Unit, onBack: () -> Unit) -> Unit
