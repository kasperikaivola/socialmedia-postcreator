package app.medley

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import app.medley.android.BackSwipe
import app.medley.android.androidPlatform
import app.medley.android.tidyOutputs
import app.medley.platform.Platform
import app.medley.ui.MedleyApp
import kotlin.concurrent.thread

class MedleyApplication : Application() {
    /** Built once per process; everything inside is created lazily. */
    val platform: Platform by lazy { androidPlatform(this) }

    override fun onCreate() {
        super.onCreate()
        thread(name = "tidy", priority = Thread.MIN_PRIORITY) { tidyOutputs(this) }
    }
}

class MainActivity : ComponentActivity() {
    private var incoming by mutableStateOf<List<String>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) incoming = shared(intent)
        val platform = (application as MedleyApplication).platform
        setContent { MedleyApp(platform, incoming) { enabled, progress, back -> BackSwipe(enabled, progress, back) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incoming = shared(intent)
    }

    /** Pictures sent here from another app's share menu. */
    private fun shared(i: Intent?): List<String> {
        val uris = when (i?.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return emptyList()
        }
        // Only what other apps offer through a provider; never a path into our own storage.
        return uris.filter { it.scheme == "content" && it.authority != "$packageName.files" }.take(60).map { it.toString() }
    }
}
