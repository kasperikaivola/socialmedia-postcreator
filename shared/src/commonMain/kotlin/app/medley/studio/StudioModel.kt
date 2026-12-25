package app.medley.studio

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.medley.engine.Brief
import app.medley.engine.BriefAi
import app.medley.engine.BriefParser
import app.medley.engine.Curator
import app.medley.engine.Format
import app.medley.engine.Insight
import app.medley.engine.Grade
import app.medley.engine.Look
import app.medley.engine.Prefs
import app.medley.engine.MediaRef
import app.medley.engine.OutputKind
import app.medley.engine.Pace
import app.medley.engine.Plan
import app.medley.engine.Planner
import app.medley.engine.Post
import app.medley.engine.Skip
import app.medley.platform.CloudSettings
import app.medley.platform.OutputFile
import app.medley.platform.Platform
import app.medley.platform.RenderState
import app.medley.render.FrameStore
import app.medley.render.StillRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Settings the user changed by hand. They win over anything read from the text. */
@Immutable
data class Tweaks(
    val kinds: Set<OutputKind>? = null, val format: Format? = null, val look: Look? = null, val pace: Pace? = null, val seconds: Int? = null,
) {
    fun over(b: Brief) = b.copy(kinds = kinds ?: b.kinds, format = format ?: b.format, look = look ?: b.look, pace = pace ?: b.pace, durationSec = seconds ?: b.durationSec)
}

enum class Notice { DEFAULTS_SAVED, SAVED, SAVE_FAILED, UNREADABLE }

@Immutable
data class StudioState(
    val items: List<MediaRef> = emptyList(),
    val insights: Map<String, Insight> = emptyMap(),
    val request: String = "",
    val tweaks: Tweaks = Tweaks(),
    /** What the app understood, from the text and the tweaks. */
    val brief: Brief = Brief(),
    val keep: Set<String> = emptySet(),
    val drop: Set<String> = emptySet(),
    /** Kept up to date while the user types, so making the posts takes no time at all. */
    val plan: Plan? = null,
    val thinking: Boolean = false,
    /** Non-null once the user has moved on to the results. */
    val posts: List<Post>? = null,
    val renders: Map<String, RenderState> = emptyMap(),
    val saving: Boolean = false,
    val notice: Notice? = null,
    val cloud: CloudSettings = CloudSettings(),
    val prefs: Prefs = Prefs(),
    /** Every post keeps the settings it was made with, so each can be adjusted on its own. */
    val briefs: Map<String, Brief> = emptyMap(),
) {
    val analysed get() = insights.size
    val ready get() = items.isNotEmpty() && insights.size == items.size
    val used: Set<String> = plan?.selection?.picked?.mapTo(HashSet()) { it.id } ?: emptySet()
    fun skipped(why: Skip) = plan?.selection?.skipped?.count { it.value == why } ?: 0
}

class StudioModel(private val platform: Platform) : ViewModel() {
    private val _state = MutableStateFlow(platform.settings.loadPrefs().let { StudioState(cloud = platform.settings.loadCloud(), prefs = it, brief = it.defaults) })
    val state: StateFlow<StudioState> = _state.asStateFlow()

    val frames = FrameStore(platform.library, viewModelScope)

    /** Set by the UI, which owns fonts. */
    var renderer: StillRenderer? = null

    private val analysisSlots = Semaphore(3)
    private var renderJob: Job? = null
    private var renderId: String? = null
    private var deliverJob: Job? = null

    /** The last request a language model has already read, with its answer. */
    private var refined: Pair<String, Brief>? = null

    private data class PlanInput(val insights: Map<String, Insight>, val order: List<String>, val brief: Brief, val keep: Set<String>, val drop: Set<String>)

    init {
        viewModelScope.launch {
            @OptIn(FlowPreview::class)
            _state.map { PlanInput(it.insights, it.items.map(MediaRef::id), it.brief, it.keep, it.drop) }
                .distinctUntilChanged()
                .debounce(90)
                .collectLatest { input -> val plan = makePlan(input); _state.update { it.copy(plan = plan) } }
        }
    }

    private suspend fun makePlan(p: PlanInput): Plan? = withContext(Dispatchers.Default) {
        val list = p.order.mapNotNull { p.insights[it] }
        if (list.isEmpty()) null else Planner.plan(list, p.brief, Curator.Overrides(p.keep, p.drop), platform.limits())
    }

    // Table

    fun add(ids: List<String>) {
        val fresh = ids.filter { id -> _state.value.items.none { it.id == id } }
        if (fresh.isEmpty()) return
        if (_state.value.prefs.onDeviceAi) onDevice.start()
        viewModelScope.launch {
            val refs = platform.library.describe(fresh)
            _state.update { s ->
                val known = s.items.mapTo(HashSet()) { it.id }
                s.copy(items = s.items + refs.filter { it.id !in known }, notice = if (refs.size < fresh.size) Notice.UNREADABLE else s.notice)
            }
            refs.forEach { ref ->
                launch {
                    val insight = analysisSlots.withPermit { platform.library.inspect(ref) }
                    _state.update { s -> if (s.items.any { it.id == ref.id }) s.copy(insights = s.insights + (ref.id to insight)) else s }
                }
            }
        }
    }

