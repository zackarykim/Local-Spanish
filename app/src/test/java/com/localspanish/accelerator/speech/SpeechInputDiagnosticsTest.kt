package com.localspanish.accelerator.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechInputDiagnosticsTest {

    @Test
    fun trimsLeadingAndTrailingSilence() {
        val samples = FloatArray(16000)
        for (i in 4000 until 8000) samples[i] = 0.5f
        val trimmed = SpeechInputDiagnostics.trimSilence(samples, sampleRate = 16000, paddingMs = 0)
        assertEquals(4000, trimmed.size)
        assertTrue(trimmed.all { it == 0.5f })
    }

    @Test
    fun returnsEmptyForPureSilence() {
        assertTrue(SpeechInputDiagnostics.trimSilence(FloatArray(1000), 16000).isEmpty())
    }

    @Test
    fun keepsShortSpeechWithPadding() {
        val samples = FloatArray(16000)
        samples[8000] = 0.4f
        val trimmed = SpeechInputDiagnostics.trimSilence(samples, sampleRate = 16000, paddingMs = 120)
        assertTrue(trimmed.isNotEmpty())
        assertTrue(trimmed.size >= 1)
    }

    @Test
    fun padsShortClipToAtLeastOneSecond() {
        val samples = FloatArray(3200) { 0.3f }
        val prepared = SpeechInputDiagnostics.prepareForRecognition(samples, 16000)
        assertEquals(16000, prepared.size)
    }
}
