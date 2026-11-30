package com.ajay.voiceagent.brain

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Ek function ka card: naam, kaam, parameters, examples, risk. */
data class FunctionDef(
    val name: String,
    val description: String,
    val params: JSONObject,
    val examples: List<String>,
    val risk: Int
)

/** Groq ka decision. */
data class Decision(
    val name: String,
    val params: JSONObject,
    val reply: String,
    val fromShortcut: Boolean,
    val needsMoreInfo: Boolean = false
)

object Registry {
    fun load(ctx: Context): List<FunctionDef> {
        val txt = ctx.assets.open("functions.json").bufferedReader().use { it.readText() }
        val arr = JSONArray(txt)
        val out = ArrayList<FunctionDef>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val ex = o.getJSONArray("examples")
            val exList = ArrayList<String>()
            for (j in 0 until ex.length()) exList.add(ex.getString(j))
            out.add(
                FunctionDef(
                    name = o.getString("name"),
                    description = o.getString("description"),
                    params = o.optJSONObject("params") ?: JSONObject(),
                    examples = exList,
                    risk = o.optInt("risk", 0)
                )
            )
        }
        return out
    }
}
