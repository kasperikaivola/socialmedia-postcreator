package app.medley

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import app.medley.engine.*
import app.medley.platform.LanguageModel
import app.medley.platform.OutputFile
import app.medley.platform.RenderState
import app.medley.render.StillRenderer
import app.medley.studio.Notice
import app.medley.studio.StudioModel
import app.medley.studio.StudioState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.awt.Color
import java.awt.image.BufferedImage
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class StudioTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    @BeforeTest fun up() = Dispatchers.setMain(main)
    @AfterTest fun down() { Dispatchers.resetMain(); main.close() }

    private fun solid(c: Color, w: Int = 900, h: Int = 1200) = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).also { it.createGraphics().apply { color = c; fillRect(0, 0, w, h); dispose() } }
    private fun noisy(seed: Int, w: Int = 600, h: Int = 800) = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).also { b ->
        val r = Random(seed); val g = b.createGraphics(); repeat(60) { g.color = Color(r.nextInt(256), r.nextInt(256), r.nextInt(256)); g.fillRect(r.nextInt(w), r.nextInt(h), r.nextInt(200), r.nextInt(200)) }; g.dispose() }
    // On desktop, text support registers itself when the first scene is created.
    init { ImageComposeScene(1, 1) {}.close() }
    private val renderer = StillRenderer(createFontFamilyResolver(), FontFamily.Default)
    private suspend fun StudioModel.until(test: (StudioState) -> Boolean) = withTimeout(20_000) { state.first(test) }

    @Test fun exportHasTheRightSizeAndColours() = runBlocking {
        val lib = DesktopLibrary(mapOf("r" to solid(Color.RED), "b" to solid(Color.BLUE)))
        val refs = lib.describe(listOf("r", "b")).associateBy { it.id }
        val post = Planner.plan(refs.values.map { lib.inspect(it) }, Brief(setOf(OutputKind.COLLAGE), backdrop = Backdrop.WHITE)).posts[0] as Post.Stills
        val page = post.pages[0]
        val px = renderer.render(page, Look.NATURAL, lib, refs).toPixelMap()
        assertEquals(1080 to 1350, px.width to px.height)
        assertEquals(1f, px[4, 4].green, 0.01f) // white margin
        for (c in page.cells) {
            val p = px[(c.rect.centerX * 1080).toInt(), (c.rect.centerY * 1350).toInt()]
            if (c.item == "r") assertTrue(p.red > 0.98f && p.blue < 0.02f) else assertTrue(p.blue > 0.98f && p.red < 0.02f)
        }
        val mono = renderer.render(page, Look.MONO, lib, refs).toPixelMap()
        val m = mono[(page.cells[0].rect.centerX * 1080).toInt(), (page.cells[0].rect.centerY * 1350).toInt()]
        assertTrue(abs(m.red - m.green) < 0.02f && abs(m.green - m.blue) < 0.02f)
    }

    @Test fun titlesFitTheirBoxOnEveryFormat() {
        for (f in Format.entries) for (text in listOf("Hi", "Lissabon im Dezember", "Donaudampfschifffahrtsgesellschaft", "A very long title that somebody typed without thinking about it")) {
            val spec = TitleSpec(text, NRect(0.056f, 0.85f, 0.944f, 0.97f), -1, false)
            val r = renderer.title(spec, f.width.toFloat(), f.height.toFloat())
            assertTrue(r.size.width <= spec.rect.width * f.width + 1 && r.lineCount <= 2, "$f $text")
        }
    }

    @Test fun fromPickingToSaving() = runBlocking(main) {
        val out = RecordingOutbox()
        val m = StudioModel(desktopPlatform(DesktopLibrary((0..7).associate { "p$it" to noisy(it) }), out)); m.renderer = renderer
        m.add((0..7).map { "p$it" } + "missing")
        m.until { it.ready && it.plan != null }
        assertEquals(Notice.UNREADABLE, m.state.value.notice); m.dismissNotice()
        m.write("2 collages of 4 photos"); m.makePosts()
        val posts = m.until { it.posts != null }.posts!!
        assertEquals(2, posts.size)
        m.save(posts[0]); m.until { it.notice == Notice.SAVED }
        assertEquals(1, out.saved.size); assertFalse(m.state.value.saving)
        m.shuffle(posts[0]); m.until { it.posts!![0].variant == posts[0].variant + 1 }
        m.backToTable(); assertNull(m.state.value.posts)
    }

    @Test fun tappingOverridesTheSelection() = runBlocking(main) {
        val m = StudioModel(desktopPlatform(DesktopLibrary((0..4).associate { "p$it" to noisy(it) })))
        m.add((0..4).map { "p$it" }); m.until { it.ready && it.used.size == 5 }
        m.toggle("p2"); m.until { "p2" !in it.used }
        m.toggle("p2"); m.until { "p2" in it.used }
        Unit
    }

    @Test fun videoSaveWaitsForTheRenderAndReportsFailure() = runBlocking(main) {
        fun model(r: RenderState, o: RecordingOutbox) = StudioModel(desktopPlatform(DesktopLibrary((0..4).associate { "p$it" to noisy(it) }), o, video = r)).also { it.renderer = renderer }
        val good = RecordingOutbox(); val m = model(RenderState.Done(OutputFile("x.mp4", true)), good)
        m.add((0..4).map { "p$it" }); m.write("reel"); m.makePosts(); m.save(m.until { it.posts != null }.posts!![0]); m.until { it.notice == Notice.SAVED }
        assertEquals("x.mp4", good.saved.single().path)
        val bad = RecordingOutbox(); val n = model(RenderState.Failed("no encoder"), bad)
        n.add((0..4).map { "p$it" }); n.write("reel"); n.makePosts(); n.save(n.until { it.posts != null }.posts!![0]); n.until { it.notice == Notice.SAVE_FAILED }
        assertTrue(bad.saved.isEmpty() && !n.state.value.saving)
    }

    @Test fun languageModelImprovesTheReadingButCannotBreakIt() = runBlocking(main) {
        suspend fun posts(answer: suspend () -> String?): List<Post> {
            val lm = object : LanguageModel { override suspend fun isAvailable() = true; override suspend fun reply(prompt: String) = answer() }
            val m = StudioModel(desktopPlatform(DesktopLibrary((0..5).associate { "p$it" to noisy(it) }), model = lm))
            m.add((0..5).map { "p$it" }); m.write("something nice to swipe through, collage"); m.makePosts()
            return m.until { it.posts != null }.posts!!
        }
        assertEquals(OutputKind.CAROUSEL, posts { "{\"outputs\":[\"carousel\"]}" }.single().kind)
        assertTrue(posts { null }.isNotEmpty())
    }
}
