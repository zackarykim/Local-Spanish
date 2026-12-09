package com.localspanish.accelerator.speech

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.util.Collections
import kotlin.math.max

class MicSampleRecorder(
    private val sampleRate: Int = 16000
) : AutoCloseable {

    private var recorder: AudioRecord? = null
    private var readThread: Thread? = null
    private var captured = Collections.synchronizedList(mutableListOf<Float>())

    @Volatile
    private var recording = false

    @Volatile
    var lastError: String? = null
        private set

    @SuppressLint("MissingPermission") // Caller checks/requests RECORD_AUDIO.
    fun start(): Boolean {
        if (recording) return true
        lastError = null
        captured = Collections.synchronizedList(mutableListOf<Float>())

        return try {
            val minBuffer = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuffer <= 0) {
                lastError = "AudioRecord min buffer query failed: $minBuffer"
                return false
            }

            val audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                max(minBuffer, sampleRate / 2)
            )
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release()
                lastError = "AudioRecord failed to initialize"
                return false
            }

            recorder = audioRecord
            recording = true
            audioRecord.startRecording()
            readThread = Thread({ readLoop(audioRecord) }, "HoldToSpeakMic").apply { start() }
            true
        } catch (t: Throwable) {
            lastError = t.message ?: t::class.java.simpleName
            stopAndRelease(returnSamples = false)
            false
        }
    }

    fun stop(): FloatArray = stopAndRelease(returnSamples = true)

    fun cancel() {
        stopAndRelease(returnSamples = false)
    }

    private fun readLoop(audioRecord: AudioRecord) {
        val window = ShortArray(512)
        while (recording) {
            val read = try {
                audioRecord.read(window, 0, window.size)
            } catch (t: Throwable) {
                lastError = t.message ?: "Microphone read failed"
                break
            }
            if (read < 0) {
                lastError = "Microphone read failed: $read"
                break
            }
            if (read == 0) continue
            val snapshot = captured
            synchronized(snapshot) {
                for (i in 0 until read) snapshot.add(window[i] / 32768.0f)
            }
        }
    }

    private fun stopAndRelease(returnSamples: Boolean): FloatArray {
        val wasRecording = recording
        recording = false

        try {
            recorder?.stop()
        } catch (_: IllegalStateException) {
            // Recorder may not have started or may already be stopped.
        }
        try {
            readThread?.join(400)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        readThread = null
        try {
            recorder?.release()
        } catch (_: IllegalStateException) {
            // Release is best-effort.
        }
        recorder = null

        val output = if (returnSamples || wasRecording) {
            val snapshot = captured
            synchronized(snapshot) {
                val result = FloatArray(snapshot.size)
                for (i in snapshot.indices) result[i] = snapshot[i]
                result
            }
        } else FloatArray(0)

        if (!returnSamples) captured = Collections.synchronizedList(mutableListOf())
        return if (returnSamples) output else FloatArray(0)
    }

    override fun close() = cancel()
}
