package com.wordrecall.app.audio

/** Every asynchronous result must still own the current request before touching playback. */
internal class LatestPlaybackRequest {
    private var version = 0L
    @Synchronized fun begin(): Long = ++version
    @Synchronized fun isCurrent(token: Long): Boolean = token == version
}
