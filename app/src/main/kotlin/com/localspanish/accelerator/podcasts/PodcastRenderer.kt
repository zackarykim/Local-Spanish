package com.localspanish.accelerator.podcasts

import com.localspanish.accelerator.domain.ai.PodcastScriptDto
import com.localspanish.accelerator.domain.audio.PcmWavReader
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID

data class RenderedPodcastSegment(
    val speaker: String,
    val spanishText: String,
    val englishText: String,
    val startMs: Long,
    val endMs: Long
)

data class RenderedPodcast(
    val audioFile: File,
    val durationMs: Long,
    val sampleRate: Int,
    val segments: List<RenderedPodcastSegment>
)

object PodcastRenderer {

    /**
     * Renders incrementally to a temporary PCM stream. A multi-minute episode is
     * never held as a boxed `MutableList<Float>` plus a second FloatArray copy.
     */
    suspend fun renderTwoVoicePcm16(
        script: PodcastScriptDto,
        outputFile: File,
        synthesizeSpeech: suspend (text: String, voiceId: String, outputWavFile: File) -> File,
        femaleVoiceId: String = "female",
        maleVoiceId: String = "male",
        silenceBetweenSegmentsMs: Long = 300L,
        onSegmentProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): RenderedPodcast {
        require(script.segments.isNotEmpty()) { "Podcast script has no segments" }
        outputFile.parentFile?.mkdirs()
        val tempDir = File(outputFile.parentFile ?: File("."), "podcast_segments_${UUID.randomUUID()}")
        tempDir.mkdirs()

        try {
            val rawPcmFile = File(tempDir, "rendered.pcm")
            val renderedSegments = mutableListOf<RenderedPodcastSegment>()
            var sampleRate = 24_000
            var firstSegment = true
            var totalSamples = 0L

            DataOutputStream(BufferedOutputStream(rawPcmFile.outputStream())).use { raw ->
                for ((index, segment) in script.segments.withIndex()) {
                    runCatching { onSegmentProgress(index + 1, script.segments.size) }
                    val speaker = normalizeSpeaker(segment.speaker, index)
                    val voiceId = if (speaker == "speaker_b") maleVoiceId else femaleVoiceId
                    val spanish = segment.spanishText.trim()
                    if (spanish.isEmpty()) continue

                    val segmentFile = File(tempDir, "segment_%03d.wav".format(index))
                    synthesizeSpeech(spanish, voiceId, segmentFile)
                    val audio = PcmWavReader.readPcm16Mono(segmentFile)

                    if (totalSamples > 0 && silenceBetweenSegmentsMs > 0) {
                        val silenceFrames = ((sampleRate * silenceBetweenSegmentsMs) / 1000L).toInt().coerceAtLeast(0)
                        totalSamples += writeSilence(raw, silenceFrames)
                    }

                    if (firstSegment) {
                        sampleRate = audio.sampleRate
                        firstSegment = false
                    }

                    val samplesForOutput = if (audio.sampleRate == sampleRate) {
                        audio.samples
                    } else {
                        resample(audio.samples, audio.sampleRate, sampleRate)
                    }
                    totalSamples += writePcmSamples(raw, samplesForOutput)

                    val speechStartSample = totalSamples - samplesForOutput.size
                    val speechEndSample = totalSamples
                    renderedSegments.add(
                        RenderedPodcastSegment(
                            speaker = speaker,
                            spanishText = spanish,
                            englishText = segment.englishText.trim(),
                            startMs = samplesToMs(speechStartSample, sampleRate).coerceAtLeast(0L),
                            endMs = samplesToMs(speechEndSample, sampleRate).coerceAtLeast(0L)
                        )
                    )
                }
            }

            require(totalSamples > 0) { "No PCM audio was rendered" }
            require(renderedSegments.isNotEmpty()) { "No rendered segments" }
            require(totalSamples * 2L <= Int.MAX_VALUE) { "Rendered podcast is too large for a PCM16 WAV" }
            writeWavFromPcm(rawPcmFile, outputFile, sampleRate, totalSamples.toInt() * 2)

            return RenderedPodcast(
                audioFile = outputFile,
                durationMs = samplesToMs(totalSamples, sampleRate),
                sampleRate = sampleRate,
                segments = renderedSegments
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun writeSilence(out: DataOutputStream, frames: Int): Int {
        if (frames <= 0) return 0
        val silence = ByteArray(4096)
        var remaining = frames
        while (remaining > 0) {
            val framesThisChunk = minOf(remaining, silence.size / 2)
            out.write(silence, 0, framesThisChunk * 2)
            remaining -= framesThisChunk
        }
        return frames
    }

    private fun writePcmSamples(out: DataOutputStream, samples: FloatArray): Int {
        if (samples.isEmpty()) return 0
        val bytes = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val clamped = samples[i].coerceIn(-1.0f, 1.0f)
            val pcm = (if (clamped <= -1.0f) {
                Short.MIN_VALUE
            } else {
                (clamped * Short.MAX_VALUE).toInt().toShort()
            }).toInt()
            bytes[i * 2] = (pcm and 0xFF).toByte()
            bytes[i * 2 + 1] = ((pcm ushr 8) and 0xFF).toByte()
        }
        out.write(bytes)
        return samples.size
    }

    private fun writeWavFromPcm(rawPcmFile: File, outputFile: File, sampleRate: Int, dataSize: Int) {
        require(sampleRate > 0) { "sampleRate must be positive" }
        if (outputFile.exists()) outputFile.delete()
        DataOutputStream(BufferedOutputStream(outputFile.outputStream())).use { out ->
            out.writeBytes("RIFF")
            writeLittleEndianInt(out, 36 + dataSize)
            out.writeBytes("WAVE")
            out.writeBytes("fmt ")
            writeLittleEndianInt(out, 16)
            writeLittleEndianShort(out, 1)
            writeLittleEndianShort(out, 1)
            writeLittleEndianInt(out, sampleRate)
            writeLittleEndianInt(out, sampleRate * 2)
            writeLittleEndianShort(out, 2)
            writeLittleEndianShort(out, 16)
            out.writeBytes("data")
            writeLittleEndianInt(out, dataSize)
            rawPcmFile.inputStream().use { raw -> raw.copyTo(out) }
        }
    }

    private fun writeLittleEndianInt(out: DataOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun writeLittleEndianShort(out: DataOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private fun resample(samples: FloatArray, sourceRate: Int, targetRate: Int): FloatArray {
        if (samples.isEmpty() || sourceRate <= 0 || targetRate <= 0) return FloatArray(0)
        if (sourceRate == targetRate) return samples.copyOf()
        val ratio = sourceRate.toDouble() / targetRate.toDouble()
        val outputSize = (samples.size / ratio).toInt().coerceAtLeast(1)
        val output = FloatArray(outputSize)
        for (i in output.indices) {
            val sourceIndex = (i * ratio).toInt().coerceIn(0, samples.lastIndex)
            output[i] = samples[sourceIndex]
        }
        return output
    }

    private fun samplesToMs(sampleCount: Long, sampleRate: Int): Long =
        ((sampleCount.toDouble() / sampleRate.toDouble()) * 1000.0).toLong()

    fun normalizeSpeaker(rawSpeaker: String, index: Int): String {
        val normalized = rawSpeaker.trim().lowercase()
        return when (normalized) {
            "narrator", "narrador", "narrative" -> "narrator"
            "speaker_a", "speaker a", "host_a", "a", "female", "f", "woman", "speaker_female", "speaker1", "host_female" -> "speaker_a"
            "speaker_b", "speaker b", "host_b", "b", "male", "m", "man", "speaker_male", "speaker2", "host_male" -> "speaker_b"
            else -> if (index % 2 == 0) "speaker_a" else "speaker_b"
        }
    }
}

