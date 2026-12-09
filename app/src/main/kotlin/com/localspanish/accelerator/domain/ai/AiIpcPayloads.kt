package com.localspanish.accelerator.domain.ai

import android.os.Bundle
import android.os.Parcel
import android.os.TransactionTooLargeException
import com.google.gson.Gson
import com.localspanish.accelerator.data.db.WordEntity
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.min

/**
 * Guards every Binder IPC payload so no call can trigger TransactionTooLargeException.
 *
 * Rules:
 * - Audio samples are NEVER put into a Bundle; they are written to a cache file and only the path is sent.
 * - All text/JSON fields are capped before being put into a Bundle.
 * - Bundles are measured with Parcel.dataSize() and rejected above [AiIpcProtocol.MAX_BUNDLE_BYTES].
 */
object AiIpcPayloads {
    private val gson = Gson()

    fun capText(value: String?, maxChars: Int = AiIpcProtocol.MAX_TEXT_CHARS): String {
        val trimmed = value.orEmpty().trim()
        if (trimmed.length <= maxChars) return trimmed
        return trimmed.take(maxChars)
    }

    fun capWords(words: List<WordEntity>, max: Int): List<WordEntity> =
        if (words.size <= max) words else words.take(max)

    fun capHistory(history: List<TutorTurn>, maxTurns: Int = AiIpcProtocol.MAX_HISTORY_TURNS): List<TutorTurn> {
        if (history.isEmpty()) return emptyList()
        val capped = history.takeLast(maxTurns).map { turn ->
            turn.copy(text = capText(turn.text, AiIpcProtocol.MAX_TRANSCRIPT_CHARS))
        }
        return capped
    }

    fun toJson(value: Any?): String = gson.toJson(value)

    fun writeSamplesToCache(cacheDir: File, samples: FloatArray, sampleRate: Int): File {
        val dir = File(cacheDir, "ipc_audio").apply { mkdirs() }
        val file = File(dir, "audio_${System.currentTimeMillis()}_${UUID.randomUUID()}.pcm16")
        DataOutputStream(FileOutputStream(file).buffered()).use { out ->
            out.writeInt(1) // version
            out.writeInt(sampleRate)
            out.writeInt(samples.size)
            for (sample in samples) {
                val pcm = (sample.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                out.writeShort(pcm.toInt())
            }
        }
        return file
    }

    fun readSamplesFromFile(path: String?): Pair<FloatArray, Int> {
        val file = path?.let { File(it) } ?: return FloatArray(0) to 16000
        try {
            if (!file.isFile) return FloatArray(0) to 16000
            DataInputStream(FileInputStream(file).buffered()).use { input ->
                val version = input.readInt()
                if (version != 1) throw LocalAiException("Unsupported audio IPC file version: $version")
                val sampleRate = input.readInt().coerceIn(8_000, 48_000)
                val count = input.readInt().coerceIn(0, 16_000 * 60) // hard cap: 60s
                val out = FloatArray(count)
                for (i in 0 until count) {
                    out[i] = try {
                        input.readShort().toFloat() / 32768f
                    } catch (_: EOFException) {
                        return out.copyOf(i) to sampleRate
                    }
                }
                return out to sampleRate
            }
        } finally {
            runCatching { if (file.exists()) file.delete() }
        }
    }

    fun writeSegmentsToCache(cacheDir: File, segments: List<FloatArray>): File {
        val dir = File(cacheDir, "ipc_audio").apply { mkdirs() }
        val file = File(dir, "segments_${System.currentTimeMillis()}_${UUID.randomUUID()}.seg16")
        DataOutputStream(FileOutputStream(file).buffered()).use { out ->
            out.writeInt(1) // version
            out.writeInt(segments.size)
            for (segment in segments) {
                val capped = min(segment.size, 16_000 * 60)
                out.writeInt(capped)
                for (i in 0 until capped) {
                    val pcm = (segment[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    out.writeShort(pcm.toInt())
                }
            }
        }
        return file
    }

    fun readSegmentsFromFile(path: String?): List<FloatArray> {
        val file = path?.let { File(it) } ?: return emptyList()
        try {
            if (!file.isFile) return emptyList()
            DataInputStream(FileInputStream(file).buffered()).use { input ->
                val version = input.readInt()
                if (version != 1) throw LocalAiException("Unsupported audio segments IPC file version: $version")
                val segmentCount = input.readInt().coerceIn(0, 64)
                val out = ArrayList<FloatArray>(segmentCount)
                for (s in 0 until segmentCount) {
                    val count = input.readInt().coerceIn(0, 16_000 * 60)
                    val arr = FloatArray(count)
                    for (i in 0 until count) {
                        arr[i] = try {
                            input.readShort().toFloat() / 32768f
                        } catch (_: EOFException) {
                            out.add(arr.copyOf(i))
                            return out
                        }
                    }
                    out.add(arr)
                }
                return out
            }
        } finally {
            runCatching { if (file.exists()) file.delete() }
        }
    }

    fun deleteFileQuietly(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching { File(path).takeIf { it.isFile }?.delete() }
    }

    fun bundleDataSizeBytes(bundle: Bundle): Int {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(bundle)
            parcel.dataSize()
        } catch (_: Throwable) {
            Int.MAX_VALUE
        } finally {
            parcel.recycle()
        }
    }

    fun assertBundleSmall(bundle: Bundle, operation: Int) {
        val size = bundleDataSizeBytes(bundle)
        if (size > AiIpcProtocol.MAX_BUNDLE_BYTES) {
            throw TransactionTooLargeException(
                "AI IPC payload too large for op=$operation: ${size}B > ${AiIpcProtocol.MAX_BUNDLE_BYTES}B"
            )
        }
    }

    fun isTransactionTooLarge(t: Throwable?): Boolean {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is TransactionTooLargeException) return true
            val name = cur.javaClass.name
            val msg = cur.message.orEmpty()
            if (name.contains("TransactionTooLargeException") ||
                msg.contains("TransactionTooLargeException", ignoreCase = true) ||
                msg.contains("data parcel size", ignoreCase = true)
            ) return true
            cur = cur.cause
            depth++
        }
        return false
    }

    /** Convenience: clamp a known-words list for JSON transport (by count + total char budget). */
    fun capWordsJson(words: List<WordEntity>, max: Int, maxChars: Int = 24_000): String {
        val limited = capWords(words, max).toMutableList()
        var json = toJson(limited)
        while (json.length > maxChars && limited.isNotEmpty()) {
            limited.removeAt(limited.lastIndex)
            json = toJson(limited)
        }
        return json
    }
}
