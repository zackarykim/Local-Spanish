package com.localspanish.accelerator.ui.setup

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatBytesTest {
    @Test
    fun `formats KB MB GB and B`() {
        assertEquals("512 B", formatBytes(512))
        assertEquals("1 KB", formatBytes(1024))
        assertEquals("1 MB", formatBytes(1024 * 1024))
        assertEquals("1.4 GB", formatBytes(1_500_000_000))
        assertEquals("0 B", formatBytes(0))
    }
}
