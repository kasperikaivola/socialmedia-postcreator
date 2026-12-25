package app.medley.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.medley.resources.*
import app.medley.studio.Notice
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** A short message that drops in from the upper edge and goes back up. Good news gets a tick, drawn by hand. */
@Composable
fun Toast(notice: Notice?, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val desk = LocalDesk.current
    val feel = LocalFeel.current
    var shown by remember { mutableStateOf<Notice?>(null) }
    val y = remember { Animatable(0f) }
    val tick = remember { Animatable(0f) }
    LaunchedEffect(notice) {
        if (notice == null) { y.animateTo(0f, feel.spring(0.34f)); shown = null; return@LaunchedEffect }
        shown = notice
        val good = notice == Notice.SAVED || notice == Notice.DEFAULTS_SAVED
        if (good) feel.success() else feel.failure()
        tick.snapTo(0f)
        launch { delay(180); tick.animateTo(1f, feel.spring(0.55f)) }
        y.animateTo(1f, feel.spring(0.45f, 0.68f))
        delay(if (good) 2200 else 5200)
        onDone()
    }
    val n = shown ?: return
    val top = WindowInsets.safeDrawing.getTop(LocalDensity.current)
    val text = stringResource(when (n) {
        Notice.DEFAULTS_SAVED -> Res.string.notice_defaults; Notice.SAVED -> Res.string.notice_saved; Notice.SAVE_FAILED -> Res.string.notice_save_failed; Notice.UNREADABLE -> Res.string.notice_unreadable
    })
    Row(
        modifier.graphicsLayer { translationY = top + 8.dp.toPx() - (1 - y.value) * (size.height + top + 24.dp.toPx()) }.padding(horizontal = 16.dp).widthIn(max = 480.dp)
            .shadow(8.dp, ButtonShape).background(desk.ink).padding(horizontal = 16.dp, vertical = 14.dp).semantics { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        if (n == Notice.SAVED || n == Notice.DEFAULTS_SAVED) Canvas(Modifier.size(18.dp)) { drawCheck(desk.panel, tick.value) }
        Text(text, color = desk.panel, style = MaterialTheme.typography.bodyMedium)
    }
}
