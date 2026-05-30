package com.example.audio

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

class SpeechRecognizerManager(
    private val context: Context,
    private val onStateChanged: (RecognizerState) -> Unit,
    private val onVolumeChanged: (Float) -> Unit,
    private val onResult: (String) -> Unit,
    private val onError: (String) -> Unit
) : RecognitionListener {

    private val TAG = "SpeechRecognizer"
    private var speechRecognizer: SpeechRecognizer? = null
    private val recognizerIntent: Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    }

    enum class RecognizerState {
        IDLE, CONNECTING, LISTENING, PROCESSING
    }

    init {
        initializeRecognizer()
    }

    private fun initializeRecognizer() {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(this@SpeechRecognizerManager)
            }
        } else {
            Log.e(TAG, "Speech recognition is not available on this device.")
            onError("Speech recognition not available.")
        }
    }

    fun startListening() {
        try {
            if (speechRecognizer == null) {
                initializeRecognizer()
            }
            speechRecognizer?.startListening(recognizerIntent)
            onStateChanged(RecognizerState.LISTENING)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start listening", e)
            onError(e.message ?: "Failed to start speech input")
        }
    }

    fun stopListening() {
        try {
            speechRecognizer?.stopListening()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop listening", e)
        }
    }

    fun destroy() {
        try {
            speechRecognizer?.destroy()
            speechRecognizer = null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to destroy SpeechRecognizer", e)
        }
    }

    // --- RecognitionListener Callbacks ---

    override fun onReadyForSpeech(params: Bundle?) {
        Log.d(TAG, "Ready for speech")
        onStateChanged(RecognizerState.LISTENING)
    }

    override fun onBeginningOfSpeech() {
        Log.d(TAG, "Beginning of speech")
    }

    override fun onRmsChanged(rmsdB: Float) {
        // Expose voice visualizer amplitude
        onVolumeChanged(rmsdB)
    }

    override fun onBufferReceived(buffer: ByteArray?) {}

    override fun onEndOfSpeech() {
        Log.d(TAG, "Speech ended, processing...")
        onStateChanged(RecognizerState.PROCESSING)
    }

    override fun onError(error: Int) {
        val errorMessage = when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
            SpeechRecognizer.ERROR_CLIENT -> "Android client error"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mic permissions missing"
            SpeechRecognizer.ERROR_NETWORK -> "Network error"
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
            SpeechRecognizer.ERROR_NO_MATCH -> "Didn't hear that"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Zoya is busy"
            SpeechRecognizer.ERROR_SERVER -> "Google speech servers slow"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Keep speaking to talk"
            else -> "Speech recognition issue"
        }
        Log.e(TAG, "Recognizer Error: $error -> $errorMessage")
        
        // Don't report "no match" or "speech timeout" as breaking errors unless they persist
        if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
            onStateChanged(RecognizerState.IDLE)
            onError(errorMessage)
        } else {
            onStateChanged(RecognizerState.IDLE)
            onError(errorMessage)
        }
    }

    override fun onResults(results: Bundle?) {
        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val text = matches?.firstOrNull()
        if (!text.isNullOrEmpty()) {
            Log.d(TAG, "Speech input results: $text")
            onStateChanged(RecognizerState.PROCESSING)
            onResult(text)
        } else {
            onStateChanged(RecognizerState.IDLE)
            onError("Didn't hear anything clearly, babe.")
        }
    }

    override fun onPartialResults(partialResults: Bundle?) {
        val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val text = matches?.firstOrNull()
        if (!text.isNullOrEmpty()) {
            Log.d(TAG, "Partial match: $text")
        }
    }

    override fun onEvent(eventType: Int, params: Bundle?) {}
}
