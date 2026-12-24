package app.medley.engine

import kotlinx.serialization.Serializable

/**
 * Everything that decides what gets made. The user's settings are a Brief, the request is read on top
 * of it, and every finished post keeps its own copy that can be adjusted. Unset fields mean "you decide".
 */
@Serializable
data class Brief(
    val kinds: Set<OutputKind> = emptySet(),
    val format: Format? = null,
    val versions: Int? = null,
    val maxItems: Int? = null,
    val durationSec: Int? = null,
    val look: Look = Look.NATURAL,
    val pace: Pace = Pace.STEADY,
    /** Null: tell it in time order, but open on the strongest shot. */
    val order: Order? = null,
    val backdrop: Backdrop = Backdrop.WHITE,
    /** Words matched against what the phone recognised in the pictures, e.g. "beach". */
    val subjects: List<String> = emptyList(),
    val peopleFirst: Boolean = false,
    val title: String? = null,
    val sound: Boolean = true,

    // Choosing
    val similar: Similar = Similar.SKIP_SIMILAR,
    val skipBlurry: Boolean = true,
    /** Used when the request names no number. */
    val collageItems: Int? = null,
    val slides: Int? = null,

    // Style. Sizes are fractions of the post's width.
    val lookStrength: Float = 1f,
    val border: Float = 0.035f,
    val gap: Float = 0.018f,
    val corners: Float = 0.012f,
    val titlePlace: TitlePlace = TitlePlace.BOTTOM,
    /** Videos: keep the title up all the time instead of only at the start. */
    val titleStays: Boolean = false,

    // Reels
    val camera: Camera = Camera.GENTLE,
    val cuts: Cuts = Cuts.AUTO,
    val fit: Fit = Fit.AUTO,

    // Video collages
    val movement: Movement = Movement.MIX,
    val energy: Energy = Energy.LIVELY,
    val onScreen: Int? = null,
    val photosToo: Boolean = false,
    val collageSound: CollageSound = CollageSound.STAR,
) {
    val grade get() = Grade(look, lookStrength)
}

/**
 * Understands requests without any AI model, in English, German and Portuguese. It runs on every
 * keystroke, so the interface can show what was understood while the user is still typing.
 */
object BriefParser {

