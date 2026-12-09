package com.localspanish.accelerator.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ModelDownloadManagerTest {

    @Test
    fun `missingSlots returns empty when every kind is present`() {
        val scanned = listOf(
            ModelSlot(ModelKind.LLM, true, listOf("models/gemma-4-E2B-it.litertlm"), "", listOf("")),
            ModelSlot(ModelKind.TTS, true, listOf("kokoro-multi-lang-v1_0/"), "", listOf("")),
            ModelSlot(ModelKind.ASR, true, listOf("encoder.int8.onnx"), "", listOf("")),
            ModelSlot(ModelKind.VAD, true, listOf("silero_vad.onnx"), "", listOf(""))
        )
        assertEquals(0, ModelManifest.missingSlots(scanned).size)
    }

    @Test
    fun `missingSlots reports only the kinds that are absent`() {
        val scanned = listOf(
            ModelSlot(ModelKind.LLM, true, emptyList(), "", listOf("")),
            ModelSlot(ModelKind.VAD, true, emptyList(), "", listOf(""))
        )
        val missing = ModelManifest.missingSlots(scanned)
        assertEquals(2, missing.size)
        assertEquals(setOf(ModelAssetSlot.TTS_SPANISH, ModelAssetSlot.ASR_SPEECH),
            missing.map { it.slot }.toSet())
    }

    @Test
    fun `find returns the spec for each slot`() {
        assertEquals(ModelAssetSlot.LLM_LITERTLM, ModelManifest.find(ModelAssetSlot.LLM_LITERTLM).slot)
        assertEquals(ModelAssetSlot.VAD_SILERO, ModelManifest.find(ModelAssetSlot.VAD_SILERO).slot)
        assertTrue(ModelManifest.find(ModelAssetSlot.TTS_SPANISH).sources.isNotEmpty())
    }

    @Test
    fun `range header is null when nothing downloaded yet`() {
        assertEquals(null, rangeHeaderFor(0L))
    }

    @Test
    fun `range header resumes from the downloaded byte offset`() {
        assertEquals("bytes=123456-", rangeHeaderFor(123456))
        assertEquals("bytes=1-", rangeHeaderFor(1))
    }

    @Test
    fun `append resume applies only to 206 with existing bytes`() {
        assertTrue(shouldAppendResume(existingBytes = 1000L, responseCode = 206))
        assertFalse(shouldAppendResume(existingBytes = 1000L, responseCode = 200))
        assertFalse(shouldAppendResume(existingBytes = 0L, responseCode = 206))
        assertFalse(shouldAppendResume(existingBytes = 1000L, responseCode = 416))
    }

    @Test
    fun `content range total is parsed`() {
        assertEquals(5000L, parseContentRangeTotal("bytes 0-999/5000"))
        assertEquals(1000L, parseContentRangeTotal("bytes 500-1499/1000"))
        assertEquals(null, parseContentRangeTotal(null))
        assertEquals(null, parseContentRangeTotal(""))
        assertEquals(null, parseContentRangeTotal("bytes */5000"))
    }

    @Test
    fun `atomic move replaces existing destination`() {
        runTestStaging { dir ->
            val dest = File(dir, "dest.bin")
            dest.writeBytes(byteArrayOf(1, 2, 3))
            val src = File(dir, "src.bin")
            src.writeBytes(byteArrayOf(9, 9))
            atomicMoveReplacing(src, dest)
            assertFalse(src.exists())
            assertTrue(dest.readBytes().contentEquals(byteArrayOf(9, 9)))
        }
    }

    @Test
    fun `safe archive output rejects path traversal`() {
        runTestStaging { dir ->
            try {
                safeArchiveOutput(dir, "../../../etc/evil")
                fail("Expected exception for path traversal")
            } catch (_: IllegalStateException) { /* expected */ }
            try {
                safeArchiveOutput(dir, "subdir/../../escape")
                fail("Expected exception for traversal via subdir")
            } catch (_: IllegalStateException) { /* expected */ }
            val ok = safeArchiveOutput(dir, "models/llm/gemma-4-E2B-it.litertlm")
            assertTrue(ok.path.startsWith(dir.canonicalPath + File.separator))
        }
    }

    @Test
    fun `sha256 hex matches known digest`() {
        runTestStaging { dir ->
            val file = File(dir, "sample.txt")
            file.writeText("hello")
            assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                sha256Hex(file).lowercase())
        }
    }

    @Test
    fun `download state initializes every slot as missing`() {
        val initial = ModelDownloadState()
        assertEquals(ModelAssetSlot.entries.size, initial.perSlot.size)
        assertTrue(initial.perSlot.values.all { it.status == ModelDownloadStatus.MISSING })
    }

    private fun runTestStaging(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("model-download-test-").toFile()
        dir.deleteOnExit()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }
}
