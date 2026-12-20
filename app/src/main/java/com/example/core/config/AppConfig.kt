package com.example.core.config

import com.example.BuildConfig
import java.text.DateFormat
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

enum class ThemeMode { DARK, LIGHT, SYSTEM }

data class CountryOption(
    val isoCode: String,
    val name: String,
    val dialCode: String,
    val defaultTimezone: String,
)

object AppConfig {
    val supabaseUrl: String
        get() = BuildConfig.SUPABASE_URL.trim().trimEnd('/')

    val supabaseAnonKey: String
        get() = BuildConfig.SUPABASE_ANON_KEY.trim()

    val isSupabaseConfigured: Boolean
        get() = supabaseUrl.startsWith("https://") &&
            !supabaseUrl.contains("YOUR_PROJECT_REF") &&
            supabaseAnonKey.isNotBlank() &&
            !supabaseAnonKey.contains("YOUR_SUPABASE_ANON_KEY")

    const val APPSTORE_LISTING_URL = "https://www.amazon.com/dp/B0HQ4H71L9"

    // External shares should promote the public Skillect listing, never expose
    // internal Supabase Edge Function endpoints.
    fun postShareUrl(postId: String): String = APPSTORE_LISTING_URL

    fun externalShareText(title: String, description: String = ""): String = buildString {
        append(title.trim().ifBlank { "Discover Skillect" })
        if (description.isNotBlank()) {
            append(10.toChar())
            append(10.toChar())
            append(description.trim())
        }
        append(10.toChar())
        append(10.toChar())
        append("Get Skillect on Amazon Appstore: ")
        append(APPSTORE_LISTING_URL)
    }

    const val MAX_POST_LENGTH = 5000
    const val MAX_COMMENT_LENGTH = 1500
    const val MAX_MESSAGE_LENGTH = 2000
    const val MAX_BIO_LENGTH = 500

    fun isValidHttpUrl(rawUrl: String?): Boolean {
        val candidate = rawUrl?.trim().orEmpty()
        if (candidate.isBlank()) return false
        val uri = try {
            android.net.Uri.parse(candidate)
        } catch (_: Exception) {
            return false
        }
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host.orEmpty()
        return (scheme == "https" || scheme == "http") && host.isNotBlank() && host.contains('.')
    }

    val supportedCountries: List<CountryOption> = listOf(
        CountryOption("US", "United States", "+1", "America/New_York"),
        CountryOption("GB", "United Kingdom", "+44", "Europe/London"),
        CountryOption("CA", "Canada", "+1", "America/Toronto"),
        CountryOption("DE", "Germany", "+49", "Europe/Berlin"),
        CountryOption("FR", "France", "+33", "Europe/Paris"),
        CountryOption("JP", "Japan", "+81", "Asia/Tokyo"),
        CountryOption("KR", "South Korea", "+82", "Asia/Seoul"),
        CountryOption("AU", "Australia", "+61", "Australia/Sydney"),
        CountryOption("BR", "Brazil", "+55", "America/Sao_Paulo"),
        CountryOption("IN", "India", "+91", "Asia/Kolkata"),
        CountryOption("NG", "Nigeria", "+234", "Africa/Lagos"),
        CountryOption("ZA", "South Africa", "+27", "Africa/Johannesburg"),
        CountryOption("SG", "Singapore", "+65", "Asia/Singapore"),
        CountryOption("AE", "United Arab Emirates", "+971", "Asia/Dubai"),
        CountryOption("MX", "Mexico", "+52", "America/Mexico_City"),
        CountryOption("ES", "Spain", "+34", "Europe/Madrid"),
        CountryOption("IT", "Italy", "+39", "Europe/Rome"),
        CountryOption("NL", "Netherlands", "+31", "Europe/Amsterdam"),
        CountryOption("SE", "Sweden", "+46", "Europe/Stockholm"),
        CountryOption("ID", "Indonesia", "+62", "Asia/Jakarta"),
    ).let { featured ->
        val featuredCodes = featured.map { it.isoCode }.toSet()
        val remaining = Locale.getISOCountries()
            .asSequence()
            .filterNot { it in featuredCodes }
            .map { code ->
                val display = Locale("", code).displayCountry.ifBlank { code }
                CountryOption(code, display, "", "UTC")
            }
            .sortedBy { it.name }
            .toList()
        featured + remaining
    }

