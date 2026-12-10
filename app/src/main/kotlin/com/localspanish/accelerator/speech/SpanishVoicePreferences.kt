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
    const val VOICE_FEMALE = "female"
    const val VOICE_MALE = "male"

    private const val PREFS_NAME = "spanish_voice_prefs"
    private const val KEY_ENGINE = "tts_engine"
    private const val KEY_ANDROID_VOICE = "android_voice_name"
    private const val KEY_VOICE_ID = "tutor_voice_id"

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

    /** "female" or "male" tutor voice used by Learn, Converse, and previews. */
    fun voiceId(context: Context): String {
        val stored = prefs(context).getString(KEY_VOICE_ID, VOICE_FEMALE).orEmpty()
        return if (stored == VOICE_MALE) VOICE_MALE else VOICE_FEMALE
    }

    fun setVoiceId(context: Context, voiceId: String) {
        val normalized = if (voiceId == VOICE_MALE) VOICE_MALE else VOICE_FEMALE
        prefs(context).edit().putString(KEY_VOICE_ID, normalized).apply()
    }

    fun androidVoiceName(context: Context): String? =
        prefs(context).getString(KEY_ANDROID_VOICE, null)?.takeIf { it.isNotBlank() }

    fun setAndroidVoiceName(context: Context, voiceName: String) {
        prefs(context).edit().putString(KEY_ANDROID_VOICE, voiceName).apply()
    }
}
