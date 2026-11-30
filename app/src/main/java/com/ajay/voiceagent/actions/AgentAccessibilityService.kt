package com.ajay.voiceagent.actions

import android.accessibilityservice.AccessibilityService
import android.content.Intent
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
                collectVisibleText(root, lines, 0)
                lines.distinct().take(80).joinToString(" | ").ifBlank { "Screen par readable text nahi mila" }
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
                val forward = action.lowercase() == "scroll_down"
                if (root.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))
                    "Screen scroll ho gayi" else "Is screen par scroll control nahi mila"
            }
            "back" -> if (performGlobalAction(GLOBAL_ACTION_BACK)) "Back kiya" else "Back action fail hua"
            else -> "Unknown UI action: $action"
        }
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
