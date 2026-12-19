package com.example.core.analytics.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackWatchTimeTrackerTest {
    @Test fun accumulatesOnlyWhilePlaybackIsActive() {
        var now = 0L
        val tracker = PlaybackWatchTimeTracker(5_000L) { now }
        tracker.onPlaybackChanged(true)
        now = 2_000L
        tracker.onPlaybackChanged(false)
        now = 20_000L
        assertEquals(2_000L, tracker.totalPlaybackMs())
        tracker.onPlaybackChanged(true)
        now = 23_000L
        assertEquals(5_000L, tracker.totalPlaybackMs())
        assertTrue(tracker.hasReachedThreshold())
    }

    @Test fun repeatedPlayingNotificationsDoNotDoubleCount() {
        var now = 100L
        val tracker = PlaybackWatchTimeTracker(5_000L) { now }
        tracker.onPlaybackChanged(true)
        now = 1_100L
        tracker.onPlaybackChanged(true)
        now = 2_100L
        tracker.onPlaybackChanged(false)
        assertEquals(2_000L, tracker.totalPlaybackMs())
    }

    @Test fun pauseBeforeThresholdIsNotEligible() {
        var now = 0L
        val tracker = PlaybackWatchTimeTracker(5_000L) { now }
        tracker.onPlaybackChanged(true)
        now = 4_999L
        tracker.onPlaybackChanged(false)
        assertFalse(tracker.hasReachedThreshold())
    }
}
