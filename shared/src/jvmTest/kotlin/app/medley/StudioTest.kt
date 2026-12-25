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
        val px = renderer.render(page, Grade.None, lib, refs).toPixelMap()
        assertEquals(1080 to 1350, px.width to px.height)
        assertEquals(1f, px[4, 4].green, 0.01f) // white margin
        for (c in page.cells) {
            val p = px[(c.rect.centerX * 1080).toInt(), (c.rect.centerY * 1350).toInt()]
            if (c.item == "r") assertTrue(p.red > 0.98f && p.blue < 0.02f) else assertTrue(p.blue > 0.98f && p.red < 0.02f)
        }
        val mono = renderer.render(page, Grade(Look.MONO), lib, refs).toPixelMap()
        val m = mono[(page.cells[0].rect.centerX * 1080).toInt(), (page.cells[0].rect.centerY * 1350).toInt()]
        assertTrue(abs(m.red - m.green) < 0.02f && abs(m.green - m.blue) < 0.02f)
    }

    @Test fun titlesFitTheirBoxOnEveryFormat() {
        for (f in Format.entries) for (text in listOf("Hi", "Lissabon im Dezember", "Donaudampfschifffahrtsgesellschaft", "A very long title that somebody typed without thinking about it")) {
            val spec = TitleSpec(text, NRect(0.056f, 0.85f, 0.944f, 0.97f), -1, false)
            val r = renderer.title(spec, f.width.toFloat(), f.height.toFloat()).layout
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

    private suspend fun ready(names: List<String>): StudioModel {
        val m = StudioModel(desktopPlatform(DesktopLibrary(names.associateWith { noisy(it.hashCode()) }))); m.renderer = renderer
        m.add(names); m.until { it.ready && it.plan != null }; return m
    }

    @Test fun settingsShapeWhatIsMadeAndTheRequestStillWins() = runBlocking(main) {
        val m = ready((0..5).map { "p$it" })
        m.setPrefs(Prefs(Brief(kinds = setOf(OutputKind.COLLAGE), look = Look.MONO, backdrop = Backdrop.BLACK, collageItems = 3)))
        m.makePosts()
        val a = m.until { it.posts != null }.posts!!.single() as Post.Stills
        assertEquals(3, a.items.size); assertEquals(Look.MONO, a.grade.look); assertEquals(0xFF000000.toInt(), a.pages[0].backgroundArgb)
        m.backToTable(); m.write("carousel, warm"); m.makePosts()
        val b = m.until { it.posts != null }.posts!!.single()
        assertEquals(OutputKind.CAROUSEL, b.kind); assertEquals(Look.WARM, b.grade.look)
    }

    @Test fun onePostCanBeAdjustedWithoutTouchingTheOthers() = runBlocking(main) {
        val m = ready((0..7).map { "p$it" }); m.write("2 collages of 4 photos"); m.makePosts()
        val (one, two) = m.until { it.posts != null }.posts!!
        fun now() = m.state.value.posts!![0] as Post.Stills
        val layout = one.let { it as Post.Stills }.pages[0].cells.map { it.rect }
        m.shuffle(one); m.until { it.posts!![0].variant == 1 }
        val shuffled = now().pages[0].cells.map { it.rect }
        m.adjust(now(), m.state.value.briefs.getValue(one.id).copy(look = Look.VIVID, lookStrength = 0.5f)); m.until { it.posts!![0].grade == Grade(Look.VIVID, 0.5f) }
        assertEquals(shuffled, now().pages[0].cells.map { it.rect }) // colours alone keep the layout
        m.adjust(now(), m.state.value.briefs.getValue(one.id).copy(border = 0.1f)); m.until { (it.posts!![0] as Post.Stills).pages[0].cells.minOf { c -> c.rect.left } > 0.09f }
        assertEquals(two, m.state.value.posts!![1]); assertNotEquals(layout, shuffled)
        val gone = now().items[0]
        m.useInPost(now(), gone); m.until { gone !in it.posts!![0].items }
        m.useInPost(now(), gone); m.until { gone in it.posts!![0].items }
        Unit
    }

    @Test fun aPostsStyleCanBecomeTheDefault() = runBlocking(main) {
        val m = ready((0..5).map { "p$it" }); m.write("collage titled Hello, black and white"); m.makePosts()
        val p = m.until { it.posts != null }.posts!![0]
        m.keepAsDefault(p)
        val d = m.state.value.prefs.defaults
        assertEquals(Look.MONO, d.look); assertNull(d.title); assertTrue(d.kinds.isEmpty())
    }

    @Test fun settingsSurviveSavingAndDamage() {
        val p = Prefs(Brief(look = Look.FADED, movement = Movement.SHUFFLE, onScreen = 7, kinds = setOf(OutputKind.REEL)), ExportPrefs(fps = 60, hevc = true), onDeviceAi = false)
        assertEquals(p, Prefs.decode(p.encode())); assertEquals(Prefs(), Prefs.decode("{oops")); assertEquals(Prefs(), Prefs.decode(null))
        assertEquals(Prefs(ExportPrefs(fps = 60).let { Brief() }, ExportPrefs(fps = 60)), Prefs.decode("{\"export\":{\"fps\":60,\"unknown\":1},\"defaults\":{\"look\":\"NEON\"}}"))
    }

    @Test fun videosMakeAMovingCollage() = runBlocking(main) {
        val m = ready((0..10).map { "clip$it" }); m.write("collage of all my videos"); m.makePosts()
        val p = m.until { it.posts != null }.posts!!.single() as Post.Mosaic
        assertEquals(11, p.items.size); assertEquals(9, p.show.tracks.size)
    }

    @Test fun aTileNeverWaitsEmptyOnceItsThumbnailIsThere() = runBlocking(main) {
        val lib = DesktopLibrary(mapOf("clip" to noisy(1))); val ref = lib.describe(listOf("clip")).single()
        val store = app.medley.render.FrameStore(lib, this)
        val thumb = store.frame(ref, 320); withTimeout(5000) { while (thumb.value == null) delay(5) }
        assertNotNull(store.frame(ref, 640, atMs = 1234).value)
        Unit
    }
}