    fun startOver() {
        deliverJob?.cancel(); stopRender()
        frames.clear()
        _state.update { StudioState(cloud = it.cloud, prefs = it.prefs, brief = it.prefs.defaults) }
    }

    /** Tap on a picture: use it if it was left out, leave it out if it was used. */
    fun toggle(id: String) = _state.update { s ->
        val used = id in s.used
        s.copy(keep = if (used) s.keep - id else s.keep + id, drop = if (used) s.drop + id else s.drop - id)
    }

    fun write(text: String) = _state.update { it.copy(request = text, brief = it.tweaks.over(read(text))) }

    fun tweak(change: (Tweaks) -> Tweaks) = _state.update { s -> val t = change(s.tweaks); s.copy(tweaks = t, brief = t.over(read(s.request))) }

    private fun read(text: String) = refined?.takeIf { it.first == text.trim() }?.second ?: BriefParser.parse(text, _state.value.prefs.defaults)

    // Results

    fun makePosts() {
        if (_state.value.thinking) return
        viewModelScope.launch {
            _state.update { it.copy(thinking = true) }
            state.first { it.ready || it.items.isEmpty() }
            refineRequest()
            val s = _state.value
            val plan = makePlan(PlanInput(s.insights, s.items.map(MediaRef::id), s.brief, s.keep, s.drop))
            _state.update { it.copy(thinking = false, plan = plan, posts = plan?.posts?.ifEmpty { null }, renders = emptyMap(), briefs = plan?.posts.orEmpty().associate { p -> p.id to plan!!.brief }) }
        }
    }

    /** Some phones take seconds to say whether they have a model of their own, so they are asked as soon as pictures arrive. */
    private val onDevice = viewModelScope.async(start = CoroutineStart.LAZY) { platform.onDeviceModel.isAvailable() }

    /** Lets a language model read the request, if there is one. The rule-based reading stands if it fails or is slow. */
    private suspend fun refineRequest() {
        val s = _state.value
        val text = s.request.trim()
        if (text.isEmpty() || refined?.first == text) return
        val prompt = BriefAi.prompt(text, s.insights.values.toList())
        val better = withTimeoutOrNull(8_000) {
            // The cloud model is opt-in, so whoever switched it on wants it used.
            val model = platform.cloudModel.takeIf { s.cloud.isComplete && it.isAvailable() }
                ?: platform.onDeviceModel.takeIf { s.prefs.onDeviceAi && withTimeoutOrNull(400) { onDevice.await() } == true }
            model?.reply(prompt)?.let { BriefAi.merge(BriefParser.parse(text, s.prefs.defaults), it) }
        } ?: return
        refined = text to better
        _state.update { it.copy(brief = it.tweaks.over(better)) }
    }

    fun backToTable() {
        deliverJob?.cancel(); stopRender()
        _state.update { it.copy(posts = null, renders = emptyMap(), saving = false) }
    }

    fun shuffle(post: Post) = replace(post) { p, s -> Planner.remake(p, s.insights, s.briefOf(p), p.variant + 1, platform.limits()) }

    /** Changes how one post is made. [items] also changes which pictures it uses. */
    fun adjust(post: Post, brief: Brief, items: List<String>? = null) {
        _state.update { it.copy(briefs = it.briefs + (post.id to brief)) }
        replace(post) { p, s ->
            val latest = s.briefOf(p)
            if (items == null && latest.copy(look = p.grade.look, lookStrength = p.grade.strength) == made[p.id]) p.withGrade(latest.grade)
            else Planner.remake(p, s.insights, latest, p.variant, platform.limits(), items ?: p.items)
        }
    }

    /** Settings each post was last built from; a change of colours alone needs no new layout. */
    private val made = HashMap<String, Brief>()

    private fun StudioState.briefOf(p: Post) = briefs[p.id] ?: brief

    /** Adds or removes one picture, unless it is the last one. */
    fun useInPost(post: Post, id: String) {
        val order = _state.value.items.map { it.id }
        val next = if (id in post.items) post.items - id else (post.items + id).sortedBy { order.indexOf(it) }
        if (next.isNotEmpty()) adjust(post, _state.value.briefOf(post), next)
    }

    fun swap(post: Post.Stills, page: Int, a: Int, b: Int) = replace(post) { p, s -> Planner.swap(p as Post.Stills, page, a, b, s.insights) }

    private fun Post.withGrade(g: Grade): Post = when (this) {
        is Post.Stills -> copy(grade = g); is Post.Reel -> copy(grade = g); is Post.Mosaic -> copy(grade = g)
    }

