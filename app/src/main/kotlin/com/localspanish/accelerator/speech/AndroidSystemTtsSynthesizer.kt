package com.localspanish.accelerator.speech

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Android system Spanish TTS fallback. It always targets a local output file and
 * explicitly avoids network voices so speech stays usable offline.
 */
class AndroidSystemTtsSynthesizer(private val context: Context) {

    suspend fun synthesizeToWavFile(text: String, outputWavFile: File): Boolean {
        val spokenText = SpanishTtsVoiceSelector.prepareNaturalSpanish(text)
        if (spokenText.isEmpty()) return false
        outputWavFile.parentFile?.mkdirs()
        if (outputWavFile.exists() && !outputWavFile.delete()) return false

        return withTimeoutOrNull(30_000L) { synthesizeToWavFileOnce(spokenText, outputWavFile) } ?: false
    }

    private suspend fun synthesizeToWavFileOnce(spokenText: String, outputWavFile: File): Boolean =
        suspendCancellableCoroutine { continuation ->
            val completed = AtomicBoolean(false)
            var tts: TextToSpeech? = null
            val utteranceId = "localspanish_${UUID.randomUUID()}"

            fun shutdown() {
                runCatching { tts?.stop() }
                runCatching { tts?.shutdown() }
                tts = null
            }

            fun finish(success: Boolean) {
                if (!completed.compareAndSet(false, true)) return
                shutdown()
                if (continuation.isActive) {
                    val produced = success && outputWavFile.isFile && outputWavFile.length() > 0L
                    continuation.resume(produced)
                }
            }

            try {
                tts = TextToSpeech(context.applicationContext) { status ->
                    if (status != TextToSpeech.SUCCESS) {
                        finish(false)
                        return@TextToSpeech
                    }

                    try {
                        val engine = tts
                        if (engine == null) {
                            finish(false)
                            return@TextToSpeech
                        }

                        SpanishTtsVoiceSelector.applyBestSpanishVoice(
                            engine = engine,
                            preferredVoiceName = SpanishVoicePreferences.androidVoiceName(context),
                            preferredGender = SpanishVoicePreferences.voiceId(context)
                        )

                        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) = Unit
                            override fun onDone(utteranceId: String?) { finish(true) }
                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) { finish(false) }
                            override fun onError(utteranceId: String?, errorCode: Int) { finish(false) }
                            override fun onStop(utteranceId: String?, interrupted: Boolean) { finish(false) }
                        })

                        val result = engine.synthesizeToFile(
                            spokenText,
                            Bundle(),
                            outputWavFile,
                            utteranceId
                        )
                        if (result != TextToSpeech.SUCCESS) finish(false)
                    } catch (_: Throwable) {
                        finish(false)
                    }
                }
            } catch (_: Throwable) {
                finish(false)
            }

            continuation.invokeOnCancellation {
                shutdown()
            }
        }
}

/**
 * Ranks installed, offline Spanish voices and prefers natural neural/local
 * voices over legacy robotic ones. Honours the learner's female/male choice.
 * Pixel devices expose `*-x-sfb-local` and `*-x-ana-local` style names.
 */
object SpanishTtsVoiceSelector {

    // Natural, warm conversational Spanish (slightly brighter, not rushed).
    const val PITCH = 1.05f
    const val SPEECH_RATE = 0.95f

    private val NATURAL_FEMALE_MARKERS = listOf(
        "sfb", "ana", "sfg", "female", "femenin", "mujer", "f1", "f2", "f3"
    )
    private val NATURAL_MALE_MARKERS = listOf(
        "male", "hombre", "masculin", "m1", "m2", "m3", "dave", "alex", "jorge", "diego"
    )
    private val ROBOTIC_MARKERS = listOf(
        "legacy", "compact", "low", "robot"
    )

