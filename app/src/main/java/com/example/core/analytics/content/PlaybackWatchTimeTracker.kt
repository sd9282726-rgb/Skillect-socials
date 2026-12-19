package com.example.core.analytics.content

import android.os.SystemClock

/** Measures real player playback using a monotonic clock. No upload or earnings logic. */
class PlaybackWatchTimeTracker(
    private val thresholdMs: Long = DEFAULT_ELIGIBLE_VIEW_THRESHOLD_MS,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private var playbackStartedAtMs: Long? = null
    private var accumulatedPlaybackMs: Long = 0L

    init { require(thresholdMs > 0L) { "thresholdMs must be positive" } }

    fun onPlaybackChanged(isPlaying: Boolean) {
        val now = nowMs()
        val startedAt = playbackStartedAtMs
        if (isPlaying && startedAt == null) playbackStartedAtMs = now
        else if (!isPlaying && startedAt != null) {
            accumulatedPlaybackMs += (now - startedAt).coerceAtLeast(0L)
            playbackStartedAtMs = null
        }
    }

    fun totalPlaybackMs(): Long {
        val activeDuration = playbackStartedAtMs?.let { (nowMs() - it).coerceAtLeast(0L) } ?: 0L
        return accumulatedPlaybackMs + activeDuration
    }

    fun hasReachedThreshold(): Boolean = totalPlaybackMs() >= thresholdMs

    companion object { const val DEFAULT_ELIGIBLE_VIEW_THRESHOLD_MS = 5_000L }
}
