package com.localspanish.accelerator.speech

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real-time microphone speech-to-text using Sherpa-ONNX Silero VAD + offline ASR.
 *
 * Audio is captured as 16 kHz mono. Silero VAD receives 512-sample windows; each
 * completed speech segment is transcribed locally and emitted as final text.
 */
class RealTimeMicTranscriber(
    private val vadModelFile: File,
    private val transcribeSamples: suspend (samples: FloatArray, sampleRate: Int) -> String,
    private val onSpeechStart: () -> Unit = {},
    private val onFinalTranscript: (String) -> Unit,
    private val onError: (Throwable) -> Unit = {}
) : AutoCloseable {

    private val micDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val closed = AtomicBoolean(false)

    @Volatile
    private var stopRequested = false

    @Volatile
    private var speaking = false

    @Volatile
    private var activeRecorder: AudioRecord? = null

    private var job: Job? = null

    @SuppressLint("MissingPermission") // Caller checks/requests RECORD_AUDIO before start().
    fun start(scope: CoroutineScope): Job {
        check(!closed.get()) { "RealTimeMicTranscriber is closed" }
        check(job?.isActive != true) { "RealTimeMicTranscriber is already running" }
        check(vadModelFile.isFile) { "Silero VAD model missing: ${vadModelFile.absolutePath}" }

        stopRequested = false
        speaking = false

        val launched = scope.launch(micDispatcher) {
            var recorder: AudioRecord? = null
            var vad: Vad? = null
            try {
                val minBuffer = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuffer <= 0) throw IllegalStateException("AudioRecord min buffer query failed: $minBuffer")

                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuffer, WINDOW_SIZE * 4)
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("AudioRecord failed to initialize")
                }

                vad = Vad(
                    assetManager = null,
                    config = VadModelConfig(
                        sileroVadModelConfig = SileroVadModelConfig(
                            model = vadModelFile.absolutePath,
                            threshold = 0.35f,
                            minSilenceDuration = 0.25f,
                            minSpeechDuration = 0.2f,
                            windowSize = WINDOW_SIZE,
                            maxSpeechDuration = 30.0f
                        ),
                        sampleRate = SAMPLE_RATE,
                        numThreads = 1,
                        provider = "cpu",
                        debug = false
                    )
                )

                activeRecorder = recorder
                recorder.startRecording()
                val shortWindow = ShortArray(WINDOW_SIZE)
                val floatWindow = FloatArray(WINDOW_SIZE)

                while (isActive && !stopRequested) {
                    val read = recorder.read(shortWindow, 0, shortWindow.size)
                    if (read <= 0) continue

                    val chunk = if (read == WINDOW_SIZE) {
                        shortsToFloats(shortWindow, floatWindow, read)
                    } else {
                        shortsToFloats(shortWindow, FloatArray(read), read)
                    }

                    val wasSpeaking = speaking
                    vad.acceptWaveform(chunk)
                    val isSpeakingNow = vad.isSpeechDetected()
                    if (isSpeakingNow && !wasSpeaking) {
                        speaking = true
                        withContext(Dispatchers.Main.immediate) { onSpeechStart() }
                    } else if (!isSpeakingNow) {
                        speaking = false
                    }

                    while (!vad.empty()) {
                        val segment = vad.front()
                        vad.pop()
                        val samples = segment.samples.copyOf()
                        val transcript = transcribeSamples(samples, SAMPLE_RATE).trim()
                        if (transcript.isNotEmpty()) {
                            withContext(Dispatchers.Main.immediate) { onFinalTranscript(transcript) }
                        }
                    }
                }

                vad.flush()
                while (!vad.empty()) {
                    val segment = vad.front()
                    vad.pop()
                    val transcript = transcribeSamples(segment.samples.copyOf(), SAMPLE_RATE).trim()
                    if (transcript.isNotEmpty()) {
                        withContext(Dispatchers.Main.immediate) { onFinalTranscript(transcript) }
                    }
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                if (!stopRequested || t !is InterruptedException) {
                    withContext(Dispatchers.Main.immediate) { onError(t) }
                }
            } finally {
                try {
                    recorder?.stop()
                } catch (_: Throwable) {
                    // Recorder may not have started or may already be stopped.
                }
                try {
                    recorder?.release()
                } catch (_: Throwable) {
                    // Release is best-effort; native resources are being torn down.
                }
                activeRecorder = null
                try {
                    vad?.release()
                } catch (_: Throwable) {
                    // VAD release can throw if native resources were already released.
                }
                speaking = false
            }
        }
        job = launched
        return launched
    }

    fun stop() {
        stopRequested = true
        try {
            activeRecorder?.stop()
        } catch (_: Throwable) {
            // Recorder may not have started or may already be stopped.
        }
        job?.cancel()
        job = null
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            stop()
        }
    }

    private fun shortsToFloats(source: ShortArray, destination: FloatArray, count: Int): FloatArray {
        for (i in 0 until count) {
            destination[i] = source[i] / 32768.0f
        }
        return destination
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val WINDOW_SIZE = 512
    }
}
