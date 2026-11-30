package app.redrive.smart

import android.graphics.RectF
import java.util.UUID
import kotlin.math.max

/**
 * Groups faces into people. Every face gets filed under a group straight away (an unnamed "unknown
 * person"), so the same person's photos land together and you only have to name the group once.
 *
 *  - A person is represented by their K clearest faces, not one average: the same person at different
 *    angles and in different light stays one group.
 *  - Poor faces (small, blurry, turned away) can join a group but never start one; if they match
 *    nobody they are kept "unsure" and retried as groups grow, instead of becoming a one-photo person.
 *  - After each run, [consolidate] merges groups that are clearly the same person. A group you named
 *    is never merged into a different named group.
 */
class FaceClusterer(private val index: SmartIndex, private val model: String) {
    companion object {
        const val K = 8                 // faces kept per person for comparison
        const val T_ASSIGN = 0.40f      // face joins a person at this similarity (measured: different people <= 0.32, same person mostly >= 0.6)
        const val T_STRONG = 0.55f      // a low-quality face needs this much to join
        const val T_MERGE = 0.40f       // two groups merge at this linkage
        const val Q_SEED = 0.30f        // quality needed to start a new person
    }

    private val people = index.loadPeopleForClustering(model, K)
    private val dirty = HashSet<String>()
    private val created = HashSet<String>()

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var d = 0f
        for (i in 0 until minOf(a.size, b.size)) d += a[i] * b[i]
        return d
    }

    /** Mean of the two strongest matches against a person's exemplars (one odd exemplar can't decide). */
    private fun score(v: FloatArray, p: SmartIndex.PersonState): Float {
        var b1 = -1f; var b2 = -1f
        for ((_, e) in p.ex) {
            val d = dot(v, e)
            if (d > b1) { b2 = b1; b1 = d } else if (d > b2) b2 = d
        }
        return if (p.ex.size < 2 || b2 < 0) b1 else (b1 + b2) / 2
    }

    private fun remember(p: SmartIndex.PersonState, q: Float, v: FloatArray, quality: Boolean) {
        p.count++
        if (quality) for (i in v.indices) if (i < p.sum.size) p.sum[i] += v[i]
        p.ex += q to v
        p.ex.sortByDescending { it.first }
        while (p.ex.size > K) p.ex.removeAt(p.ex.size - 1)
        dirty += p.id
    }

    /** Files one face. Returns the person it joined, or null if it was kept unsure. */
    fun assign(key: String, box: RectF, vec: FloatArray, crop: ByteArray?, q: Float): String? {
        var best: SmartIndex.PersonState? = null
        var bestScore = -1f
        for (p in people.values) {
            val s = score(vec, p)
            if (s > bestScore) { bestScore = s; best = p }
        }
        val id = UUID.randomUUID().toString()
        val seed = q >= Q_SEED
        return when {
            best != null && bestScore >= T_ASSIGN && (seed || bestScore >= T_STRONG) -> {
                index.insertFace(id, key, best.id, box, vec, crop, q, model)
                remember(best, q, vec, seed)
                best.id
            }
            seed -> {
                val pid = UUID.randomUUID().toString()
                val p = SmartIndex.PersonState(pid, null, false, 1, vec.copyOf(), mutableListOf(q to vec))
                people[pid] = p
                created += pid; dirty += pid
                index.insertFaceAfterPerson(pid, vec, id, key, box, crop, q, model)
                pid
            }
            else -> {
                index.insertFace(id, key, null, box, vec, crop, q, model)
                null
            }
        }
    }

    /** Link strength between two people: mean of their three most similar exemplar pairs. */
    private fun linkage(a: SmartIndex.PersonState, b: SmartIndex.PersonState): Float {
        val sims = ArrayList<Float>(a.ex.size * b.ex.size)
        for ((_, x) in a.ex) for ((_, y) in b.ex) sims += dot(x, y)
        sims.sortDescending()
        val top = sims.take(3)
        return if (top.isEmpty()) 0f else top.sum() / top.size
    }

    /** Retry unsure faces, then merge groups that are the same person. Call once at the end of a run. */
    fun consolidate() {
        // 1. unsure faces: maybe a group has grown enough to claim them
        for ((fid, v, q) in index.unsureFaces(model)) {
            var best: SmartIndex.PersonState? = null; var s = -1f
            for (p in people.values) { val sc = score(v, p); if (sc > s) { s = sc; best = p } }
            if (best != null && s >= T_STRONG) { index.setFacePerson(fid, best.id); remember(best, q, v, false) }
        }
        // 2. merge near-duplicates, strongest link first
        while (true) {
            val list = people.values.toList()
            var bestPair: Pair<SmartIndex.PersonState, SmartIndex.PersonState>? = null
            var bestLink = T_MERGE
            for (i in list.indices) for (j in i + 1 until list.size) {
                val a = list[i]; val b = list[j]
                if (a.name != null && b.name != null && !a.name.equals(b.name, ignoreCase = true)) continue
                // cheap pre-filter on the averages before comparing exemplars
                val ca = a.sum; val cb = b.sum
                var d = 0f; var na = 0f; var nb = 0f
                for (k in ca.indices) { d += ca[k] * cb.getOrElse(k) { 0f }; na += ca[k] * ca[k]; nb += cb[k] * cb.getOrElse(k) { 0f } }
                if (na == 0f || nb == 0f || d / kotlin.math.sqrt(na * nb) < 0.25f) continue
                val l = linkage(a, b)
                if (l >= bestLink) { bestLink = l; bestPair = a to b }
            }
            val (a, b) = bestPair ?: break
            // keep the named one (it carries the name), else the bigger group
            val keep = when { a.name != null && b.name == null -> a; b.name != null && a.name == null -> b; a.count >= b.count -> a else -> b }
            val drop = if (keep === a) b else a
            index.movePersonFaces(drop.id, keep.id)
            if (keep.name == null) keep.name = drop.name
            keep.count += drop.count
            for (k in keep.sum.indices) keep.sum[k] += drop.sum.getOrElse(k) { 0f }
            keep.ex += drop.ex
            keep.ex.sortByDescending { it.first }
            while (keep.ex.size > K) keep.ex.removeAt(keep.ex.size - 1)
            people.remove(drop.id); created.remove(drop.id); dirty -= drop.id; dirty += keep.id
        }
        flush()
    }

    /** Writes each changed person's average and count. */
    fun flush() {
        for (id in dirty) {
            val p = people[id] ?: continue
            index.savePerson(id, p.sum, p.count, isNew = false)
        }
        dirty.clear(); created.clear()
    }
}
