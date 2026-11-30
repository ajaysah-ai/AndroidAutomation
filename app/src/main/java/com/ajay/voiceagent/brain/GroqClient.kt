package com.ajay.voiceagent.brain

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class GroqClient(private val prefs: SharedPreferences) {

    companion object {
        private const val URL_CHAT = "https://api.groq.com/openai/v1/chat/completions"
        private const val MODEL = "llama-3.3-70b-versatile"
        private const val SYSTEM =
            "You are a function router for an Android voice assistant. The user speaks Hindi, English or Hinglish. " +
                "You get user_text and a list of candidate functions. Pick exactly ONE candidate that matches the " +
                "user's intent and fill its parameters from user_text. " +
                "Rules: app names, song names and place names must be written in English letters as they appear on a phone. " +
                "Numbers must be numbers. Use 24-hour time for alarms. Never invent a function that is not in candidates. " +
                "If nothing fits, use function \"none\". " +
                "Reply with JSON only, in this exact shape: " +
                "{\"function\":\"<name>\",\"params\":{...},\"reply\":\"<short Hinglish sentence>\"}"
    }

    fun decide(userText: String, cands: List<FunctionDef>): Decision {
        val key = prefs.getString("groq_key", "")?.trim().orEmpty()
        if (key.isEmpty()) throw IllegalStateException("Groq API key nahi hai. App me key daalo.")

        val candArr = JSONArray()
        for (c in cands) {
            candArr.put(
                JSONObject().put("name", c.name).put("description", c.description).put("params", c.params)
            )
        }
        val userMsg = JSONObject().put("user_text", userText).put("candidates", candArr).toString()

        val body = JSONObject()
            .put("model", MODEL)
            .put("temperature", 0)
            .put("max_tokens", 300)
            .put("response_format", JSONObject().put("type", "json_object"))
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", SYSTEM))
                    .put(JSONObject().put("role", "user").put("content", userMsg))
            )

        val conn = URL(URL_CHAT).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", "VoiceAgent/1.0")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val txt = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code == 429) throw IllegalStateException("Groq ki limit ho gayi (429). Thoda ruko.")
            if (code == 401) throw IllegalStateException("Groq API key galat hai (401).")
            if (code !in 200..299) throw IllegalStateException("Groq error $code")

            val content = JSONObject(txt).getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").getString("content")
            val clean = content.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val j = JSONObject(clean)
            return Decision(
                name = j.optString("function", "none"),
                params = j.optJSONObject("params") ?: JSONObject(),
                reply = j.optString("reply", ""),
                fromShortcut = false
            )
        } finally {
            conn.disconnect()
        }
    }
}
