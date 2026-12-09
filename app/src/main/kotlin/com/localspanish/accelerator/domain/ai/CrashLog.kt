package com.localspanish.accelerator.domain.ai

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persists uncaught exception stack traces to external files dir so they can be
 * surfaced in a "Diagnostics & Crash Log" viewer without requiring ADB.
 *
 * Logs are written to:
 *   <context.getExternalFilesDir("logs")>/last_crash.txt
 *   <context.getExternalFilesDir("logs")>/crash_yyyyMMdd_HHmmss.txt
 */
internal fun buildCrashReport(throwable: Throwable, tag: String, timeLabel: String): String {
    val writer = StringWriter()
    val printWriter = PrintWriter(writer)

    // Include exception type + message, then Java/Kotlin stack frames, nested
    // causes, and suppressed exceptions via Throwable.printStackTrace(PrintWriter).
    printWriter.println("--- Tag: $tag ---")
    printWriter.println("--- Time: $timeLabel ---")
    throwable.printStackTrace(printWriter)
    printWriter.flush()
    return writer.toString()
}

class CrashLog private constructor(private val context: Context) {

    private val logDir: File
        get() = context.getExternalFilesDir("logs")?.apply { mkdirs() }
            ?: context.filesDir.resolve("logs").apply { mkdirs() }

    /**
     * Installs a default uncaught exception handler that records the stack trace
     * before delegating to the previous handler. Call once from Application.onCreate.
     */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            record(throwable, "uncaught")
            previous?.uncaughtException(thread, throwable)
        }
    }

    /**
     * Records a throwable (uncaught or manual) to disk. Safe to call from any thread.
     */
    @Synchronized
    fun record(throwable: Throwable, tag: String = "manual"): File {
        val lastFile = try { File(logDir, "last_crash.txt") } catch (_: Throwable) {
            context.filesDir.resolve("logs").apply { mkdirs() }.resolve("last_crash.txt")
        }
        return try {
            val timeLabel = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val output = buildCrashReport(throwable, tag, timeLabel)

            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val datedFile = File(logDir, "crash_$timestamp.txt")

            // Best-effort: a full disk / unavailable external storage must not
            // replace the original crash with a crash-logging crash.
            runCatching {
                FileOutputStream(datedFile).use { out -> out.write(output.toByteArray(Charsets.UTF_8)) }
            }
            runCatching {
                FileOutputStream(lastFile).use { out -> out.write(output.toByteArray(Charsets.UTF_8)) }
            }
            lastFile
        } catch (_: Throwable) {
            lastFile
        }
    }

    fun readLastCrash(): String? = runCatching {
        val lastFile = File(logDir, "last_crash.txt")
        if (lastFile.isFile && lastFile.length() > 0) lastFile.readText(Charsets.UTF_8) else null
    }.getOrNull()

    fun clear() {
        runCatching {
            val lastFile = File(logDir, "last_crash.txt")
            if (lastFile.isFile) lastFile.delete()
            logDir.listFiles()
                ?.filter { it.name.startsWith("crash_") && it.name.endsWith(".txt") }
                ?.forEach { it.delete() }
        }
    }

    fun listCrashes(): List<File> = runCatching {
        logDir.listFiles()
            ?.filter { it.name.startsWith("crash_") && it.name.endsWith(".txt") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }.getOrDefault(emptyList())

    companion object {
        @Volatile
        private var instance: CrashLog? = null

        fun init(context: Context): CrashLog {
            val existing = instance
            if (existing != null) return existing
            return synchronized(this) {
                val again = instance
                if (again != null) again
                else {
                    val created = CrashLog(context.applicationContext)
                    instance = created
                    created
                }
            }
        }

        fun get(): CrashLog? = instance
    }
}
