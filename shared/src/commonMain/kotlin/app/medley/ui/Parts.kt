package app.medley.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.medley.engine.Format
import app.medley.engine.Look
import app.medley.engine.OutputKind
import app.medley.engine.Pace
import app.medley.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun MainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) = Button(
    onClick, modifier.heightIn(min = 52.dp), enabled, ButtonShape,
    colors = ButtonDefaults.buttonColors(disabledContainerColor = LocalDesk.current.line, disabledContentColor = LocalDesk.current.quiet),
) { Text(text, style = MaterialTheme.typography.labelLarge) }

@Composable
fun SideButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) = OutlinedButton(
    onClick, modifier.heightIn(min = 52.dp), enabled, ButtonShape,
    colors = ButtonDefaults.outlinedButtonColors(contentColor = LocalDesk.current.ink), border = BorderStroke(1.dp, LocalDesk.current.line),
) { Text(text, style = MaterialTheme.typography.labelLarge) }

@Composable
fun SmallButton(text: String, onClick: () -> Unit) = OutlinedButton({ onClick() }, Modifier.heightIn(min = 44.dp), shape = ButtonShape, border = BorderStroke(1.dp, LocalDesk.current.line),
    colors = ButtonDefaults.outlinedButtonColors(contentColor = LocalDesk.current.ink), contentPadding = PaddingValues(horizontal = 14.dp)) { Text(text, style = MaterialTheme.typography.labelLarge) }

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) = TextButton(
    onClick, modifier.heightIn(min = 48.dp), shape = ButtonShape, contentPadding = PaddingValues(horizontal = 12.dp),
) { Text(text, style = MaterialTheme.typography.labelLarge, color = LocalDesk.current.ink) }

/** A setting shown as "name value"; tapping it opens the choices. */
@Composable
fun <T> Setting(name: String, value: String, options: List<Pair<T, String>>, onPick: (T) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton({ open = true }, Modifier.heightIn(min = 44.dp), shape = ButtonShape, border = BorderStroke(1.dp, LocalDesk.current.line), colors = ButtonDefaults.outlinedButtonColors(contentColor = LocalDesk.current.ink), contentPadding = PaddingValues(horizontal = 14.dp)) {
            Text(buildAnnotatedString {
                withStyle(SpanStyle(color = LocalDesk.current.quiet)) { append(name); append("  ") }
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(value) }
            }, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { (v, label) -> DropdownMenuItem({ Text(label, style = MaterialTheme.typography.bodyLarge) }, { open = false; onPick(v) }) }
        }
    }
}

val OutputKind.text: StringResource get() = when (this) {
    OutputKind.REEL -> Res.string.kind_reel; OutputKind.COLLAGE -> Res.string.kind_collage
    OutputKind.CAROUSEL -> Res.string.kind_carousel; OutputKind.VIDEO_GRID -> Res.string.kind_grid
}
val Look.text: StringResource get() = when (this) {
    Look.NATURAL -> Res.string.look_natural; Look.WARM -> Res.string.look_warm; Look.COOL -> Res.string.look_cool
    Look.VIVID -> Res.string.look_vivid; Look.FADED -> Res.string.look_faded; Look.MONO -> Res.string.look_mono
}
val Pace.text: StringResource get() = when (this) {
    Pace.CALM -> Res.string.pace_calm; Pace.STEADY -> Res.string.pace_steady; Pace.QUICK -> Res.string.pace_quick
}
val Format.text: StringResource get() = when (this) {
    Format.STORY -> Res.string.shape_story; Format.TALL -> Res.string.shape_tall; Format.PORTRAIT -> Res.string.shape_portrait
    Format.SQUARE -> Res.string.shape_square; Format.WIDE -> Res.string.shape_wide
}

@Composable
fun lookOptions() = Look.entries.map { it to stringResource(it.text) }

@Composable
fun formatOptions() = Format.entries.map { it to stringResource(it.text) }
