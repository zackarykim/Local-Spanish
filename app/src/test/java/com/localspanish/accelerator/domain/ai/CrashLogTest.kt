package com.localspanish.accelerator.domain.ai

import org.junit.Assert.assertTrue
import org.junit.Test

class CrashLogTest {
    @Test
    fun `crash report includes exception type message and full printed stack trace`() {
        val error = IllegalStateException("native model exploded")

        val output = buildCrashReport(error, tag = "unit", timeLabel = "2026-12-08 12:00:00")

        assertTrue(output.contains("java.lang.IllegalStateException: native model exploded"))
        assertTrue(output.contains("\n\tat "))
        assertTrue(output.contains("--- Tag: unit ---"))
        assertTrue(output.contains("--- Time: 2026-12-08 12:00:00 ---"))
    }

    @Test
    fun `crash report preserves exception cause`() {
        val root = UnsupportedOperationException("JNI close failed")
        val error = IllegalStateException("native init failed", root)

        val output = buildCrashReport(error, tag = "unit", timeLabel = "now")

        assertTrue(output.contains("java.lang.IllegalStateException: native init failed"))
        assertTrue(output.contains("Caused by: java.lang.UnsupportedOperationException: JNI close failed"))
    }
}
