package com.localspanish.accelerator.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmModelPresetTest {
    @Test
    fun `requested smaller and larger verified ungated litert lm presets are first class`() {
        val presets = LlmModelPreset.entries
        assertTrue(presets.any { it.id == "qwen3-0.6b-fast" })
        assertTrue(presets.any { it.id == "qwen2.5-1.5b-balanced-fast" })
        assertTrue(presets.any { it.id == "gemma4-e2b-quality" })
        assertTrue(presets.any { it.id == "gemma3-270m-it-q8.litertlm" })

        val qwen3 = presets.single { it.id == "qwen3-0.6b-fast" }
        assertEquals("https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm", qwen3.source.url)
        assertEquals("Qwen3-0.6B.litertlm", qwen3.source.targetFileName)
        assertEquals(613_722_264L, qwen3.source.expectedBytes)

        val qwen25 = presets.single { it.id == "qwen2.5-1.5b-balanced-fast" }
        assertEquals("https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm", qwen25.source.url)

        val gemma = presets.single { it.id == "gemma4-e2b-quality" }
        assertEquals("https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm", gemma.source.url)
        assertEquals(2_588_147_712L, gemma.source.expectedBytes)

        presets.forEach { preset ->
            assertTrue(preset.source.url.startsWith("https://huggingface.co/litert-community/"))
            assertTrue(preset.source.url.endsWith(".litertlm"))
            assertTrue(preset.source.targetFileName.orEmpty().endsWith(".litertlm"))
        }
    }

    @Test
    fun `Gemma 3 270M ultra lite is an independently selectable small fast model`() {
        val preset = LlmModelPreset.entries.single { it.id == "gemma3-270m-it-q8.litertlm" }
        assertEquals("Gemma 3 270M · Ultra-Lite", preset.title)
        assertEquals("gemma3-270m-it-q8.litertlm", preset.source.targetFileName)
        assertEquals("https://huggingface.co/litert-community/gemma-3-270m-it/resolve/main/gemma3-270m-it-q8.litertlm", preset.source.url)
        assertEquals(304_005_120L, preset.source.expectedBytes)
    }

    @Test
    fun `blank sha256 means no checksum verification requirement`() {
        val source = ModelDownloadSource(url = "https://example.com/model.litertlm", sha256 = "")
        assertNotNull(source)
        assertEquals("", source.sha256)
    }
}
