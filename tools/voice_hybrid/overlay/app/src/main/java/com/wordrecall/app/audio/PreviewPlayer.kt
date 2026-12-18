package com.wordrecall.app.audio

import android.content.Context
import android.net.Uri
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer

/** Short audition clips never replace the study queue or mark extra words as studied. */
internal class PreviewPlayer(context: Context, private val state: (String?,Boolean) -> Unit) {
    private val player = ExoPlayer.Builder(context.applicationContext).build().apply {
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
        setHandleAudioBecomingNoisy(true)
        addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) state(null,false)
            }
            override fun onPlayerError(error: PlaybackException) { state(null,true) }
        })
    }
    fun start(key: String, uris: List<Uri>, rate: Float = 1f) {
        require(uris.isNotEmpty())
        player.setMediaItems(uris.map { MediaItem.fromUri(it) })
        player.setPlaybackSpeed(rate)
        state(key,false)
        player.prepare()
        player.play()
    }
    fun stop() { player.stop(); player.clearMediaItems(); state(null,false) }
    fun release() { player.release() }
}
