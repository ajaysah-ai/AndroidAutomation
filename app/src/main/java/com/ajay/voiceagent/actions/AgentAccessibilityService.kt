package com.ajay.voiceagent.actions

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * The service receives accessibility events system-wide, but this implementation
 * reads window content and performs clicks only for the WhatsApp allowlist.
 * Do not expand that allowlist to banking, payment, password-manager or other
 * sensitive apps.
 *
 * Kaam: WhatsApp chat khulne ke baad Send button dabana.
 * Global actions (back/home/recents/notifications) bhi yahin se hote hain.
 */
class AgentAccessibilityService : AccessibilityService() {

    companion object {
        private val ALLOWED = setOf("com.whatsapp", "com.whatsapp.w4b")

        @Volatile
        var instance: AgentAccessibilityService? = null

        @Volatile
        private var sendUntil = 0L

        val isEnabled: Boolean get() = instance != null

        /** Agle 15 second tak WhatsApp me Send button dabao. */
        fun requestAutoSend() {
            sendUntil = System.currentTimeMillis() + 15000
        }
    }

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (System.currentTimeMillis() > sendUntil) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg !in ALLOWED) return

        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() !in ALLOWED) return

        val btn = findSendButton(root, pkg) ?: return
        if (btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            sendUntil = 0L
        }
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