    /** Reads [text] on top of [defaults]: whatever the text does not mention stays as set. */
    fun parse(text: String, defaults: Brief = Brief()): Brief {
        val title = findTitle(text)
        // The title's own words must not be read as instructions ("Summer beach" is not a filter).
        val rest = if (title == null) text else text.replace(title, " ")
        val s = fold(rest)
        val words = s.split(Regex("[^a-z0-9:.]+")).map { it.trim('.', ':') }.filter { it.isNotEmpty() }

        fun has(vararg stems: String) = words.any { w -> stems.any { w.startsWith(it) } }
        fun hasWord(vararg exact: String) = words.any { it in exact }
        fun negated(vararg stems: String): Boolean = words.withIndex().any { (i, w) ->
            stems.any { w.startsWith(it) } && (1..2).any { d -> words.getOrNull(i - d) in NEGATIONS }
        }
        fun wants(vararg stems: String) = has(*stems) && !negated(*stems)

        val kinds = buildSet {
            // "A dynamic video collage", "animated collage", "moving mosaic".
            val moving = has("dynami", "animat", "animier", "moving", "bewegt", "lebendig", "movimento")
            val grid = hasWord("grid", "raster") || has("nebeneinander", "split", "lado a lado", "gleichzeitig") ||
                "side by side" in s || "lado a lado" in s || "at the same time" in s
            val video = wants("video", "reel", "clip", "film", "movie", "filme", "recap", "montage", "tiktok", "short") ||
                hasWord("vid", "vids")
            val explicitReel = wants("reel", "recap", "montage", "tiktok", "movie", "filme")
            val collage = wants("collage", "kollage", "colagem", "colagens", "mosai")
            val videoCollage = moving && collage || Regex("video[ -]?(s )?(collage|kollage|grid|raster|colage)").containsMatchIn(s) ||
                Regex("(collage|kollage|colagem|grid|mosai\\w*)( \\w+){0,3} (video|clip)").containsMatchIn(s) && !has("photo", "foto", "picture", "bild")
            when {
                videoCollage -> add(OutputKind.VIDEO_GRID)
                collage || grid -> add(OutputKind.COLLAGE)
            }
            if (wants("carousel", "karussell", "carrossel", "slides", "swipe")) add(OutputKind.CAROUSEL)
            // "a collage of my videos" talks about the source, not a second output.
            if (explicitReel || (video && isEmpty() && asksForVideoOutput(s, words))) add(OutputKind.REEL)
        }

        return defaults.copy(
            kinds = kinds.ifEmpty { defaults.kinds },
            format = findFormat(s, ::has, ::hasWord) ?: defaults.format,
            versions = findCount(words, VERSION_NOUNS)?.coerceIn(1, 6) ?: defaults.versions,
            maxItems = (findCount(words, ITEM_NOUNS) ?: videoCount(words, kinds))?.coerceIn(1, 40) ?: defaults.maxItems,
            durationSec = findDuration(s) ?: defaults.durationSec,
            look = when {
                has("monochrom", "schwarzweiss", "grayscale") || hasWord("sw", "bw") || "preto e branco" in s ||
                    "black and white" in s || "black & white" in s || "schwarz-weiss" in s || "b&w" in s || "schwarz weiss" in s -> Look.MONO
                has("vivid", "colorful", "colourful", "bunt", "saturat", "vibrant", "color pop", "kraftig", "colorid") -> Look.VIVID
                has("faded", "vintage", "retro", "film look", "nostalg", "analog") || "film look" in s -> Look.FADED
                has("warm", "golden", "sunset", "quente", "gemutlich", "cozy", "cosy") -> Look.WARM
                hasWord("cool", "cold", "kuhl", "kalt", "frio", "fria") || has("moody", "icy") -> Look.COOL
                else -> defaults.look
            },
            pace = when {
                has("fast", "quick", "upbeat", "energetic", "energisch", "schnell", "dynami", "rapid", "party", "animad", "punchy", "hype") -> Pace.QUICK
                has("slow", "calm", "relax", "langsam", "ruhig", "calmo", "calma", "lento", "lenta", "gentle", "dreamy", "chill", "suave") -> Pace.CALM
                else -> defaults.pace
            },
            order = when {
                has("chronolog", "cronolog", "timeline") || "in order" in s -> Order.BY_TIME
                "best first" in s || "beste zuerst" in s || "strongest first" in s -> Order.BEST_FIRST
                "my order" in s || "as picked" in s || "order i picked" in s || "meine reihenfolge" in s -> Order.AS_PICKED
                else -> defaults.order
            },
            backdrop = when {
                Regex("(black|schwarz\\w*|dark|dunkl\\w*|pret[ao]) (background|border|frame|hintergrund|rand|rahmen|fundo|borda)").containsMatchIn(s) ||
                    Regex("(fundo|borda) pret[ao]").containsMatchIn(s) -> Backdrop.BLACK
                Regex("(no|without|ohne|sem|kein\\w*) (border|frame|gap|rand|rahmen|abstand|borda)").containsMatchIn(s) ||
                    has("borderless", "rahmenlos", "randlos") -> Backdrop.NONE
                Regex("(colou?red|matching|tinted|farbig\\w*|passend\\w*) (background|border|frame|hintergrund|rand|rahmen)").containsMatchIn(s) ||
                    "fundo colorido" in s -> Backdrop.TINT
                Regex("(blur\\w*|unscharf\\w*|verschwommen\\w*) (background|border|frame|hintergrund|rand|rahmen)").containsMatchIn(s) || "fundo desfocado" in s -> Backdrop.BLUR
                Regex("(white|weiss\\w*) (background|border|frame|hintergrund|rand|rahmen)").containsMatchIn(s) || "fundo branco" in s -> Backdrop.WHITE
                else -> defaults.backdrop
            },
            subjects = Subjects.find(words.filterIndexed { i, _ -> (1..2).none { d -> words.getOrNull(i - d) in NEGATIONS } }),
            peopleFirst = defaults.peopleFirst || has("people", "face", "portrait", "friend", "family", "selfie", "everyone", "leute", "mensch", "gesicht",
                "freund", "familie", "pessoa", "amig", "rosto", "smil", "lachel", "kids", "kinder", "crianca", "baby"),
            title = title ?: defaults.title,
            sound = defaults.sound && !(has("mute", "silent", "stumm", "lautlos", "tonlos", "mudo") ||
                negated("sound", "audio", "ton", "som", "gerausch", "noise")),
            movement = when {
                hasWord("still", "static", "statisch", "starr", "parado") -> Movement.STILL
                has("spotlight") -> Movement.SPOTLIGHT
                has("unfold", "entfalt") -> Movement.UNFOLD
                hasWord("shuffle", "shuffling", "flying", "fliegend") -> Movement.SHUFFLE
                else -> defaults.movement
            },
            energy = when {
                has("wild", "crazy", "excit", "aufregend", "verruckt", "spannend", "explosiv", "louc", "empolgant", "bold") -> Energy.BOLD
                has("gentle", "calm", "sanft", "ruhig", "suave", "calmo", "calma", "slow", "langsam", "lento") -> Energy.GENTLE
                else -> defaults.energy
            },
        )
    }

