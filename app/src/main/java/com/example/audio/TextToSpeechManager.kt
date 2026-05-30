package com.example.audio

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import java.util.Locale

class TextToSpeechManager(
    private val context: Context,
    private val onSpeakingStarted: () -> Unit,
    private val onSpeakingFinished: () -> Unit,
    private val onError: (String) -> Unit
) : TextToSpeech.OnInitListener {

    private val TAG = "TextToSpeech"
    private var tts: TextToSpeech? = null
    private var isInitialized = false

    init {
        tts = TextToSpeech(context.applicationContext, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale.US)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                Log.e(TAG, "English language is not supported or missing data.")
                onError("TTS English package missing.")
            } else {
                isInitialized = true
                configureSassyVoice()
                setupProgressListener()
            }
        } else {
            Log.e(TAG, "Initialization of TextToSpeech failed.")
            onError("TTS Init failed.")
        }
    }

    private fun configureSassyVoice() {
        tts?.let { engine ->
            // Sassy styling indicators: Custom higher pitch and slightly faster speech rate!
            engine.setPitch(1.22f)       // Bright, young sound
            engine.setSpeechRate(1.08f)   // Lively, fast and smart cadence

            // Attempt to look for a female-sounding voice package on modern Androids
            try {
                val availableVoices = engine.voices
                if (!availableVoices.isNullOrEmpty()) {
                    // Look for an English voice that is high quality and typically female
                    val femaleVoice = availableVoices.firstOrNull { voice ->
                        voice.locale.language == "en" && (
                            voice.name.lowercase().contains("female") || 
                            voice.name.lowercase().contains("zira") || 
                            voice.name.lowercase().contains("network") || 
                            voice.name.lowercase().contains("local")
                        ) && !voice.isNetworkConnectionRequired
                    } ?: availableVoices.firstOrNull { it.locale.language == "en" }

                    femaleVoice?.let {
                        engine.voice = it
                        Log.d(TAG, "Configured female voice: ${it.name}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Could not filter voice lists", e)
            }
        }
    }

    private fun setupProgressListener() {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                Log.d(TAG, "Started speaking utterance: $utteranceId")
                onSpeakingStarted()
            }

            override fun onDone(utteranceId: String?) {
                Log.d(TAG, "Finished speaking utterance: $utteranceId")
                onSpeakingFinished()
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                Log.e(TAG, "TTS Utterance Error")
                onSpeakingFinished()
                onError("Utterance failed.")
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                Log.e(TAG, "TTS error code: $errorCode")
                onSpeakingFinished()
                onError("TTS error code: $errorCode")
            }
        })
    }

    fun speak(text: String, utteranceId: String = "zoya_speech") {
        if (!isInitialized || tts == null) {
            Log.e(TAG, "Cannot speak. TTS not initialized yet.")
            return
        }

        try {
            // Stop prior audio outputs first (interrupt support)
            stop()

            val params = android.os.Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
            }
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        } catch (e: Exception) {
            Log.e(TAG, "Error invoking speech engine", e)
            onSpeakingFinished()
            onError(e.message ?: "Failed to speak")
        }
    }

    fun stop() {
        try {
            tts?.stop()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop TTS", e)
        }
    }

    fun shutdown() {
        try {
            tts?.stop()
            tts?.shutdown()
            tts = null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to shutdown TTS", e)
        }
    }
}
