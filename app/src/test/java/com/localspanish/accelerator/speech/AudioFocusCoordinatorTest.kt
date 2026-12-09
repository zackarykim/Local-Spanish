package com.localspanish.accelerator.speech

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class AudioFocusCoordinatorTest {
    @Test
    fun `pause podcasts fans out to registered Media3 pausers and unregisters cleanly`() {
        val calls = AtomicInteger(0)
        val pauser = { calls.incrementAndGet(); Unit }

        AudioFocusCoordinator.registerPodcastPauser(pauser)
        AudioFocusCoordinator.pausePodcasts()
        assertEquals(1, calls.get())

        AudioFocusCoordinator.pausePodcasts()
        assertEquals(2, calls.get())

        AudioFocusCoordinator.unregisterPodcastPauser(pauser)
        AudioFocusCoordinator.pausePodcasts()
        assertEquals(2, calls.get())
    }
}
