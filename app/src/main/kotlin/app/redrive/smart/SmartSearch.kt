package app.redrive.smart

import android.content.Context
import android.util.Log
import app.redrive.storage.Entry
import app.redrive.storage.SecureStore
import app.redrive.storage.githubBackend
import java.util.Calendar

/**
 * "mumbai beach with mom 2026" ->
 *   place filter  : mumbai           (from geocoded photo locations)
 *   date filter   : 2026             (years, months, "last week"…)
 *   meaning       : "beach with mom" (EmbeddingGemma 2 text vector, ranked by cosine)
 * No LLM involved; the parts that are facts become SQL filters, the rest is semantic.
 */
object SmartSearch {
    @Volatile private var neutral: FloatArray? = null
    /** [snippets]: entry id -> text found inside it, with the match in [brackets]. */
    data class Result(val entries: List<Entry>, val summary: String, val snippets: Map<String, String> = emptyMap(), val hint: String? = null)

    private class Parsed(val text: String, val where: List<String>, val args: List<String>, val labels: List<String>, val unresolved: List<String> = emptyList())

    /**
     * Words people use for the same relative. A group you named "Mammi" is found by "mom", "mummy", "mother",
     * "maa"… and the other way round, so you don't have to guess which word you used when naming.
     */
    private val RELATIVES = listOf(
        setOf("mom", "mommy", "mum", "mummy", "mother", "mama", "mamma", "mammi", "maa", "amma", "ammi", "mataji", "mata"),
        setOf("dad", "daddy", "papa", "pappa", "father", "abbu", "appa", "pitaji", "pita"),
        setOf("brother", "bro", "bhai", "bhaiya", "bhaiyya"),
        setOf("sister", "sis", "didi", "behen", "behan", "behna"),
        setOf("wife", "biwi", "patni"),
        setOf("husband", "hubby", "pati"),
        setOf("son", "beta"),
        setOf("daughter", "beti"),
        setOf("grandma", "granny", "nani", "dadi"),
        setOf("grandpa", "nana", "dada"),
    )

    private val MONTHS = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")
    private val NOISE = setOf("photo", "photos", "pic", "pics", "picture", "pictures", "image", "images", "in", "at", "on", "from", "of", "the", "my", "during")

    private fun monthStr(c: Calendar) = "%04d-%02d".format(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1)

