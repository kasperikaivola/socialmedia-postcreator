package app.medley.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.medley.platform.CloudSettings
import app.medley.platform.Platform
import app.medley.render.StillRenderer
import app.medley.resources.*
import app.medley.studio.Notice
import app.medley.studio.StudioModel
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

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

    onBackHandler(s.posts != null, model::backToTable)
    LaunchedEffect(incoming) { if (incoming.isNotEmpty()) model.add(incoming) }
    LaunchedEffect(s.notice) {
        val text = when (s.notice) {
            Notice.SAVED -> Res.string.notice_saved; Notice.SAVE_FAILED -> Res.string.notice_save_failed; Notice.UNREADABLE -> Res.string.notice_unreadable; null -> return@LaunchedEffect
        }
        snackbar.showSnackbar(getString(text)); model.dismissNotice()
    }

    Box(Modifier.fillMaxSize().background(LocalDesk.current.table)) {
        AnimatedContent(s.posts != null, transitionSpec = {
            if (targetState) (fadeIn() + scaleIn(initialScale = 0.94f)) togetherWith fadeOut() else fadeIn() togetherWith fadeOut()
        }) { results ->
            if (results) ResultsScreen(s, model, renderer, platform.ui) else TableScreen(s, model, pick, { settings = true })
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.TopCenter).navigationBarsPadding().padding(top = 48.dp))
    }
    if (settings) SettingsSheet(s.cloud, { model.saveCloud(it) }, { settings = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(initial: CloudSettings, onSave: (CloudSettings) -> Unit, onClose: () -> Unit) {
    var c by remember { mutableStateOf(initial) }
    ModalBottomSheet(onClose, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        Column(Modifier.verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 20.dp).padding(bottom = 20.dp), Arrangement.spacedBy(14.dp)) {
            Text(stringResource(Res.string.cloud_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(Res.string.cloud_body), color = LocalDesk.current.quiet, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth().toggleable(c.enabled, role = Role.Switch) { c = c.copy(enabled = it) }, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.cloud_switch), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(c.enabled, null)
            }
            if (c.enabled) {
                val badAddress = c.endpoint.isNotEmpty() && !c.endpoint.startsWith("https://")
                OutlinedTextField(c.endpoint, { c = c.copy(endpoint = it.trim()) }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.cloud_endpoint)) }, singleLine = true,
                    isError = badAddress, supportingText = if (badAddress) ({ Text(stringResource(Res.string.cloud_https)) }) else null)
                OutlinedTextField(c.model, { c = c.copy(model = it.trim()) }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.cloud_model)) }, singleLine = true)
                OutlinedTextField(c.key, { c = c.copy(key = it.trim()) }, Modifier.fillMaxWidth(), label = { Text(stringResource(Res.string.cloud_key)) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            }
            MainButton(stringResource(Res.string.done), { onSave(c); onClose() }, Modifier.fillMaxWidth(), enabled = !c.enabled || c.isComplete)
        }
    }
}
