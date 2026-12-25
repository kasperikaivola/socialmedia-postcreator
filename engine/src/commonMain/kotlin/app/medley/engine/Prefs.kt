package app.medley.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class VideoQuality(val bitsPerPixel: Float) { SMALL(0.10f), STANDARD(0.18f), HIGH(0.30f) }

/** How finished files are written. Does not change what a post looks like. */
@Serializable
data class ExportPrefs(
    /** Width of a vertical or square post; wide posts keep the same width. */
    val videoWidth: Int = 1080,
    val photoWidth: Int = 1080,
    val fps: Int = 30,
    val quality: VideoQuality = VideoQuality.STANDARD,
    val hevc: Boolean = false,
    val jpegQuality: Int = 95,
) {
    fun videoSize(f: Format) = size(f, videoWidth)
    fun photoSize(f: Format) = size(f, photoWidth)
    private fun size(f: Format, width: Int): Pair<Int, Int> = width / 2 * 2 to (f.height.toLong() * width / f.width / 2 * 2).toInt()

    fun bitrate(w: Int, h: Int): Int = (w.toLong() * h * fps * quality.bitsPerPixel * if (hevc) 0.65f else 1f).toInt()
}

/** Everything the user has set. Requests are read on top of [defaults]. */
@Serializable
data class Prefs(val defaults: Brief = Brief(), val export: ExportPrefs = ExportPrefs(), val onDeviceAi: Boolean = true,
    /** How the app itself behaves. */
    val vibration: Boolean = true, val lessMotion: Boolean = false) {
    fun encode(): String = json.encodeToString(this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = false }

        /** Settings written by another version load as far as they are understood; damaged ones start fresh. */
        fun decode(text: String?): Prefs = text?.let { runCatching { json.decodeFromString<Prefs>(it) }.getOrNull() } ?: Prefs()
    }
}
