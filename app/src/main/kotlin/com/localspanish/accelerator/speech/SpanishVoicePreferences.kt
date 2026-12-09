package com.localspanish.accelerator.speech

import android.content.Context
import android.content.SharedPreferences

/**
 * Shared user choice for the Spanish tutor voice. Both the `:ai` speech path and
 * the Settings audition button read these values so previewing a voice matches
 * exactly what lessons, podcasts, and Converse will use.
 */
object SpanishVoicePreferences {
    const val ENGINE_ANDROID = "android"
    const val ENGINE_SHERPA = "sherpa"

    private const val PREFS_NAME = "spanish_voice_prefs"
    private const val KEY_ENGINE = "tts_engine"
    private const val KEY_ANDROID_VOICE = "android_voice_name"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun engine(context: Context): String {
        val stored = prefs(context).getString(KEY_ENGINE, ENGINE_SHERPA).orEmpty()
        return if (stored == ENGINE_ANDROID) ENGINE_ANDROID else ENGINE_SHERPA
    }

    fun setEngine(context: Context, engine: String) {
        val normalized = if (engine == ENGINE_ANDROID) ENGINE_ANDROID else ENGINE_SHERPA
        prefs(context).edit().putString(KEY_ENGINE, normalized).apply()
    }

    fun androidVoiceName(context: Context): String? =
        prefs(context).getString(KEY_ANDROID_VOICE, null)?.takeIf { it.isNotBlank() }

    fun setAndroidVoiceName(context: Context, voiceName: String) {
        prefs(context).edit().putString(KEY_ANDROID_VOICE, voiceName).apply()
    }
}
