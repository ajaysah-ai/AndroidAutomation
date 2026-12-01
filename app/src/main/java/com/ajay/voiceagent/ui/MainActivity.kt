package com.ajay.voiceagent.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.ajay.voiceagent.brain.FunctionDef
import com.ajay.voiceagent.brain.Registry
import com.ajay.voiceagent.actions.AgentAccessibilityService
import com.ajay.voiceagent.data.Db

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var db: Db
    private lateinit var statusTv: TextView
    private lateinit var historyTv: TextView
    private lateinit var langBtn: Button
    private lateinit var keyEt: EditText
    private lateinit var guideSearchEt: EditText
    private lateinit var guideContainer: LinearLayout
    private var guideFunctions: List<FunctionDef> = emptyList()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("agent", MODE_PRIVATE)
        db = Db(this)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun heading(t: String) = TextView(this).apply {
        text = t
        textSize = 16f
        setPadding(0, dp(18), 0, dp(4))
        setTypeface(null, android.graphics.Typeface.BOLD)
    }

    private fun btn(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t
        setAllCaps(false)
        setOnClickListener { onClick() }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(32), dp(16), dp(24))
        }
        val scroll = ScrollView(this)
        scroll.addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(scroll)

        root.addView(TextView(this).apply {
            text = "🎤 Voice Agent"
            textSize = 24f
            setTypeface(null, android.graphics.Typeface.BOLD)
        })

        // 1. API key
        root.addView(heading("1. Groq API key"))
        keyEt = EditText(this).apply {
            hint = "gsk_... (multiple keys: comma separated)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("groq_key", ""))
        }
        root.addView(keyEt)
        root.addView(btn("Key save karo") {
            val candidate = keyEt.text.toString().trim()
            val keys = candidate.split(Regex("[,;\\n\\r]+")).map { it.trim() }.filter { it.isNotEmpty() }
            if (keys.isEmpty() || keys.any { !it.startsWith("gsk_") || it.any { ch -> ch.isWhitespace() || ch.isISOControl() } }) {
                keyEt.error = "Har key gsk_ se start ho. Multiple keys comma ya semicolon se alag karein"
                Toast.makeText(this, "API key save nahi hui. Apni Groq Console key paste karein.", Toast.LENGTH_LONG).show()
            } else {
                prefs.edit().putString("groq_key", candidate).apply()
                keyEt.error = null
                Toast.makeText(this, "${keys.size} Groq API key(s) saved", Toast.LENGTH_SHORT).show()
                refresh()
            }
        })

        // 2. Language
        root.addView(heading("2. Bolne ki language"))
        langBtn = btn("") {
            val cur = prefs.getString("lang", "hi-IN")
            prefs.edit().putString("lang", if (cur == "hi-IN") "en-IN" else "hi-IN").apply()
            refresh()
        }
        root.addView(langBtn)

        // 3. Permissions
        root.addView(heading("3. Permissions (ek baar)"))
        root.addView(btn("Mic, Call, Contacts, Notification allow") { askRuntimePerms() })
        root.addView(btn("Overlay (floating icon) allow") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(btn("Accessibility ON (screen read, scroll aur click ke liye)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(btn("Accessibility grey ho to: App info kholo") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            Toast.makeText(this, "Upar 3-dot menu me \"Allow restricted settings\" dabao", Toast.LENGTH_LONG).show()
        })
        statusTv = TextView(this).apply { textSize = 14f; setPadding(0, dp(8), 0, 0) }
        root.addView(statusTv)

        // 4. Start / Stop
        root.addView(heading("4. Floating icon"))
        root.addView(btn("▶ Start") { startAgent() })
        root.addView(btn("■ Stop") {
            stopService(Intent(this, FloatingService::class.java))
            Toast.makeText(this, "Band ho gaya", Toast.LENGTH_SHORT).show()
        })

        // 5. Features and command guide
        root.addView(heading("5. Features & command examples"))
        root.addView(TextView(this).apply {
            text = "Yahan dekhein agent kya kar sakta hai aur use kaise command deni hai. Example copy karke voice ya text command mein use karein. Hindi ko English letters (Hinglish) mein bol sakte hain."
            textSize = 14f
        })
        guideSearchEt = EditText(this).apply {
            hint = "Search: WhatsApp, music, scroll, call..."
            setSingleLine(true)
        }
        root.addView(guideSearchEt)
        root.addView(btn("Search features") { renderCommandGuide(guideSearchEt.text.toString()) })
        root.addView(btn("Show all features") {
            guideSearchEt.setText("")
            renderCommandGuide("")
        })
        guideContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(guideContainer)
        guideFunctions = try { Registry.load(this) } catch (_: Exception) { emptyList() }
        renderCommandGuide("")

        // 6. History
        root.addView(heading("6. History"))
        historyTv = TextView(this).apply { textSize = 13f }
        root.addView(historyTv)
        root.addView(btn("History delete karo") {
            db.clearHistory()
            refresh()
        })
    }

    private fun copyCommand(command: String) {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Example command", command))
        Toast.makeText(this, "Command copied", Toast.LENGTH_SHORT).show()
    }

    private fun addGuideCard(title: String, description: String, examples: List<String>, support: String) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(0xFFF1F3F5.toInt())
        }
        card.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        card.addView(TextView(this).apply {
            text = "$support\n$description"
            textSize = 13f
            setPadding(0, dp(3), 0, dp(6))
        })
        examples.forEach { example ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val command = TextView(this).apply {
                text = "• $example"
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(0, dp(5), dp(6), dp(5))
            }
            row.addView(command)
            row.addView(btn("Copy") { copyCommand(example) }.apply {
                minWidth = dp(64)
            })
            card.addView(row)
        }
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.setMargins(0, dp(5), 0, dp(5))
        guideContainer.addView(card, params)
    }

    private fun renderCommandGuide(rawQuery: String) {
        if (!::guideContainer.isInitialized) return
        guideContainer.removeAllViews()
        val query = rawQuery.trim().lowercase()
        val categories = listOf(
            Triple("Phone & app control", setOf("open_app", "system_action", "open_camera", "open_settings", "playstore_search"), "Built-in action"),
            Triple("YouTube & music", setOf("youtube_play", "music_play", "media_control"), "Built-in action"),
            Triple("Calls & messages", setOf("make_call", "send_sms", "whatsapp_send"), "Confirmation may be required"),
            Triple("Phone utilities", setOf("set_alarm", "set_timer", "flashlight", "volume", "navigate"), "Built-in action"),
            Triple("Screen understanding & UI control", setOf("ui_action"), "Accessibility / screen dependent")
        )
        var shown = 0
        categories.forEach { (title, names, support) ->
            guideFunctions.filter { it.name in names }.forEach { fn ->
                val searchable = (fn.name + " " + fn.description + " " + fn.examples.joinToString(" ")).lowercase()
                if (query.isEmpty() || searchable.contains(query) || title.lowercase().contains(query)) {
                    addGuideCard(fn.name.replace('_', ' ').replaceFirstChar { it.uppercase() }, fn.description, fn.examples, support)
                    shown++
                }
            }
        }

        val workflows = listOf(
            Triple("Instagram — screen-based navigation", "Open Instagram first. Tabs and controls depend on the installed app version and visible screen; use screen inspection if a control is not found.", listOf(
                "Instagram kholo aur home tab par jao",
                "Instagram kholo aur Reels tab open karo",
                "Instagram notifications kholo",
                "Instagram par @username search karo aur profile kholo",
                "Instagram DM kholo, @username search karo aur chat open karo"
            )),
            Triple("WhatsApp — chats and messages", "Chat navigation uses visible UI controls. Sending a message is a consequential action; review the recipient and message before sending.", listOf(
                "WhatsApp kholo aur Rahul ki chat search karo",
                "WhatsApp mein Mummy ki chat kholo",
                "Rahul ko WhatsApp par message bhejo: Main 10 minute mein aa raha hoon"
            )),
            Triple("YouTube — Home and Shorts", "YouTube tab navigation is screen-dependent. Video search and playback use the registered YouTube action.", listOf(
                "YouTube kholo aur Shorts tab open karo",
                "YouTube par cricket highlights search karo",
                "YouTube par Arijit Singh ke gaane chalao"
            )),
            Triple("Spotify — search and playback", "Song selection depends on the current Spotify screen. Playback controls use Android media controls.", listOf(
                "Spotify kholo",
                "Spotify par gym playlist search karo",
                "Spotify par next song chalao",
                "Music pause karo"
            )),
            Triple("Multi-step screen commands", "Agent should observe the current screen between steps. Some apps may block or change UI controls.", listOf(
                "Screen par search box dhoondo, uspe click karo aur cricket type karo",
                "Neeche scroll karo aur second video open karo",
                "Screen read karo aur visible buttons ke naam aur coordinates batao"
            ))
        )
        workflows.forEach { (title, description, examples) ->
            val searchable = (title + " " + description + " " + examples.joinToString(" ")).lowercase()
            if (query.isEmpty() || searchable.contains(query)) {
                addGuideCard(title, description, examples, "UI-dependent workflow")
                shown++
            }
        }
        if (shown == 0) {
            guideContainer.addView(TextView(this).apply {
                text = "Is search ke liye feature nahi mila. Dusra keyword try karein."
                textSize = 14f
                setPadding(0, dp(12), 0, dp(12))
            })
        }
        guideContainer.addView(TextView(this).apply {
            text = "Note: App-specific tab navigation, profile selection aur chat opening screen layout par depend karte hain. Feature example ka matlab guaranteed support nahi hai. Agar agent control locate na kar paye, pehle 'screen inspect karo' bolkar visible controls check karein. App ko close karne ke liye supported tareeka Home ya Back hai; Android doosre app ko force-stop karne nahi deta."
            textSize = 12f
            setPadding(0, dp(12), 0, dp(8))
        })
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun askRuntimePerms() {
        val list = arrayListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_CONTACTS
        )
        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(list.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    private fun startAgent() {
        if (!granted(Manifest.permission.RECORD_AUDIO)) {
            Toast.makeText(this, "Pehle Mic permission do", Toast.LENGTH_LONG).show()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Pehle Overlay permission do", Toast.LENGTH_LONG).show()
            return
        }
        startForegroundService(Intent(this, FloatingService::class.java))
        moveTaskToBack(true)
    }

    private fun mark(ok: Boolean) = if (ok) "✅" else "❌"

    private fun refresh() {
        val lang = prefs.getString("lang", "hi-IN")
        langBtn.text = if (lang == "hi-IN") "Abhi: Hindi + English mix (hi-IN). Badlo" else "Abhi: English (en-IN). Badlo"
        val hasKey = !prefs.getString("groq_key", "").isNullOrBlank()
        statusTv.text =
            "${mark(hasKey)} Groq key\n" +
                "${mark(granted(Manifest.permission.RECORD_AUDIO))} Mic\n" +
                "${mark(Settings.canDrawOverlays(this))} Overlay\n" +
                "${mark(AgentAccessibilityService.isEnabled)} Accessibility (optional)\n" +
                "${mark(granted(Manifest.permission.CALL_PHONE))} Direct call (optional)\n" +
                "${mark(granted(Manifest.permission.READ_CONTACTS))} Contacts (naam se call/message)"
        val h = db.recentHistory(30)
        historyTv.text = if (h.isEmpty()) "Abhi kuch nahi." else h.joinToString("\n\n")
    }
}