    fun prepareNaturalSpanish(text: String): String {
        val collapsed = text
            .replace('\u00A0', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        if (collapsed.isEmpty()) return ""
        // Normalize spacing around punctuation so engines breathe at commas,
        // periods, and question/exclamation marks instead of reading through them.
        return collapsed
            .replace(Regex("\\s*([,;:])\\s*"), "$1 ")
            .replace(Regex("\\s*([.!?])\\s*"), "$1 ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun applyBestSpanishVoice(
        engine: TextToSpeech,
        preferredVoiceName: String? = null,
        preferredGender: String? = null
    ) {
        val voice = runCatching { pickBestSpanishVoice(engine, preferredVoiceName, preferredGender) }.getOrNull()
        // Assign the voice directly; only touch the language when the engine
        // rejected the voice (setting language afterwards can override it).
        val applied = voice != null && runCatching {
            engine.voice = voice
            engine.voice?.name.equals(voice.name, ignoreCase = true)
        }.getOrDefault(false)
        if (!applied) {
            val fallback = listOf(
                Locale("es", "MX"),
                Locale("es", "US"),
                Locale("es", "ES"),
                Locale("es")
            ).firstOrNull { locale ->
                runCatching { engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE }.getOrDefault(false)
            } ?: Locale("es", "US")
            runCatching { engine.language = fallback }
        }
        runCatching { engine.setPitch(PITCH) }
        runCatching { engine.setSpeechRate(SPEECH_RATE) }
    }

    fun pickBestSpanishVoice(
        engine: TextToSpeech,
        preferredVoiceName: String? = null,
        preferredGender: String? = null
    ): Voice? {
        val voices = runCatching { engine.voices }.getOrNull().orEmpty()
        val offlineSpanish = voices.filter { voice ->
            voice != null &&
                voice.locale.language.equals("es", ignoreCase = true) &&
                !voice.isNetworkConnectionRequired &&
                !voice.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
        }
        if (offlineSpanish.isEmpty()) return null

        val preferred = preferredVoiceName
            ?.takeIf { it.isNotBlank() }
            ?.let { name -> offlineSpanish.firstOrNull { it.name.equals(name, ignoreCase = true) } }
        if (preferred != null) return preferred

        return offlineSpanish.maxWithOrNull(
            compareBy<Voice> { scoreVoice(it, preferredGender) }
                .thenByDescending { it.quality }
                .thenByDescending { it.locale.country.equals("US", ignoreCase = true) }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    fun scoreVoice(voice: Voice, preferredGender: String? = null): Int {
        var score = 0
        val name = voice.name.lowercase(Locale.ROOT)
        val country = voice.locale.country.uppercase(Locale.ROOT)
        when (country) {
            "MX" -> score += 46
            "US" -> score += 44
            "ES" -> score += 18
            else -> score += 10
        }
        // Prefer Google's higher-quality offline neural/local voices when present.
        if (voice.quality >= Voice.QUALITY_VERY_HIGH) score += 50
        else if (voice.quality >= Voice.QUALITY_HIGH) score += 35
        else if (voice.quality >= Voice.QUALITY_NORMAL) score += 8
        else score -= 20
        if (voice.latency <= Voice.LATENCY_VERY_LOW) score += 8
        else if (voice.latency <= Voice.LATENCY_LOW) score += 4

        val female = NATURAL_FEMALE_MARKERS.any { name.contains(it) }
        val male = NATURAL_MALE_MARKERS.any { name.contains(it) }
        if (preferredGender.equals(SpanishVoicePreferences.VOICE_MALE, ignoreCase = true)) {
            if (male) score += 45
            if (female) score -= 45
        } else {
            if (female) score += 45
            if (male) score -= 30
        }
        if (name.contains("neural") || name.contains("local") || name.contains("enhanced")) score += 18
        if (name.contains("google")) score += 6
        if (ROBOTIC_MARKERS.any { name.contains(it) }) score -= 60
        // Avoid robotic/legacy es-ES low-quality fallbacks when better MX/US voices exist.
        if (country == "ES" && voice.quality <= Voice.QUALITY_NORMAL) score -= 35
        if (name.contains("network")) score -= 100
        if (voice.isNetworkConnectionRequired) score -= 200
        return score
    }

    fun describeVoice(voice: Voice?): String {
        if (voice == null) return "Automatic best offline Spanish female voice"
        val country = voice.locale.country.ifBlank { voice.locale.language }.uppercase(Locale.ROOT)
        val quality = when {
            voice.quality >= Voice.QUALITY_VERY_HIGH -> "Very high"
            voice.quality >= Voice.QUALITY_HIGH -> "High"
            voice.quality >= Voice.QUALITY_NORMAL -> "Normal"
            else -> "Basic"
        }
        return "${voice.name} · $country · $quality"
    }
}

/** Shared fallback used by podcasts, Learn, Converse, and speech rendering. */
suspend fun synthesizeWithAndroidSystemTts(
    context: Context,
    text: String,
    outputWavFile: File
): Boolean = try {
    AndroidSystemTtsSynthesizer(context).synthesizeToWavFile(text, outputWavFile)
} catch (_: CancellationException) {
    throw CancellationException("System TTS cancelled")
} catch (_: Throwable) {
    false
}
