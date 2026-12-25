package app.medley.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.medley.engine.Brief
import app.medley.engine.OutputKind
import app.medley.engine.Prefs
import app.medley.platform.CloudSettings
import app.medley.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/** Everything the user can decide in advance. Changes apply at once; there is nothing to confirm. */
@Composable
fun SettingsScreen(prefs: Prefs, cloud: CloudSettings, onPrefs: (Prefs) -> Unit, onCloud: (CloudSettings) -> Unit, onClose: () -> Unit) {
    val desk = LocalDesk.current
    val b = prefs.defaults
    fun set(n: Brief) = onPrefs(prefs.copy(defaults = n))
    var resets by remember { mutableIntStateOf(0) }
    var asked by remember { mutableStateOf(false) }
    val auto = stringResource(Res.string.auto); val on = stringResource(Res.string.on); val off = stringResource(Res.string.off)

    Column(Modifier.fillMaxSize().background(desk.table).windowInsetsPadding(WindowInsets.safeDrawing), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(Res.string.settings), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            QuietButton(stringResource(Res.string.adjust_done), onClose)
        }
        Column(Modifier.widthIn(max = 640.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 24.dp), Arrangement.spacedBy(8.dp)) {
            Text(stringResource(Res.string.settings_intro), Modifier.padding(horizontal = 8.dp).padding(bottom = 8.dp), desk.quiet, style = MaterialTheme.typography.bodyMedium)
            key(resets) {
                val names = OutputKind.entries.associateWith { stringResource(it.text) }
                val mix = stringResource(Res.string.mixed)
                Section(stringResource(Res.string.sec_make), listOf(b.kinds.sorted().joinToString(" + ") { names.getValue(it) }.ifEmpty { mix }, b.format?.label ?: auto).joinToString(", ")) {
                    Choice(stringResource(Res.string.set_kinds), names.toList(), b.kinds, stringResource(Res.string.set_kinds_help), many = true) { k -> set(b.copy(kinds = if (k in b.kinds) b.kinds - k else b.kinds + k)) }
                    Amount(stringResource(Res.string.set_versions), (b.versions ?: 1).toFloat(), 1f..6f, 4, { stringResource(Res.string.number, it.roundToInt()) }) { v -> set(b.copy(versions = v.roundToInt().takeIf { it > 1 })) }
                    ShapeChoice(b, ::set, stringResource(Res.string.set_shape_help), auto = true)
                    LengthChoice(b, ::set)
                }
                Section(stringResource(Res.string.sec_choose), listOf(stringResource(Res.string.set_blurry) + ": " + if (b.skipBlurry) on else off).joinToString()) { ChoosingControls(b, ::set) }
                Section(stringResource(Res.string.sec_style), stringResource(b.look.text)) { StyleControls(b, frame = true, ::set) }
                Section(stringResource(Res.string.sec_title), "") { TitlePlacement(b, video = true, ::set) }
                Section(stringResource(Res.string.sec_reel), stringResource(b.pace.text)) { PaceChoice(b, ::set); ReelControls(b, ::set); SoundToggle(b, ::set) }
                Section(stringResource(Res.string.sec_mosaic), stringResource(when (b.movement) {
                    app.medley.engine.Movement.MIX -> Res.string.move_mix; app.medley.engine.Movement.SPOTLIGHT -> Res.string.move_spotlight; app.medley.engine.Movement.UNFOLD -> Res.string.move_unfold
                    app.medley.engine.Movement.SHUFFLE -> Res.string.move_shuffle; app.medley.engine.Movement.STILL -> Res.string.move_still
                })) {
                    MosaicControls(b, ::set)
                    Toggle(stringResource(Res.string.set_photos_too), b.photosToo) { set(b.copy(photosToo = it)) }
                }
                Section(stringResource(Res.string.sec_export), stringResource(Res.string.size_value, prefs.export.videoWidth)) { ExportControls(prefs.export) { onPrefs(prefs.copy(export = it)) } }
                Section(stringResource(Res.string.sec_ai), stringResource(Res.string.cloud_switch) + ": " + if (cloud.enabled) on else off) {
                    Toggle(stringResource(Res.string.set_device_ai), prefs.onDeviceAi, stringResource(Res.string.set_device_ai_help)) { onPrefs(prefs.copy(onDeviceAi = it)) }
                    CloudControls(cloud, onCloud)
                }
                Section(stringResource(Res.string.sec_app), "") {
                    Toggle(stringResource(Res.string.set_vibration), prefs.vibration) { onPrefs(prefs.copy(vibration = it)) }
                    Toggle(stringResource(Res.string.set_less_motion), prefs.lessMotion, stringResource(Res.string.set_less_motion_help)) { onPrefs(prefs.copy(lessMotion = it)) }
                }
            }
            QuietButton(stringResource(if (asked) Res.string.settings_reset_confirm else Res.string.settings_reset), { if (asked) { onPrefs(Prefs()); resets++ }; asked = !asked })
        }
    }
}

@Composable
private fun CloudControls(initial: CloudSettings, onSave: (CloudSettings) -> Unit) {
    var c by remember { mutableStateOf(initial) }
    // Saved when leaving, so a half-typed key is not encrypted and stored letter by letter.
    val latest by rememberUpdatedState(c); val save by rememberUpdatedState(onSave)
    DisposableEffect(Unit) { onDispose { if (latest != initial) save(latest) } }
    Toggle(stringResource(Res.string.cloud_switch), c.enabled, stringResource(Res.string.cloud_body)) { c = c.copy(enabled = it) }
    Appear(c.enabled) {
        val badAddress = c.endpoint.isNotEmpty() && !c.endpoint.startsWith("https://")
        OutlinedTextField(c.endpoint, { c = c.copy(endpoint = it.trim()) }, Modifier.control(), label = { Text(stringResource(Res.string.cloud_endpoint)) }, singleLine = true, shape = ButtonShape,
            isError = badAddress, supportingText = if (badAddress) ({ Text(stringResource(Res.string.cloud_https)) }) else null)
        OutlinedTextField(c.model, { c = c.copy(model = it.trim()) }, Modifier.control(), label = { Text(stringResource(Res.string.cloud_model)) }, singleLine = true, shape = ButtonShape)
        OutlinedTextField(c.key, { c = c.copy(key = it.trim()) }, Modifier.control(), label = { Text(stringResource(Res.string.cloud_key)) }, singleLine = true, shape = ButtonShape, visualTransformation = PasswordVisualTransformation())
    }
}
