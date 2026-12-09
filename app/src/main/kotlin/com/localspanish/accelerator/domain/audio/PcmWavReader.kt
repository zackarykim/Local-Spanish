package com.localspanish.accelerator.domain.audio

import java.io.File

data class PcmWavAudio(
    val samples: FloatArray,
    val sampleRate: Int
)

object PcmWavReader {
    fun readPcm16Mono(file: File): PcmWavAudio {
        val bytes = file.readBytes()
        require(bytes.size >= 44) { "WAV file too short: ${file.absolutePath}" }
        require(String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") { "Not a RIFF WAV: ${file.absolutePath}" }
        require(String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE") { "Not a WAVE file: ${file.absolutePath}" }

        var offset = 12
        var sampleRate = -1
        var channels = 1
        var bitsPerSample = 16
        var audioFormat = 1
        var dataOffset = -1
        var dataSize = 0

        while (offset + 8 <= bytes.size) {
            val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = littleEndianInt(bytes, offset + 4).coerceAtLeast(0)
            val payloadOffset = offset + 8
            if (payloadOffset > bytes.size) break

            when (chunkId) {
                "fmt " -> {
                    if (chunkSize >= 16 && payloadOffset + 16 <= bytes.size) {
                        audioFormat = littleEndianShort(bytes, payloadOffset)
                        channels = littleEndianShort(bytes, payloadOffset + 2).coerceAtLeast(1)
                        sampleRate = littleEndianInt(bytes, payloadOffset + 4)
                        bitsPerSample = littleEndianShort(bytes, payloadOffset + 14)
                    }
                }
                "data" -> {
                    dataOffset = payloadOffset
                    dataSize = chunkSize.coerceAtMost(bytes.size - payloadOffset)
                }
            }

            offset = payloadOffset + chunkSize + (chunkSize and 1)
        }

        require(sampleRate > 0) { "Missing fmt sample rate in ${file.absolutePath}" }
        require(dataOffset >= 0 && dataSize > 0) { "Missing data chunk in ${file.absolutePath}" }
        require(audioFormat == 1) { "Only PCM WAV is supported; format=$audioFormat" }
        require(bitsPerSample == 16) { "Only PCM16 WAV is supported; bits=$bitsPerSample" }

        val frameSize = 2 * channels
        val frameCount = dataSize / frameSize
        val mono = FloatArray(frameCount)
        for (frame in 0 until frameCount) {
            val frameOffset = dataOffset + frame * frameSize
            if (channels == 1) {
                mono[frame] = pcm16(bytes, frameOffset) / 32768.0f
            } else {
                var sum = 0.0f
                for (channel in 0 until channels) sum += pcm16(bytes, frameOffset + channel * 2) / 32768.0f
                mono[frame] = (sum / channels).coerceIn(-1.0f, 1.0f)
            }
        }

        return PcmWavAudio(mono, sampleRate)
    }

    private fun pcm16(bytes: ByteArray, offset: Int): Int {
        val unsigned = (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
        return if (unsigned >= 32768) unsigned - 65536 else unsigned
    }

    private fun littleEndianInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun littleEndianShort(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
}
