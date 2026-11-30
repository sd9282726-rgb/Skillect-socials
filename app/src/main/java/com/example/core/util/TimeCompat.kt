package com.example.core.util

import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * API 24-safe ISO-8601 UTC helpers (java.time requires API 26 without desugaring).
 */
object TimeCompat {
    private val isoFormats = arrayOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
    )

    fun nowUtcIso(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    /** Epoch millis, or null if unparseable. */
    fun parseToEpochMillis(raw: String?): Long? {
        val rawValue = raw?.trim().orEmpty()
        if (rawValue.isEmpty()) return null
        // Supabase may return microsecond precision; Android's SimpleDateFormat
        // expects milliseconds, so keep the first three fractional digits.
        val value = Regex("(\\\\.\\\\d{3})\\\\d+(?=Z|[+-]\\\\d{2}:?\\\\d{2}$)")
            .replace(rawValue) { match -> match.groupValues[1] }
        for (pattern in isoFormats) {
            try {
                val fmt = SimpleDateFormat(pattern, Locale.US)
                fmt.timeZone = TimeZone.getTimeZone("UTC")
                fmt.isLenient = true
                return fmt.parse(value)?.time
            } catch (_: ParseException) {
                // try next
            }
        }
        return null
    }

    fun formatRelativeTime(rawTimestamp: String): String {
        val timestamp = parseToEpochMillis(rawTimestamp) ?: return "Just now"
        val seconds = ((System.currentTimeMillis() - timestamp) / 1_000L).coerceAtLeast(0L)
        return when {
            seconds < 45 -> "A few seconds ago"
            seconds < 90 -> "1 minute ago"
            seconds < 3_600 -> "${seconds / 60} minutes ago"
            seconds < 5_400 -> "1 hour ago"
            seconds < 86_400 -> "${seconds / 3_600} hours ago"
            seconds < 129_600 -> "1 day ago"
            seconds < 604_800 -> "${seconds / 86_400} days ago"
            seconds < 1_209_600 -> "1 week ago"
            seconds < 2_592_000 -> "${seconds / 604_800} weeks ago"
            seconds < 3_888_000 -> "1 month ago"
            seconds < 31_536_000 -> "${seconds / 2_592_000} months ago"
            seconds < 47_304_000 -> "1 year ago"
            else -> "${seconds / 31_536_000} years ago"
        }
    }

    fun isAfter(laterIso: String?, earlierIso: String?): Boolean {
        val later = parseToEpochMillis(laterIso) ?: return false
        val earlier = parseToEpochMillis(earlierIso) ?: return false
        return later > earlier
    }
}
