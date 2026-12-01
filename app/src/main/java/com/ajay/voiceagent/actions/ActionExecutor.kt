package com.ajay.voiceagent.actions

import android.Manifest
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import android.accessibilityservice.AccessibilityService
import com.ajay.voiceagent.brain.Text
import com.ajay.voiceagent.brain.GroqClient
import com.ajay.voiceagent.safety.SafetyGuard
import org.json.JSONObject
import java.util.Locale

class ActionExecutor(private val ctx: Context, private val groq: GroqClient) {

    data class Result(val ok: Boolean, val msg: String)

    private val defaultCountryCode = "91" // India. 10 digit number par ye lagega.

    fun run(name: String, p: JSONObject): Result = try {
        when (name) {
            "open_app" -> openApp(p)
            "youtube_play" -> youtube(p)
            "music_play" -> music(p)
            "media_control" -> mediaControl(p)
            "make_call" -> makeCall(p)
            "send_sms" -> sendSms(p)
            "whatsapp_send" -> whatsappSend(p)
            "set_alarm" -> setAlarm(p)
            "set_timer" -> setTimer(p)
            "flashlight" -> flashlight(p)
            "volume" -> volume(p)
            "navigate" -> navigate(p)
            "open_camera" -> openCamera()
            "open_settings" -> openSettings(p)
            "playstore_search" -> playstore(p)
            "system_action" -> systemAction(p)
            "ui_action" -> uiAction(p)
            else -> Result(false, "Ye function mujhe nahi aata: $name")
        }
    } catch (e: Exception) {
        Result(false, "Error: ${e.message}")
    }

    // ---------- helpers ----------

    private fun tryStart(vararg intents: Intent): Boolean {
        for (i in intents) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                ctx.startActivity(i)
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        return false
    }

    private fun has(perm: String) = ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    private fun isNumber(s: String) = s.count { it.isDigit() } >= 7

