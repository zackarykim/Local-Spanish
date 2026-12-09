package com.localspanish.accelerator.domain.audio

import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File

object WavFileWriter {

    fun writePcm16Mono(file: File, samples: FloatArray, sampleRate: Int) {
        require(sampleRate > 0) { "sampleRate must be positive" }
        file.parentFile?.mkdirs()

        val dataSize = samples.size * 2
        val byteRate = sampleRate * 2
        val riffSize = 36 + dataSize

        DataOutputStream(BufferedOutputStream(file.outputStream())).use { out ->
            // RIFF header
            out.writeBytes("RIFF")
            out.writeLittleEndianInt(riffSize)
            out.writeBytes("WAVE")

            // fmt chunk: PCM 16-bit mono
            out.writeBytes("fmt ")
            out.writeLittleEndianInt(16)
            out.writeLittleEndianShort(1)
            out.writeLittleEndianShort(1)
            out.writeLittleEndianInt(sampleRate)
            out.writeLittleEndianInt(byteRate)
            out.writeLittleEndianShort(2)
            out.writeLittleEndianShort(16)

            // data chunk
            out.writeBytes("data")
            out.writeLittleEndianInt(dataSize)
            for (sample in samples) {
                val clamped = sample.coerceIn(-1.0f, 1.0f)
                val pcm = if (clamped <= -1.0f) {
                    Short.MIN_VALUE
                } else {
                    (clamped * Short.MAX_VALUE).toInt().toShort()
                }
                out.writeLittleEndianShort(pcm.toInt())
            }
        }
    }

    private fun DataOutputStream.writeLittleEndianInt(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 24) and 0xFF)
    }

    private fun DataOutputStream.writeLittleEndianShort(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
    }
}
