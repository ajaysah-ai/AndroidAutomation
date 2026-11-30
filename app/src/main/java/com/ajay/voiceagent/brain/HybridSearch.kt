package com.ajay.voiceagent.brain

import com.ajay.voiceagent.data.Stat

/**
 * Hybrid search:
 *  1) BM25  -> keyword match
 *  2) char-trigram cosine -> fuzzy match (Hinglish spelling alag ho to bhi kaam karta hai)
 *  3) RRF  -> dono ranking ko mila deta hai
 *  4) Feedback ranker -> 👍/👎 se score upar neeche
 *
 * Note: ye asli embedding model nahi hai. Baad me chaho to fuzzy wale hisse ko
 * on-device embedding model se badal sakte ho. Baaki pipeline same rahegi.
 */
class HybridSearch(private val defs: List<FunctionDef>) {

    data class Hit(val def: FunctionDef, val score: Double)

    private val docs: List<List<String>> = defs.map {
        Text.tokens(it.name.replace('_', ' ') + " " + it.description + " " + it.examples.joinToString(" "))
    }
    private val avgdl: Double = docs.map { it.size }.average().let { if (it.isNaN() || it == 0.0) 1.0 else it }
    private val df: Map<String, Int> = HashMap<String, Int>().also { m ->
        for (d in docs) for (t in d.toSet()) m[t] = (m[t] ?: 0) + 1
    }
    private val tri: List<List<Map<String, Int>>> = defs.map { d ->
        (d.examples + d.description).map { Text.trigrams(it) }
    }

    private val k1 = 1.5
    private val b = 0.75

    fun search(query: String, stats: Map<String, Stat>, k: Int = 5): List<Hit> {
        val n = defs.size
        val qTokens = Text.tokens(query).toSet()
        val qTri = Text.trigrams(query)
        val bm = DoubleArray(n)
        val fz = DoubleArray(n)

        for (i in 0 until n) {
            val d = docs[i]
            val tf = HashMap<String, Int>()
            for (t in d) tf[t] = (tf[t] ?: 0) + 1
            var s = 0.0
            for (t in qTokens) {
                val f = tf[t] ?: continue
                val dfi = df[t] ?: 0
                val idf = Math.log(1.0 + (n - dfi + 0.5) / (dfi + 0.5))
                s += idf * (f * (k1 + 1)) / (f + k1 * (1 - b + b * d.size / avgdl))
            }
            bm[i] = s
            fz[i] = tri[i].maxOfOrNull { Text.cosine(qTri, it) } ?: 0.0
        }

        val rrf = DoubleArray(n)
        addRanks(bm, rrf)
        addRanks(fz, rrf)

        val hits = ArrayList<Hit>()
        for (i in 0 until n) {
            val st = stats[defs[i].name]
            val fb = if (st == null) 0.0 else
                (st.likes - st.dislikes).coerceIn(-5, 5) * 0.002 + Math.log(1.0 + st.uses) * 0.001
            hits.add(Hit(defs[i], rrf[i] + fb))
        }
        return hits.sortedByDescending { it.score }.take(k)
    }

    private fun addRanks(scores: DoubleArray, out: DoubleArray) {
        val idx = scores.indices.filter { scores[it] > 0 }.sortedByDescending { scores[it] }
        idx.forEachIndexed { rank, i -> out[i] += 1.0 / (60 + rank + 1) }
    }
}
