package com.pocketagy.app.core.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

fun mergeDictatedText(prefix: String, dictated: String): String {
    val cleanPrefix = prefix.trimEnd()
    val cleanDictated = dictated.trim()
    if (cleanDictated.isEmpty()) return cleanPrefix
    if (cleanPrefix.isEmpty()) return cleanDictated
    return "$cleanPrefix $cleanDictated"
}

class VoiceDictationController(
    private val context: Context,
) {
    private var recognizer: SpeechRecognizer? = null
    private var isListening: Boolean = false

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun startListening(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit,
        onListeningChanged: (Boolean) -> Unit,
    ) {
        if (!isAvailable()) {
            onError("On-device speech recognition is not available on this device.")
            return
        }

        cancelAndDestroy()

        val speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = speechRecognizer

        speechRecognizer.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                    onListeningChanged(true)
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) = Unit

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    isListening = false
                    onListeningChanged(false)
                }

                override fun onError(error: Int) {
                    isListening = false
                    onListeningChanged(false)
                    releaseRecognizer()
                    val message = mapError(error)
                    if (message != null) {
                        onError(message)
                    }
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    onListeningChanged(false)
                    val best = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                    releaseRecognizer()
                    if (best.isNotBlank()) {
                        onFinal(best)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                    if (partial.isNotBlank()) {
                        onPartial(partial)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            },
        )

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

        isListening = true
        onListeningChanged(true)
        speechRecognizer.startListening(intent)
    }

    /**
     * Signals end-of-speech gracefully so SpeechRecognizer flushes its final
     * recognition hypothesis via `onResults` instead of dropping the trailing phrase.
     */
    fun stopListening() {
        isListening = false
        runCatching { recognizer?.stopListening() }
    }

    fun cancelAndDestroy() {
        isListening = false
        runCatching { recognizer?.cancel() }
        releaseRecognizer()
    }

    fun destroy() {
        cancelAndDestroy()
    }

    private fun releaseRecognizer() {
        val current = recognizer
        recognizer = null
        runCatching { current?.destroy() }
    }

    private fun mapError(code: Int): String? = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH,
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
        SpeechRecognizer.ERROR_CLIENT,
        -> null
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            "Microphone permission is required for voice dictation."
        SpeechRecognizer.ERROR_AUDIO ->
            "Audio recording error. Check microphone access."
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        -> "Speech recognition network unavailable."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
            "Speech recognizer is busy. Try again in a moment."
        else -> "Voice dictation failed (error $code)."
    }
}
