package app.medley.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import androidx.compose.animation.core.spring as physicalSpring

/**
 * How the app moves and what it feels like under the finger. Three rules hold everywhere:
 *
 * - Something that exists before and after a change travels between its two places.
 * - Something that is new comes from behind an edge or out of the thing that was touched. It does not fade in,
 *   except pictures that had to be loaded first.
 * - Everything runs on springs, so it can be caught and turned around at any moment and keeps its speed.
 *
 * Android's own "remove animations" switch is respected by Compose; [moves] is the app's own switch on top.
 */
@Stable
class Feel(val moves: Boolean, private val vibrates: Boolean, private val haptics: HapticFeedback?) {
    /** [response] is the time of one swing in seconds: smaller is snappier. [damping] 1 stops dead, less bounces. */
    fun <T> spring(response: Float, damping: Float = 1f, threshold: T? = null): FiniteAnimationSpec<T> {
        if (!moves) return snap()
        val rate = 2 * PI.toFloat() / response
        return physicalSpring(damping, rate * rate, threshold)
    }

    private fun buzz(type: HapticFeedbackType) { if (vibrates) haptics?.performHapticFeedback(type) }

    fun tick() = buzz(HapticFeedbackType.SegmentTick)
    fun fineTick() = buzz(HapticFeedbackType.SegmentFrequentTick)
    fun press() = buzz(HapticFeedbackType.ContextClick)
    fun flip(on: Boolean) = buzz(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
    fun lift() = buzz(HapticFeedbackType.LongPress)
    fun settle() = buzz(HapticFeedbackType.GestureEnd)
    fun success() = buzz(HapticFeedbackType.Confirm)
    fun failure() = buzz(HapticFeedbackType.Reject)
}

val LocalFeel = staticCompositionLocalOf { Feel(moves = true, vibrates = false, haptics = null) }

/** Gives way under the finger and springs back. A very short tap is still seen to go down first. */
@Composable
fun Modifier.squish(source: InteractionSource, depth: Float = 0.955f): Modifier {
    val feel = LocalFeel.current
    val size = remember { Animatable(1f) }
    LaunchedEffect(source, feel) {
        if (!feel.moves) return@LaunchedEffect
        var going: Job? = null
        source.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> { going?.cancel(); going = launch { size.animateTo(depth, feel.spring(0.15f)) } }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    val down = going
                    going = launch { if (size.value > (1 + depth) / 2) down?.join() else down?.cancel(); size.animateTo(1f, feel.spring(0.36f, 0.5f)) }
                }
            }
        }
    }
    return graphicsLayer { scaleX = size.value; scaleY = size.value }
}

/** Text whose changes roll through: the new line pushes the old one out. [up] is the way it rolls. */
@Composable
fun <T> Rolling(value: T, modifier: Modifier = Modifier, up: (T, T) -> Boolean = { _, _ -> true }, contentAlignment: Alignment = Alignment.CenterStart, content: @Composable (T) -> Unit) {
    val feel = LocalFeel.current
    AnimatedContent(value, modifier, {
        val way = if (up(initialState, targetState)) 1 else -1
        slideInVertically(feel.spring(0.34f, 0.86f)) { it * way } togetherWith slideOutVertically(feel.spring(0.3f)) { -it * way } using SizeTransform(clip = true) { _, _ -> feel.spring(0.34f) }
    }, contentAlignment) { content(it) }
}

/** Something that is only sometimes there: an edge moves aside and uncovers it. */
@Composable
fun Appear(visible: Boolean, content: @Composable () -> Unit) {
    val feel = LocalFeel.current
    AnimatedVisibility(visible, enter = expandVertically(feel.spring(0.4f, 0.92f), Alignment.Top), exit = shrinkVertically(feel.spring(0.3f), Alignment.Top)) { Column { content() } }
}

/** The part of a movement between [from] and [to], as 0 to 1. */
fun phase(t: Float, from: Float, to: Float): Float = ((t - from) / (to - from)).coerceIn(0f, 1f)

/** Keeps its state but takes no part in drawing, touch or accessibility while [hidden]. */
fun Modifier.placedUnless(hidden: () -> Boolean) = layout { m, c -> val p = m.measure(c); layout(p.width, p.height) { if (!hidden()) p.place(0, 0) } }
