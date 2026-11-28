package org.prashisalive.smartremote.sheets

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Voice input for "Type on TV" (port of `VoiceInput.swift`). Uses the on-device recogniser when the phone has
 * one (Android 12+), otherwise the default recognition service. The final transcript goes to `onFinal`, which
 * types it on the TV and presses Enter. Main thread only; the caller checks RECORD_AUDIO first.
 */
class VoiceInput(private val context: Context) {
    var isListening by mutableStateOf(false)
        private set
    var partial by mutableStateOf("")
        private set
    var message by mutableStateOf<String?>(null)
        private set

    private var recognizer: SpeechRecognizer? = null
    private var onFinal: ((String) -> Unit)? = null

    fun toggle(onFinal: (String) -> Unit) {
        if (isListening) finish() else start(onFinal)
    }

    fun permissionDenied() {
        message = "Allow the microphone for Remote to use voice input."
    }

    private fun start(onFinal: (String) -> Unit) {
        message = null
        val onDevice = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(context)) {
            message = "Voice input isn't available on this phone."
            return
        }
        val recognizer = try {
            if (onDevice && Build.VERSION.SDK_INT >= 31) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
        } catch (e: Exception) {
            message = "Could not start voice input."
            return
        }
        this.recognizer = recognizer
        this.onFinal = onFinal
        recognizer.setRecognitionListener(listener)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        partial = ""
        isListening = true
        try {
            recognizer.startListening(intent)
        } catch (e: Exception) {
            message = "Could not start voice input."
            stop()
        }
    }

    /** Stop listening and use what was heard so far (the recogniser then delivers its final result). */
    fun finish() {
        val recognizer = recognizer
        if (recognizer == null) {
            complete()
        } else {
            recognizer.stopListening()
        }
    }

    private fun complete(finalText: String? = null) {
        if (!isListening) return
        val text = (finalText ?: partial).trim()
        val deliver = onFinal
        stop()
        if (text.isEmpty()) {
            message = "Didn't catch that. Try again."
        } else {
            message = "Heard: “$text”"
            deliver?.invoke(text)
        }
    }

    /** Stop without sending anything (app going to the background, page closing). */
    fun stop() {
        recognizer?.let {
            it.cancel()
            it.destroy()
        }
        recognizer = null
        onFinal = null
        isListening = false
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            firstResult(partialResults)?.let { if (it.isNotBlank()) partial = it }
        }

        override fun onResults(results: Bundle?) {
            complete(firstResult(results))
        }

        override fun onError(error: Int) {
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                stop()
                permissionDenied()
                return
            }
            if (partial.isBlank() && error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                stop()
                message = "Voice input stopped (error $error). Try again."
                return
            }
            complete()
        }
    }

    private fun firstResult(bundle: Bundle?): String? =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
}
