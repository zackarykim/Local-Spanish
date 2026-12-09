package com.localspanish.accelerator.domain.audio

import java.io.File

object WavDuration {
    fun durationMs(filePath: String, spanishFallback: String = ""): Long {
        if (filePath.isNotBlank()) {
            val file = File(filePath)
            if (file.isFile) {
                readWavDurationMs(file)?.let { return it }
            }
        }
        return estimateSpeechDurationMs(spanishFallback)
    }

    fun readWavDurationMs(file: File): Long? {
        return try {
            val bytes = file.readBytes()
            if (bytes.size < 44 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
            if (String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null

            var offset = 12
            var sampleRate = 0
            var channels = 1
            var bitsPerSample = 16
            var dataSize = 0

            while (offset + 8 <= bytes.size) {
                val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
                val chunkSize = littleEndianInt(bytes, offset + 4).coerceAtLeast(0)
                val dataOffset = offset + 8
                if (dataOffset > bytes.size) break

                when (chunkId) {
                    "fmt " -> {
                        if (chunkSize >= 16 && dataOffset + 16 <= bytes.size) {
                            channels = littleEndianShort(bytes, dataOffset + 2).coerceAtLeast(1)
                            sampleRate = littleEndianInt(bytes, dataOffset + 4).coerceAtLeast(1)
                            bitsPerSample = littleEndianShort(bytes, dataOffset + 14).coerceAtLeast(1)
                        }
                    }
                    "data" -> {
                        dataSize = chunkSize.coerceAtMost(bytes.size - dataOffset)
                    }
                }
                offset = dataOffset + chunkSize + (chunkSize and 1)
            }

            if (sampleRate <= 0 || dataSize <= 0) return null
            val bytesPerSample = (bitsPerSample / 8).coerceAtLeast(1)
            val frameSize = (bytesPerSample * channels).coerceAtLeast(1)
            val frames = dataSize / frameSize
            ((frames.toDouble() / sampleRate.toDouble()) * 1000.0).toLong().coerceAtLeast(1L)
        } catch (_: Exception) {
            null
        }
    }

    fun estimateSpeechDurationMs(spanishText: String): Long {
        val words = spanishText.split(Regex("\\s+")).count { it.isNotBlank() }
        return (words * 330L).coerceIn(700L, 12_000L)
    }

    private fun littleEndianInt(bytes: ByteArray, offset: Int): Int {
        if (offset + 3 >= bytes.size) return 0
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun littleEndianShort(bytes: ByteArray, offset: Int): Int {
        if (offset + 1 >= bytes.size) return 0
        return (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }
}
