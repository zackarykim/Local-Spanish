package com.localspanish.accelerator.podcasts

import com.localspanish.accelerator.domain.ai.PodcastSegmentDto
import com.localspanish.accelerator.domain.ai.PodcastScriptDto
import com.localspanish.accelerator.domain.audio.PcmWavReader
import com.localspanish.accelerator.domain.audio.WavFileWriter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PodcastRendererTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `renders two voices to PCM16 with exact sample-derived timestamps`() = runTest {
        val sampleRate = 1000
        val samplesPerSegment = 500 // 500 ms
        val output = temporaryFolder.newFile("podcast.wav")
        val requestedVoices = mutableListOf<Pair<String, String>>()

        val script = PodcastScriptDto(
            title = "Dos voces",
            topicTag = "test",
            segments = listOf(
                PodcastSegmentDto(speaker = "female", spanishText = "Buenos días.", englishText = "Good morning."),
                PodcastSegmentDto(speaker = "male", spanishText = "¿Qué vas a hacer hoy?", englishText = "What are you going to do today?"),
                PodcastSegmentDto(speaker = "female", spanishText = "Voy a practicar.", englishText = "I am going to practice.")
            )
        )

        val rendered = PodcastRenderer.renderTwoVoicePcm16(
            script = script,
            outputFile = output,
            synthesizeSpeech = { text, voiceId, segmentOutput ->
                requestedVoices.add(text to voiceId)
                WavFileWriter.writePcm16Mono(segmentOutput, FloatArray(samplesPerSegment) { 0.1f }, sampleRate)
                segmentOutput
            },
            femaleVoiceId = "female_sid",
            maleVoiceId = "male_sid",
            silenceBetweenSegmentsMs = 100L
        )

        assertEquals(listOf("female_sid", "male_sid", "female_sid"), requestedVoices.map { it.second })
        assertEquals(listOf("speaker_a", "speaker_b", "speaker_a"), rendered.segments.map { it.speaker })

        // Three 500ms segments + two 100ms silences.
        assertEquals(1700L, rendered.durationMs)
        assertEquals(0L, rendered.segments[0].startMs)
        assertEquals(500L, rendered.segments[0].endMs)
        assertEquals(600L, rendered.segments[1].startMs)
        assertEquals(1100L, rendered.segments[1].endMs)
        assertEquals(1200L, rendered.segments[2].startMs)
        assertEquals(1700L, rendered.segments[2].endMs)

        val wav = PcmWavReader.readPcm16Mono(output)
        assertEquals(sampleRate, wav.sampleRate)
        assertEquals(1700, wav.samples.size)
    }

    @Test
    fun `speaker normalization and active segment lookup`() {
        assertEquals("speaker_a", PodcastRenderer.normalizeSpeaker("F", 0))
        assertEquals("speaker_b", PodcastRenderer.normalizeSpeaker("man", 0))
        assertEquals("narrator", PodcastRenderer.normalizeSpeaker("narrator", 0))
        val segments = listOf(
            RenderedPodcastSegment("female", "a", "a", 0, 1000),
            RenderedPodcastSegment("male", "b", "b", 1200, 2000),
            RenderedPodcastSegment("female", "c", "c", 2200, 3000)
        )
        assertEquals(0, activeSegmentIndex(segments, 100))
        assertEquals(1, activeSegmentIndex(segments, 1300))
        assertEquals(2, activeSegmentIndex(segments, 2500))
    }

    @Test
    fun `decode rendered podcast segments`() {
        val json = """[{"speaker":"female","spanishText":"Hola.","englishText":"Hello.","startMs":0,"endMs":500}]"""
        val segments = decodePodcastSegments(json)
        assertEquals(1, segments.size)
        assertEquals("Hola.", segments[0].spanishText)
        assertTrue(segments[0].endMs > segments[0].startMs)
    }
}
