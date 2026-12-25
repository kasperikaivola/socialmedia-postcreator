package app.medley.android

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaFormat
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import app.medley.engine.Choreographer
import app.medley.engine.Limits
import app.medley.platform.OutputFile
import app.medley.platform.Platform
import app.medley.platform.PlatformUi
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

fun androidPlatform(context: Context): Platform {
    val app = context.applicationContext
    val library = AndroidMediaLibrary(app)
    val settings = SecureSettings(app)
    return Platform(library, Media3Exporter(app, library), AndroidOutbox(app), GeminiNano(), CloudModel(settings), settings, AndroidUi, limits = { deviceLimits })
}

/**
 * How many videos can be decoded side by side. Phones publish this; one decoder is left for the rest of
 * the system. If a phone promises too much, Media3 falls back to software decoders.
 */
private val deviceLimits: Limits by lazy {
    val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
    val counts = listOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC).mapNotNull { type ->
        decoders.filter { type in it.supportedTypes }.maxOfOrNull { it.getCapabilitiesForType(type).maxSupportedInstances }
    }
    Limits(videosAtOnce = ((counts.minOrNull() ?: 5) - 1).coerceIn(2, Choreographer.MAX_AT_ONCE))
}

fun tidyOutputs(context: Context) = Outputs.tidy(context)

private object AndroidUi : PlatformUi {
    /** The system photo picker: the app sees only what the user picks and asks for no permission at all. */
    @Composable
    override fun rememberPicker(onPicked: (List<String>) -> Unit): () -> Unit {
        val picked by rememberUpdatedState(onPicked)
        val launcher = rememberLauncherForActivityResult(PickMultipleVisualMedia(60)) { uris -> if (uris.isNotEmpty()) picked(uris.map { it.toString() }) }
        return remember(launcher) { { launcher.launch(PickVisualMediaRequest(PickVisualMedia.ImageAndVideo)) } }
    }

    @OptIn(UnstableApi::class)
    @Composable
    override fun Video(file: OutputFile, muted: Boolean, playing: Boolean, time: MutableLongState, onShown: () -> Unit, modifier: Modifier) {
        val context = LocalContext.current
        val shown by rememberUpdatedState(onShown)
        val player = remember(file) {
            // The file is on the phone, so two seconds ahead is plenty. The default would load a short loop dozens of times over.
            val load = DefaultLoadControl.Builder().setBufferDurationsMs(1_000, 2_000, 100, 250).build()
            ExoPlayer.Builder(context).setLoadControl(load).build().apply {
                // The preview runs on while this one gets ready, so it aims a little ahead and takes over in step.
                setMediaItem(MediaItem.fromUri(File(file.path).toUri()), time.longValue + HANDOVER_MS); repeatMode = Player.REPEAT_MODE_ONE
                addListener(object : Player.Listener { override fun onRenderedFirstFrame() = shown() })
                volume = 0f; prepare()
            }
        }
        LaunchedEffect(player, muted) { player.volume = if (muted) 0f else 1f }
        LaunchedEffect(player, playing) {
            if (!playing) return@LaunchedEffect
            while (true) { delay(40); if (player.playbackState == Player.STATE_READY) time.longValue = player.currentPosition }
        }
        LifecycleStartEffect(player, playing) { if (playing) player.play(); onStopOrDispose { player.pause() } }
        DisposableEffect(player) { onDispose { player.release() } }
        // A texture view moves with the pager like any other content; a surface view would not.
        PlayerSurface(player, modifier, SURFACE_TYPE_TEXTURE_VIEW)
    }

    private const val HANDOVER_MS = 180L
}

/** Android's back swipe, with its progress on versions that report it. */
@Composable
fun BackSwipe(enabled: Boolean, onProgress: (Float?) -> Unit, onBack: () -> Unit) {
    val progress by rememberUpdatedState(onProgress); val back by rememberUpdatedState(onBack)
    PredictiveBackHandler(enabled) { events ->
        try { events.collect { progress(it.progress) } } catch (e: CancellationException) { progress(null); throw e }
        back()
    }
}
