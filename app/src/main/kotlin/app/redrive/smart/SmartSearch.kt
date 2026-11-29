package app.redrive.smart

import android.content.Context
import android.util.Log
import app.redrive.storage.Entry
import app.redrive.storage.SecureStore
import app.redrive.storage.githubBackend
import java.util.Calendar

/**
 * "mumbai beach with mom 2024" ->
 *   place filter  : mumbai           (from geocoded photo locations)
 *   date filter   : 2024             (years, months, "last week"…)
 *   meaning       : "beach with mom" (EmbeddingGemma 2 text vector, ranked by cosine)
 * No LLM involved; the parts that are facts become SQL filters, the rest is semantic.
 */
object SmartSearch {
    data class Result(val entries: List<Entry>, val summary: String)

    private class Parsed(val text: String, val where: List<String>, val args: List<String>, val labels: List<String>)

    private val MONTHS = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")
    private val NOISE = setOf("photo", "photos", "pic", "pics", "picture", "pictures", "image", "images", "in", "at", "on", "from", "of", "the", "my", "during")

    private fun monthStr(c: Calendar) = "%04d-%02d".format(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1)

    private fun parse(raw: String, places: Set<String>): Parsed {
        var text = " " + raw.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ") + " "
        val where = mutableListOf<String>()
        val args = mutableListOf<String>()
        val labels = mutableListOf<String>()
        fun eat(word: String) { text = text.replace(Regex("\\s${Regex.escape(word)}\\s"), " ") }

        // Place: longest known place name that appears in the query.
        places.filter { Regex("\\s${Regex.escape(it)}\\s").containsMatchIn(text) }.maxByOrNull { it.length }?.let { p ->
            where += "lower(place) LIKE ?"; args += "%$p%"; labels += "📍 ${p.replaceFirstChar(Char::titlecase)}"; eat(p)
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
        return Parsed(rest, where, args, labels)
    }

    suspend fun search(ctx: Context, index: SmartIndex, raw: String): Result {
        val q = parse(raw, index.placeWords())
        val rows = index.candidates(q.where, q.args)
        val summary = q.labels.joinToString("  ")
        if (q.text.isBlank()) {
            // Only facts (place/date): newest first.
            return if (q.where.isEmpty()) Result(emptyList(), "") else Result(rows.sortedByDescending { it.taken }.take(300).map { it.entry() }, summary)
        }
        if (!SmartModel.ready(ctx)) return Result(emptyList(), summary)
        val model = SmartModel.id(ctx)
        val withVec = rows.filter { it.vec != null && it.vec.isNotEmpty() && it.model == model }
        if (withVec.isEmpty()) return Result(emptyList(), summary)
        val qv = SmartModel.embedQuery(ctx, q.text)
        val scored = withVec.map { r ->
            val v = r.vec!!
            var dot = 0f
            for (i in 0 until minOf(v.size, qv.size)) dot += qv[i] * v[i]
            r to dot / 127f
        }.sortedByDescending { it.second }
        val best = scored.first().second
        Log.d("SmartSearch", "'${q.text}' best=$best top=${scored.take(5).map { "%.3f".format(it.second) }}")
        // Scores are relative: keep what is close to the best match.
        val hits = scored.take(60).filter { it.second >= best - 0.06f }
        index.touchShards(hits.map { it.first.month }.toSet())
        return Result(hits.map { it.first.entry() }, summary)
    }

    /** Months older than 90 days live on GitHub; fetch them when a search wants everything. */
    suspend fun loadOlder(ctx: Context, index: SmartIndex): Boolean {
        val gh = SecureStore(ctx).githubBackend() ?: return false
        val sync = ShardSync(gh, index, SmartModel.id(ctx), SmartModel.dim(ctx))
        if (!sync.hasUnloaded()) return false
        return runCatching { sync.pull(SmartWorker.KEEP_MS, all = true) > 0 }.getOrDefault(false)
    }
}