    val supportedLanguages: List<Pair<String, String>> = listOf(
        "en" to "English",
        "es" to "Español",
        "fr" to "Français",
        "de" to "Deutsch",
        "pt" to "Português",
        "hi" to "हिन्दी",
        "ar" to "العربية",
        "ja" to "日本語",
        "ko" to "한국어",
    )

    val communityCategories: List<String> = listOf(
        "All",
        "Design",
        "Development",
        "Marketing",
        "Business",
        "Photography",
        "Music",
        "Writing",
        "Education",
        "Health",
        "Other",
    )

    fun calculateAgeYears(birthDateIso: String): Int? {
        val cleaned = birthDateIso.trim().take(10)
        if (cleaned.length < 10) return null
        return try {
            val parts = cleaned.split("-")
            if (parts.size != 3) return null
            val year = parts[0].toInt()
            val month = parts[1].toInt()
            val day = parts[2].toInt()
            val dob = Calendar.getInstance().apply {
                isLenient = false
                clear()
                set(year, month - 1, day, 0, 0, 0)
                set(Calendar.MILLISECOND, 0)
                timeInMillis // Force strict calendar validation; reject dates such as 2020-13-40.
            }
            val today = Calendar.getInstance()
            if (dob.after(today)) return null

            var age = today.get(Calendar.YEAR) - dob.get(Calendar.YEAR)
            val birthdayHasNotOccurredThisYear =
                today.get(Calendar.MONTH) < dob.get(Calendar.MONTH) ||
                    (today.get(Calendar.MONTH) == dob.get(Calendar.MONTH) &&
                        today.get(Calendar.DAY_OF_MONTH) < dob.get(Calendar.DAY_OF_MONTH))
            if (birthdayHasNotOccurredThisYear) age -= 1
            age
        } catch (_: Exception) {
            null
        }
    }

    fun isEligibleAge16Plus(birthDateIso: String): Boolean {
        val age = calculateAgeYears(birthDateIso) ?: return false
        return age >= 16
    }

    fun isMinor16To17(birthDateIso: String): Boolean {
        val age = calculateAgeYears(birthDateIso) ?: return false
        return age in 16..17
    }

    fun formatCompactCount(count: Int, locale: Locale = Locale.getDefault()): String {
        val safe = maxOf(0, count)
        val nf = NumberFormat.getNumberInstance(locale)
        return when {
            safe >= 1_000_000 -> String.format(locale, "%.1fM", safe / 1_000_000.0)
            safe >= 10_000 -> String.format(locale, "%.1fK", safe / 1_000.0)
            else -> nf.format(safe)
        }
    }

    fun formatRelativeTimestamp(isoTimestamp: String, locale: Locale = Locale.getDefault()): String {
        return com.example.core.util.TimeCompat.formatRelativeTime(isoTimestamp)
    }

    fun formatPostTimestamp(isoTimestamp: String, locale: Locale = Locale.getDefault()): String {
        val parsed = parseIsoTimestamp(isoTimestamp) ?: return isoTimestamp
        val date = DateFormat.getDateInstance(DateFormat.SHORT, locale).format(parsed)
        val time = DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(parsed)
        return "$date · $time"
    }

    fun parseIsoTimestamp(raw: String): Date? {
        if (raw.isBlank()) return null
        // Normalize microsecond fractions so SimpleDateFormat can parse
        // e.g. 2026-11-16T06:20:03.618962+00:00 → 2026-11-16T06:20:03.618+00:00
        val normalized = raw.trim().replace(Regex("""(\\.\\d{3})\\d+"""), "$1")
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
            "yyyy-MM-dd'T'HH:mm:ssZ",
            "yyyy-MM-dd HH:mm:ss",
        )
        for (pattern in patterns) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val parsed = sdf.parse(normalized)
                if (parsed != null) return parsed
            } catch (_: Exception) {
                // Try next format
            }
        }
        return try {
            Date.from(java.time.Instant.parse(raw.trim()))
        } catch (_: Exception) {
            try {
                Date.from(java.time.Instant.parse(normalized))
            } catch (_: Exception) {
                null
            }
        }
    }
}
