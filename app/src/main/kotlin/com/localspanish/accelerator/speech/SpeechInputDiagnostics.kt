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

    fun emptyTranscriptMessage(samples: FloatArray): String = when {
        samples.isEmpty() -> "No audio was captured. Hold the button and try again."
        !hasVoiceEnergy(samples) ->
            "Microphone captured silence. Check mic permission and hold the button while speaking."
        else ->
            "Didn't catch that — tap to speak again. (Heard audio, but offline recognizer returned no words.)"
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
        val minSamples = (sampleRate * 0.7f).toInt()
        val targetSize = maxOf(samples.size, minSamples)
        val out = FloatArray(targetSize)
        for (i in samples.indices) {
            out[i] = (samples[i] * gain).coerceIn(-1f, 1f)
        }
        return out
    }
}
