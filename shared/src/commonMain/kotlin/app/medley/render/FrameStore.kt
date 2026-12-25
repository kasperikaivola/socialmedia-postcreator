package app.medley.render

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import app.medley.engine.MediaRef
import app.medley.platform.MediaLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Decoded frames for the screen, kept in a size-bounded LRU. Thumbnails, collage tiles and the reel
 * preview all draw from here, so a picture is decoded once per size and never on the main thread.
 *
 * Frames are handed out as [State]: the draw phase reads them, so an arriving picture repaints its
 * tile without recomposing or re-measuring anything. Main thread only.
 */
class FrameStore(private val library: MediaLibrary, private val scope: CoroutineScope, private val maxBytes: Long = 96L shl 20) {
    private data class Key(val id: String, val size: Int, val atMs: Long)
    private class Entry(val state: androidx.compose.runtime.MutableState<ImageBitmap?>, var bytes: Long = 0)

    private val entries = LinkedHashMap<Key, Entry>()
    private var total = 0L

    fun frame(item: MediaRef, size: Int, atMs: Long? = null): State<ImageBitmap?> {
        val key = Key(item.id, bucket(size), atMs ?: -1)
        entries.remove(key)?.let { entries[key] = it; return it.state } // move to the young end
        // Something of the same picture, at another size, is a better placeholder than nothing.
        val ready = if (key.size == SOFT_PX) emptyList() else entries.entries.filter { it.key.id == item.id && it.key.size != SOFT_PX && it.value.state.value != null }
        // Best is the same moment at another size; for videos, any moment still beats an empty tile.
        val standIn = (ready.lastOrNull { it.key.atMs == key.atMs } ?: ready.lastOrNull())?.value?.state?.value
        val entry = Entry(mutableStateOf(standIn))
        entries[key] = entry
        scope.launch {
            // The softening pass needs to read the pixels, so ask for a CPU-readable frame.
            val image = if (key.size == SOFT_PX) library.frame(item, SOFT_PX, atMs, forExport = true)?.let { withContext(Dispatchers.Default) { soften(it) } }
            else library.frame(item, key.size, atMs)
            if (entries[key] !== entry) return@launch
            if (image == null) { entries -= key; return@launch }
            entry.state.value = image
            entry.bytes = 4L * image.width * image.height
            total += entry.bytes
            trim(key)
        }
        return entry.state
    }

    /** Whatever is at hand of a picture, without asking for anything. */
    fun peek(id: String): ImageBitmap? = entries.entries.lastOrNull { it.key.id == id && it.key.size != SOFT_PX && it.value.state.value != null }?.value?.state?.value

    private fun trim(newest: Key) {
        val it = entries.entries.iterator()
        while (total > maxBytes && it.hasNext()) {
            val (k, e) = it.next()
            if (k == newest || e.bytes == 0L) continue
            total -= e.bytes
            it.remove() // Anything still on screen holds its own reference.
        }
    }

    fun clear() { entries.clear(); total = 0 }

    /** Few distinct sizes means more cache hits. */
    private fun bucket(px: Int) = when { px <= SOFT_PX -> SOFT_PX; px <= 320 -> 320; px <= 640 -> 640; else -> 1080 }
}
