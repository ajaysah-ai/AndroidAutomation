package com.ajay.voiceagent.brain

import org.json.JSONObject

object Text {
    // \p{M} zaroori hai, warna Hindi ki matraein kat jati hain
    private val splitter = Regex("[^\\p{L}\\p{M}\\p{N}]+")

    fun norm(s: String): String = s.lowercase().replace(splitter, " ").trim()

    fun tokens(s: String): List<String> = norm(s).split(" ").filter { it.isNotEmpty() }

    fun trigrams(s: String): Map<String, Int> {
        val p = " " + norm(s) + " "
        val m = HashMap<String, Int>()
        if (p.length < 3) {
            m[p] = 1
            return m
        }
        for (i in 0..p.length - 3) {
            val g = p.substring(i, i + 3)
            m[g] = (m[g] ?: 0) + 1
        }
        return m
    }

    fun cosine(a: Map<String, Int>, b: Map<String, Int>): Double {
        var dot = 0.0
        for ((k, v) in a) {
            val w = b[k]
            if (w != null) dot += v.toDouble() * w.toDouble()
        }
        var na = 0.0
        for (v in a.values) na += v.toDouble() * v
        var nb = 0.0
        for (v in b.values) nb += v.toDouble() * v
        return if (na == 0.0 || nb == 0.0) 0.0 else dot / (Math.sqrt(na) * Math.sqrt(nb))
    }

    fun paramsToString(p: JSONObject): String {
        val parts = ArrayList<String>()
        val it = p.keys()
        while (it.hasNext()) {
            val k = it.next()
            parts.add("$k=${p.opt(k)}")
        }
        return parts.joinToString(", ")
    }
}