    private fun parse(raw: String, places: Set<String>, people: Map<String, List<String>>): Parsed {
        var text = " " + raw.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ") + " "
        val where = mutableListOf<String>()
        val args = mutableListOf<String>()
        val labels = mutableListOf<String>()
        fun eat(word: String) { text = text.replace(Regex("\\s${Regex.escape(word)}\\s"), " ") }

        // Place: longest known place name that appears in the query.
        places.filter { Regex("\\s${Regex.escape(it)}\\s").containsMatchIn(text) }.maxByOrNull { it.length }?.let { p ->
            where += "lower(place) LIKE ?"; args += "%$p%"; labels += "📍 ${p.replaceFirstChar(Char::titlecase)}"; eat(p)
        }

        // People: names the user gave to face groups ("mom", "rahul"), longest first.
        people.keys.sortedByDescending { it.length }.filter { Regex("\\s${Regex.escape(it)}\\s").containsMatchIn(text) }.forEach { name ->
            val ids = people.getValue(name)
            where += "key IN (SELECT key FROM faces WHERE person IN (${ids.joinToString(",") { "?" }}))"
            args += ids
            labels += "👤 ${name.replaceFirstChar(Char::titlecase)}"
            eat(name)
        }

        // Relatives by any of their usual names ("mom" finds the group named "Mammi").
        val unresolved = mutableListOf<String>()
        for (group in RELATIVES) {
            val used = group.filter { Regex("\\s${Regex.escape(it)}\\s").containsMatchIn(text) }
            if (used.isEmpty()) continue
            val ids = people.filterKeys { it in group }.values.flatten().distinct()
            used.forEach { eat(it) }
            if (ids.isNotEmpty()) {
                where += "key IN (SELECT key FROM faces WHERE person IN (${ids.joinToString(",") { "?" }}))"
                args += ids
                labels += "👤 ${used.first().replaceFirstChar(Char::titlecase)}"
            } else unresolved += used.first()
        }

        // Dates.
        val now = Calendar.getInstance()
        val year = Regex("\\s((19|20)\\d{2})\\s").find(text)?.groupValues?.get(1)
        year?.let { eat(it) }
        val month = MONTHS.indexOfFirst { m -> Regex("\\s(${m}|${m.take(3)})\\s").containsMatchIn(text) }.takeIf { it >= 0 }
        month?.let { i -> eat(MONTHS[i]); eat(MONTHS[i].take(3)) }
        when {
            year != null && month != null -> { where += "month = ?"; args += "%s-%02d".format(year, month + 1); labels += "📅 ${MONTHS[month].replaceFirstChar(Char::titlecase)} $year" }
            year != null -> { where += "month LIKE ?"; args += "$year-%"; labels += "📅 $year" }
            month != null -> { where += "month LIKE ?"; args += "%-%02d".format(month + 1); labels += "📅 ${MONTHS[month].replaceFirstChar(Char::titlecase)}" }
        }
        fun since(field: Int, amount: Int, label: String, phrase: String) {
            if (text.contains(" $phrase ")) {
                val c = Calendar.getInstance().apply { add(field, -amount) }
                where += "taken >= ?"; args += c.timeInMillis.toString(); labels += "📅 $label"; text = text.replace(" $phrase ", " ")
            }
        }
        since(Calendar.DAY_OF_YEAR, 1, "Today", "today")
        since(Calendar.DAY_OF_YEAR, 2, "Yesterday", "yesterday")
        since(Calendar.DAY_OF_YEAR, 7, "Last week", "last week")
        since(Calendar.DAY_OF_YEAR, 7, "This week", "this week")
        since(Calendar.MONTH, 1, "Last month", "last month")
        if (text.contains(" this month ")) { where += "month = ?"; args += monthStr(now); labels += "📅 This month"; text = text.replace(" this month ", " ") }
        if (text.contains(" this year ")) { where += "month LIKE ?"; args += "${now.get(Calendar.YEAR)}-%"; labels += "📅 This year"; text = text.replace(" this year ", " ") }
        if (text.contains(" last year ")) { where += "month LIKE ?"; args += "${now.get(Calendar.YEAR) - 1}-%"; labels += "📅 Last year"; text = text.replace(" last year ", " ") }

        val rest = text.split(" ").filter { it.isNotBlank() && it !in NOISE }.joinToString(" ")
        if (rest.isNotBlank()) labels += "✨ “$rest”"
        return Parsed(rest, where, args, labels, unresolved)
    }

