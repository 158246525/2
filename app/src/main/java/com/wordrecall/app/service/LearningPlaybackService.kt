package com.wordrecall.app.service

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import android.os.Process
import android.content.pm.ApplicationInfo
import android.util.Log
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** MediaSessionService keeps playback alive with a system media notification while the screen is off. */
class LearningPlaybackService : MediaSessionService() {
    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val audioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build()
        player = ExoPlayer.Builder(this).build().apply {
            setAudioAttributes(audioAttributes, true)
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_LOCAL)
            repeatMode = Player.REPEAT_MODE_OFF
            if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        if (!player.isPlaying || (!events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) && !events.contains(Player.EVENT_IS_PLAYING_CHANGED))) return
                        val cursor = player.currentMediaItem?.mediaId?.split('/') ?: return
                        if (cursor.size == 3) Log.d("WordRecallPlayback", "playing queue=${cursor[1]} step=${cursor[2]}")
                    }
                })
            }
        }
        mediaSession = MediaSession.Builder(this, player!!).setCallback(object : MediaSession.Callback {
            override fun onAddMediaItems(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: List<MediaItem>,
            ): ListenableFuture<List<MediaItem>> {
                if (controller.uid != Process.myUid()) {
                    return Futures.immediateFailedFuture(SecurityException("Only the learning app may supply audio"))
                }
                val resolved = ArrayList<MediaItem>(mediaItems.size)
                for (item in mediaItems) {
                    val asset = item.requestMetadata.mediaUri
                    if (asset == null || !LOCAL_AUDIO.matches(asset.toString())) {
                        return Futures.immediateFailedFuture(IllegalArgumentException("Expected a bundled MP3"))
                    }
                    resolved += item.buildUpon().setUri(asset).build()
                }
                return Futures.immediateFuture(resolved)
            }
        }).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession.takeIf { controllerInfo.uid == Process.myUid() || controllerInfo.isTrusted }

    private companion object {
        val LOCAL_AUDIO = Regex("asset:///((audio/(en-us|en-uk|zh)/[a-z0-9-]+/[a-z0-9_]+)|(pauses/recall-(1000|2500|3500)))[.]mp3")
    }

    override fun onDestroy() {
        mediaSession?.release()
        mediaSession = null
        player?.release()
        player = null
        super.onDestroy()
    }
}
