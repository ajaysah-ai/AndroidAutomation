package com.ajay.voiceagent.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Stat(val likes: Int, val dislikes: Int, val uses: Int)
data class Shortcut(val fn: String, val params: String)

/** Sab kuch phone ke andar. Kahin upload nahi hota. */
class Db(ctx: Context) : SQLiteOpenHelper(ctx, "agent.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE function_stats(function_id TEXT PRIMARY KEY, likes INTEGER DEFAULT 0, " +
                "dislikes INTEGER DEFAULT 0, use_count INTEGER DEFAULT 0, last_used INTEGER DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE command_history(id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER, " +
                "spoken_text TEXT, chosen_function TEXT, params_json TEXT, result TEXT, feedback INTEGER DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE shortcuts(normalized_text TEXT PRIMARY KEY, function_id TEXT, " +
                "params_json TEXT, hit_count INTEGER DEFAULT 0)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    @Synchronized
    fun stats(): Map<String, Stat> {
        val m = HashMap<String, Stat>()
        readableDatabase.rawQuery(
            "SELECT function_id, likes, dislikes, use_count FROM function_stats", null
        ).use { c ->
            while (c.moveToNext()) m[c.getString(0)] = Stat(c.getInt(1), c.getInt(2), c.getInt(3))
        }
        return m
    }

    private fun ensureStat(fn: String) {
        writableDatabase.execSQL("INSERT OR IGNORE INTO function_stats(function_id) VALUES(?)", arrayOf(fn))
    }

    @Synchronized
    fun bumpUse(fn: String) {
        ensureStat(fn)
        writableDatabase.execSQL(
            "UPDATE function_stats SET use_count = use_count + 1, last_used = ? WHERE function_id = ?",
            arrayOf<Any>(System.currentTimeMillis(), fn)
        )
    }

    @Synchronized
    fun addFeedback(fn: String, delta: Int) {
        ensureStat(fn)
        val col = if (delta > 0) "likes" else "dislikes"
        writableDatabase.execSQL("UPDATE function_stats SET $col = $col + 1 WHERE function_id = ?", arrayOf(fn))
    }

    @Synchronized
    fun insertHistory(spoken: String, fn: String, params: String, result: String): Long {
        val cv = ContentValues()
        cv.put("time", System.currentTimeMillis())
        cv.put("spoken_text", spoken)
        cv.put("chosen_function", fn)
        cv.put("params_json", params)
        cv.put("result", result)
        cv.put("feedback", 0)
        return writableDatabase.insert("command_history", null, cv)
    }

    @Synchronized
    fun setFeedback(id: Long, fb: Int) {
        writableDatabase.execSQL("UPDATE command_history SET feedback = ? WHERE id = ?", arrayOf<Any>(fb, id))
    }

    @Synchronized
    fun recentHistory(n: Int): List<String> {
        val fmt = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())
        val out = ArrayList<String>()
        readableDatabase.rawQuery(
            "SELECT time, spoken_text, chosen_function, result, feedback FROM command_history ORDER BY id DESC LIMIT $n",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val fb = when (c.getInt(4)) {
                    1 -> " 👍"
                    -1 -> " 👎"
                    else -> ""
                }
                out.add("${fmt.format(Date(c.getLong(0)))}  \"${c.getString(1)}\"\n   → ${c.getString(2)} | ${c.getString(3)}$fb")
            }
        }
        return out
    }

    /** Recent user turns and assistant outcomes for multi-turn follow-up context. */
    @Synchronized
    fun conversationContext(n: Int = 10): List<String> {
        val out = ArrayList<String>()
        readableDatabase.rawQuery(
            "SELECT spoken_text, chosen_function, params_json, result FROM command_history ORDER BY id DESC LIMIT ?",
            arrayOf(n.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val spoken = c.getString(0) ?: continue
                out.add("USER: " + spoken)
                val fn = c.getString(1) ?: "none"
                val params = c.getString(2) ?: "{}"
                val result = c.getString(3) ?: ""
                if (result.isNotBlank()) out.add("ASSISTANT: Previous action " + fn + " params " + params + ". Result: " + result)
            }
        }
        return out.asReversed()
    }

    @Synchronized
    fun clearHistory() {
        writableDatabase.execSQL("DELETE FROM command_history")
    }

    @Synchronized
    fun getShortcut(norm: String): Shortcut? {
        readableDatabase.rawQuery(
            "SELECT function_id, params_json FROM shortcuts WHERE normalized_text = ?", arrayOf(norm)
        ).use { c ->
            if (c.moveToFirst()) return Shortcut(c.getString(0), c.getString(1))
        }
        return null
    }

    @Synchronized
    fun upsertShortcut(norm: String, fn: String, params: String) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO shortcuts(normalized_text, function_id, params_json, hit_count) " +
                "VALUES(?, ?, ?, COALESCE((SELECT hit_count FROM shortcuts WHERE normalized_text = ?), 0))",
            arrayOf(norm, fn, params, norm)
        )
    }

    @Synchronized
    fun hitShortcut(norm: String) {
        writableDatabase.execSQL(
            "UPDATE shortcuts SET hit_count = hit_count + 1 WHERE normalized_text = ?", arrayOf(norm)
        )
    }

    @Synchronized
    fun deleteShortcut(norm: String) {
        writableDatabase.execSQL("DELETE FROM shortcuts WHERE normalized_text = ?", arrayOf(norm))
    }
}