    suspend fun search(ctx: Context, index: SmartIndex, raw: String): Result {
        val q = parse(raw, index.placeWords(), index.peopleNames())
        val rows = index.candidates(q.where, q.args)
        val summary = q.labels.joinToString("  ")
        // "mom" with nobody named mom: say so, instead of showing random photos for a word that isn't visual.
        val hint = q.unresolved.firstOrNull()?.let { "No one is named “$it” yet. Open People and name that face group, then search again." }
        if (q.unresolved.isNotEmpty() && q.text.isBlank() && q.where.isEmpty()) return Result(emptyList(), "", hint = hint)
        if (q.text.isBlank()) {
            // Only facts (people/place/date): newest first.
            return if (q.where.isEmpty()) Result(emptyList(), "") else Result(rows.sortedByDescending { it.taken }.take(300).map { it.entry() }, summary, hint = hint)
        }
        // Exact words written inside photos and documents come first (bills, IDs, screenshots).
        val allowed = rows.associateBy { it.key }
        val textHits = index.textSearch(q.text).filterKeys { it in allowed }
        val textRows = textHits.keys.mapNotNull { allowed[it] }
        val snippets = textRows.associate { it.entry().id to textHits.getValue(it.key) }
        if (!SmartModel.ready(ctx)) return Result(textRows.map { it.entry() }, summary, snippets, hint)
        val model = SmartModel.stamp(ctx)
        fun usable(r: SmartIndex.Row) = r.vec != null && r.vec.isNotEmpty() && r.model == model
        // Relevance is a property of (photo, query), not of the filters: judge every photo against the
        // whole library, then let the filters only choose which of the relevant ones to show.
        val everything = if (q.where.isEmpty()) rows else index.candidates(emptyList(), emptyList())
        val library = everything.filter(::usable)
        if (library.isEmpty()) return Result(textRows.map { it.entry() }, summary, snippets, hint)
        val qv = SmartModel.embedQuery(ctx, q.text)
        // Some photos (screenshots, text-heavy images) score high for every query ("hubness").
        // Scoring against a neutral query and subtracting removes that per-photo bias.
        val nv = neutral ?: SmartModel.embedQuery(ctx, "a photo").also { neutral = it }
        fun dot(a: FloatArray, v: ByteArray): Float {
            var d = 0f
            for (i in 0 until minOf(v.size, a.size)) d += a[i] * v[i]
            return d / 127f
        }
        val all = library.map { r -> r to (dot(qv, r.vec!!) - dot(nv, r.vec)) }
        val sc = all.map { it.second }
        val mean = sc.average()
        val std = kotlin.math.sqrt(sc.map { (it - mean) * (it - mean) }.average()).toFloat().coerceAtLeast(0.01f)
        val best = sc.max()
        // A match stands out from the crowd: >= 2 standard deviations above the library's average score
        // (a fixed margin below the best when the library is too small for statistics).
        fun relevant(score: Float) = if (all.size >= 20) (score - mean) / std >= 2.0f else score >= 0f && score >= best - 0.04f
        Log.d("SmartSearch", "'${q.text}' n=${sc.size} mean=%.3f std=%.3f best=%.3f top=${all.sortedByDescending { it.second }.take(16).joinToString(" ") { it.first.name.take(5) + "%.3f".format(it.second) }}".format(mean, std, best))

        val allowedKeys = rows.map { it.key }.toSet()
        val ranked = all.filter { relevant(it.second) }.sortedByDescending { it.second }
        val together = ranked.filter { it.first.key in allowedKeys }.take(60)
        val textKeys = textRows.map { it.key }.toSet()
        if (together.isNotEmpty() || q.where.isEmpty()) {
            index.touchShards(together.map { it.first.month }.toSet())
            return Result(textRows.map { it.entry() } + together.filter { it.first.key !in textKeys }.map { it.first.entry() }, summary, snippets, hint)
        }
        // Nothing fits the person/place/date AND the words together. Don't pad with unrelated photos:
        // say so, and show the photos that do match the words.
        val onlyWords = ranked.take(30)
        val note = "$summary  ·  none together, showing “${q.text}” photos instead"
        return Result(textRows.map { it.entry() } + onlyWords.filter { it.first.key !in textKeys }.map { it.first.entry() }, note, snippets, hint)
    }

    /** Months older than 90 days live on GitHub; fetch them when a search wants everything. */
    suspend fun loadOlder(ctx: Context, index: SmartIndex): Boolean {
        val gh = SecureStore(ctx).githubBackend() ?: return false
        val sync = ShardSync(gh, index, SmartModel.stamp(ctx), SmartModel.dim(ctx), SecureStore(ctx), ModelRegistry.face(ctx).id)
        if (!sync.hasUnloaded()) return false
        return runCatching { sync.pull(SmartWorker.KEEP_MS, all = true) > 0 }.getOrDefault(false)
    }
}