    private val NEGATIONS = setOf("no", "not", "without", "dont", "ohne", "kein", "keine", "keinen", "nicht", "sem", "nao", "except", "ausser")
    private val VERSION_NOUNS = listOf("version", "variant", "option", "collage", "kollage", "colage", "reel", "post", "carousel",
        "karussell", "carross", "stor", "beitrag", "versao", "versoes", "idea", "design", "layout")
    private val ITEM_NOUNS = listOf("photo", "foto", "picture", "pic", "image", "bild", "shot", "item", "aufnahme", "image", "best", "slide", "clip")
    private val NUMBER_WORDS = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "zwei" to 2, "drei" to 3, "vier" to 4, "funf" to 5, "sechs" to 6, "sieben" to 7, "acht" to 8, "neun" to 9, "zehn" to 10,
        "dois" to 2, "duas" to 2, "tres" to 3, "quatro" to 4, "cinco" to 5, "seis" to 6, "sete" to 7, "oito" to 8, "nove" to 9, "dez" to 10,
    )

    /** "best 6", "6 photos", "three different collages": a number near a noun from [nouns]. */
    private fun findCount(words: List<String>, nouns: List<String>): Int? {
        for ((i, w) in words.withIndex()) {
            val n = w.toIntOrNull() ?: NUMBER_WORDS[w] ?: continue
            if (n > 60) continue
            for (d in 1..3) {
                val next = words.getOrNull(i + d) ?: break
                if (next.toIntOrNull() != null || next in UNITS) break
                if (nouns.any { next.startsWith(it) }) return n
                // A noun of the other family ends the search: in "3 collages of 6 photos" the 3 is about collages.
                if ((VERSION_NOUNS + ITEM_NOUNS).any { next.startsWith(it) }) break
            }
            if (nouns === ITEM_NOUNS && words.getOrNull(i - 1)?.startsWith("best") == true) return n
        }
        return null
    }

    /** "A collage of 9 videos" is about the material, "make 3 videos" about the results. */
    private fun videoCount(words: List<String>, kinds: Set<OutputKind>): Int? {
        val n = findCount(words, listOf("video", "vid")) ?: return null
        return n.takeIf { OutputKind.VIDEO_GRID in kinds || OutputKind.COLLAGE in kinds || words.any { it in setOf("of", "from", "aus", "von", "mit", "with", "de", "com") } }
    }

    private val UNITS = setOf("s", "sec", "secs", "second", "seconds", "sek", "sekunden", "sekunde", "seg", "segundos", "min", "minute", "minutes", "minuten")

    private fun findDuration(s: String): Int? {
        Regex("(\\d{1,3})\\s*-?\\s*(s|secs?|seconds?|sek|sekunden?|sekundiges|seg|segundos?)\\b").find(s)?.let {
            return it.groupValues[1].toInt().coerceIn(3, 180)
        }
        Regex("(\\d)\\s*-?\\s*(min|minutes?|minuten?|minutos?)\\b").find(s)?.let { return (it.groupValues[1].toInt() * 60).coerceIn(3, 180) }
        if (Regex("half a minute|halbe minute|meio minuto").containsMatchIn(s)) return 30
        return null
    }

    private fun findFormat(s: String, has: (Array<out String>) -> Boolean, hasWord: (Array<out String>) -> Boolean): Format? = when {
        "9:16" in s -> Format.STORY
        "4:5" in s -> Format.PORTRAIT
        "3:4" in s -> Format.TALL
        "1:1" in s -> Format.SQUARE
        "1.91" in s || "16:9" in s -> Format.WIDE
        has(arrayOf("square", "quadrat", "quadrad")) -> Format.SQUARE
        has(arrayOf("landscape format", "querformat", "widescreen", "horizontal")) -> Format.WIDE
        hasWord(arrayOf("story", "stories", "storys", "whatsapp", "status")) -> Format.STORY
        hasWord(arrayOf("feed")) || has(arrayOf("hochformat", "vertical")) -> Format.PORTRAIT
        else -> null
    }

    private fun asksForVideoOutput(s: String, words: List<String>): Boolean {
        // "my videos" names the material; "a video", "make video" or a duration names the result.
        if (Regex("(from|of|with|aus|von|mit|dos|das|de) (my |the |these |meinen |den |diesen |meus |os )?(videos|clips)").containsMatchIn(s) &&
            words.none { it == "video" || it == "clip" || it == "film" }) return false
        return true
    }

    private fun findTitle(text: String): String? {
        Regex("[\"“”„«]([^\"“”„«»]{1,60})[\"“”»]").find(text)?.let { return it.groupValues[1].trim().ifEmpty { null } }
        return Regex("(?:titled|title|called|caption|with the text|titel|namens|mit dem text|chamad[oa]|t[ií]tulo|com o texto)\\s*:?\\s+([^,.;\\n]{1,60})", RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.get(1)?.trim()?.ifEmpty { null }
    }

    /** Lower-cases and removes accents so "größer", "GROSSER" and "grosser" read the same. */
    internal fun fold(text: String): String = buildString(text.length) {
        for (c in text.lowercase()) when (c) {
            'ä', 'á', 'à', 'â', 'ã', 'å' -> append('a')
            'ö', 'ó', 'ò', 'ô', 'õ' -> append('o')
            'ü', 'ú', 'ù', 'û' -> append('u')
            'é', 'è', 'ê', 'ë' -> append('e')
            'í', 'ì', 'î', 'ï' -> append('i')
            'ç' -> append('c'); 'ñ' -> append('n'); 'ß' -> append("ss")
            '\'', '’' -> {}
            else -> append(c)
        }
    }
}