    private var changing: Job? = null

    private fun replace(post: Post, change: (Post, StudioState) -> Post) {
        if (renderId == post.id) stopRender()
        val before = changing
        changing = viewModelScope.launch {
            // One after the other, so quick taps build on each other.
            before?.join()
            val s = _state.value
            val current = s.posts?.firstOrNull { it.id == post.id } ?: return@launch
            val next = withContext(Dispatchers.Default) { change(current, s) }
            made[next.id] = s.briefOf(next).copy(look = next.grade.look, lookStrength = next.grade.strength)
            _state.update { it.copy(posts = it.posts?.map { p -> if (p.id == next.id) next else p }, renders = if (next == current) it.renders else it.renders - next.id) }
        }
    }

    /** Starts producing the real video for the post on screen. Only one runs at a time. */
    fun show(post: Post) {
        // Swiping on while a video is being saved must not cancel that video.
        if (_state.value.saving && renderId != null && renderId != post.id) return
        if (post is Post.Stills) { stopRender(); return }
        val existing = _state.value.renders[post.id]
        if (existing is RenderState.Done || existing is RenderState.Failed || (renderId == post.id && renderJob?.isActive == true)) return
        stopRender()
        val r = renderer ?: return
        renderId = post.id
        renderJob = viewModelScope.launch {
            val refs = _state.value.items.associateBy { it.id }
            platform.videos.render(post, refs, r.source(platform.library, refs), _state.value.prefs.export)
                .catch { if (it is CancellationException) throw it; emit(RenderState.Failed(it.message ?: "Unknown error")) }
                .collect { st -> _state.update { it.copy(renders = it.renders + (post.id to st)) } }
        }
    }

    fun retry(post: Post) { _state.update { it.copy(renders = it.renders - post.id) }; show(post) }

    private fun stopRender() {
        val id = renderId ?: return
        renderJob?.cancel(); renderJob = null; renderId = null
        _state.update { if (it.renders[id] is RenderState.Working) it.copy(renders = it.renders - id) else it }
    }

    fun save(post: Post) = deliver(post) { platform.outbox.saveToGallery(it); Notice.SAVED }

    fun share(post: Post) = deliver(post) { platform.outbox.share(it); null }

    private fun deliver(post: Post, action: suspend (List<OutputFile>) -> Notice?) {
        if (_state.value.saving) return
        _state.update { it.copy(saving = true) }
        deliverJob = viewModelScope.launch {
            val notice = try {
                action(files(post))
            } catch (e: CancellationException) { throw e } catch (e: Exception) { Notice.SAVE_FAILED }
            _state.update { it.copy(saving = false, notice = notice) }
        }
    }

    private suspend fun files(post: Post): List<OutputFile> = when (post) {
        is Post.Stills -> {
            val refs = _state.value.items.associateBy { it.id }
            val r = checkNotNull(renderer)
            val export = _state.value.prefs.export
            val (w, h) = export.photoSize(post.format)
            val two = Semaphore(2) // Enough to keep both big cores busy without holding many canvases.
            withContext(Dispatchers.Default) {
                post.pages.mapIndexed { i, page ->
                    async { two.withPermit { platform.outbox.writeImage(r.render(page, post.grade, platform.library, refs, w, h), "${post.id}-${i + 1}", export.jpegQuality) } }
                }.awaitAll()
            }
        }
        else -> {
            show(post)
            when (val s = state.map { it.renders[post.id] }.first { it is RenderState.Done || it is RenderState.Failed }) {
                is RenderState.Done -> listOf(s.file)
                else -> error((s as RenderState.Failed).reason)
            }
        }
    }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    /** Applies at once: to the next posts, and to how current ones are exported. */
    fun setPrefs(p: Prefs) {
        platform.settings.savePrefs(p)
        refined = null
        val exportChanged = p.export != _state.value.prefs.export
        if (exportChanged) stopRender()
        _state.update { s ->
            val t = s.tweaks
            s.copy(prefs = p, brief = t.over(BriefParser.parse(s.request, p.defaults)), renders = if (exportChanged) emptyMap() else s.renders)
        }
    }

    /** Makes a post's style the starting point for everything from now on. Its text and subject stay behind. */
    fun keepAsDefault(post: Post) {
        val d = _state.value.prefs.defaults
        val b = _state.value.briefOf(post)
        setPrefs(_state.value.prefs.copy(defaults = b.copy(kinds = d.kinds, format = d.format, versions = d.versions, maxItems = d.maxItems, durationSec = d.durationSec, subjects = emptyList(), title = null)))
        _state.update { it.copy(notice = Notice.DEFAULTS_SAVED) }
    }

    fun saveCloud(c: CloudSettings) { platform.settings.saveCloud(c); refined = null; _state.update { it.copy(cloud = c) } }
}
