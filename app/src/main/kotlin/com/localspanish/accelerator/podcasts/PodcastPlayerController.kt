package com.localspanish.accelerator.podcasts

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.localspanish.accelerator.PodcastPlaybackService
import com.localspanish.accelerator.data.db.PodcastEpisodeEntity
import com.localspanish.accelerator.domain.ai.CrashLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class PodcastPlayerController(private val context: Context) : AutoCloseable {
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    @Volatile private var controller: MediaController? = null
    private val connectMutex = Mutex()
    private val mainExecutor = ContextCompat.getMainExecutor(context.applicationContext)
    private val appContext = context.applicationContext

    suspend fun connect(): MediaController {
        controller?.let { return it }

        return connectMutex.withLock {
            controller?.let { return@withLock it }
            try {
                suspendCancellableCoroutine { continuation ->
                    val sessionToken = SessionToken(appContext, ComponentName(appContext, PodcastPlaybackService::class.java))
                    val future = MediaController.Builder(appContext, sessionToken).buildAsync()
                    controllerFuture = future

                    future.addListener(
                        {
                            try {
                                val connected = future.get()
                                controller = connected
                                controllerFuture = null
                                if (continuation.isActive) continuation.resume(connected)
                            } catch (t: CancellationException) {
                                controllerFuture = null
                                if (continuation.isActive) continuation.cancel(t)
                            } catch (t: Throwable) {
                                controllerFuture = null
                                recordCrash(t, "PodcastPlayerController.connect.future")
                                if (continuation.isActive) continuation.resumeWithException(t)
                            }
                        },
                        mainExecutor
                    )

                    continuation.invokeOnCancellation {
                        try { future.cancel(true) } catch (t: Throwable) { recordCrash(t, "PodcastPlayerController.connect.cancel") }
                    }
                }
            } catch (t: CancellationException) {
                controllerFuture = null
                throw t
            } catch (t: Throwable) {
                controllerFuture = null
                recordCrash(t, "PodcastPlayerController.connect")
                throw t
            }
        }
    }

    suspend fun playEpisode(episode: PodcastEpisodeEntity, startPositionMs: Long = 0L): Boolean = withContext(Dispatchers.Main.immediate) {
        try {
            val audioFile = File(episode.audioFilePath)
            if (!audioFile.isFile || audioFile.length() <= 0L || !audioFile.canRead()) return@withContext false

            val player = controller ?: connect()
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.fromFile(audioFile))
                .setMediaMetadata(PodcastPlaybackService.defaultMetadata(episode.title, episode.topicTag))
                .build()

            player.stop()
            player.clearMediaItems()
            player.setMediaItem(mediaItem)
            player.prepare()
            player.seekTo(startPositionMs.coerceAtLeast(0L))
            player.play()
            true
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            recordCrash(t, "PodcastPlayerController.playEpisode")
            false
        }
    }

    fun pause() = safe("pause") { controller?.pause() }
    fun play() = safe("play") { controller?.play() }
    fun togglePlayPause() = safe("togglePlayPause") {
        val player = controller ?: return@safe
        if (player.isPlaying) player.pause() else player.play()
    }

    fun seekBy(deltaMs: Long) = safe("seekBy") {
        val player = controller ?: return@safe
        val duration = player.duration.coerceAtLeast(0L)
        val target = (player.currentPosition + deltaMs).coerceIn(0L, duration)
        player.seekTo(target)
    }

    fun seekTo(positionMs: Long) = safe("seekTo") { controller?.seekTo(positionMs.coerceAtLeast(0L)) }
    fun setPlaybackSpeed(speed: Float) = safe("setPlaybackSpeed") { controller?.setPlaybackSpeed(speed.coerceIn(0.5f, 2.0f)) }

    fun currentPositionMs(): Long = try { controller?.currentPosition?.coerceAtLeast(0L) ?: 0L } catch (t: Throwable) { recordCrash(t, "PodcastPlayerController.currentPositionMs"); 0L }
    fun durationMs(): Long = try { controller?.duration?.coerceAtLeast(0L) ?: 0L } catch (t: Throwable) { recordCrash(t, "PodcastPlayerController.durationMs"); 0L }
    fun isPlaying(): Boolean = try { controller?.isPlaying ?: false } catch (t: Throwable) { recordCrash(t, "PodcastPlayerController.isPlaying"); false }
    fun playbackState(): Int = try { controller?.playbackState ?: Player.STATE_IDLE } catch (t: Throwable) { recordCrash(t, "PodcastPlayerController.playbackState"); Player.STATE_IDLE }

    override fun close() {
        try { controller?.release() } catch (t: Throwable) { recordCrash(t, "PodcastPlayerController.close.release") }
        controller = null
        try { controllerFuture?.cancel(false) } catch (t: Throwable) { recordCrash(t, "PodcastPlayerController.close.cancelFuture") }
        controllerFuture = null
    }

    private inline fun safe(tag: String, block: () -> Unit) {
        try { block() } catch (t: CancellationException) { throw t } catch (t: Throwable) { recordCrash(t, "PodcastPlayerController.$tag") }
    }

    private fun recordCrash(throwable: Throwable, tag: String) {
        try { CrashLog.init(appContext).record(throwable, tag) } catch (_: Throwable) { /* diagnostics must not crash playback */ }
    }
}
