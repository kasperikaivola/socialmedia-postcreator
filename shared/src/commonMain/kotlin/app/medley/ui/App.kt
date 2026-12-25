package app.medley.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.medley.platform.BackGesture
import app.medley.platform.Platform
import app.medley.render.StillRenderer
import app.medley.studio.StudioModel
import kotlinx.coroutines.launch

/** The whole app. Android hosts it in an activity; iOS will host it in a UIViewController. */
@Composable
fun MedleyApp(
    platform: Platform,
    /** Items handed over by another app's share menu. */
    incoming: List<String> = emptyList(),
    model: StudioModel = viewModel { StudioModel(platform) },
    onBack: BackGesture = { _, _, _ -> },
) = MedleyTheme {
    val s by model.state.collectAsStateWithLifecycle()
    val resolver = LocalFontFamilyResolver.current
    val family = displayFamily()
    val renderer = remember(resolver, family) { StillRenderer(resolver, family) }
    SideEffect { model.renderer = renderer }
    val pick = platform.ui.rememberPicker(model::add)
    val haptics = LocalHapticFeedback.current
    val feel = remember(haptics, s.prefs.vibration, s.prefs.lessMotion) { Feel(!s.prefs.lessMotion, s.prefs.vibration, haptics) }
    LaunchedEffect(incoming) { if (incoming.isNotEmpty()) model.add(incoming) }

    CompositionLocalProvider(LocalFeel provides feel) {
        val flight = remember { Flight(s.posts != null) }
        // The posts stay on screen until their pictures are back on the film.
        val last = remember { mutableStateOf(s.posts) }
        LaunchedEffect(s.posts != null) {
            if (s.posts != null) { flight.go(feel); feel.settle() } else if (last.value != null) { flight.back(feel); last.value = null }
        }
        SideEffect { if (s.posts != null) last.value = s.posts }
        val posts = s.posts ?: last.value

        // Settings are a page that slides over whatever is open, and is pulled off again by the back gesture.
        val page = remember { Animatable(0f) }
        var settings by remember { mutableStateOf(false) }
        val pageOut by remember { derivedStateOf { page.value > 0f } }
        val scope = rememberCoroutineScope()
        LaunchedEffect(settings) { if (settings) withFrameNanos { }; page.animateTo(if (settings) 1f else 0f, feel.spring(0.46f, 1f, 0.0005f)) }

        Box(Modifier.fillMaxSize().background(LocalDesk.current.table).onPlaced { flight.root = it }) {
            Box(Modifier.fillMaxSize().graphicsLayer { translationX = -0.24f * size.width * page.value }.drawWithContent { drawContent(); if (page.value > 0f) drawRect(Color.Black, alpha = 0.32f * page.value.coerceIn(0f, 1f)) }) {
                Box(Modifier.placedUnless { flight.landed || page.value >= 1f }) { TableScreen(s, model, flight, pick) { feel.press(); settings = true } }
                if (posts != null) ResultsScreen(posts, s, model, renderer, platform.ui, flight, settings, onBack) { feel.press(); settings = true }
                FlightLayer(flight, s.items, { s.insights[it]?.focus }, model.frames, renderer)
            }
            if (settings || pageOut) Box(Modifier.fillMaxSize().graphicsLayer { translationX = size.width * (1 - page.value) }) {
                SettingsScreen(s.prefs, s.cloud, model::setPrefs, model::saveCloud) { settings = false }
            }
            onBack(settings, { p -> scope.launch { if (p != null) page.snapTo(1 - 0.35f * p) else page.animateTo(1f, feel.spring(0.36f)) } }) { settings = false }
            Toast(s.notice, model::dismissNotice, Modifier.align(Alignment.TopCenter))
        }
    }
}
