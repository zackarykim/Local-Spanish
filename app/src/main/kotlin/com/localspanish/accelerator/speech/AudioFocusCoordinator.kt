package com.localspanish.accelerator.speech

import android.os.Handler
import android.os.Looper
import com.localspanish.accelerator.domain.ai.CrashLog

object AudioFocusCoordinator {
    private val podcastPausers = mutableSetOf<() -> Unit>()
    private val mainHandler: Handler? = try {
        Looper.getMainLooper()?.let { Handler(it) }
    } catch (_: Throwable) { null }

    @Synchronized
    fun registerPodcastPauser(pauser: () -> Unit) {
        podcastPausers.add(pauser)
    }

    @Synchronized
    fun unregisterPodcastPauser(pauser: () -> Unit) {
        podcastPausers.remove(pauser)
    }

    fun pausePodcasts() {
        val callbacks = synchronized(this) { podcastPausers.toList() }
        if (callbacks.isEmpty()) return

        val looper = try { Looper.getMainLooper() } catch (_: Throwable) { null }
        val handler = mainHandler
        if (handler != null && looper != null && Looper.myLooper() != looper) {
            handler.post { runPausers(callbacks) }
        } else {
            runPausers(callbacks)
        }
    }

    private fun runPausers(callbacks: List<() -> Unit>) {
        for (pauser in callbacks) {
            try { pauser() } catch (t: Throwable) {
                try { CrashLog.get()?.record(t, "AudioFocusCoordinator.pausePodcasts") } catch (_: Throwable) { /* no-op */ }
            }
        }
    }
}
