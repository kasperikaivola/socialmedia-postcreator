package app.medley.ui

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.medley.engine.OutputKind
import app.medley.engine.Pace
import app.medley.resources.*
import app.medley.studio.StudioModel
import app.medley.studio.StudioState
import org.jetbrains.compose.resources.stringResource

@Composable
fun TableScreen(s: StudioState, model: StudioModel, flight: Flight, pick: () -> Unit, openSettings: () -> Unit) {
    val desk = LocalDesk.current
    val feel = LocalFeel.current
    // Remembered so that the film still has its pictures while it is pushed away.
    val last = remember { arrayOf(s) }
    if (s.items.isNotEmpty()) last[0] = s
    val top = WindowInsets.safeDrawing.getTop(LocalDensity.current)
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        Row(Modifier.fillMaxWidth().graphicsLayer { translationY = -(size.height + top) * Flight.leaving(flight.t.value) }.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(Res.string.app_name), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            if (s.items.isNotEmpty()) QuietButton(stringResource(Res.string.start_over), { feel.press(); model.startOver() })
            QuietButton(stringResource(Res.string.settings), openSettings)
        }
        // The film is pushed in from below and pushes the empty strip out; starting over goes the other way.
        AnimatedContent(s.items.isEmpty(), Modifier.weight(1f).graphicsLayer { translationY = (flight.root?.size?.height ?: 0) * Flight.leaving(flight.t.value) }, {
            val way = if (targetState) -1 else 1
            slideInVertically(feel.spring(0.55f, 0.9f, IntOffset.VisibilityThreshold)) { it * way } togetherWith slideOutVertically(feel.spring(0.55f, 0.9f, IntOffset.VisibilityThreshold)) { -it * way }
        }) { empty -> if (empty) Empty(pick, Modifier.fillMaxSize()) else Film(if (s.items.isEmpty()) last[0] else s, model, flight, pick) }
    }
}

@Composable
private fun Film(s: StudioState, model: StudioModel, flight: Flight, pick: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val looking = !s.ready || s.plan == null
            val line = if (looking) stringResource(Res.string.looking, (s.analysed + 1).coerceAtMost(s.items.size), s.items.size)
            else stringResource(Res.string.using, s.used.size, s.items.size)
            // Counting up while looking is too quick to roll.
            val before = remember { HashMap<Int, String>() }
            val key = if (looking) -1 else s.used.size
            before[key] = line
            Rolling(key, Modifier.weight(1f), { a, b -> b > a }) { Text(if (it == key) line else before[it].orEmpty(), Modifier.fillMaxWidth(), LocalDesk.current.quiet, style = MaterialTheme.typography.bodyMedium) }
            QuietButton(stringResource(Res.string.add_more), pick)
        }
        ContactSheet(s.items, { s.insights[it]?.focus }, s.used, s.plan?.selection?.skipped.orEmpty(), model.frames, flight, model::toggle, Modifier.weight(1f).fillMaxWidth())
        RequestPanel(s, model)
    }
}

@Composable
private fun Empty(pick: () -> Unit, modifier: Modifier) {
    val desk = LocalDesk.current
    Column(modifier.padding(horizontal = 20.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // A blank strip of film: this is where the pictures will lie.
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            Column(Modifier.widthIn(max = 420.dp).background(desk.film).padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(3) { Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { repeat(4) { Box(Modifier.weight(1f).aspectRatio(1f).background(desk.table)) } } }
            }
        }
        Text(stringResource(Res.string.empty_title), style = MaterialTheme.typography.displaySmall)
        Text(stringResource(Res.string.empty_body), Modifier.widthIn(max = 520.dp), desk.quiet, style = MaterialTheme.typography.bodyLarge)
        MainButton(stringResource(Res.string.pick), pick, Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp))
    }
}

@Composable
private fun RequestPanel(s: StudioState, model: StudioModel) {
    val desk = LocalDesk.current
    val keyboard = LocalFocusManager.current
    // The field owns its text. Waiting for it to come back through the app state would lose letters on a busy phone.
    var text by remember { mutableStateOf(s.request) }
    val feel = LocalFeel.current
    val go = { keyboard.clearFocus(); feel.press(); model.makePosts() }
    Column(Modifier.fillMaxWidth().background(desk.panel).imePadding().navigationBarsPadding().padding(top = 14.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            text, { text = it; model.write(it) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            label = { Text(stringResource(Res.string.request_label)) },
            placeholder = { Text(stringResource(Res.string.request_hint), color = desk.quiet) },
            minLines = 1, maxLines = 4, shape = ButtonShape,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { go() }),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = desk.ink, unfocusedBorderColor = desk.line, focusedLabelColor = desk.ink, unfocusedLabelColor = desk.quiet,
                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent),
        )
        Understood(s, model)
        MainButton(stringResource(if (s.thinking) Res.string.thinking else Res.string.make), go, Modifier.fillMaxWidth().padding(horizontal = 16.dp), s.items.isNotEmpty(), if (s.thinking) Work() else null)
    }
}

/** Shows how the request was read, live. Every part can be corrected by tapping it. */
@Composable
private fun Understood(s: StudioState, model: StudioModel) {
    val b = s.brief
    val auto = stringResource(Res.string.auto)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        val mix = stringResource(Res.string.mixed)
        val kindNames = OutputKind.entries.associateWith { stringResource(it.text) }
        Setting(stringResource(Res.string.chip_output), if (b.kinds.isEmpty()) mix else b.kinds.sorted().joinToString(" + ") { kindNames.getValue(it) }, { k -> b.kinds == setOfNotNull(k) },
            listOf<Pair<OutputKind?, String>>(null to mix) + kindNames.map { it.key to it.value }, { k -> model.tweak { it.copy(kinds = setOfNotNull(k)) } })
        Setting(stringResource(Res.string.chip_shape), b.format?.label ?: auto, { it == b.format }, formatOptions(), { f -> model.tweak { it.copy(format = f) } })
        Setting(stringResource(Res.string.chip_look), stringResource(b.look.text), { it == b.look }, lookOptions(), { l -> model.tweak { it.copy(look = l) } })
        Setting(stringResource(Res.string.chip_pace), stringResource(b.pace.text), { it == b.pace }, Pace.entries.map { it to stringResource(it.text) }, { p -> model.tweak { it.copy(pace = p) } })
        Setting(stringResource(Res.string.chip_length), b.durationSec?.let { stringResource(Res.string.seconds, it) } ?: auto, { it == b.durationSec },
            listOf(7, 15, 30, 60, 90).map { it to stringResource(Res.string.seconds, it) }, { d -> model.tweak { it.copy(seconds = d) } })
    }
}