/** Links everyday words in three languages to the labels the on-device model uses. */
object Subjects {
    private class Topic(val name: String, val stems: List<String>, val labels: List<String>)

    private val topics = listOf(
        Topic("beach", listOf("beach", "strand", "praia", "ocean", "sea", "meer", "mar", "coast"), listOf("beach", "sand", "sea", "surfing", "swimming", "wakeboarding", "boat", "sailboat")),
        Topic("food", listOf("food", "essen", "comida", "meal", "dinner", "lunch", "breakfast", "cake", "kuchen", "bolo", "restaurant", "dish", "gericht"), listOf("food", "cuisine", "meal", "cake", "fruit", "vegetable", "cup", "coffee", "bread", "lunch", "supper", "juice", "pizza", "cookie", "fast food", "alcohol", "wine", "beer", "tableware")),
        Topic("dog", listOf("dog", "hund", "cachorr", "pupp", "welpe"), listOf("dog", "pet")),
        Topic("cat", listOf("cat", "cats", "katze", "gato", "gata", "kitten"), listOf("cat", "pet")),
        Topic("animals", listOf("animal", "tier", "bicho", "pet", "bird", "vogel", "horse", "pferd", "wildlife"), listOf("dog", "cat", "pet", "bird", "horse", "duck", "bear", "butterfly", "insect", "penguin", "shark", "turtle", "dinosaur", "herd", "cattle", "bull")),
        Topic("mountains", listOf("mountain", "berg", "alpen", "montanha", "hike", "hiking", "wander", "trilha"), listOf("mountain", "rock", "forest", "snowboarding", "skiing", "cliff")),
        Topic("nature", listOf("nature", "natur", "landscape", "landschaft", "scenery", "paisage", "forest", "wald", "floresta", "flower", "blume", "flor"), listOf("mountain", "forest", "flower", "sky", "plant", "tree", "river", "waterfall", "lake", "garden", "petal", "field", "park", "jungle")),
        Topic("sunset", listOf("sunset", "sonnenuntergang", "sunrise", "sonnenaufgang", "por do sol", "sky", "himmel", "ceu"), listOf("sunset", "sky", "moon")),
        Topic("city", listOf("city", "stadt", "cidade", "street", "strasse", "rua", "building", "gebaude", "skyline", "architect"), listOf("building", "skyscraper", "bridge", "road", "tower", "metropolis", "church", "castle", "monument", "arch", "cathedral", "vehicle")),
        Topic("snow", listOf("snow", "schnee", "neve", "ski", "winter"), listOf("snowboarding", "skiing", "sled", "ice", "glacier", "snow")),
        Topic("party", listOf("party", "feier", "festa", "wedding", "hochzeit", "casamento", "birthday", "geburtstag", "aniversario", "concert", "konzert"), listOf("event", "party", "balloon", "bride", "concert", "nightclub", "dance", "cake", "wine", "fireworks", "crowd", "christmas")),
        Topic("cars", listOf("car", "cars", "auto", "autos", "carro", "motorbike", "motorrad", "moto"), listOf("car", "vehicle", "motorcycle", "wheel", "racing", "bumper", "tire", "van", "windshield")),
        Topic("sport", listOf("sport", "football", "fussball", "futebol", "soccer", "gym", "running", "bike", "fahrrad", "surf"), listOf("sports", "ball", "soccer", "stadium", "running", "bicycle", "surfing", "skateboard", "basketball", "team", "gymnastics", "muscle", "competition")),
    )

    fun find(words: List<String>): List<String> = topics.filter { t ->
        words.any { w -> t.stems.any { if (it.length <= 4) w == it || w == it + "s" || w == it + "e" else w.startsWith(it) } }
    }.map { it.name }

    /** 0..1: how well [labels] answer the wanted [subjects]. */
    fun match(subjects: List<String>, labels: List<Label>): Float {
        if (subjects.isEmpty() || labels.isEmpty()) return 0f
        return subjects.maxOf { name ->
            val wanted = topics.firstOrNull { it.name == name }?.labels ?: listOf(name.lowercase())
            labels.filter { it.text.lowercase() in wanted }.maxOfOrNull { it.confidence } ?: 0f
        }
    }

    val names: List<String> get() = topics.map { it.name }
}
