package app.medley.android

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import app.medley.platform.OutputFile
import app.medley.platform.Platform
import app.medley.platform.PlatformUi
import java.io.File

fun androidPlatform(context: Context): Platform {
    val app = context.applicationContext
    val library = AndroidMediaLibrary(app)
    val settings = SecureSettings(app)
    return Platform(library, Media3Exporter(app, library), AndroidOutbox(app), GeminiNano(), CloudModel(settings), settings, AndroidUi)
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
    override fun Video(file: OutputFile, muted: Boolean, modifier: Modifier) {
        val context = LocalContext.current
        val player = remember(file) {
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.fromUri(File(file.path).toUri())); repeatMode = Player.REPEAT_MODE_ONE
                volume = 0f; prepare()
            }
        }
        LaunchedEffect(player, muted) { player.volume = if (muted) 0f else 1f }
        LifecycleStartEffect(player) { player.play(); onStopOrDispose { player.pause() } }
        DisposableEffect(player) { onDispose { player.release() } }
        // A texture view moves with the pager and fades like any other content; a surface view would not.
        PlayerSurface(player, modifier, SURFACE_TYPE_TEXTURE_VIEW)
    }
}
