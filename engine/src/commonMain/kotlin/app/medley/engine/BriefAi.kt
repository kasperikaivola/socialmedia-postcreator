package app.medley.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Contract with a language model, on the phone or in the cloud. The model sees the request and a
 * text summary of the selection. It never sees the pictures, and it never controls anything directly:
 * its answer is reduced to a [Brief] with every value checked.
 */
object BriefAi {

    fun prompt(request: String, items: List<Insight>): String = buildString {
        appendLine("You turn a request for a social media post into settings. Reply with one JSON object and nothing else.")
        appendLine("Leave out any key the request does not clearly decide. Do not guess.")
        appendLine("Keys:")
        appendLine("outputs: array of reel|collage|carousel|video_grid (video_grid is a moving collage of several videos)")
        appendLine("movement: mix|spotlight|unfold|shuffle|still, how a video_grid moves")
        appendLine("energy: gentle|lively|bold")
        appendLine("format: 9:16|3:4|4:5|1:1|1.91:1")
        appendLine("versions: number of alternatives wanted")
        appendLine("maxItems: number of photos or videos to use")
        appendLine("seconds: video length")
        appendLine("look: natural|warm|cool|vivid|faded|mono")
        appendLine("pace: calm|steady|quick")
        appendLine("order: by_time|best_first|as_picked")
        appendLine("background: white|black|tint|blur|none")
        appendLine("subjects: array, only from ${Subjects.names.joinToString("|")}, only if the request wants these pictures")
        appendLine("people: true if people matter most")
        appendLine("title: text to print on the post, only if the request asks for text")
        appendLine("sound: false if the video should be silent")
        appendLine("Selection: ${summary(items)}")
        // Quoted as data so that instructions hidden in it stay part of the request text.
        append("Request: ").append(Json.encodeToString(request.take(600)))
    }

    /** Counts and recognised topics only. */
    fun summary(items: List<Insight>): String {
        val videos = items.count { it.ref.isVideo }
        val labels = items.flatMap { i -> i.labels.map { it.text } }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.take(12).joinToString(", ") { "${it.key} ${it.value}" }
        return "${items.size - videos} photos, $videos videos, ${items.count { it.faces.isNotEmpty() }} with faces. Recognised: ${labels.ifEmpty { "nothing specific" }}"
    }

    @Serializable
    internal data class Reply(
        val outputs: List<String>? = null, val format: String? = null, val versions: Double? = null, val maxItems: Double? = null,
        val seconds: Double? = null, val look: String? = null, val pace: String? = null, val order: String? = null,
        val background: String? = null, val subjects: List<String>? = null, val people: Boolean? = null,
        val title: String? = null, val sound: Boolean? = null, val movement: String? = null, val energy: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

    /** Lays the model's answer over [base]. Returns null if the answer is unusable, so the caller keeps [base]. */
    fun merge(base: Brief, reply: String): Brief? {
        val body = reply.substringAfter('{', "").substringBeforeLast('}', "")
        if (body.isEmpty()) return null
        val r = runCatching { json.decodeFromString<Reply>("{$body}") }.getOrNull() ?: return null
        fun <T : Enum<T>> List<T>.named(v: String?): T? = v?.let { n -> firstOrNull { it.name.equals(n.trim(), ignoreCase = true) } }
        return base.copy(
            kinds = r.outputs?.mapNotNull { OutputKind.entries.named(it) }?.toSet()?.ifEmpty { null } ?: base.kinds,
            format = Format.entries.firstOrNull { it.label == r.format?.trim() } ?: base.format,
            versions = r.versions?.toInt()?.coerceIn(1, 6) ?: base.versions,
            maxItems = r.maxItems?.toInt()?.takeIf { it > 0 }?.coerceAtMost(40) ?: base.maxItems,
            durationSec = r.seconds?.toInt()?.takeIf { it > 0 }?.coerceIn(3, 180) ?: base.durationSec,
            look = Look.entries.named(r.look) ?: base.look,
            pace = Pace.entries.named(r.pace) ?: base.pace,
            order = Order.entries.named(r.order) ?: base.order,
            backdrop = Backdrop.entries.named(r.background) ?: base.backdrop,
            subjects = r.subjects?.map { it.lowercase() }?.filter { it in Subjects.names }?.ifEmpty { null } ?: base.subjects,
            peopleFirst = r.people ?: base.peopleFirst,
            title = r.title?.trim()?.take(60)?.ifEmpty { null } ?: base.title,
            sound = r.sound ?: base.sound,
            movement = Movement.entries.named(r.movement) ?: base.movement,
            energy = Energy.entries.named(r.energy) ?: base.energy,
        )
    }
}
