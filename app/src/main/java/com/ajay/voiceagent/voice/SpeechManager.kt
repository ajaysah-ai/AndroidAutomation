package com.ajay.voiceagent.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/** Live text: onPartialResults har word par aata hai (Python ke yield jaisa). */
class SpeechManager(private val ctx: Context, private val cb: Callback) {

    companion object {
        // Wait for a full 3 seconds of silence before the recognizer finalizes speech.
        private const val SPEECH_COMPLETE_SILENCE_MS = 3_000L
        private const val SPEECH_POSSIBLY_COMPLETE_SILENCE_MS = 3_000L
    }

    interface Callback {
        fun onPartial(text: String)
        fun onFinal(text: String)
        fun onError(msg: String)
    }

    private var rec: SpeechRecognizer? = null

    fun available(): Boolean = SpeechRecognizer.isRecognitionAvailable(ctx)

    fun start(lang: String) {
        destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(ctx)
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrBlank()) cb.onPartial(t)
            }

            override fun onResults(results: Bundle?) {
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (t.isNullOrBlank()) cb.onError("Kuch sunai nahi diya") else cb.onFinal(t)
            }

            override fun onError(error: Int) {
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Kuch sunai nahi diya"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Internet check karo"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mic permission do"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Mic busy hai, dobara try karo"
                    else -> "Voice error ($error)"
                }
                cb.onError(msg)
            }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)

            // Keep the input session open across short pauses. The recognition
            // service finalizes the utterance after about 3 seconds of silence.
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                SPEECH_COMPLETE_SILENCE_MS
            )
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                SPEECH_POSSIBLY_COMPLETE_SILENCE_MS
            )
        }
        rec = r
        r.startListening(i)
    }

    /** Bolna khatam, ab final result do. */
    fun stop() {
        rec?.stopListening()
    }

    fun cancel() {
        rec?.cancel()
    }

    fun destroy() {
        rec?.destroy()
        rec = null
    }
}
