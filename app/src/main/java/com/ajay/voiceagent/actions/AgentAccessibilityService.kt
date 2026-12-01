package com.ajay.voiceagent.actions

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.view.Display
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.Executor
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Accessibility bridge for ordinary, visible app UI.
 * Sensitive apps and system permission/authentication surfaces are never automated.
 * Existing WhatsApp send behavior remains opt-in and time-limited.
 */
class AgentAccessibilityService : AccessibilityService() {

    companion object {
        private val SENSITIVE_PACKAGES = setOf(
            "com.google.android.apps.walletnfcrel", "com.phonepe.app",
            "net.one97.paytm", "com.google.android.gms", "com.android.settings"
        )

        @Volatile var instance: AgentAccessibilityService? = null
            private set
        @Volatile private var sendUntil = 0L
        val isEnabled: Boolean get() = instance != null

        fun requestAutoSend() { sendUntil = System.currentTimeMillis() + 15000 }

        fun captureScreenBase64(): String {
            val service = instance ?: return ""
            return service.captureScreenBase64Internal()
        }

        /** Runs an ordinary UI action on the accessibility service thread. */
        fun uiAction(action: String, target: String = "", value: String = ""): String {
            val service = instance ?: return "Accessibility service enabled nahi hai"
            return service.runUiAction(action, target, value)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }
    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || System.currentTimeMillis() > sendUntil) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != pkg) return
        val btn = findSendButton(root, pkg) ?: return
        if (btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) sendUntil = 0L
    }

    private fun runUiAction(action: String, target: String, value: String): String {
        if (Looper.myLooper() == Looper.getMainLooper()) return performUiAction(action, target, value)
        val result = AtomicReference("UI action timeout")
        val latch = CountDownLatch(1)
        mainHandler.post {
            try { result.set(performUiAction(action, target, value)) }
            catch (e: Exception) { result.set("UI action error: ${e.message}") }
            finally { latch.countDown() }
        }
        latch.await(2500, TimeUnit.MILLISECONDS)
        return result.get()
    }

    private fun performUiAction(action: String, target: String, value: String): String {
        val root = rootInActiveWindow ?: return "Koi active app screen nahi mila"
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isBlank() || pkg == packageName) return "Is screen par UI automation available nahi hai"
        if (isSensitive(pkg)) return "Security ke liye banking, payment, authentication aur Settings screens par automation band hai"
        if (root.className?.toString()?.contains("Permission", true) == true) {
            return "Android permission dialog ko user khud handle kare"
        }

        return when (action.lowercase()) {
            "inspect" -> {
                val lines = ArrayList<String>()
                collectNodeDetails(root, lines, 0)
                lines.take(100).joinToString("\n").ifBlank { "Screen par readable controls nahi mile" }
            }
            "tap" -> {
                val x = target.toFloatOrNull() ?: return "X coordinate invalid hai"
                val y = value.toFloatOrNull() ?: return "Y coordinate invalid hai"
                val dm = resources.displayMetrics
                if (x < 0 || y < 0 || x >= dm.widthPixels || y >= dm.heightPixels) return "Coordinates screen ke bahar hain (${dm.widthPixels}x${dm.heightPixels})"
                val path = android.graphics.Path().apply { moveTo(x, y) }
                val gesture = android.accessibilityservice.GestureDescription.Builder()
                    .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 90))
                    .build()
                if (dispatchGesture(gesture, null, null)) "Coordinate tap bheja: x=${x.toInt()}, y=${y.toInt()}" else "Coordinate tap dispatch nahi hua"
            }
            "click" -> {
                if (target.isBlank()) return "Click ke liye button ya text ka naam dein"
                val node = findTarget(root, target) ?: return "Screen par '$target' nahi mila"
                val clickable = clickableAncestor(node) ?: node
                if (clickable.isEnabled && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    "'$target' par click kiya"
                else "Is control par click nahi ho paya"
            }
            "type" -> {
                if (value.isBlank()) return "Type karne ke liye text nahi mila"
                val node = if (target.isBlank()) findFocusedEditable(root) else findTarget(root, target)
                if (node == null || !node.isEditable) return "Target editable text field nahi mila"
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val args = android.os.Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                }
                if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) "Text field mein text enter kiya"
                else "Text enter nahi ho paya"
            }
            "scroll_down", "scroll_up" -> {
                val down = action.lowercase() == "scroll_down"
                val scrollable = findBestScrollable(root)
                val nodeScrolled = scrollable?.performAction(
                    if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                ) == true
                if (nodeScrolled) "Scrollable container accessibility scroll successful"
                else {
                    val dm = resources.displayMetrics
                    val bounds = Rect()
                    scrollable?.getBoundsInScreen(bounds)
                    val area = if (scrollable != null && bounds.width() > 80 && bounds.height() > 160) bounds else Rect(0, 0, dm.widthPixels, dm.heightPixels)
                    val x = area.centerX().toFloat()
                    val fromY = if (down) area.top + area.height() * 0.82f else area.top + area.height() * 0.22f
                    val toY = if (down) area.top + area.height() * 0.22f else area.top + area.height() * 0.82f
                    val path = android.graphics.Path().apply { moveTo(x, fromY); lineTo(x, toY) }
                    val gesture = android.accessibilityservice.GestureDescription.Builder()
                        .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 520))
                        .build()
                    if (dispatchGesture(gesture, null, null)) "Swipe gesture dispatched in scroll area" else "Scroll action aur swipe dono fail hue"
                }
            }
            "back" -> if (performGlobalAction(GLOBAL_ACTION_BACK)) "Back kiya" else "Back action fail hua"
            else -> "Unknown UI action: $action"
        }
    }


    private fun findBestScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 24) return
            if (node.isVisibleToUser && node.isEnabled && node.isScrollable) {
                val r = Rect()
                node.getBoundsInScreen(r)
                val area = r.width().toLong().coerceAtLeast(0) * r.height().toLong().coerceAtLeast(0)
                if (area > bestArea) { bestArea = area; best = node }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, depth + 1) }
        }
        visit(root, 0)
        return best
    }

    private fun collectNodeDetails(node: AccessibilityNodeInfo, out: MutableList<String>, depth: Int) {
        if (depth > 24 || out.size >= 140 || !node.isVisibleToUser) return
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0 && (text.isNotBlank() || desc.isNotBlank() || node.isClickable || node.isEditable || node.isScrollable || node.isCheckable || node.isFocusable)) {
            val label = text.ifBlank { desc }.ifBlank { node.className?.toString()?.substringAfterLast('.') ?: "control" }
            val item = org.json.JSONObject()
                .put("label", label.take(180))
                .put("text", text.take(180))
                .put("contentDescription", desc.take(180))
                .put("className", node.className?.toString().orEmpty())
                .put("viewId", node.viewIdResourceName.orEmpty())
                .put("clickable", node.isClickable || clickableAncestor(node) != null)
                .put("enabled", node.isEnabled)
                .put("editable", node.isEditable)
                .put("checkable", node.isCheckable)
                .put("checked", node.isChecked)
                .put("selected", node.isSelected)
                .put("focused", node.isFocused)
                .put("scrollable", node.isScrollable)
                .put("bounds", org.json.JSONObject().put("left", rect.left).put("top", rect.top).put("right", rect.right).put("bottom", rect.bottom))
                .put("center", org.json.JSONObject().put("x", rect.centerX()).put("y", rect.centerY()))
            out.add(item.toString())
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { collectNodeDetails(it, out, depth + 1) }
    }
    private fun captureScreenBase64Internal(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "SCREENSHOT_ERROR: Android 11 (API 30) or newer is required"
        }
        val latch = CountDownLatch(1)
        val encoded = AtomicReference("")
        val failure = AtomicReference("Screenshot callback timeout")
        try {
            // Do not post this callback to the main looper: this method waits for the
            // result, so doing so from the main thread would deadlock until timeout.
            val callbackExecutor = Executor { command ->
                Thread(command, "AccessibilityScreenshotCallback").start()
            }
            takeScreenshot(Display.DEFAULT_DISPLAY, callbackExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    try {
                        val bitmap = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        if (bitmap == null) {
                            failure.set("Screenshot buffer could not be decoded")
                        } else {
                            val software = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                            if (software == null) {
                                failure.set("Screenshot bitmap conversion failed")
                            } else {
                                val scaled = if (software.width > 1280)
                                    Bitmap.createScaledBitmap(software, 1280, (software.height * 1280f / software.width).toInt(), true)
                                else software
                                val out = ByteArrayOutputStream()
                                if (scaled.compress(Bitmap.CompressFormat.JPEG, 72, out) && out.size() > 0) {
                                    encoded.set(Base64.getEncoder().encodeToString(out.toByteArray()))
                                } else {
                                    failure.set("Screenshot JPEG encoding failed")
                                }
                                if (scaled !== software) scaled.recycle()
                                software.recycle()
                            }
                            bitmap.recycle()
                        }
                        result.hardwareBuffer.close()
                    } catch (e: Exception) {
                        failure.set("Screenshot processing failed: ${e.message ?: e.javaClass.simpleName}")
                    } finally {
                        latch.countDown()
                    }
                }
                override fun onFailure(errorCode: Int) {
                    failure.set("Android takeScreenshot failed (errorCode=$errorCode). Check that the Accessibility Service is enabled and no secure/protected screen is open.")
                    latch.countDown()
                }
            })
            if (!latch.await(6, TimeUnit.SECONDS)) {
                return "SCREENSHOT_ERROR: ${failure.get()}"
            }
        } catch (e: Exception) {
            return "SCREENSHOT_ERROR: ${e.message ?: e.javaClass.simpleName}"
        }
        return encoded.get().ifBlank { "SCREENSHOT_ERROR: ${failure.get()}" }
    }

    private fun isSensitive(pkg: String): Boolean {
        if (pkg in SENSITIVE_PACKAGES) return true
        val p = pkg.lowercase()
        return listOf("bank", "wallet", "pay", "upi", "payment", "authenticator", "password")
            .any { p.contains(it) }
    }

    private fun collectVisibleText(node: AccessibilityNodeInfo, out: MutableList<String>, depth: Int) {
        if (depth > 18 || out.size >= 100) return
        if (node.isVisibleToUser) {
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (text.isNotBlank()) out.add(text)
            if (desc.isNotBlank() && desc != text) out.add(desc)
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { child ->
            collectVisibleText(child, out, depth + 1)
        }
    }

    private fun findTarget(root: AccessibilityNodeInfo, target: String): AccessibilityNodeInfo? {
        val q = target.trim()
        if (q.startsWith("id:", true)) {
            val requestedId = q.substringAfter(':').trim()
            val byId = root.findAccessibilityNodeInfosByViewId(requestedId)
            byId?.firstOrNull { it.isVisibleToUser && it.isEnabled }?.let { return it }
        }
        val exact = root.findAccessibilityNodeInfosByText(q)?.firstOrNull { it.isVisibleToUser }
        if (exact != null) return exact
        return findByDescription(root, q, 0)
    }

    private fun findByDescription(node: AccessibilityNodeInfo, q: String, depth: Int): AccessibilityNodeInfo? {
        if (depth > 18) return null
        val desc = node.contentDescription?.toString().orEmpty()
        val text = node.text?.toString().orEmpty()
        if (node.isVisibleToUser && (desc.equals(q, true) || text.equals(q, true))) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findByDescription(child, q, depth + 1)
            if (found != null) return found
        }
        return null
    }

    private fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        repeat(6) {
            if (current == null) return null
            if (current!!.isClickable) return current
            current = current!!.parent
        }
        return null
    }

    private fun findFocusedEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isFocused) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFocusedEditable(child)
            if (found != null) return found
        }
        return null
    }

    private fun findSendButton(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
        byId?.firstOrNull { it.isEnabled }?.let { return it }
        for (label in listOf("Send", "भेजें")) {
            val list = root.findAccessibilityNodeInfosByText(label)
            list?.firstOrNull { it.isEnabled && (it.isClickable || it.parent?.isClickable == true) }?.let {
                return if (it.isClickable) it else it.parent
            }
        }
        return null
    }
}
