package com.localspanish.accelerator.speech

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Shared helpers for deciding whether an empty ASR result means "the mic was
 * silent" or "the recognizer failed", and for making quiet-but-valid speech
 * easier for the offline Whisper/Parakeet models to decode.
 */
object SpeechInputDiagnostics {

    /** Peak absolute amplitude of normalized PCM in [-1, 1]. */
    fun peak(samples: FloatArray): Float {
        var p = 0f
        for (sample in samples) {
            val a = abs(sample)
            if (a > p) p = a
        }
        return p
    }

    /** Root-mean-square energy of normalized PCM. */
    fun rms(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sum = 0.0
        for (sample in samples) sum += sample.toDouble() * sample.toDouble()
        return sqrt(sum / samples.size).toFloat()
    }

    /**
     * True when the clip contains more than DAC/room noise. The threshold is
     * deliberately low so a short, soft 1-2 second answer still reaches ASR.
     */
    fun hasVoiceEnergy(samples: FloatArray): Boolean {
        val p = peak(samples)
        val r = rms(samples)
        return p >= 0.0035f || r >= 0.0012f
    }

    fun emptyTranscriptMessage(samples: FloatArray, sampleRate: Int = 16000): String {
        val seconds = if (sampleRate > 0) samples.size.toFloat() / sampleRate else 0f
        val details = String.format(java.util.Locale.US, "%.1fs of audio, peak %.2f", seconds, peak(samples))
        return when {
            samples.isEmpty() -> "No audio was captured. Hold the button and try again."
            !hasVoiceEnergy(samples) ->
                "The microphone heard only silence ($details). Check RECORD_AUDIO permission, then hold the button and speak close to the phone."
            else ->
                "The offline recognizer returned no words ($details). Tap to retry, or tap \"Use phone dictation\". If it repeats: Settings → Speech models → reinstall Whisper or Parakeet."
        }
    }

    fun failureMessage(raw: String?): String {
        val message = raw?.trim().orEmpty()
        val lower = message.lowercase()
        return when {
            lower.contains("whisper") || lower.contains("parakeet") || lower.contains("asr") ->
                "Speech model unavailable. Install Whisper or Parakeet in Settings → Voice & Speech Models."
            lower.contains("permission") || lower.contains("microphone") || lower.contains("audiorecord") ->
                "Microphone unavailable. Check RECORD_AUDIO permission and try again."
            message.isNotBlank() -> message
            else -> "Speech recognition failed. Try again."
        }
    }

    /**
     * Quiet speech is normal on a phone held at arm's length. Apply modest peak
     * normalization and pad short clips with silence so the recognizer has
     * enough frames to decode instead of returning an empty transcript.
     */
    fun prepareForRecognition(samples: FloatArray, sampleRate: Int): FloatArray {
        if (samples.isEmpty() || sampleRate <= 0) return samples
        val p = peak(samples)
        if (p < 0.002f) return samples // genuine silence: report it, don't amplify noise
        val gain = if (p < 0.45f) (0.9f / p).coerceAtMost(12f) else 1f
        // Whisper needs roughly a second of frames; 0.7 s clips often decode to "".
        val minSamples = (sampleRate * 1.0f).toInt()
        val targetSize = maxOf(samples.size, minSamples)
        val out = FloatArray(targetSize)
        for (i in samples.indices) {
            out[i] = (samples[i] * gain).coerceIn(-1f, 1f)
        }
        return out
    }

    /**
     * Removes near-silent lead-in and tail so the recognizer focuses on speech
     * instead of noise. Returns an empty array when nothing crosses the
     * threshold (the caller then decides whether to keep the original).
     */
    fun trimSilence(
        samples: FloatArray,
        sampleRate: Int,
        threshold: Float = 0.005f,
        paddingMs: Int = 120
    ): FloatArray {
        if (samples.isEmpty() || sampleRate <= 0) return FloatArray(0)
        var first = -1
        var last = -1
        for (i in samples.indices) {
            if (abs(samples[i]) >= threshold) {
                if (first < 0) first = i
                last = i
            }
        }
        if (first < 0 || last < first) return FloatArray(0)
        val padding = (sampleRate * paddingMs / 1000).coerceAtLeast(0)
        val start = (first - padding).coerceAtLeast(0)
        val end = (last + padding).coerceAtMost(samples.lastIndex)
        return samples.copyOfRange(start, end + 1)
    }
}
