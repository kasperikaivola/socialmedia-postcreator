package app.medley.engine

/** Where one picture of a post is at an instant. [radius] is a fraction of the canvas width. */
data class Landing(val item: String, val atMs: Long?, val rect: NRect, val crop: NRect, val radius: Float)

/**
 * The pictures of a post as they stand at one moment, bottom one first. Used to let the pictures travel
 * between the contact sheet and the post: they arrive exactly where the preview then draws them.
 */
object Landings {
    fun of(post: Post, timeMs: Long = 0, page: Int = 0): List<Landing> = when (post) {
        is Post.Stills -> post.pages.getOrElse(page) { post.pages[0] }.landings()
        is Post.Reel -> {
            val (index, t) = post.at(timeMs)
            val scene = post.scenes[index]
            val k = Motion.scale(scene, t)
            when (scene) {
                is Scene.Photo -> listOf(Landing(scene.item, null, NRect.Full, Motion.photoCrop(scene, t), 0f))
                is Scene.Clip -> listOf(Landing(scene.item, scene.startMs + scene.holdMs / 2, scene.window, scene.crop, 0f))
                is Scene.Spread -> scene.page.landings()
            }.map { it.copy(rect = it.rect.scaled(k)) }
        }
        is Post.Mosaic -> post.show.corners(timeMs).let { r -> post.show.frame(timeMs).filterNotNull().reversed().map { Landing(it.turn.item, it.turn.posterMs, it.rect, it.crop, r) } }
    }

    /** What lies behind the pictures at that moment: a colour, and perhaps a picture spread out of focus. */
    fun backing(post: Post, timeMs: Long = 0, page: Int = 0): Pair<Int, PageCell?> = when (post) {
        is Post.Stills -> post.pages.getOrElse(page) { post.pages[0] }.let { it.backgroundArgb to it.soft }
        is Post.Mosaic -> post.backgroundArgb to post.soft
        is Post.Reel -> when (val s = post.scenes[post.at(timeMs).first]) {
            is Scene.Spread -> s.page.backgroundArgb to s.page.soft
            is Scene.Clip -> BLACK to s.soft
            is Scene.Photo -> BLACK to null
        }
    }

    /** The words that show at that moment. */
    fun title(post: Post, timeMs: Long = 0, page: Int = 0): TitleSpec? = when (post) {
        is Post.Stills -> post.pages.getOrElse(page) { post.pages[0] }.title
        is Post.Mosaic -> post.title.takeIf { timeMs < post.titleMs }
        is Post.Reel -> post.title.takeIf { post.titleStays || post.at(timeMs).first == 0 }
    }

    private const val BLACK = 0xFF000000.toInt()

    private fun Page.landings() = cells.map { Landing(it.item, it.atMs, it.rect, it.crop, radius) }

    private fun NRect.scaled(k: Float) = if (k == 1f) this else
        NRect(0.5f + (left - 0.5f) * k, 0.5f + (top - 0.5f) * k, 0.5f + (right - 0.5f) * k, 0.5f + (bottom - 0.5f) * k)

    /** One of [count] pictures setting off one after another. Overshoot of [t] is passed on, so springs still bounce. */
    fun turn(t: Float, order: Int, count: Int, spread: Float = 0.35f): Float =
        if (count < 2) t else (t * (1 + spread) - spread * order / (count - 1)).let { if (it < 0f) 0f else if (t <= 1f && it > 1f) 1f else if (t > 1f) minOf(it, t) else it }
}
