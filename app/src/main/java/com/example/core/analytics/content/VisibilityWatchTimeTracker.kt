package com.example.core.analytics.content

/** Reports one eligible view after continuous, sufficiently visible time. */
class VisibilityWatchTimeTracker(
    private val thresholdMs: Long = DEFAULT_ELIGIBLE_VIEW_THRESHOLD_MS,
) {
    private var visibleStartedAtMs: Long? = null
    private var reported = false

    init { require(thresholdMs > 0L) { "thresholdMs must be positive" } }

    /** Returns the continuous visible duration once the threshold is reached. */
    fun updateVisibility(isVisible: Boolean, nowMs: Long): Long? {
        if (reported) return null
        if (!isVisible) {
            visibleStartedAtMs = null
            return null
        }

        val startedAt = visibleStartedAtMs ?: nowMs.also { visibleStartedAtMs = it }
        val duration = (nowMs - startedAt).coerceAtLeast(0L)
        if (duration >= thresholdMs) {
            reported = true
            return duration
        }
        return null
    }

    companion object { const val DEFAULT_ELIGIBLE_VIEW_THRESHOLD_MS = 2_000L }
}
