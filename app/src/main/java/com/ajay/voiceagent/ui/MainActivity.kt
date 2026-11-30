package com.ajay.voiceagent.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.ajay.voiceagent.actions.AgentAccessibilityService
import com.ajay.voiceagent.data.Db

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var db: Db
    private lateinit var statusTv: TextView
    private lateinit var historyTv: TextView
    private lateinit var langBtn: Button
    private lateinit var keyEt: EditText
    private lateinit var picovoiceEt: EditText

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

        // 2. On-device wake word
        root.addView(heading("2. Coco wake word (Picovoice)"))
        picovoiceEt = EditText(this).apply {
            hint = "Picovoice AccessKey"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("picovoice_access_key", ""))
        }
        root.addView(picovoiceEt)
        root.addView(btn("Picovoice key save karo") {
            val key = picovoiceEt.text.toString().trim()
            if (key.isBlank()) {
                picovoiceEt.error = "Picovoice Console AccessKey required"
            } else {
                prefs.edit().putString("picovoice_access_key", key).apply()
                picovoiceEt.error = null
                Toast.makeText(this, "Picovoice key saved on this device", Toast.LENGTH_SHORT).show()
            }
        })
        root.addView(TextView(this).apply {
            text = "Custom Coco .ppn model app/src/main/assets/coco_android.ppn mein add karna hoga. Key ko GitHub par commit na karein."
            textSize = 13f
        })

        // 3. Language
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

        // 5. History
        root.addView(heading("5. History"))
        historyTv = TextView(this).apply { textSize = 13f }
        root.addView(historyTv)
        root.addView(btn("History delete karo") {
            db.clearHistory()
            refresh()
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
