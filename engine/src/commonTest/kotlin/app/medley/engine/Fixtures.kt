package app.medley.engine

import kotlin.random.Random

fun stats(sharp: Float = 0.7f, hash: Long = Random.nextLong(), focus: NRect = NRect(0.35f, 0.3f, 0.65f, 0.7f)) =
    PixelStats(sharp, 0.8f, 0.5f, hash, 0xFF4080C0.toInt(), focus)

fun photo(id: String, w: Int = 3000, h: Int = 4000, sharp: Float = 0.7f, hash: Long = id.hashCode() * -7046029254386353131L, at: Long? = null,
          faces: List<Face> = emptyList(), labels: List<String> = emptyList()) =
    Insight(MediaRef(id, MediaKind.PHOTO, w, h, takenAtMs = at), stats(sharp, hash), faces, labels.map { Label(it, 0.9f) })

fun video(id: String, w: Int = 1080, h: Int = 1920, ms: Long = 20_000, at: Long? = null) =
    Insight(MediaRef(id, MediaKind.VIDEO, w, h, ms, at), stats(hash = id.hashCode() * -7046029254386353131L),
        moments = listOf(Moment(4000, 9000, 0.9f), Moment(12_000, 17_000, 0.8f)).filter { it.endMs <= ms }.ifEmpty { listOf(Moment(0, ms, 0.5f)) })
