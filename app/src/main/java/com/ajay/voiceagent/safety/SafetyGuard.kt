package com.ajay.voiceagent.safety

import com.ajay.voiceagent.brain.FunctionDef
import com.ajay.voiceagent.brain.Text
import org.json.JSONObject

sealed class Verdict {
    object Allow : Verdict()
    data class Confirm(val msg: String) : Verdict()
    data class Block(val msg: String) : Verdict()
}

object SafetyGuard {

    /** Bank / payment apps. Inhe app kholta bhi nahi, touch bhi nahi. */
    private val blockedPackages = setOf(
        "com.phonepe.app",
        "com.google.android.apps.nbu.paisa.user",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.dreamplug.androidapp",
        "com.sbi.SBIFreedomPlus",
        "com.sbi.lotusintouch",
        "com.snapwork.hdfc",
        "com.csam.icici.bank.imobile",
        "com.axis.mobile",
        "com.kotak.mobile",
        "com.mobikwik_new",
        "com.freecharge.android",
        "in.amazon.mShop.android.shopping.pay"
    )

    private val blockedWords = setOf(
        "bank", "banking", "upi", "bhim", "pay", "paytm", "phonepe", "gpay", "wallet",
        "sbi", "yono", "hdfc", "icici", "axis", "kotak", "cred", "mobikwik", "freecharge",
        "paypal", "amazonpay", "payment", "payments"
    )

    fun isBlocked(pkg: String, label: String): Boolean {
        if (pkg in blockedPackages) return true
        val words = Text.tokens(label).toSet() + Text.tokens(pkg.replace('.', ' '))
        return words.any { it in blockedWords }
    }

    fun check(def: FunctionDef, params: JSONObject): Verdict {
        if (def.name == "open_app" && isBlocked("", params.optString("app_name"))) {
            return Verdict.Block("Banking/payment app ko main touch nahi karta.")
        }
        if (def.name == "playstore_search" && isBlocked("", params.optString("query"))) {
            return Verdict.Block("Banking/payment app ke liye main kuch nahi karta.")
        }
        if (def.risk >= 1) {
            val msg = when (def.name) {
                "make_call" -> "Call lagau: ${params.optString("contact")}?"
                "send_sms" -> "SMS bhejun ${params.optString("contact")} ko: \"${params.optString("message")}\"?"
                "whatsapp_send" -> "WhatsApp bhejun ${params.optString("contact")} ko: \"${params.optString("message")}\"?"
                else -> "${def.name} chalau?"
            }
            return Verdict.Confirm(msg)
        }
        return Verdict.Allow
    }
}
