package com.ajay.voiceagent.voice

import ai.picovoice.porcupine.PorcupineManager
import android.content.Context

/**
 * On-device wake-word detector.
 * Place the custom English "Coco" model at app/src/main/assets/coco_android.ppn.
 */
class WakeWordManager(
    private val context: Context,
    private val onWakeWord: () -> Unit,
    private val onError: (String) -> Unit = {}
) {
    private var manager: PorcupineManager? = null
    private var isRunning = false

    fun start(accessKey: String): Boolean {
        if (manager != null) {
            if (isRunning) return true
            return try {
                manager?.start()
                isRunning = true
                true
            } catch (e: Exception) {
                onError(e.message ?: "Porcupine start failed")
                false
            }
        }
        if (accessKey.isBlank()) {
            onError("Picovoice AccessKey missing")
            return false
        }
        return try {
            val callback = ai.picovoice.porcupine.PorcupineManagerCallback { _ ->
                onWakeWord()
            }
            manager = PorcupineManager.Builder()
                .setAccessKey(accessKey)
                .setKeywordPath("coco_android.ppn")
                .setSensitivity(0.65f)
                .build(context.applicationContext, callback)
            manager?.start()
            isRunning = true
            true
        } catch (e: Exception) {
            manager?.delete()
            manager = null
            isRunning = false
            onError(e.message ?: "Porcupine initialization failed")
            false
        }
    }

    fun stop() {
        try { if (isRunning) manager?.stop() } catch (_: Exception) {}
        isRunning = false
    }

    fun destroy() {
        try { manager?.delete() } catch (_: Exception) {}
        manager = null
        isRunning = false
    }
}
