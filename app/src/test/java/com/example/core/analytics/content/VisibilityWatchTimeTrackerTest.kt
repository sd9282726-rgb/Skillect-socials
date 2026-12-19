package com.example.core.analytics.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VisibilityWatchTimeTrackerTest {
    @Test fun reportsAfterContinuousVisibleThreshold() {
        val tracker = VisibilityWatchTimeTracker(2_000L)
        assertNull(tracker.updateVisibility(true, 100L))
        assertNull(tracker.updateVisibility(true, 2_099L))
        assertEquals(2_000L, tracker.updateVisibility(true, 2_100L))
    }

    @Test fun leavingViewportResetsContinuousTimer() {
        val tracker = VisibilityWatchTimeTracker(2_000L)
        assertNull(tracker.updateVisibility(true, 0L))
        assertNull(tracker.updateVisibility(false, 1_500L))
        assertNull(tracker.updateVisibility(true, 1_600L))
        assertNull(tracker.updateVisibility(true, 3_599L))
        assertEquals(2_000L, tracker.updateVisibility(true, 3_600L))
    }

    @Test fun reportsOnlyOnce() {
        val tracker = VisibilityWatchTimeTracker(1_000L)
        assertEquals(1_000L, tracker.updateVisibility(true, 1_000L))
        assertNull(tracker.updateVisibility(false, 1_100L))
        assertNull(tracker.updateVisibility(true, 5_000L))
    }
}
