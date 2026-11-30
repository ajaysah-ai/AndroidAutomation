package com.ajay.voiceagent.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.ajay.voiceagent.actions.ActionExecutor
import com.ajay.voiceagent.brain.Decision
import com.ajay.voiceagent.brain.FunctionDef
import com.ajay.voiceagent.brain.GroqClient
import com.ajay.voiceagent.brain.HybridSearch
import com.ajay.voiceagent.brain.Registry
import com.ajay.voiceagent.brain.Text
import com.ajay.voiceagent.data.Db
import com.ajay.voiceagent.safety.SafetyGuard
import com.ajay.voiceagent.safety.Verdict
import com.ajay.voiceagent.voice.SpeechManager
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Floating icon + chhota panel.
 * Icon tap: bolna shuru  ->  dobara tap: bolna khatam  ->  soch/action ke time tap: rok do.
 */
class FloatingService : Service(), SpeechManager.Callback {

    private enum class State { IDLE, LISTENING, THINKING, ACTING }

    companion object {
        private const val CH = "voice_agent"
        private const val ACTION_STOP = "com.ajay.voiceagent.STOP"
        private const val C_IDLE = 0xFF1976D2.toInt()
        private const val C_LISTEN = 0xFFD32F2F.toInt()
        private const val C_THINK = 0xFFF57C00.toInt()
        private const val C_ACT = 0xFF388E3C.toInt()
    }

    private val main = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()

    private lateinit var wm: WindowManager
    private lateinit var prefs: SharedPreferences
    private lateinit var db: Db
    private lateinit var defs: List<FunctionDef>
    private lateinit var defMap: Map<String, FunctionDef>
    private lateinit var search: HybridSearch
    private lateinit var groq: GroqClient
    private lateinit var executor: ActionExecutor
    private lateinit var speech: SpeechManager
    private var tts: TextToSpeech? = null
    private var wakeWord: com.ajay.voiceagent.voice.WakeWordManager? = null
    private val commandBuffer = StringBuilder()
    private val finalizeCommand = Runnable {
        val complete = commandBuffer.toString().trim()
        commandBuffer.clear()
        if (complete.isNotBlank() && state == State.LISTENING) {
            speech.cancel()
            process(complete)
        }
    }
    @Volatile private var ttsReady = false
    private var awaitingFollowUp = false

    private lateinit var icon: TextView
    private lateinit var iconLp: WindowManager.LayoutParams
    private lateinit var panel: LinearLayout
    private lateinit var panelLp: WindowManager.LayoutParams
    private lateinit var tvHeard: TextView
    private lateinit var tvDecision: TextView
    private lateinit var tvStatus: TextView
    private lateinit var rowConfirm: LinearLayout
    private lateinit var rowFeedback: LinearLayout
    private var panelShown = false

    private var state = State.IDLE
    @Volatile private var serviceDestroyed = false
    private var token = 0

    // Aakhri command ka data (feedback ke liye)
    private var lastText = ""
    private var lastNorm = ""
    private var lastFn = ""
    private var lastParams = JSONObject()
    private var lastOk = false
    private var lastHistId = -1L