    /** Capitalize the first Latin letter without changing Hindi/other scripts. */
    private fun sentenceCase(value: String): String =
        value.trim().replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
        }

    data class ContactMatch(val displayName: String, val number: String, val score: Int)

    /**
     * Normalize labels such as "Suraj Bhai (SAFETY)" without treating the
     * SAFETY tag as part of the person's name. Also tolerate command wrappers
     * accidentally included by speech/LLM extraction (e.g. "contact-Suraj").
     */
    private fun contactKey(raw: String): String {
        var value = raw.trim()
        value = value.replace(Regex("(?i)^\\s*(contact|person|name)\\s*[-:=]\\s*"), "")
        value = value.replace(Regex("(?i)^\\s*(please\\s+)?(call|phone|dial)\\s+"), "")
        value = value.replace(Regex("(?i)\\s+(please|ko|ka|ki|se)$"), "")
        // Contact labels often carry account/source tags in brackets.
        repeat(3) {
            value = value.replace(Regex("\\s*[（(\\[【][^）)\\]】]*[）)\\]】]\\s*$"), "")
        }
        return Text.norm(value)
    }

    private fun withoutHonorific(name: String): String {
        val honorifics = setOf("bhai", "ji", "sir", "madam", "didi", "bro")
        val parts = name.split(" ").filter { it.isNotBlank() }.toMutableList()
        while (parts.size > 1 && parts.last() in honorifics) parts.removeAt(parts.lastIndex)
        return parts.joinToString(" ")
    }

    private fun contactScore(requested: String, saved: String): Int {
        if (requested.isBlank() || saved.isBlank()) return 0
        if (requested == saved) return 100
        // "Suraj" and "Suraj Bhai" are equivalent only as a unique honorific variant.
        if (withoutHonorific(requested) == withoutHonorific(saved)) return 95
        // Word order can differ in speech recognition; require the same full token set.
        val a = requested.split(" ").filter { it.isNotBlank() }.toSet()
        val b = saved.split(" ").filter { it.isNotBlank() }.toSet()
        if (a.size > 1 && a == b) return 90
        if (saved.startsWith(requested) || saved.contains(requested)) return 60
        return 0
    }

    private fun resolveContactMatches(contact: String): List<ContactMatch> {
        if (!has(Manifest.permission.READ_CONTACTS)) return emptyList()
        val requested = contactKey(contact)
        if (requested.isBlank()) return emptyList()
        val byNumber = LinkedHashMap<String, ContactMatch>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            null
        )?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val name = if (nameIndex >= 0) cursor.getString(nameIndex).orEmpty() else ""
                val number = if (numberIndex >= 0) cursor.getString(numberIndex).orEmpty() else ""
                if (name.isBlank() || number.isBlank()) continue
                val score = contactScore(requested, contactKey(name))
                if (score <= 0) continue
                val numberKey = number.filter { it.isDigit() }
                if (numberKey.isBlank()) continue
                val previous = byNumber[numberKey]
                if (previous == null || score > previous.score) {
                    byNumber[numberKey] = ContactMatch(name, number, score)
                }
            }
        }
        return byNumber.values.sortedWith(compareByDescending<ContactMatch> { it.score }.thenBy { it.displayName })
    }

    private fun bestContactMatches(contact: String): List<ContactMatch> {
        val matches = resolveContactMatches(contact)
        val bestScore = matches.maxOfOrNull { it.score } ?: return emptyList()
        return matches.filter { it.score == bestScore }
    }

    private fun resolveNumber(contact: String): String? {
        if (isNumber(contact)) return contact.filter { it.isDigit() || it == '+' }
        val best = bestContactMatches(contact)
        // Never guess between two different phone numbers, even if names look alike.
        return best.singleOrNull()?.takeIf { it.score >= 90 }?.number
    }

    private fun contactFailureMessage(contact: String): String {
        val all = resolveContactMatches(contact)
        val bestScore = all.maxOfOrNull { it.score } ?: 0
        val best = all.filter { it.score == bestScore }

        // Multiple phone numbers for the same saved name are not duplicate people.
        // Ask the user to distinguish by the last four digits instead of guessing.
        if (bestScore >= 90 && best.size > 1) {
            val choices = best.take(5).joinToString("; ") { match ->
                val last4 = match.number.filter { it.isDigit() }.takeLast(4)
                "${match.displayName} (•••• $last4)"
            }
            return "Is contact ke multiple numbers hain: $choices. Kaun sa number use karna hai? Last 4 digits boliye."
        }
        if (bestScore >= 90 && best.size == 1) {
            val only = best.single()
            return "Contact ${only.displayName} mila, lekin number resolve nahi hua. Contacts permission aur phone number check karein."
        }

        val suggestions = all.distinctBy { it.displayName.lowercase() to it.number.filter { ch -> ch.isDigit() } }
            .take(3)
        if (suggestions.isNotEmpty()) {
            val labels = suggestions.joinToString("; ") { match ->
                val last4 = match.number.filter { it.isDigit() }.takeLast(4)
                "${match.displayName} (•••• $last4)"
            }
            return "Exact naam match nahi hua. Kya inme se koi sahi hai: $labels? Naam ya number ke last 4 digits confirm karein."
        }
        return "\"$contact\" naam ka contact nahi mila. Contact ka naam phone me saved naam ke kareeb boliye."
    }

    private fun needContactsMsg(contact: String): String? =
        if (!isNumber(contact) && !has(Manifest.permission.READ_CONTACTS))
            "Contacts permission do, tab naam se number dhundh paunga." else null

    private fun waNumber(raw: String): String {
        var d = raw.filter { it.isDigit() }
        if (d.length == 11 && d.startsWith("0")) d = d.substring(1)
        if (d.length == 10) d = defaultCountryCode + d
        return d
    }

    private fun installed(pkg: String): Boolean = try {
        ctx.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    // ---------- actions ----------

    private fun openApp(p: JSONObject): Result {
        val q = p.optString("app_name").trim()
        if (q.isEmpty()) return Result(false, "App ka naam samajh nahi aaya")
        if (SafetyGuard.isBlocked("", q)) return Result(false, "Banking/payment app ko main touch nahi karta.")

        val pm = ctx.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val apps = pm.queryIntentActivities(main, 0)
        val qn = Text.norm(q)
        val qTri = Text.trigrams(q)

        var bestPkg: String? = null
        var bestLabel = ""
        var bestScore = 0.0
        for (ri in apps) {
            val pkg = ri.activityInfo.packageName
            if (pkg == ctx.packageName) continue
            val label = ri.loadLabel(pm).toString()
            val ln = Text.norm(label)
            val score = when {
                ln == qn -> 1.0
                ln.contains(qn) || qn.contains(ln) && ln.length >= 3 -> 0.85
                else -> Text.cosine(qTri, Text.trigrams(label))
            }
            if (score > bestScore) {
                bestScore = score; bestPkg = pkg; bestLabel = label
            }
        }
        if (bestPkg == null || bestScore < 0.5) return Result(false, "\"$q\" naam ka app nahi mila")
        if (SafetyGuard.isBlocked(bestPkg, bestLabel)) {
            return Result(false, "Banking/payment app ko main touch nahi karta.")
        }
        val launch = pm.getLaunchIntentForPackage(bestPkg) ?: return Result(false, "App khul nahi paya")
        return if (tryStart(launch)) Result(true, "$bestLabel khul gaya") else Result(false, "App khul nahi paya")
    }

    private fun youtube(p: JSONObject): Result {
        val q = p.optString("query").trim()
        if (q.isEmpty()) return Result(false, "Kya search karna hai?")
        val uri = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))
        val ok = tryStart(
            Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.youtube"),
            Intent(Intent.ACTION_VIEW, uri)
        )
        return if (ok) Result(true, "YouTube par \"$q\" ke results khul gaye") else Result(false, "YouTube nahi khul paya")
    }

    private fun music(p: JSONObject): Result {
        val q = p.optString("query").trim()
        val app = p.optString("app", "spotify").lowercase()
        val pkg = if (app.contains("yt") || app.contains("youtube")) "com.google.android.apps.youtube.music" else "com.spotify.music"
        if (q.isEmpty()) {
            val l = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return Result(false, "Music app nahi mila")
            return if (tryStart(l)) Result(true, "Music app khul gaya") else Result(false, "Music app nahi khul paya")
        }
        val i = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .setPackage(pkg)
            .putExtra(SearchManager.QUERY, q)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
        if (tryStart(i)) return Result(true, "\"$q\" chalane ki koshish ki")
        // fallback: YouTube search
        return youtube(JSONObject().put("query", q))
    }

    private fun mediaControl(p: JSONObject): Result {
        val code = when (p.optString("action").lowercase()) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return Result(true, "Media control bhej diya")
    }

    private fun makeCall(p: JSONObject): Result {
        val contact = p.optString("contact").trim()
        if (contact.isEmpty()) return Result(false, "Kisko call karna hai?")
        needContactsMsg(contact)?.let { return Result(false, it) }
        val num = resolveNumber(contact) ?: return Result(false, contactFailureMessage(contact))
        val uri = Uri.parse("tel:" + Uri.encode(num))
        val action = if (has(Manifest.permission.CALL_PHONE)) Intent.ACTION_CALL else Intent.ACTION_DIAL
        return if (tryStart(Intent(action, uri))) Result(true, "Call: $contact") else Result(false, "Call nahi lag paya")
    }

    private fun sendSms(p: JSONObject): Result {
        val contact = p.optString("contact").trim()
        val msg = sentenceCase(p.optString("message"))
        if (contact.isEmpty()) return Result(false, "Kisko SMS bhejna hai?")
        needContactsMsg(contact)?.let { return Result(false, it) }
        val num = resolveNumber(contact) ?: run {
            val suggestions = resolveContactMatches(contact).take(3).joinToString(", ") { it.displayName }
            return Result(false, if (suggestions.isNotBlank()) "Exact contact nahi mila. Kya aapka matlab $suggestions hai? Pura naam confirm karein." else "\"$contact\" naam ka exact contact nahi mila. Pura naam boliye.")
        }
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(num))).putExtra("sms_body", msg)
        return if (tryStart(i)) Result(true, "SMS ready hai. Send aap dabaiye.") else Result(false, "SMS app nahi khula")
    }

    private fun whatsappSend(p: JSONObject): Result {
        val contact = p.optString("contact").trim()
        val msg = p.optString("message")
        if (contact.isEmpty()) return Result(false, "Kisko message bhejna hai?")
        needContactsMsg(contact)?.let { return Result(false, it) }
        val num = resolveNumber(contact) ?: run {
            val suggestions = resolveContactMatches(contact).take(3).joinToString(", ") { it.displayName }
            return Result(false, if (suggestions.isNotBlank()) "Exact contact nahi mila. Kya aapka matlab $suggestions hai? Pura naam confirm karein." else "\"$contact\" naam ka exact contact nahi mila. Pura naam boliye.")
        }
        val pkg = when {
            installed("com.whatsapp") -> "com.whatsapp"
            installed("com.whatsapp.w4b") -> "com.whatsapp.w4b"
            else -> return Result(false, "WhatsApp installed nahi hai")
        }
        val uri = Uri.parse("https://wa.me/" + waNumber(num) + "?text=" + Uri.encode(msg))
        val auto = AgentAccessibilityService.isEnabled
        if (auto) AgentAccessibilityService.requestAutoSend()
        val ok = tryStart(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))
        return when {
            !ok -> Result(false, "WhatsApp nahi khula")
            auto -> Result(true, "Message bhej raha hoon...")
            else -> Result(true, "Chat khul gaya. Send aap dabaiye (Accessibility ON nahi hai).")
        }
    }

    private fun setAlarm(p: JSONObject): Result {
        val h = p.optInt("hour", -1)
        val m = p.optInt("minute", 0)
        if (h !in 0..23 || m !in 0..59) return Result(false, "Alarm ka time samajh nahi aaya")
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h)
            .putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_MESSAGE, p.optString("label", ""))
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        return if (tryStart(i)) Result(true, "Alarm laga diya: %02d:%02d".format(h, m)) else Result(false, "Alarm nahi laga")
    }

    private fun setTimer(p: JSONObject): Result {
        val s = p.optInt("seconds", 0)
        if (s <= 0) return Result(false, "Timer ka time samajh nahi aaya")
        val i = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, s)
            .putExtra(AlarmClock.EXTRA_MESSAGE, p.optString("label", ""))
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        return if (tryStart(i)) Result(true, "Timer laga diya: $s second") else Result(false, "Timer nahi laga")
    }

    private fun flashlight(p: JSONObject): Result {
        val on = !p.optString("state", "on").lowercase().startsWith("off")
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return Result(false, "Flash nahi mila")
        cm.setTorchMode(id, on)
        return Result(true, if (on) "Torch on" else "Torch off")
    }

    private fun volume(p: JSONObject): Result {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val s = AudioManager.STREAM_MUSIC
        when (p.optString("action").lowercase()) {
            "up" -> am.adjustStreamVolume(s, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "down" -> am.adjustStreamVolume(s, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            "mute" -> am.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
            "max" -> am.setStreamVolume(s, am.getStreamMaxVolume(s), AudioManager.FLAG_SHOW_UI)
            else -> return Result(false, "Volume ka action samajh nahi aaya")
        }
        return Result(true, "Volume ho gaya")
    }

    private fun navigate(p: JSONObject): Result {
        val place = p.optString("place").trim()
        if (place.isEmpty()) return Result(false, "Kahan jana hai?")
        val ok = tryStart(
            Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(place)))
                .setPackage("com.google.android.apps.maps"),
            Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(place)))
        )
        return if (ok) Result(true, "Maps me \"$place\" khul gaya") else Result(false, "Maps nahi khula")
    }

    private fun openCamera(): Result =
        if (tryStart(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))) Result(true, "Camera khul gaya")
        else Result(false, "Camera nahi khula")

    private fun openSettings(p: JSONObject): Result {
        val action = when (p.optString("page").lowercase()) {
            "wifi", "wi-fi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return if (tryStart(Intent(action))) Result(true, "Settings khul gayi") else Result(false, "Settings nahi khuli")
    }

    private fun playstore(p: JSONObject): Result {
        val q = p.optString("query").trim()
        if (q.isEmpty()) return Result(false, "Kaun sa app dhundna hai?")
        val ok = tryStart(
            Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=" + Uri.encode(q) + "&c=apps"))
                .setPackage("com.android.vending"),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=" + Uri.encode(q) + "&c=apps"))
        )
        return if (ok) Result(true, "Play Store me \"$q\" dhundh diya. Install aap dabaiye.") else Result(false, "Play Store nahi khula")
    }

    /** Generic visible-screen interaction via the user's enabled Accessibility service. */
    private fun uiAction(p: JSONObject): Result {
        val action = p.optString("action").trim().lowercase()
        val target = p.optString("target").trim()
        val value = p.optString("value")
        if (action !in setOf("inspect", "vision", "tap", "click", "type", "scroll_down", "scroll_up", "back")) {
            return Result(false, "Action inspect, vision, tap, click, type, scroll_down, scroll_up ya back hona chahiye")
        }
        if (action == "type" && value.isBlank()) return Result(false, "Kaunsa text type karna hai?")
        if (action == "tap") {
            val x = target.toFloatOrNull() ?: return Result(false, "Tap ke liye valid X coordinate dein")
            val y = value.toFloatOrNull() ?: return Result(false, "Tap ke liye valid Y coordinate dein")
            if (x < 0 || y < 0 || x >= ctx.resources.displayMetrics.widthPixels || y >= ctx.resources.displayMetrics.heightPixels)
                return Result(false, "Coordinates current screen ke bahar hain; screen dobara inspect karein")
        }
        if (action == "vision") {
            return try {
                val image = AgentAccessibilityService.captureScreenBase64()
                if (image.startsWith("SCREENSHOT_ERROR:", ignoreCase = true)) {
                    return Result(false, image.removePrefix("SCREENSHOT_ERROR:").trim())
                }
                if (image.isBlank()) {
                    return Result(false, "Screenshot empty hai. Accessibility service ON karke dobara try karein.")
                }
                val tree = AgentAccessibilityService.uiAction("inspect")
                val dm = ctx.resources.displayMetrics
                val answer = groq.inspectScreen(image, p.optString("question"), dm.widthPixels, dm.heightPixels, tree)
                val parsed = try { JSONObject(answer) } catch (_: Exception) { null }
                if (parsed == null) Result(true, answer.take(1800)) else {
                    val summary = parsed.optString("summary", "Screen analyse ho gayi")
                    val elements = parsed.optJSONArray("elements") ?: org.json.JSONArray()
                    val lines = ArrayList<String>()
                    for (i in 0 until minOf(elements.length(), 16)) {
                        val el = elements.optJSONObject(i) ?: continue
                        val confidence = el.optDouble("confidence", 0.0)
                        val label = el.optString("label", "Control")
                        val type = el.optString("type", "unknown")
                        val x = el.optInt("x", -1); val y = el.optInt("y", -1)
                        val bounds = "bounds=[${el.optInt("left")},${el.optInt("top")},${el.optInt("right")},${el.optInt("bottom")}]"
                        lines.add("$label ($type) — centre X:$x Y:$y, $bounds, confidence=${"%.2f".format(Locale.US, confidence)}")
                    }
                    Result(true, summary + if (lines.isEmpty()) "" else "\n" + lines.joinToString("\n"))
                }
            } catch (e: Exception) { Result(false, e.message ?: "Vision error") }
        }
        val result = AgentAccessibilityService.uiAction(action, target, value)
        val failed = listOf("Accessibility service", "Koi active", "Security", "Is screen", "Unknown", "Target", "Click ke", "Text enter nahi", "Is control", "Coordinates screen")
        return Result(failed.none { result.startsWith(it) }, result)
    }
    private fun systemAction(p: JSONObject): Result {
        val svc = AgentAccessibilityService.instance
            ?: return Result(false, "Accessibility ON karo, tab ye kaam hoga")
        val a = when (p.optString("action").lowercase()) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            else -> return Result(false, "Action samajh nahi aaya")
        }
        return if (svc.performGlobalAction(a)) Result(true, "Ho gaya") else Result(false, "Nahi ho paya")
    }
}
