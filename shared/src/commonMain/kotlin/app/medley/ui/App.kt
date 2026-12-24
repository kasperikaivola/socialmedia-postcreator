package app.medley.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.medley.platform.Platform
import app.medley.render.StillRenderer
import app.medley.resources.*
import app.medley.studio.Notice
import app.medley.studio.StudioModel
import org.jetbrains.compose.resources.getString

private enum class Place { TABLE, RESULTS, SETTINGS }

/** The whole app. Android hosts it in an activity; iOS will host it in a UIViewController. */
@Composable
fun MedleyApp(
    platform: Platform,
    /** Items handed over by another app's share menu. */
    incoming: List<String> = emptyList(),
    model: StudioModel = viewModel { StudioModel(platform) },
    onBackHandler: @Composable (Boolean, () -> Unit) -> Unit = { _, _ -> },
) = MedleyTheme {
    val s by model.state.collectAsStateWithLifecycle()
    val resolver = LocalFontFamilyResolver.current
    val family = displayFamily()
    val renderer = remember(resolver, family) { StillRenderer(resolver, family) }
    SideEffect { model.renderer = renderer }
    val pick = platform.ui.rememberPicker(model::add)
    var settings by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    onBackHandler(settings) { settings = false }
    LaunchedEffect(incoming) { if (incoming.isNotEmpty()) model.add(incoming) }
    LaunchedEffect(s.notice) {
        val text = when (s.notice) {
            Notice.DEFAULTS_SAVED -> Res.string.notice_defaults; Notice.SAVED -> Res.string.notice_saved; Notice.SAVE_FAILED -> Res.string.notice_save_failed; Notice.UNREADABLE -> Res.string.notice_unreadable; null -> return@LaunchedEffect
        }
        snackbar.showSnackbar(getString(text)); model.dismissNotice()
    }

    Box(Modifier.fillMaxSize().background(LocalDesk.current.table)) {
        AnimatedContent(if (settings) Place.SETTINGS else if (s.posts != null) Place.RESULTS else Place.TABLE, transitionSpec = {
            if (targetState > initialState) (fadeIn() + scaleIn(initialScale = 0.94f)) togetherWith fadeOut() else fadeIn() togetherWith fadeOut()
        }) { place ->
            when (place) {
                Place.TABLE -> TableScreen(s, model, pick, { settings = true })
                Place.RESULTS -> ResultsScreen(s, model, renderer, platform.ui, onBackHandler, { settings = true })
                Place.SETTINGS -> SettingsScreen(s.prefs, s.cloud, model::setPrefs, model::saveCloud, { settings = false })
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.TopCenter).navigationBarsPadding().padding(top = 48.dp))
    }
}
