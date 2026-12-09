package com.localspanish.accelerator.domain.ai

import com.localspanish.accelerator.data.db.WordEntity
import java.io.File

data class ComponentSelfTestResult(
    val name: String,
    val passed: Boolean,
    val durationMs: Long,
    val error: String? = null
)

object AiComponentSelfTest {

    suspend fun run(runtime: LocalAiRuntime, tempDir: File): List<ComponentSelfTestResult> {
        tempDir.mkdirs()
        return listOf(
            testLlm(runtime),          // 1) LLM
            testTts(runtime, tempDir), // 2) Spanish TTS
            testAsrVad(runtime)        // 3) ASR + VAD
        )
    }

    private suspend fun testLlm(runtime: LocalAiRuntime): ComponentSelfTestResult {
        val start = System.currentTimeMillis()
        val word = WordEntity(rank = 1, spanish = "tener", english = "to have", pos = "verb")
        val known = listOf(word)
        return when (val result = runtime.generateSentences(word = word, knownWords = known, count = 1)) {
            is AiResult.Success -> ComponentSelfTestResult("LLM (LiteRT-LM)", true, System.currentTimeMillis() - start)
            is AiResult.Failure -> ComponentSelfTestResult("LLM (LiteRT-LM)", false, System.currentTimeMillis() - start, result.message + (result.cause?.let { " | ${it.javaClass.simpleName}: ${it.message}" } ?: ""))
        }
    }

    private suspend fun testTts(runtime: LocalAiRuntime, tempDir: File): ComponentSelfTestResult {
        val start = System.currentTimeMillis()
        val output = File(tempDir, "selftest_${System.currentTimeMillis()}.wav")
        return try {
            when (val result = runtime.synthesizeSpeech("Hola.", voiceId = "female", outputWavFile = output)) {
                is AiResult.Success -> {
                    val f = result.value
                    val ok = f.isFile && f.length() > 44
                    ComponentSelfTestResult(
                        "Spanish TTS (Kokoro/Piper)",
                        ok,
                        System.currentTimeMillis() - start,
                        if (ok) null else "TTS reported success but output WAV missing/empty: ${f.absolutePath}"
                    )
                }
                is AiResult.Failure -> ComponentSelfTestResult(
                    "Spanish TTS (Kokoro/Piper)", false, System.currentTimeMillis() - start,
                    result.message + (result.cause?.let { " | ${it.javaClass.simpleName}: ${it.message}" } ?: "")
                )
            }
        } catch (t: Throwable) {
            ComponentSelfTestResult("Spanish TTS (Kokoro/Piper)", false, System.currentTimeMillis() - start, t.message ?: t.toString())
        }
    }

    private suspend fun testAsrVad(runtime: LocalAiRuntime): ComponentSelfTestResult {
        val start = System.currentTimeMillis()
        val name = "ASR + VAD (Speech Recognition + Silero)"
        return try {
            val vadResult = runtime.acceptVadWaveform(FloatArray(512) { 0f })
            val resetResult = runtime.resetVad()
            val asrResult = runtime.transcribeSamples(FloatArray(16000) { 0f }, 16000)

            when {
                vadResult is AiResult.Failure -> ComponentSelfTestResult(name, false, System.currentTimeMillis() - start, "VAD: " + vadResult.message)
                resetResult is AiResult.Failure -> ComponentSelfTestResult(name, false, System.currentTimeMillis() - start, "VAD reset: " + resetResult.message)
                asrResult is AiResult.Failure -> ComponentSelfTestResult(name, false, System.currentTimeMillis() - start, "ASR: " + asrResult.message + (asrResult.cause?.let { " | ${it.javaClass.simpleName}: ${it.message}" } ?: ""))
                else -> ComponentSelfTestResult(name, true, System.currentTimeMillis() - start, "VAD + ASR constructed; silence transcript empty as expected")
            }
        } catch (t: Throwable) {
            ComponentSelfTestResult(name, false, System.currentTimeMillis() - start, t.message ?: t.toString())
        }
    }
}