    private val hideRunnable = Runnable { if (state == State.IDLE) hidePanel() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startAsForeground() // pehle foreground, warna Android crash karta hai
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Overlay permission do", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }

        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs = getSharedPreferences("agent", MODE_PRIVATE)
        db = Db(this)
        defs = Registry.load(this)
        defMap = defs.associateBy { it.name }
        search = HybridSearch(defs)
        groq = GroqClient(prefs)
        executor = ActionExecutor(this, groq)
        speech = SpeechManager(this, this)
        wakeWord = com.ajay.voiceagent.voice.WakeWordManager(this, {
            main.post {
                if (!serviceDestroyed && state == State.IDLE) startListening()
            }
        }, { error ->
            main.post { if (!serviceDestroyed) tvStatus.text = "Wake word: $error" }
        })
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) tts?.language = Locale("hi", "IN")
        }

        buildIcon()
        buildPanel()
        main.post { armWakeWord() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        serviceDestroyed = true
        token++
        main.removeCallbacksAndMessages(null)
        main.removeCallbacks(finalizeCommand)
        wakeWord?.destroy()
        wakeWord = null
        if (::speech.isInitialized) speech.destroy()
        tts?.stop()
        tts?.shutdown()
        if (::wm.isInitialized) {
            try { wm.removeView(icon) } catch (_: Exception) {}
            if (panelShown) try { wm.removeView(panel) } catch (_: Exception) {}
        }
        bg.shutdownNow()
        super.onDestroy()
    }

    // ---------- foreground notification ----------

    private fun startAsForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH, "Voice Agent", NotificationManager.IMPORTANCE_LOW))
        val stopPi = PendingIntent.getService(
            this, 0, Intent(this, FloatingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Band karo", stopPi
        ).build()
        val n = Notification.Builder(this, CH)
            .setContentTitle("Voice Agent chal raha hai")
            .setContentText("Icon tap karke bolo")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(stopAction)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, n)
        }
    }

    // ---------- UI build ----------

    private fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun rounded(color: Int, r: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(r).toFloat()
        setColor(color)
    }

    private fun overlayType() = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    private fun buildIcon() {
        icon = TextView(this).apply {
            text = "🎤"
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = circle(C_IDLE)
            elevation = dp(6).toFloat()
        }
        iconLp = WindowManager.LayoutParams(
            dp(56), dp(56), overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(8)
            y = dp(300)
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        icon.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = iconLp.x; startY = iconLp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (Math.abs(dx) > dp(8) || Math.abs(dy) > dp(8)) moved = true
                    if (moved) {
                        iconLp.x = startX + dx.toInt()
                        iconLp.y = startY + dy.toInt()
                        wm.updateViewLayout(icon, iconLp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onIconTap()
                    true
                }
                else -> false
            }
        }
        wm.addView(icon, iconLp)
    }

    private fun label(size: Float, bold: Boolean = false, color: Int = Color.WHITE) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(3), 0, dp(3))
    }

    private fun chip(text: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = rounded(color, 20)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.setMargins(0, dp(6), dp(10), 0)
        layoutParams = lp
        setOnClickListener { onClick() }
    }

    private fun buildPanel() {
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xEE202124.toInt(), 16)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        tvHeard = label(18f, true)
        tvDecision = label(14f, false, 0xFF8AB4F8.toInt())
        tvStatus = label(15f)
        rowConfirm = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        rowFeedback = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        val stop = chip("✕ STOP", 0xFF5F6368.toInt()) { cancelAll() }

        panel.addView(tvHeard)
        panel.addView(tvDecision)
        panel.addView(tvStatus)
        panel.addView(rowConfirm)
        panel.addView(rowFeedback)
        panel.addView(stop)

        panelLp = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(60)
        }
    }

    private fun showPanel() {
        main.removeCallbacks(hideRunnable)
        if (!panelShown) {
            wm.addView(panel, panelLp)
            panelShown = true
        }
    }

    private fun hidePanel() {
        if (panelShown) {
            try { wm.removeView(panel) } catch (_: Exception) {}
            panelShown = false
        }
    }

    private fun scheduleHide(ms: Long) {
        main.removeCallbacks(hideRunnable)
        main.postDelayed(hideRunnable, ms)
    }

    private fun setState(s: State) {
        state = s
        val (emoji, color) = when (s) {
            State.IDLE -> "🎤" to C_IDLE
            State.LISTENING -> "⏺" to C_LISTEN
            State.THINKING -> "🧠" to C_THINK
            State.ACTING -> "⚙" to C_ACT
        }
        icon.text = emoji
        icon.background = circle(color)
    }

    private fun resetPanelTexts() {
        tvHeard.text = ""
        tvDecision.text = ""
        tvStatus.text = ""
        rowConfirm.visibility = View.GONE
        rowFeedback.visibility = View.GONE
    }

    // ---------- flow ----------

    private fun onIconTap() {
        when (state) {
            State.IDLE -> startListening()
            State.LISTENING -> speech.stop()
            else -> cancelAll()
        }
    }

    private fun startListening() {
        wakeWord?.stop()
        main.removeCallbacks(finalizeCommand)
        commandBuffer.clear()
        if (!speech.available()) {
            Toast.makeText(this, "Is phone me speech recognition nahi hai", Toast.LENGTH_LONG).show()
            return
        }
        token++
        resetPanelTexts()
        showPanel()
        tvHeard.text = "Boliye..."
        setState(State.LISTENING)
        speech.start(prefs.getString("lang", "hi-IN") ?: "hi-IN")
    }

    private fun cancelAll() {
        token++
        main.removeCallbacks(finalizeCommand)
        commandBuffer.clear()
        speech.cancel()
        wakeWord?.stop()
        main.removeCallbacks(hideRunnable)
        setState(State.IDLE)
        hidePanel()
    }

    // SpeechManager.Callback
    override fun onPartial(text: String) {
        tvHeard.text = (commandBuffer.toString() + " " + text).trim()
    }

    override fun onFinal(text: String) {
        val clean = text.trim().replace(Regex("(?i)^(hi|hello|hey)\\s+coco[, ]*"), "")
            .replace(Regex("(?i)^coco[, ]*"), "").trim()
        if (clean.isNotBlank()) {
            if (commandBuffer.isNotEmpty()) commandBuffer.append(" ")
            commandBuffer.append(clean)
            tvHeard.text = commandBuffer.toString()
            main.removeCallbacks(finalizeCommand)
            main.postDelayed(finalizeCommand, 10_000L)
        }
        // SpeechRecognizer is one-shot; reopen it so pauses do not truncate a long command.
        if (state == State.LISTENING && !serviceDestroyed) {
            main.postDelayed({
                if (state == State.LISTENING && !serviceDestroyed) {
                    try { speech.start(prefs.getString("lang", "hi-IN") ?: "hi-IN") }
                    catch (_: Exception) { /* final buffer timer still safely completes */ }
                }
            }, 250L)
        }
    }

    override fun onError(msg: String) {
        if (state == State.LISTENING && commandBuffer.isNotEmpty() && !serviceDestroyed) {
            // Keep the existing 10-second deadline; silence errors must not reset it.
            main.postDelayed({
                if (state == State.LISTENING && !serviceDestroyed) {
                    try { speech.start(prefs.getString("lang", "hi-IN") ?: "hi-IN") } catch (_: Exception) {}
                }
            }, 500L)
            return
        }
        setState(State.IDLE)
        tvStatus.text = "⚠ $msg"
        armWakeWord()
        scheduleHide(4000)
    }

    private fun armWakeWord() {
        if (serviceDestroyed || state != State.IDLE) return
        val key = prefs.getString("picovoice_access_key", "").orEmpty()
        if (key.isBlank()) {
            tvStatus.text = "Coco wake word setup pending: Picovoice key + coco_android.ppn"
            return
        }
        val started = wakeWord?.start(key) == true
        if (started) tvStatus.text = "Coco sun raha hai (on-device wake word)"
    }

    private fun process(text: String) {
        val my = token
        lastText = text
        lastNorm = Text.norm(text)
        setState(State.THINKING)
        tvStatus.text = "Soch raha hoon..."

        bg.execute {
            var decision: Decision? = null
            try {
                // 1) Shortcut: pehle 👍 mila hua command, seedha chalao (Groq call nahi)
                val sc = db.getShortcut(lastNorm)
                val scDef = if (sc != null) defMap[sc.fn] else null
                if (sc != null && scDef != null && scDef.risk == 0) {
                    db.hitShortcut(lastNorm)
                    decision = Decision(sc.fn, JSONObject(sc.params), "", true)
                }
                // 2) Hybrid search + feedback re-order -> top 5 -> Groq
                if (decision == null) {
                    // Keep every registered tool available to Groq. A top-5 cutoff can hide
                    // the correct tool when the request uses Hindi/Hinglish wording.
                    val cands = search.search(text, db.stats(), defs.size).map { it.def }
                    decision = groq.decide(text, cands, db.conversationContext(30))
                }
            } catch (e: Exception) {
                val m = e.message ?: "Error"
                main.post {
                    if (my == token) {
                        setState(State.IDLE)
                        tvStatus.text = "⚠ $m"
                        scheduleHide(6000)
                    }
                }
                return@execute
            }
            val d = decision ?: return@execute
            main.post { if (my == token) onDecision(d) }
        }
    }

    private fun onDecision(d: Decision) {
        if (d.needsMoreInfo) {
            awaitingFollowUp = true
            db.insertHistory(lastText, "clarification", d.params.toString(), d.reply)
            tvDecision.text = "Ek detail chahiye"
            tvStatus.text = d.reply
            speakAndResume(d.reply)
            return
        }
        val def = defMap[d.name]
        if (def == null || d.name == "none") {
            setState(State.IDLE)
            tvDecision.text = ""
            tvStatus.text = if (d.reply.isNotBlank()) d.reply else "Samajh nahi aaya. Dobara bolo."
            if (d.reply.isNotBlank() && ttsReady) speakAndRearm(d.reply, "assistant_reply")
            else armWakeWord()
            db.insertHistory(lastText, "none", "{}", "samajh nahi aaya")
            scheduleHide(5000)
            return
        }
        awaitingFollowUp = false
        lastFn = def.name
        lastParams = d.params
        tvDecision.text = (if (d.fromShortcut) "⚡ " else "🧠 ") + def.name + "(" + Text.paramsToString(d.params) + ")"

        when (val v = SafetyGuard.check(def, d.params)) {
            is Verdict.Block -> {
                setState(State.IDLE)
                tvStatus.text = "⛔ " + v.msg
                db.insertHistory(lastText, def.name, d.params.toString(), "blocked")
                scheduleHide(6000)
            }
            is Verdict.Confirm -> {
                setState(State.IDLE)
                tvStatus.text = v.msg
                showConfirm(def, d)
            }
            is Verdict.Allow -> execute(def, d)
        }
    }

    private fun showConfirm(def: FunctionDef, d: Decision) {
        rowConfirm.removeAllViews()
        rowConfirm.addView(chip("✅ Haan", 0xFF388E3C.toInt()) {
            rowConfirm.visibility = View.GONE
            execute(def, d)
        })
        rowConfirm.addView(chip("❌ Nahi", 0xFFD32F2F.toInt()) {
            rowConfirm.visibility = View.GONE
            tvStatus.text = "Cancel kar diya"
            db.insertHistory(lastText, def.name, d.params.toString(), "cancel")
            scheduleHide(2500)
        })
        rowConfirm.visibility = View.VISIBLE
        main.removeCallbacks(hideRunnable)
    }

    private fun execute(def: FunctionDef, d: Decision) {
        val my = token
        setState(State.ACTING)
        tvStatus.text = "Taking action..."
        // Android actions can block (package manager, content resolver, intents).
        // Run them off the main thread, then update the overlay on the main thread.
        bg.execute {
            if (my != token || serviceDestroyed) return@execute
            val r = executor.run(def.name, d.params)
            main.post {
                if (my != token || serviceDestroyed) return@post
                lastOk = r.ok
                tvStatus.text = (if (r.ok) "✅ " else "❌ ") + r.msg
                if (ttsReady && r.msg.isNotBlank()) speakAndRearm(r.msg, "action_result")
                else armWakeWord()
                db.bumpUse(def.name)
                lastHistId = db.insertHistory(lastText, def.name, d.params.toString(), if (r.ok) "success" else "fail: ${r.msg}")
                setState(State.IDLE)
                showFeedback()
                scheduleHide(12000)
            }
        }
    }

    private fun speakAndRearm(message: String, utteranceId: String) {
        val engine = tts ?: return
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { main.post { armWakeWord() } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { main.post { armWakeWord() } }
        })
        engine.speak(message, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    /** Speak a clarification through the phone speaker, then keep the task listening. */
    private fun speakAndResume(message: String) {
        val engine = tts
        if (engine == null || !ttsReady || message.isBlank()) {
            tvStatus.text = message + " (Jawab dene ke liye mic tap karein)"
            setState(State.IDLE)
            return
        }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                main.post {
                    if (awaitingFollowUp && !serviceDestroyed) resumeFollowUpListening()
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                main.post { if (awaitingFollowUp) setState(State.IDLE) }
            }
        })
        engine.speak(message, TextToSpeech.QUEUE_FLUSH, null, "follow_up_prompt")
    }

    private fun resumeFollowUpListening() {
        if (!awaitingFollowUp || serviceDestroyed) return
        if (!speech.available()) {
            setState(State.IDLE)
            tvStatus.text = "Mic dobara start nahi hua. Icon tap karke jawab dein."
            return
        }
        setState(State.LISTENING)
        tvStatus.text = "Aapka jawab sun raha hoon..."
        speech.start(prefs.getString("lang", "hi-IN") ?: "hi-IN")
    }

    private fun showFeedback() {
        rowFeedback.removeAllViews()
        rowFeedback.addView(chip("👍", 0xFF388E3C.toInt()) { giveFeedback(1) })
        rowFeedback.addView(chip("👎", 0xFFD32F2F.toInt()) { giveFeedback(-1) })
        rowFeedback.visibility = View.VISIBLE
    }

    private fun giveFeedback(fb: Int) {
        val fn = lastFn
        val id = lastHistId
        val norm = lastNorm
        val params = lastParams.toString()
        val risk = defMap[fn]?.risk ?: 1
        val ok = lastOk
        bg.execute {
            db.addFeedback(fn, fb)
            if (id >= 0) db.setFeedback(id, fb)
            if (fb > 0 && ok && risk == 0) db.upsertShortcut(norm, fn, params)
            if (fb < 0) db.deleteShortcut(norm)
        }
        rowFeedback.visibility = View.GONE
        tvStatus.text = tvStatus.text.toString() + "  (feedback mila)"
        scheduleHide(2500)
    }
}
