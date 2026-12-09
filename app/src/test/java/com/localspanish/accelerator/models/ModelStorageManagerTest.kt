package com.localspanish.accelerator.models

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ModelStorageManagerTest {
    @Test
    fun `deleteStorageEntry only removes canonical content inside a model root and never root itself`() {
        val temp = Files.createTempDirectory("model-storage-safe-delete").toFile()
        val root = temp.resolve("models").apply { mkdirs() }.canonicalFile
        val siblingPrefix = temp.resolve("models-evil").apply { mkdirs() }.canonicalFile
        val context = mockk<Context>(relaxed = true)
        val storage = spyk(ModelStorageManager(context))
        every { storage.modelRoots } returns listOf(root)
        every { storage.rescan() } returns emptyList()

        val nestedFolder = root.resolve("llm").apply { mkdirs() }
        val insideFile = nestedFolder.resolve("model.litertlm").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val outsideFile = siblingPrefix.resolve("other.bin").apply { writeBytes(byteArrayOf(9)) }

        assertFalse(storage.deleteStorageEntry(root.absolutePath))
        assertFalse(storage.deleteStorageEntry(outsideFile.absolutePath))
        assertTrue(outsideFile.isFile)
        assertTrue(storage.deleteStorageEntry(insideFile.absolutePath))
        assertFalse(insideFile.exists())

        val insideDirectory = root.resolve("tts").apply { mkdirs() }
        insideDirectory.resolve("voice.bin").writeBytes(byteArrayOf(4, 5))
        assertTrue(storage.deleteStorageEntry(insideDirectory.absolutePath))
        assertFalse(insideDirectory.exists())

        temp.deleteRecursively()
    }
}
