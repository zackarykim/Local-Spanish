package com.localspanish.accelerator

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.localspanish.accelerator.domain.ai.CrashLog
import com.localspanish.accelerator.speech.AudioFocusCoordinator

class PodcastPlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var podcastPauser: (() -> Unit)? = null

    override fun onCreate() {
        var player: ExoPlayer? = null
        try {
            super.onCreate()
            val createdPlayer = ExoPlayer.Builder(this)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                        .build(),
                    true
                )
                .setHandleAudioBecomingNoisy(true)
                .build()
            player = createdPlayer
            createdPlayer.repeatMode = Player.REPEAT_MODE_OFF
            createdPlayer.playWhenReady = false
            createdPlayer.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    recordCrash(error, "PodcastPlaybackService.onPlayerError")
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    // Media3 recovers on a later valid media item; playback errors never reach app-wide crash handling.
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    // Session state is published by Media3; no-op listener keeps renderer/player errors observed.
                }
            })

            val session = MediaSession.Builder(this, createdPlayer)
                .setId("LocalSpanishPodcastSession")
                .setMediaButtonPreferences(emptyList())
                .build()
            mediaSession = session

            val pauser = {
                try { createdPlayer.pause() } catch (t: Throwable) { recordCrash(t, "PodcastPlaybackService.pauser") }
            }
            podcastPauser = pauser
            AudioFocusCoordinator.registerPodcastPauser(pauser)
        } catch (t: Throwable) {
            recordCrash(t, "PodcastPlaybackService.onCreate")
            try { player?.release() } catch (releaseError: Throwable) { recordCrash(releaseError, "PodcastPlaybackService.onCreate.releasePlayer") }
            try { mediaSession?.release() } catch (releaseError: Throwable) { recordCrash(releaseError, "PodcastPlaybackService.onCreate.releaseSession") }
            mediaSession = null
            podcastPauser = null
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        try { podcastPauser?.let { AudioFocusCoordinator.unregisterPodcastPauser(it) } } catch (t: Throwable) { recordCrash(t, "PodcastPlaybackService.onDestroy.unregister") }
        podcastPauser = null

        val session = mediaSession
        mediaSession = null
        if (session != null) {
            try { session.player.release() } catch (t: Throwable) { recordCrash(t, "PodcastPlaybackService.onDestroy.releasePlayer") }
            try { session.release() } catch (t: Throwable) { recordCrash(t, "PodcastPlaybackService.onDestroy.releaseSession") }
        }
        try { super.onDestroy() } catch (t: Throwable) { recordCrash(t, "PodcastPlaybackService.onDestroy.super") }
    }

    private fun recordCrash(throwable: Throwable, tag: String) {
        try { CrashLog.init(applicationContext).record(throwable, tag) } catch (_: Throwable) { /* never crash while reporting */ }
    }

    companion object {
        fun defaultMetadata(title: String, topicTag: String): MediaMetadata =
            MediaMetadata.Builder()
                .setTitle(title)
                .setSubtitle(topicTag)
                .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST)
                .build()
    }
}
