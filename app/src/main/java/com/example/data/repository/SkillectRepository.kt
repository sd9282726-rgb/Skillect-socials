package com.example.data.repository

import android.util.Base64
import com.example.core.config.AppConfig
import com.example.core.network.AchievementDto
import com.example.core.network.BlockRowDto
import com.example.core.network.CommentDto
import com.example.core.network.CreatorAnalyticsSummaryDto
import com.example.core.network.CreatorEarningEntryDto
import com.example.core.network.CreatorMonetizationStatusDto
import com.example.core.network.CreatorPayoutRequestDto
import com.example.core.network.AdminCreatorPayoutRequestDto
import com.example.core.network.CreatorPayoutAutomationStatusDto
import com.example.core.network.CreatorPayoutBatchDto
import com.example.core.network.CreatorPayoutBatchItemDto
import com.example.core.network.CreateCreatorPayoutRequestDto
import com.example.core.network.CommunityDto
import com.example.core.network.CommunityMemberDto
import com.example.core.network.ConversationDto
import com.example.core.network.CreateAchievementRequest
import com.example.core.network.CreateAppealRequest
import com.example.core.network.AccountEnforcementDto
import com.example.core.network.CreateAuditLogRequest
import com.example.core.network.CreateCommentRequest
import com.example.core.network.CreateCommunityRequest
import com.example.core.network.CreateDirectConversationParams
import com.example.core.network.CreateExperienceRequest
import com.example.core.network.CreatePostRequest
import com.example.core.network.CreateProjectRequest
import com.example.core.network.CreateReportRequest
import com.example.core.network.ExperienceDto
import com.example.core.network.FollowRowDto
import com.example.core.network.FollowRequestDto
import com.example.core.network.MessageDto
import com.example.core.network.MessageRequestDto
import com.example.core.network.ModerationAppealDto
import com.example.core.network.ModerationMediaDto
import com.example.core.network.ModerationAuditLogDto
import com.example.core.network.MuteRowDto
import com.example.core.network.NotificationDto
import com.example.core.network.PasswordSignInRequest
import com.example.core.network.PersistedSession
import com.example.core.network.PostDto
import com.example.core.network.ProfileDto
import com.example.core.network.ProfileCountsDto
import com.example.core.network.ProfileUpsertDto
import com.example.core.network.ProjectDto
import com.example.core.network.RecoverPasswordRequest
import com.example.core.network.VerifyOtpRequest
import com.example.core.network.RefreshTokenRequest
import com.example.core.network.ReportDto
import com.example.core.network.ResolveModerationAppealRequest
import com.example.core.network.SavedCollectionDto
import com.example.core.network.SavedPostDto
import com.example.core.network.SendMessageRequest
import com.example.core.network.SessionStore
import com.example.core.network.SignUpRequest
import com.example.core.network.StartConversationRequest
import com.example.core.network.StartConversationResponse
import com.example.core.network.SkillDto
import com.example.core.network.SupabaseAuthApi
import com.example.core.network.SupabasePostgrestApi
import com.example.core.network.SupabaseRealtimeClient
import com.example.core.network.SupabaseStorageApi
import com.example.core.network.UpdatePasswordRequest
import com.example.core.network.UserPreferences
import com.example.core.notifications.AnalyticsTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class BackendNotConfiguredException :
    IllegalStateException("Skillect is getting ready. Please try again soon.")

class AuthenticationRequiredException(action: String = "perform this action") :
    IllegalStateException("Sign in or create an account to $action.")

enum class FeedTab { FOLLOWING, RECOMMENDED, DISCOVER }

data class FollowToggleResult(val wasFollowing: Boolean, val isFollowing: Boolean)

data class CreatorWalletData(
    val monetizationStatus: CreatorMonetizationStatusDto,
    val earnings: List<CreatorEarningEntryDto>,
    val payouts: List<CreatorPayoutRequestDto>,
)


class SkillectRepository(
    val sessionStore: SessionStore,
    private val authApi: SupabaseAuthApi,
    private val postgrestApi: SupabasePostgrestApi,
    val realtimeClient: SupabaseRealtimeClient,
    private val analyticsTracker: AnalyticsTracker,
    private val isConfiguredCheck: () -> Boolean = { AppConfig.isSupabaseConfigured },
    private val storageApi: SupabaseStorageApi? = null,
) {
    val sessionFlow: Flow<PersistedSession> = sessionStore.sessionFlow
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val conversationIdByPeerId = ConcurrentHashMap<String, String>()
    private val profileByIdCache = ConcurrentHashMap<String, ProfileDto>()
    private val b2ResolveSemaphore = Semaphore(8)

    private inline fun <T> guardConfigured(block: () -> Result<T>): Result<T> {
        if (!isConfiguredCheck()) {
            return Result.failure(BackendNotConfiguredException())
        }
        return try {
            block()
        } catch (cancelled: CancellationException) {
            // Preserve structured cancellation so stale Explore/community requests cannot publish old results.
            throw cancelled
        } catch (_: IOException) {
            Result.failure(IOException("Your connection seems unstable. Check your internet and try again."))
        } catch (e: Exception) {
            analyticsTracker.recordNonFatal(e)
            Result.failure(IllegalStateException("Something went wrong. Please try again."))
        }
    }

    private suspend fun requireUserId(action: String): String? {
        val uid = sessionStore.currentSession().userId
        return uid.takeIf { it.isNotBlank() }
    }

    /**
     * Resolve profile details for activity rows when PostgREST's embedded relation
     * is absent. Only the public identity fields needed by the UI are requested.
     */
    private suspend fun resolveAuthorProfiles(userIds: Collection<String>): Map<String, ProfileDto> {
        val ids = userIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return emptyMap()

        val missingIds = ids.filterNot(profileByIdCache::containsKey)
        if (missingIds.isNotEmpty()) {
            val response = postgrestApi.getProfiles(
                select = "id,display_name,username,avatar_url",
                idFilter = "in.(" + missingIds.joinToString(",") + ")",
                order = null,
                limit = missingIds.size,
            )
            if (response.isSuccessful) {
                response.body().orEmpty().forEach { profile ->
                    profileByIdCache[profile.id] = profile
                }
            }
        }
        return ids.mapNotNull { id -> profileByIdCache[id]?.let { id to it } }.toMap()
    }

    private fun <T> Response<T>.parseError(): String {
        val raw = errorBody()?.string().orEmpty()
        val extracted = try {
            val json = JSONObject(raw)
            json.optString("msg").ifBlank {
                json.optString("message").ifBlank {
                    json.optString("error_description").ifBlank {
                        json.optString("error").ifBlank {
                            json.optString("error_code").ifBlank { "HTTP ${code()}" }
                        }
                    }
                }
            }
        } catch (_: Exception) {
            raw.ifBlank { "HTTP ${code()}" }
        }
        return mapFriendlyAuthMessage(extracted)
    }

    private fun mapFriendlyAuthMessage(message: String): String {
        val lower = message.lowercase()
        return when {
            "already registered" in lower || "user_already_exists" in lower ->
                "An account with this email already exists. Try signing in or resetting your password."
            "invalid login credentials" in lower || "invalid_credentials" in lower ->
                "Incorrect email or password. Please check your credentials and try again."
            "weak_password" in lower || "password should be at least" in lower ->
                "Password is too weak. Use at least 8 characters with letters and numbers."
            "email not confirmed" in lower ->
                "We couldn’t finish creating your account. Please try again later."
            "expired" in lower || "otp_expired" in lower ->
                "This recovery link has expired or already been used. Please request a new reset email."
            else -> "Something went wrong. Please try again."
        }
    }

    suspend fun signUp(
        email: String,
        password: String,
        birthDateIso: String,
        countryCode: String,
    ): Result<PersistedSession> = guardConfigured {
        val trimmedEmail = email.trim()
        if (!trimmedEmail.contains("@") || !trimmedEmail.contains(".")) {
            return@guardConfigured Result.failure(IllegalArgumentException("Please enter a valid email address."))
        }
        if (password.length < 8) {
            return@guardConfigured Result.failure(IllegalArgumentException("Password must be at least 8 characters."))
        }
        if (!AppConfig.isEligibleAge16Plus(birthDateIso)) {
            return@guardConfigured Result.failure(
                IllegalArgumentException("You must be at least 16 years old to join Skillect."),
            )
        }
        val response = authApi.signUp(
            SignUpRequest(
                email = trimmedEmail,
                password = password,
                data = mapOf(
                    "birth_date" to birthDateIso.trim(),
                    "country_code" to countryCode,
                ),
            ),
        )
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        }
        val body = response.body()
        val userId = body?.user?.id.orEmpty()
        val accessToken = body?.accessToken.orEmpty()
        val session = PersistedSession(
            accessToken = accessToken,
            refreshToken = body?.refreshToken.orEmpty(),
            userId = userId,
            email = trimmedEmail,
        )
        if (!session.isAuthenticated) {
            return@guardConfigured Result.failure(
                IllegalStateException(
                    "We couldn’t finish creating your account. Please try again later.",
                ),
            )
        }
        sessionStore.saveSession(session)
        analyticsTracker.logEvent("sign_up", mapOf("country" to countryCode))
        Result.success(session)
    }

    suspend fun signIn(email: String, password: String): Result<PersistedSession> = guardConfigured {
        val response = authApi.signInWithPassword(
            PasswordSignInRequest(email = email.trim(), password = password),
        )
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        }
        val body = response.body() ?: return@guardConfigured Result.failure(IllegalStateException("We couldn’t sign you in. Please try again."))
        val session = PersistedSession(
            accessToken = body.accessToken.orEmpty(),
            refreshToken = body.refreshToken.orEmpty(),
            userId = body.user?.id.orEmpty(),
            email = body.user?.email ?: email.trim(),
        )
        sessionStore.saveSession(session)
        if (session.userId.isNotBlank()) {
        }
        analyticsTracker.logEvent("login")
        Result.success(session)
    }

    fun syncTelemetryAndPushToken(userId: String) {
        if (userId.isBlank()) return
        analyticsTracker.setUserId(userId)
        analyticsTracker.fetchFcmToken { token -> syncFcmTokenAsync(token) }
    }

    suspend fun fetchCurrentAuthUserMetadata(): Map<String, Any?> {
        if (!isConfiguredCheck()) return emptyMap()
        return try {
            val resp = authApi.getCurrentUser()
            if (resp.isSuccessful) resp.body()?.userMetadata.orEmpty() else emptyMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }

    suspend fun recoverPassword(email: String): Result<Unit> = guardConfigured {
        val clean = email.trim()
        if (clean.isBlank() || !clean.contains("@")) {
            return@guardConfigured Result.failure(IllegalArgumentException("Please enter a valid email address."))
        }
        val resp = authApi.recoverPassword(
            request = RecoverPasswordRequest(email = clean),
        )
        if (resp.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(resp.parseError()))
    }

    suspend fun verifyPasswordRecoveryOtp(email: String, token: String): Result<String> = guardConfigured {
        val cleanEmail = email.trim()
        val cleanToken = token.filter(Char::isDigit)
        if (cleanEmail.isBlank() || !cleanEmail.contains("@") || cleanToken.length != 6) {
            return@guardConfigured Result.failure(
                IllegalArgumentException("Enter a valid email address and the 6-digit reset code."),
            )
        }
        val response = authApi.verifyOtp(
            VerifyOtpRequest(email = cleanEmail, token = cleanToken, type = "recovery"),
        )
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        }
        val accessToken = response.body()?.accessToken.orEmpty()
        if (accessToken.isBlank()) {
            Result.failure(IllegalStateException("We couldn’t verify that code. Please request a new one."))
        } else {
            Result.success(accessToken)
        }
    }

    suspend fun completePasswordRecovery(recoveryAccessToken: String, newPassword: String): Result<Unit> =
        guardConfigured {
            if (recoveryAccessToken.isBlank()) {
                return@guardConfigured Result.failure(
                    IllegalArgumentException("This password reset link is no longer valid. Please request a new one."),
                )
            }
            if (newPassword.length < 8) {
                return@guardConfigured Result.failure(
                    IllegalArgumentException("New password must be at least 8 characters."),
                )
            }
            val resp = authApi.updateUserPassword(
                bearerToken = "Bearer $recoveryAccessToken",
                request = UpdatePasswordRequest(password = newPassword),
            )
            if (resp.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(resp.parseError()))
        }

    private fun accessTokenNeedsRefresh(accessToken: String, safetyWindowSeconds: Long = 120L): Boolean {
        val payload = accessToken.split('.').getOrNull(1) ?: return true
        val expiresAt = runCatching {
            val decoded = Base64.decode(
                payload,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
            )
            JSONObject(String(decoded, Charsets.UTF_8)).optLong("exp", 0L)
        }.getOrDefault(0L)
        if (expiresAt <= 0L) return true
        val nowSeconds = System.currentTimeMillis() / 1_000L
        return expiresAt - nowSeconds <= safetyWindowSeconds
    }

    suspend fun refreshSessionIfNeeded(): Result<PersistedSession?> = guardConfigured {
        val current = sessionStore.currentSession()
        if (!current.isAuthenticated || current.refreshToken.isBlank()) {
            return@guardConfigured Result.success(null)
        }
        // Avoid a network round trip on every app launch when the access token
        // is still valid. Refresh shortly before expiry; the HTTP authenticator
        // remains the fallback if the server rejects a token unexpectedly.
        if (!accessTokenNeedsRefresh(current.accessToken)) {
            return@guardConfigured Result.success(current)
        }
        val resp = authApi.refreshToken(RefreshTokenRequest(current.refreshToken))
        if (!resp.isSuccessful) {
            if (resp.code() == 400 || resp.code() == 401) {
                sessionStore.clearSession()
                return@guardConfigured Result.success(null)
            }
            return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        }
        val body = resp.body() ?: return@guardConfigured Result.success(current)
        val refreshed = current.copy(
            accessToken = body.accessToken.orEmpty().ifBlank { current.accessToken },
            refreshToken = body.refreshToken.orEmpty().ifBlank { current.refreshToken },
        )
        sessionStore.saveSession(refreshed)
        Result.success(refreshed)
    }

    suspend fun signOut(): Result<Unit> {
        val currentSession = sessionStore.currentSession()
        if (isConfiguredCheck() && currentSession.userId.isNotBlank()) {
            try {
                val fcmToken = analyticsTracker.currentFcmTokenOrNull()
                if (!fcmToken.isNullOrBlank()) {
                    postgrestApi.deleteDeviceToken(
                        userIdEq = "eq.${currentSession.userId}",
                        platformEq = "eq.android",
                        tokenEq = "eq.$fcmToken",
                    )
                }
            } catch (_: Exception) {
                // Token cleanup is best-effort; never block signing out.
            }
            try {
                authApi.signOut()
            } catch (_: Exception) {
            }
        }
        realtimeClient.disconnect()
        conversationIdByPeerId.clear()
        profileByIdCache.clear()
        analyticsTracker.setUserId(null)
        sessionStore.clearSession()
        return Result.success(Unit)
    }

    suspend fun requestAccountDeletion(): Result<Unit> = guardConfigured {
        requireUserId("delete your account") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("delete your account"))
        val resp = postgrestApi.requestAccountDeletion()
        if (resp.isSuccessful) {
            signOut()
            Result.success(Unit)
        } else {
            val rpcResp = postgrestApi.requestAccountDeletionRpc()
            if (rpcResp.isSuccessful) {
                signOut()
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException(resp.parseError()))
            }
        }
    }

    suspend fun checkUsernameAvailable(username: String): Result<Boolean> = guardConfigured {
        val clean = username.trim().lowercase()
        val resp = postgrestApi.getProfiles(select = "id", usernameFilter = "eq.$clean", limit = 1)
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty().isEmpty())
    }

    suspend fun fetchMyProfile(): Result<ProfileDto?> = guardConfigured {
        val uid = sessionStore.currentSession().userId
        if (uid.isBlank()) return@guardConfigured Result.success(null)
        val resp = postgrestApi.getProfiles(idFilter = "eq.$uid", limit = 1)
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body()?.firstOrNull())
    }

    fun cachedProfileById(userId: String): ProfileDto? = profileByIdCache[userId]

    suspend fun fetchProfileById(userId: String): Result<ProfileDto?> = guardConfigured {
        val resp = postgrestApi.getProfiles(idFilter = "eq.$userId", limit = 1)
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        val profile = resp.body()?.firstOrNull() ?: run {
            val preview = postgrestApi.getPrivateProfilePreview(mapOf("p_profile_id" to userId))
            if (!preview.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(preview.parseError()))
            preview.body()?.firstOrNull()
        }
        if (profile != null) profileByIdCache[userId] = profile
        Result.success(profile)
    }

    suspend fun upsertProfile(profile: ProfileUpsertDto): Result<ProfileDto> = guardConfigured {
        val uid = requireUserId("create or edit a profile")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("create or edit a profile"))
        val cleanUsername = profile.username.trim().lowercase()
        if (!cleanUsername.matches(Regex("^[a-z0-9_.]{3,30}$"))) {
            return@guardConfigured Result.failure(IllegalArgumentException("Username must be 3–30 characters (letters, numbers, _ or .)."))
        }
        if (profile.displayName.isBlank()) {
            return@guardConfigured Result.failure(IllegalArgumentException("Display name is required."))
        }
        if (profile.skills.map { it.trim() }.filter { it.isNotBlank() }.isEmpty()) {
            return@guardConfigured Result.failure(IllegalArgumentException("Choose at least one skill to continue."))
        }
        val birth = profile.birthDate?.trim().orEmpty()
        if (birth.isBlank() || !AppConfig.isEligibleAge16Plus(birth)) {
            return@guardConfigured Result.failure(IllegalArgumentException("A valid date of birth proving you are at least 16 is required."))
        }
        val safeLinks = profile.portfolioLinks.filter { AppConfig.isValidHttpUrl(it.url) }
        val resolvedWebsite = profile.website.trim().ifBlank { safeLinks.firstOrNull()?.url.orEmpty() }
        val countryCode = profile.countryCode.trim().ifBlank { "US" }
        val countryName = profile.regionLabel.trim().ifBlank { countryCode }

        // The live database requires moderated profile writes to pass through this
        // server-side gateway; direct authenticated profile upserts are rejected.
        val moderationBody = mutableMapOf<String, Any?>(
            "type" to "profile",
            "display_name" to profile.displayName.trim().take(80),
            "username" to cleanUsername,
            "bio" to profile.bio.trim().take(AppConfig.MAX_BIO_LENGTH),
            "skills" to profile.skills,
            "interests" to profile.interests,
            "country" to countryCode,
            "location" to countryName,
            "website" to resolvedWebsite,
            "date_of_birth" to birth,
            "is_private" to profile.isPrivate,
            "onboarded" to true,
        )
        profile.avatarUrl?.takeIf { it.isNotBlank() }?.let { moderationBody["avatar_url"] = it }

        val moderated = postgrestApi.moderateText(moderationBody)
        if (!moderated.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException(moderated.parseError()))
        }
        if (moderated.body()?.profileSaved != true) {
            return@guardConfigured Result.failure(IllegalStateException("We couldn’t save your profile. Please try again."))
        }

        // The first moderation-gateway request already persists all profile fields.
        // A second profile request returned a false 503 after the successful save.
        val savedResponse = postgrestApi.getProfiles(idFilter = "eq.$uid", limit = 1)
        if (!savedResponse.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException(savedResponse.parseError()))
        }
        val saved = savedResponse.body()?.firstOrNull()
            ?: return@guardConfigured Result.failure(IllegalStateException("We couldn’t finish saving your profile. Please try again."))
        profileByIdCache[uid] = saved
        Result.success(saved)
    }

    suspend fun updateProfileFields(userId: String, updates: Map<String, Any?>): Result<ProfileDto> = guardConfigured {
        val uid = requireUserId("edit your profile") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("edit your profile"))
        if (userId != uid) return@guardConfigured Result.failure(IllegalArgumentException("You can only edit your own profile."))
        val existingResponse = postgrestApi.getProfiles(idFilter = "eq.$uid", limit = 1)
        if (!existingResponse.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(existingResponse.parseError()))
        val existing = existingResponse.body()?.firstOrNull()
            ?: return@guardConfigured Result.failure(IllegalStateException("Your profile could not be found."))
        val sanitized = updates.toMutableMap()
        if (sanitized.containsKey("region_label") && !sanitized.containsKey("location")) {
            sanitized["location"] = sanitized.remove("region_label")
        }
        sanitized.remove("region_label")
        sanitized.remove("headline")
        sanitized.remove("role")
        sanitized.remove("is_verified")
        sanitized.remove("account_status")
        sanitized.remove("followers_count")
        sanitized.remove("following_count")
        sanitized.remove("posts_count")
        sanitized.remove("allow_dms_from")
        val body = mutableMapOf<String, Any?>(
            "type" to "profile",
            "username" to existing.username,
            "display_name" to existing.displayName,
            "bio" to existing.bio,
            "location" to existing.regionLabel,
            "website" to existing.website,
            "skills" to existing.skills,
            "interests" to existing.interests,
            "country" to existing.countryCode,
            "date_of_birth" to existing.birthDate,
            "is_private" to existing.isPrivate,
            "onboarded" to existing.onboarded,
            // Null avatar URLs must be omitted: the moderation gateway only accepts
            // a preset avatar or a secure HTTPS photo when the field is supplied.
            "cover_url" to existing.coverUrl,
        )
        if (sanitized.containsKey("avatar_url") && sanitized["avatar_url"]?.toString().isNullOrBlank()) {
            sanitized.remove("avatar_url")
        }
        body.putAll(sanitized)
        if (!body.containsKey("avatar_url")) {
            existing.avatarUrl?.takeIf { it.isNotBlank() }?.let { body["avatar_url"] = it }
        }
        val content = listOf(
            body["display_name"]?.toString(),
            body["username"]?.toString(),
            body["bio"]?.toString(),
            body["location"]?.toString(),
            body["website"]?.toString(),
            (body["skills"] as? List<*>)?.joinToString(", "),
            (body["interests"] as? List<*>)?.joinToString(", "),
        ).filterNotNull().filter { it.isNotBlank() }.joinToString("\n")
        body["content"] = content
        val moderated = postgrestApi.moderateText(body)
        if (!moderated.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(moderated.parseError()))
        if (moderated.body()?.profileSaved != true) {
            return@guardConfigured Result.failure(IllegalStateException("We couldn’t update your profile. Please try again."))
        }
        val savedResponse = postgrestApi.getProfiles(idFilter = "eq.$uid", limit = 1)
        if (!savedResponse.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(savedResponse.parseError()))
        val saved = savedResponse.body()?.firstOrNull()
            ?: return@guardConfigured Result.failure(IllegalStateException("We couldn’t finish updating your profile. Please try again."))

        val unpersistedFields = sanitized.keys.filter { key ->
            val expected = sanitized[key]
            val actual: Any? = when (key) {
                "display_name" -> saved.displayName
                "website" -> saved.website
                "bio" -> saved.bio
                "location" -> saved.regionLabel
                "country" -> saved.countryCode
                "interests" -> saved.interests
                "skills" -> saved.skills
                "avatar_url" -> saved.avatarUrl
                "cover_url" -> saved.coverUrl
                "is_private" -> saved.isPrivate
                else -> expected
            }
            when (expected) {
                is String -> actual?.toString().orEmpty().trim() != expected.trim()
                is List<*> -> (actual as? List<*>)?.map { it?.toString().orEmpty().trim() } !=
                    expected.map { it?.toString().orEmpty().trim() }
                else -> actual != expected
            }
        }
        if (unpersistedFields.isNotEmpty()) {
            return@guardConfigured Result.failure(
                IllegalStateException(
                    "These profile fields were not saved: ${unpersistedFields.joinToString(", ")}. Please retry.",
                ),
            )
        }
        profileByIdCache[uid] = saved
        Result.success(saved)
    }

    suspend fun syncUserSkills(skillNames: List<String>): Result<Unit> = guardConfigured {
        val uid = requireUserId("save skills") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("save skills"))
        val cleanSkills = skillNames.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        updateProfileFields(uid, mapOf("skills" to cleanSkills)).map { Unit }
    }

    private fun PostDto.isShortVideo(): Boolean {
        if (postType.equals("video", ignoreCase = true)) return true
        if (mediaTypes.any { it.equals("video", ignoreCase = true) }) return true
        return (mediaUrls + listOfNotNull(imageUrl)).any { url ->
            val path = url.substringBefore('?').lowercase()
            path.endsWith(".mp4") || path.endsWith(".mov") ||
                path.endsWith(".m4v") || path.endsWith(".webm")
        }
    }

    private fun PostDto.normalizedForUi(): PostDto {
        val resolvedMediaUrls = mediaUrls.ifEmpty {
            listOfNotNull(imageUrl?.takeIf { it.isNotBlank() })
        }
        val resolvedMediaTypes = mediaTypes.ifEmpty {
            resolvedMediaUrls.map { url ->
                val lower = url.lowercase()
                if (lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".webm")) "video" else "image"
            }
        }
        val resolvedType = when {
            postType != "text" -> postType
            !category.isNullOrBlank() -> category
            resolvedMediaTypes.contains("video") -> "video"
            resolvedMediaUrls.size > 1 -> "carousel"
            resolvedMediaUrls.size == 1 -> "image"
            else -> "text"
        }
        val resolvedSkills = skillTags.ifEmpty { tags }
        return copy(
            postType = resolvedType,
            mediaUrls = resolvedMediaUrls,
            mediaTypes = resolvedMediaTypes,
            skillTags = resolvedSkills,
        )
    }

    private suspend fun resolveB2PostMedia(post: PostDto): PostDto {
        val refs = (post.mediaUrls + listOfNotNull(post.imageUrl))
            .filter { it.startsWith("b2://") }
            .distinct()
        if (refs.isEmpty()) return post

        val resolved = coroutineScope {
            refs.map { mediaRef ->
                async(Dispatchers.IO) {
                    b2ResolveSemaphore.withPermit {
                        val response = runCatching {
                            postgrestApi.b2MediaAction(
                                mapOf(
                                    "action" to "resolve_post_media",
                                    "post_id" to post.id,
                                    "object_key" to mediaRef,
                                ),
                            )
                        }.getOrNull()
                        if (response?.isSuccessful == true) {
                            val signed = runCatching {
                                JSONObject(response.body()?.string().orEmpty()).optString("signed_url")
                            }.getOrDefault("")
                            if (signed.startsWith("https://")) mediaRef to signed else null
                        } else {
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull().toMap()
        }

        val image = post.imageUrl?.let { url ->
            if (url.startsWith("b2://")) resolved[url] else url
        }
        val urls = post.mediaUrls.mapNotNull { url ->
            if (url.startsWith("b2://")) resolved[url] else url
        }
        return post.copy(imageUrl = image, mediaUrls = urls)
    }

    private suspend fun resolveB2PostMedia(posts: List<PostDto>): List<PostDto> = coroutineScope {
        posts.map { post -> async(Dispatchers.IO) { resolveB2PostMedia(post) } }.awaitAll()
    }

    suspend fun fetchFeed(tab: FeedTab, limit: Int = 20, offset: Int = 0): Result<List<PostDto>> = guardConfigured {
        val trace = analyticsTracker.startTrace("fetch_feed_${tab.name.lowercase()}")
        try {
            val session = sessionStore.currentSession()
            if (tab == FeedTab.FOLLOWING && session.userId.isBlank()) {
                return@guardConfigured Result.success(emptyList())
            }
            val order = when (tab) {
                FeedTab.FOLLOWING -> "created_at.desc"
                FeedTab.RECOMMENDED -> "created_at.desc"
                FeedTab.DISCOVER -> "created_at.desc"
            }
            val authorFilter = if (tab == FeedTab.FOLLOWING && session.userId.isNotBlank()) {
                val followingIds = getFollowingIds(session.userId).getOrDefault(emptyList()) + session.userId
                "in.(${followingIds.joinToString(",")})"
            } else {
                null
            }
            // Fetch the regular feed without PostgREST array/OR filters. Older installs
            // can contain mixed legacy media metadata; filtering after normalization
            // keeps text, image, carousel and poll posts visible across schema versions.
            val resp = postgrestApi.getPosts(
                authorIdFilter = authorFilter,
                postTypeColumnFilter = "neq.quote",
                quotedPostIdFilter = "is.null",
                order = order,
                limit = limit,
                offset = offset,
            )
            if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
            // Shorts are intentionally kept out of the regular feed. Hidden
            // moderation-pending media must not leave a caption-only feed card.
            val posts = resp.body().orEmpty()
                .map { it.normalizedForUi() }
                .filterNot { it.moderationHidden || it.isShortVideo() }
                .sortedByDescending { it.createdAt }
            val resolvedPosts = resolveB2PostMedia(posts)
            resolvedPosts.mapNotNull { it.author }.forEach { author -> profileByIdCache[author.id] = author }
            Result.success(resolvedPosts)
        } finally {
            analyticsTracker.stopTrace(trace)
        }
    }

    suspend fun fetchMyLikedPostIds(): Result<Set<String>> = guardConfigured {
        val uid = sessionStore.currentSession().userId
        if (uid.isBlank()) return@guardConfigured Result.success(emptySet())
        val likedIds = linkedSetOf<String>()
        var offset = 0
        while (true) {
            val resp = postgrestApi.getPostLikes(userIdEq = "eq.$uid", limit = 200, offset = offset)
            if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
            val page = resp.body().orEmpty()
            likedIds.addAll(page.map { it.postId })
            if (page.size < 200) break
            offset += page.size
        }
        Result.success(likedIds)
    }

    suspend fun fetchMyPollVotes(): Result<Map<String, String>> = guardConfigured {
        val uid = sessionStore.currentSession().userId
        if (uid.isBlank()) return@guardConfigured Result.success(emptyMap())
        val resp = postgrestApi.getPollVotes(userIdEq = "eq.$uid")
        if (resp.code() == 404) return@guardConfigured Result.success(emptyMap())
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty().associate { it.postId to it.optionId })
    }

    suspend fun fetchShortVideos(): Result<List<PostDto>> = guardConfigured {
        // Do not rely on a PostgREST OR/array-containment expression here.
        // Video uploads from older app versions may have post_type set but no
        // media_types entry, while newer uploads may have the inverse.
        val resp = postgrestApi.getPosts(
            postTypeColumnFilter = "neq.quote",
            quotedPostIdFilter = "is.null",
            order = "created_at.desc",
            limit = 200,
        )
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        val videos = resp.body().orEmpty()
            .map { it.normalizedForUi() }
            .filter { post -> !post.moderationHidden && post.isShortVideo() }
        Result.success(resolveB2PostMedia(videos.sortedByDescending { it.createdAt }))
    }

    suspend fun fetchPostsByAuthor(authorId: String): Result<List<PostDto>> = guardConfigured {
        val resp = postgrestApi.getPosts(authorIdFilter = "eq.$authorId", limit = 30)
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resolveB2PostMedia(resp.body().orEmpty().map { it.normalizedForUi() }))
    }

    suspend fun fetchSharedPost(postId: String): Result<PostDto?> = guardConfigured {
        val cleanId = postId.trim()
        if (cleanId.isBlank()) return@guardConfigured Result.success(null)
        val resp = postgrestApi.getPosts(idFilter = "eq.$cleanId", limit = 1)
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        val post = resp.body()?.firstOrNull()?.normalizedForUi()
        Result.success(post?.let { resolveB2PostMedia(it) })
    }

    suspend fun createPost(
        request: CreatePostRequest,
        pollOptionTexts: List<String> = emptyList(),
    ): Result<PostDto> = guardConfigured {
        val uid = requireUserId("create a post") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("create a post"))
        val trimmedContent = request.content.trim()
        if (trimmedContent.isBlank() && request.repostedPostId == null) {
            return@guardConfigured Result.failure(IllegalArgumentException("Post content is required."))
        }
        if (trimmedContent.length > AppConfig.MAX_POST_LENGTH) {
            return@guardConfigured Result.failure(IllegalArgumentException("Post exceeds ${AppConfig.MAX_POST_LENGTH} character limit."))
        }
        val isRepost = request.repostedPostId != null || request.quotedPostId != null
        if (!isRepost && (!request.imageUrl.isNullOrBlank() || request.mediaUrls.isNotEmpty())) {
            return@guardConfigured Result.failure(IllegalArgumentException("Please choose your photo or video again and try posting."))
        }
        val cleanLink = request.linkUrl?.trim()?.takeIf { it.isNotBlank() }
        if (cleanLink != null && !AppConfig.isValidHttpUrl(cleanLink)) {
            return@guardConfigured Result.failure(IllegalArgumentException("Please enter a valid website link using http or https."))
        }
        val cleanPollOptions = pollOptionTexts.map { it.trim() }.filter { it.isNotBlank() }
        if (request.postType == "poll" && cleanPollOptions.size < 2) {
            return@guardConfigured Result.failure(IllegalArgumentException("Polls must include at least 2 options."))
        }
        val finalContent = if (cleanLink != null && !trimmedContent.contains(cleanLink)) {
            listOf(trimmedContent, cleanLink).filter { it.isNotBlank() }.joinToString("\n").take(AppConfig.MAX_POST_LENGTH)
        } else trimmedContent
        val mergedTags = (request.tags + request.skillTags + request.hashtags)
            .map { it.trim().removePrefix("#") }
            .filter { it.isNotBlank() }
            .distinct()
            .take(10)
        val body = mutableMapOf<String, Any?>(
            "type" to "post",
            "content" to finalContent,
            "post_type" to request.postType,
            "tags" to mergedTags,
            "hashtags" to request.hashtags,
            "mentions" to request.mentions,
            "skill_tags" to request.skillTags,
            "media_urls" to (request.mediaUrls.ifEmpty { listOfNotNull(request.imageUrl) }),
            "media_types" to request.mediaTypes,
            "category" to (request.category ?: request.postType),
        )
        cleanLink?.let { body["link_url"] = it }
        request.linkTitle?.takeIf { it.isNotBlank() }?.let { body["link_title"] = it.trim().take(160) }
        request.projectId?.let { body["project_id"] = it }
        request.repostedPostId?.let { body["reposted_post_id"] = it }
        request.quotedPostId?.let { body["quoted_post_id"] = it }
        request.communityId?.let { body["community_id"] = it }
        val moderated = postgrestApi.moderateText(body)
        if (!moderated.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(moderated.parseError()))
        val createdId = moderated.body()?.id ?: moderated.body()?.postId
            ?: return@guardConfigured Result.failure(IllegalStateException("Your post couldn’t be published. Please try again."))
        val postResponse = postgrestApi.getPosts(idFilter = "eq.$createdId", limit = 1)
        if (!postResponse.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(postResponse.parseError()))
        val created = postResponse.body()?.firstOrNull()?.normalizedForUi()
            ?: return@guardConfigured Result.failure(IllegalStateException("Your post couldn’t be shown. Please refresh and try again."))
        if (cleanPollOptions.isNotEmpty()) {
            val rows = cleanPollOptions.mapIndexed { idx, option ->
                mapOf("post_id" to created.id, "option_text" to option.take(120), "sort_order" to idx)
            }
            try { postgrestApi.createPollOptions(rows) } catch (_: Exception) { }
        }
        analyticsTracker.logEvent("create_post", mapOf("post_type" to request.postType))
        Result.success(created)
    }

    suspend fun createVideoPost(
        storagePath: String,
        content: String,
        tags: List<String>,
        category: String,
        communityId: String?,
    ): Result<String> = guardConfigured {
        val uid = requireUserId("publish a video") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("publish a video"))
        if (!storagePath.startsWith("$uid/") || storagePath.contains("..")) {
            return@guardConfigured Result.failure(IllegalArgumentException("We couldn’t upload this video. Please try again."))
        }
        val body = mutableMapOf<String, Any?>(
            "storage_provider" to "b2",
            "storage_path" to storagePath,
            "post_type" to "video",
            "content" to content.trim().take(AppConfig.MAX_POST_LENGTH),
            "tags" to tags.map { it.trim().removePrefix("#") }.filter { it.isNotBlank() }.distinct().take(10),
            "category" to category,
        )
        communityId?.let { body["community_id"] = it }
        suspend fun removeUnattachedUpload() {
            runCatching {
                postgrestApi.b2MediaAction(
                    mapOf("action" to "delete_unattached_upload", "object_key" to "b2://" + storagePath),
                )
            }
        }
        val response = try {
            postgrestApi.submitVideoPost(body)
        } catch (_: Exception) {
            removeUnattachedUpload()
            return@guardConfigured Result.failure(IllegalStateException("We couldn’t finish publishing this video. Please try again."))
        }
        if (!response.isSuccessful) {
            removeUnattachedUpload()
            return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        }
        val postId = response.body()?.postId ?: response.body()?.id
        if (postId.isNullOrBlank()) {
            removeUnattachedUpload()
            return@guardConfigured Result.failure(IllegalStateException("We couldn’t finish publishing this video. Please try again."))
        }
        Result.success(postId)
    }

    suspend fun editPost(postId: String, content: String): Result<PostDto> = guardConfigured {
        requireUserId("edit posts") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("edit posts"))
        val clean = content.trim()
        if (clean.isBlank()) {
            return@guardConfigured Result.failure(IllegalArgumentException("Post content cannot be empty."))
        }
        val resp = postgrestApi.updatePost(
            idEq = "eq.$postId",
            updates = mapOf("content" to clean.take(AppConfig.MAX_POST_LENGTH)),
        )
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        val updated = resp.body()?.firstOrNull()?.normalizedForUi()
            ?: return@guardConfigured Result.failure(IllegalStateException("Your post couldn’t be updated. Please try again."))
        Result.success(updated)
    }

    suspend fun deletePost(postId: String): Result<Unit> = guardConfigured {
        requireUserId("delete posts") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("delete posts"))
        val mediaCleanup = runCatching {
            postgrestApi.b2MediaAction(mapOf("action" to "delete_post_media", "post_id" to postId))
        }.getOrNull()
        if (mediaCleanup == null || !mediaCleanup.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException("We couldn’t safely remove this post’s media. Please try again."))
        }
        val resp = postgrestApi.deletePost(idEq = "eq.$postId")
        if (resp.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(resp.parseError()))
    }

    suspend fun setPostLike(postId: String, shouldLike: Boolean): Result<Boolean> = guardConfigured {
        val uid = requireUserId("like posts") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("like posts"))
        val response = if (shouldLike) {
            postgrestApi.likePost(mapOf("post_id" to postId, "user_id" to uid))
        } else {
            postgrestApi.unlikePost("eq.$postId", "eq.$uid")
        }
        if (response.isSuccessful) Result.success(shouldLike)
        else Result.failure(IllegalStateException(response.parseError()))
    }

    suspend fun votePoll(postId: String, optionId: String): Result<Unit> = guardConfigured {
        val uid = requireUserId("vote in polls") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("vote in polls"))
        val resp = postgrestApi.castPollVote(mapOf("post_id" to postId, "option_id" to optionId, "user_id" to uid))
        if (resp.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(resp.parseError()))
    }

    suspend fun fetchComments(postId: String): Result<List<CommentDto>> = guardConfigured {
        val resp = postgrestApi.getComments(postIdEq = "eq.$postId")
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        val comments = resp.body().orEmpty()
        comments.mapNotNull { it.author }.forEach { profileByIdCache[it.id] = it }
        val profiles = resolveAuthorProfiles(comments.map { it.authorId })
        Result.success(comments.map { comment ->
            comment.copy(author = comment.author ?: profiles[comment.authorId])
        })
    }

    suspend fun addComment(postId: String, content: String, parentCommentId: String? = null): Result<CommentDto> =
        guardConfigured {
            requireUserId("comment or reply") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("comment or reply"))
            val clean = content.trim()
            if (clean.isBlank()) return@guardConfigured Result.failure(IllegalArgumentException("Comment cannot be blank."))
            val moderated = postgrestApi.moderateText(
                mapOf(
                    "type" to "comment",
                    "content" to clean.take(AppConfig.MAX_COMMENT_LENGTH),
                    "post_id" to postId,
                    "parent_id" to parentCommentId,
                    "parent_comment_id" to parentCommentId,
                ),
            )
            if (!moderated.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(moderated.parseError()))
            val commentId = moderated.body()?.commentId ?: moderated.body()?.id
                ?: return@guardConfigured Result.failure(IllegalStateException("Your comment couldn’t be posted. Please try again."))
            val saved = postgrestApi.getComments(postIdEq = "eq.$postId", idEq = "eq.$commentId")
            if (!saved.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(saved.parseError()))
            val comment = saved.body()?.firstOrNull()
                ?: return@guardConfigured Result.failure(IllegalStateException("Your comment couldn’t be shown. Please refresh and try again."))
            comment.author?.let { profileByIdCache[it.id] = it }
            val author = comment.author ?: resolveAuthorProfiles(listOf(comment.authorId))[comment.authorId]
            Result.success(comment.copy(author = author))
        }

    suspend fun fetchFollowCounts(userId: String): Result<Pair<Int, Int>> = guardConfigured {
        val followers = postgrestApi.countFollowers(followingIdEq = "eq.$userId")
        val following = postgrestApi.countFollowing(followerIdEq = "eq.$userId")
        fun exactCount(response: retrofit2.Response<Void>): Int? =
            response.headers()["Content-Range"]?.substringAfterLast("/")?.toIntOrNull()
        val followerCount = followers.takeIf { it.isSuccessful }?.let(::exactCount)
        val followingCount = following.takeIf { it.isSuccessful }?.let(::exactCount)
        if (followerCount == null || followingCount == null) {
            val followerRows = postgrestApi.getFollows(followingIdEq = "eq.$userId")
            val followingRows = postgrestApi.getFollows(followerIdEq = "eq.$userId")
            if (!followerRows.isSuccessful || !followingRows.isSuccessful) {
                return@guardConfigured Result.failure(IllegalStateException("We couldn’t load your connections right now. Please try again."))
            }
            return@guardConfigured Result.success(followerRows.body().orEmpty().size to followingRows.body().orEmpty().size)
        }
        Result.success(followerCount to followingCount)
    }

    suspend fun fetchProfileCounts(userId: String): Result<ProfileCountsDto> = guardConfigured {
        val response = postgrestApi.getProfileCounts(mapOf("p_user_id" to userId))
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException("We couldn’t load this profile right now. Please try again."))
        }
        Result.success(
            response.body() ?: return@guardConfigured Result.failure(
                IllegalStateException("We couldn’t load this profile right now. Please try again."),
            ),
        )
    }

    suspend fun recordCreatorContentEvent(
        expectedViewerId: String,
        postId: String,
        eventType: String,
        reportedWatchTimeMs: Long,
    ): Result<Boolean> = guardConfigured {
        if (expectedViewerId.isBlank()) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("record creator analytics"))
        }
        val activeViewerId = sessionStore.currentSession().userId
        if (activeViewerId != expectedViewerId) {
            return@guardConfigured Result.success(false)
        }
        if (requireUserId("record creator analytics").isNullOrBlank()) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("record creator analytics"))
        }
        if (postId.isBlank() || eventType !in setOf("feed_view", "short_playback")) {
            return@guardConfigured Result.failure(IllegalArgumentException("Invalid creator analytics event"))
        }
        val threshold = if (eventType == "feed_view") 2_000L else 5_000L
        if (reportedWatchTimeMs < threshold) return@guardConfigured Result.failure(IllegalArgumentException("Creator analytics threshold not reached"))
        val response = postgrestApi.recordCreatorAnalytics(
            mapOf(
                "action" to "record",
                // The server compares this captured identity with the JWT identity,
                // closing the race where the active token changes before dispatch.
                "viewer_id" to expectedViewerId,
                "post_id" to postId,
                "event_type" to eventType,
                "event_key" to java.util.UUID.randomUUID().toString(),
                // Keep every event inside the server's accepted range. Feed events
                // only need the 2s eligibility threshold; long visibility is capped.
                "reported_watch_time_ms" to reportedWatchTimeMs.coerceIn(threshold, 300_000L).toInt(),
            ),
        )
        // A session can change while Retrofit is awaiting the response. Never surface
        // an old viewer's result to the newly signed-in account.
        if (sessionStore.currentSession().userId != expectedViewerId) {
            return@guardConfigured Result.success(false)
        }
        if (!response.isSuccessful) return@guardConfigured Result.failure(IllegalStateException("Creator analytics event could not be recorded"))
        Result.success(response.body()?.accepted == true)
    }

    suspend fun fetchCreatorAnalytics(expectedViewerId: String): Result<CreatorAnalyticsSummaryDto> = guardConfigured {
        if (expectedViewerId.isBlank()) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("view creator analytics"))
        }
        if (sessionStore.currentSession().userId != expectedViewerId ||
            requireUserId("view creator analytics").isNullOrBlank()
        ) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("view creator analytics"))
        }
        val response = postgrestApi.getCreatorAnalytics(
            mapOf("action" to "summary", "viewer_id" to expectedViewerId),
        )
        if (sessionStore.currentSession().userId != expectedViewerId) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("view creator analytics"))
        }
        if (!response.isSuccessful) return@guardConfigured Result.failure(IllegalStateException("Creator analytics are temporarily unavailable"))
        Result.success(response.body() ?: return@guardConfigured Result.failure(IllegalStateException("Creator analytics are temporarily unavailable")))
    }


    /**
     * Loads only the signed-in creator's wallet data. Ledger and payout rows are
     * filtered by RLS; the eligibility RPC exposes only the caller's own status.
     */
    /** Admin-only payout queue. The database RPC independently checks active admin role. */
    suspend fun fetchAdminCreatorPayouts(): Result<List<AdminCreatorPayoutRequestDto>> = guardConfigured {
        val adminId = requireUserId("review creator payout requests")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("review creator payout requests"))
        val response = postgrestApi.getAdminCreatorPayoutRequests(emptyMap())
        if (sessionStore.currentSession().userId != adminId) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("review creator payout requests"))
        }
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException("You are not authorized to view the creator payout queue, or it is temporarily unavailable."))
        }
        Result.success(response.body().orEmpty())
    }

    suspend fun fetchCreatorPayoutAutomationStatus(): Result<CreatorPayoutAutomationStatusDto> = guardConfigured {
        val adminId = requireUserId("view payout automation settings")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("view payout automation settings"))
        val response = postgrestApi.getCreatorPayoutAutomationStatus(emptyMap())
        if (sessionStore.currentSession().userId != adminId) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("view payout automation settings"))
        }
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException("Payout automation settings are unavailable or you are not authorized."))
        }
        Result.success(response.body()?.firstOrNull()
            ?: return@guardConfigured Result.failure(IllegalStateException("Payout automation settings were not returned.")))
    }

    suspend fun fetchCreatorPayoutBatches(): Result<List<CreatorPayoutBatchDto>> = guardConfigured {
        val adminId = requireUserId("review payout batches")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("review payout batches"))
        val response = postgrestApi.getCreatorPayoutBatches(mapOf("p_limit" to 50))
        if (sessionStore.currentSession().userId != adminId) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("review payout batches"))
        }
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException("Payout batches are unavailable or you are not authorized."))
        }
        Result.success(response.body().orEmpty())
    }

    suspend fun fetchCreatorPayoutBatchItems(batchId: String): Result<List<CreatorPayoutBatchItemDto>> = guardConfigured {
        val adminId = requireUserId("review payout batch recipients")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("review payout batch recipients"))
        if (batchId.isBlank()) {
            return@guardConfigured Result.failure(IllegalArgumentException("A payout batch is required."))
        }
        val response = postgrestApi.getCreatorPayoutBatchItems(mapOf("p_batch_id" to batchId))
        if (sessionStore.currentSession().userId != adminId) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("review payout batch recipients"))
        }
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException("Payout batch recipients are unavailable or you are not authorized."))
        }
        Result.success(response.body().orEmpty())
    }

    suspend fun updateCreatorPayoutAutoApprovalConfig(
        enabled: Boolean,
        maxItemAmountMinor: Long,
        maxBatchAmountMinor: Long,
        maxBatchItems: Int,
    ): Result<Unit> = guardConfigured {
        val adminId = requireUserId("update payout automation settings")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("update payout automation settings"))
        if (maxItemAmountMinor <= 0 || maxBatchAmountMinor <= 0 || maxBatchItems <= 0) {
            return@guardConfigured Result.failure(IllegalArgumentException("All automatic approval limits must be positive."))
        }
        val response = postgrestApi.updateCreatorPayoutAutoApprovalConfig(
            mapOf(
                "p_enabled" to enabled,
                "p_max_item_amount_minor" to maxItemAmountMinor,
                "p_max_batch_amount_minor" to maxBatchAmountMinor,
                "p_max_batch_items" to maxBatchItems,
            ),
        )
        if (sessionStore.currentSession().userId != adminId) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("update payout automation settings"))
        }
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException("Payout automation settings could not be saved."))
        }
        Result.success(Unit)
    }

    suspend fun approveCreatorPayoutBatch(batchId: String): Result<Unit> = guardConfigured {
        val adminId = requireUserId("approve a payout batch")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("approve a payout batch"))
        if (batchId.isBlank()) {
            return@guardConfigured Result.failure(IllegalArgumentException("A payout batch is required."))
        }
        val response = postgrestApi.approveCreatorPayoutBatch(mapOf("p_batch_id" to batchId))
        if (sessionStore.currentSession().userId != adminId) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("approve a payout batch"))
        }
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException("The batch could not be approved. Eligibility or payout routing may have changed."))
        }
        Result.success(Unit)
    }


    /** Calls the isolated Gemini test endpoint; the Edge Function enforces the admin JWT claim. */
    suspend fun runGeminiModerationTest(
        mimeType: String,
        videoBase64: String,
    ): Result<String> = guardConfigured {
        val adminId = requireUserId("run the Gemini moderation test")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("run the Gemini moderation test"))
        if (mimeType !in setOf("video/mp4", "video/webm", "video/quicktime") ||
            videoBase64.isBlank() || videoBase64.length > 12_000_000
        ) {
            return@guardConfigured Result.failure(IllegalArgumentException("Choose a supported video file no larger than 8 MB."))
        }
        val response = postgrestApi.runGeminiModerationTest(
            mapOf("mime_type" to mimeType, "video_base64" to videoBase64),
        )
        if (sessionStore.currentSession().userId != adminId) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("run the Gemini moderation test"))
        }
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        }
        val resultBody = response.body()?.string().orEmpty()
        if (resultBody.isBlank()) {
            return@guardConfigured Result.failure(IllegalStateException("The moderation test returned an empty response."))
        }
        Result.success(resultBody)
    }

    /** Status changes are accepted only by the database's active-admin transition RPC. */
    suspend fun transitionAdminCreatorPayout(
        requestId: String,
        nextStatus: String,
        paymentReference: String? = null,
    ): Result<Unit> = guardConfigured {
        val adminId = requireUserId("process creator payout requests")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("process creator payout requests"))
        if (requestId.isBlank() ||
            nextStatus !in setOf("approved", "processing", "paid", "failed", "cancelled") ||
            (nextStatus == "paid" && paymentReference.isNullOrBlank()) ||
            (nextStatus != "paid" && paymentReference != null) ||
            (paymentReference?.length ?: 0) > 200
        ) {
            return@guardConfigured Result.failure(IllegalArgumentException("Invalid payout status change"))
        }
        val params = mutableMapOf<String, Any>(
            "p_request_id" to requestId,
            "p_next_status" to nextStatus,
        )
        paymentReference?.let { params["p_payment_reference"] = it.trim() }
        val response = postgrestApi.adminTransitionCreatorPayout(params)
        if (sessionStore.currentSession().userId != adminId) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("process creator payout requests"))
        }
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException("The payout status could not be changed. Check the allowed status transition and try again."))
        }
        Result.success(Unit)
    }

    suspend fun fetchCreatorWallet(expectedViewerId: String): Result<CreatorWalletData> = guardConfigured {
        if (expectedViewerId.isBlank() || sessionStore.currentSession().userId != expectedViewerId ||
            requireUserId("view creator wallet").isNullOrBlank()
        ) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("view creator wallet"))
        }
        val statusResponse = postgrestApi.getMyCreatorMonetizationStatus()
        val earningsResponse = postgrestApi.getCreatorEarningEntries()
        val payoutsResponse = postgrestApi.getMyCreatorPayoutRequests()
        if (sessionStore.currentSession().userId != expectedViewerId) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("view creator wallet"))
        }
        if (!statusResponse.isSuccessful || !earningsResponse.isSuccessful || !payoutsResponse.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException("Creator wallet is temporarily unavailable"))
        }
        val status = statusResponse.body()?.firstOrNull()
            ?: CreatorMonetizationStatusDto()
        Result.success(
            CreatorWalletData(
                monetizationStatus = status,
                earnings = earningsResponse.body().orEmpty(),
                payouts = payoutsResponse.body().orEmpty(),
            ),
        )
    }

    /** Server-side trigger independently enforces DOB, verified-18+ status and balance. */
    suspend fun requestCreatorPayout(
        expectedViewerId: String,
        amountMinor: Long,
        payoutMethod: String,
        currency: String,
        upiVpa: String,
    ): Result<CreatorPayoutRequestDto> = guardConfigured {
        if (expectedViewerId.isBlank() || sessionStore.currentSession().userId != expectedViewerId ||
            requireUserId("request a creator payout").isNullOrBlank()
        ) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("request a creator payout"))
        }
        val normalizedVpa = upiVpa.trim()
        val validVpa = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{1,127}@[A-Za-z0-9][A-Za-z0-9.-]{1,63}$").matches(normalizedVpa)
        if (amountMinor <= 0L || payoutMethod != "india_manual_upi" || currency != "INR" || !validVpa) {
            return@guardConfigured Result.failure(IllegalArgumentException("Enter a valid UPI ID and a positive INR payout amount."))
        }
        val response = postgrestApi.createCreatorPayoutRequest(
            CreateCreatorPayoutRequestDto(amountMinor = amountMinor, upiVpa = normalizedVpa),
        )
        if (sessionStore.currentSession().userId != expectedViewerId) {
            return@guardConfigured Result.failure(AuthenticationRequiredException("request a creator payout"))
        }
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException("Payout request was not accepted. Check eligibility and available balance."))
        }
        val created = response.body()?.firstOrNull()
            ?: return@guardConfigured Result.failure(IllegalStateException("Payout request confirmation was not returned"))
        Result.success(created)
    }

    suspend fun fetchPostCount(userId: String): Result<Int> = guardConfigured {
        val response = postgrestApi.countPostsByAuthor(authorIdEq = "eq.$userId")
        if (!response.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        val count = response.headers()["Content-Range"]?.substringAfterLast("/")?.toIntOrNull()
            ?: return@guardConfigured Result.failure(IllegalStateException("We couldn’t load this profile’s post count."))
        Result.success(count)
    }

    suspend fun getFollowingIds(userId: String): Result<List<String>> = guardConfigured {
        val resp = postgrestApi.getFollows(followerIdEq = "eq.$userId")
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty().map { it.followingId })
    }

    suspend fun isFollowingUser(targetUserId: String): Result<Boolean> = guardConfigured {
        val uid = requireUserId("check connections")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("check connections"))
        val response = postgrestApi.getFollows(
            followerIdEq = "eq.$uid",
            followingIdEq = "eq.$targetUserId",
            limit = 1,
        )
        if (!response.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        Result.success(!response.body().isNullOrEmpty())
    }

    suspend fun toggleFollow(targetUserId: String, currentlyFollowing: Boolean? = null): Result<FollowToggleResult> = guardConfigured {
        val uid = requireUserId("follow creators") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("follow creators"))
        if (uid == targetUserId) return@guardConfigured Result.failure(IllegalArgumentException("Cannot follow yourself"))
        val wasFollowing = currentlyFollowing ?: run {
            val current = postgrestApi.getFollows(
                followerIdEq = "eq.$uid",
                followingIdEq = "eq.$targetUserId",
                limit = 1,
            )
            if (!current.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(current.parseError()))
            !current.body().isNullOrEmpty()
        }
        val response = if (wasFollowing) {
            postgrestApi.unfollowUser("eq.$uid", "eq.$targetUserId")
        } else {
            postgrestApi.followUser(FollowRowDto(uid, targetUserId))
        }
        if (response.isSuccessful) Result.success(FollowToggleResult(wasFollowing, !wasFollowing))
        else Result.failure(IllegalStateException(response.parseError()))
    }

    suspend fun blockUser(targetUserId: String): Result<Unit> = guardConfigured {
        val uid = requireUserId("block accounts") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("block accounts"))
        if (uid == targetUserId) return@guardConfigured Result.failure(IllegalArgumentException("Cannot block yourself"))
        val resp = postgrestApi.blockUser(mapOf("blocker_id" to uid, "blocked_id" to targetUserId))
        if (resp.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(resp.parseError()))
    }

    suspend fun unblockUser(targetUserId: String): Result<Unit> = guardConfigured {
        val uid = requireUserId("unblock accounts") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("unblock accounts"))
        val resp = postgrestApi.unblockUser("eq.$uid", "eq.$targetUserId")
        if (resp.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(resp.parseError()))
    }

    suspend fun fetchBlockedAccounts(): Result<List<BlockRowDto>> = guardConfigured {
        val uid = sessionStore.currentSession().userId
        if (uid.isBlank()) return@guardConfigured Result.success(emptyList())
        val resp = postgrestApi.getBlocks("eq.$uid")
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        val rows = resp.body().orEmpty()
        if (rows.isEmpty()) return@guardConfigured Result.success(emptyList())
        val ids = rows.map { it.blockedId }.distinct()
        val profiles = postgrestApi.getProfiles(idFilter = "in.(" + ids.joinToString(",") + ")", limit = ids.size.coerceAtMost(1000))
        val byId = if (profiles.isSuccessful) profiles.body().orEmpty().associateBy { it.id } else emptyMap()
        Result.success(rows.map { row -> row.copy(blocked = byId[row.blockedId]) })
    }

    suspend fun fetchNetworkProfiles(userId: String, followers: Boolean): Result<List<ProfileDto>> = guardConfigured {
        if (userId.isBlank()) return@guardConfigured Result.success(emptyList())
        val response = postgrestApi.getProfileNetwork(
            mapOf("p_user_id" to userId, "p_followers" to followers),
        )
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException("We couldn’t load this network right now. Please try again."))
        }
        val profiles = response.body().orEmpty()
        profiles.forEach { profile -> profileByIdCache[profile.id] = profile }
        Result.success(profiles)
    }

    suspend fun muteUser(targetUserId: String): Result<Unit> = guardConfigured {
        val uid = requireUserId("mute accounts") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("mute accounts"))
        if (uid == targetUserId) return@guardConfigured Result.failure(IllegalArgumentException("Cannot mute yourself"))
        val resp = postgrestApi.muteUser(MuteRowDto(uid, targetUserId))
        if (resp.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(resp.parseError()))
    }

    suspend fun fetchSkillBasedProfileSuggestions(
        skillNames: List<String>,
        interestNames: List<String>,
        limit: Int = 8,
    ): Result<List<ProfileDto>> = guardConfigured {
        val uid = requireUserId("find creators")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("find creators"))
        val cleanSkills = skillNames.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (cleanSkills.isEmpty()) {
            return@guardConfigured Result.failure(IllegalArgumentException("Choose at least one skill to find creators."))
        }
        val cleanInterests = interestNames.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val response = postgrestApi.getSkillBasedProfileSuggestions(
            mapOf(
                "p_skill_names" to cleanSkills,
                "p_interest_names" to cleanInterests,
                "p_limit" to limit.coerceIn(1, 20),
            ),
        )
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(
                IllegalStateException("We couldn’t find creators right now. Please try again."),
            )
        }
        val profiles = response.body().orEmpty().filterNot { it.id == uid }
        profiles.forEach { profile -> profileByIdCache[profile.id] = profile }
        Result.success(profiles)
    }

    suspend fun searchProfiles(query: String): Result<List<ProfileDto>> = guardConfigured {
        val sanitized = query.trim().replace(",", "").replace("(", "").replace(")", "")
        val filter = if (sanitized.isBlank()) null else "(display_name.ilike.*$sanitized*,bio.ilike.*$sanitized*)"
        val resp = postgrestApi.getProfiles(orFilter = filter, limit = 25)
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        val profiles = resp.body().orEmpty()
        profiles.forEach { profile -> profileByIdCache[profile.id] = profile }
        Result.success(profiles)
    }

    suspend fun searchPosts(query: String, sort: String = "created_at.desc"): Result<List<PostDto>> = guardConfigured {
        val sanitized = query.trim().replace(",", "").replace("(", "").replace(")", "")
        val filter = if (sanitized.isBlank()) null else "(content.ilike.*$sanitized*)"
        val resp = postgrestApi.getPosts(
            postTypeColumnFilter = "neq.quote",
            quotedPostIdFilter = "is.null",
            orFilter = filter,
            order = sort,
            limit = 25,
        )
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resolveB2PostMedia(resp.body().orEmpty().map { it.normalizedForUi() }))
    }

    suspend fun fetchCommunities(category: String? = null, query: String = ""): Result<List<CommunityDto>> =
        guardConfigured {
            val sanitized = query.trim().replace(",", "").replace("(", "").replace(")", "")
            val catFilter = category?.takeIf { it != "All" }?.let { "eq.$it" }
            val orFilter = if (sanitized.isBlank()) null else "(name.ilike.*$sanitized*,description.ilike.*$sanitized*)"
            val resp = postgrestApi.getCommunities(categoryEq = catFilter, orFilter = orFilter)
            if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
            Result.success(resp.body().orEmpty())
        }

    suspend fun fetchMyJoinedCommunityIds(): Result<Set<String>> = guardConfigured {
        val uid = sessionStore.currentSession().userId
        if (uid.isBlank()) return@guardConfigured Result.success(emptySet())
        val resp = postgrestApi.getCommunityMembers(userIdEq = "eq.$uid", select = "community_id,user_id,role,status,created_at")
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty().filter { it.status == "active" }.map { it.communityId }.toSet())
    }

    suspend fun fetchMyPendingCommunityIds(): Result<Set<String>> = guardConfigured {
        val uid = sessionStore.currentSession().userId
        if (uid.isBlank()) return@guardConfigured Result.success(emptySet())
        val resp = postgrestApi.getCommunityMembers(userIdEq = "eq.$uid", select = "community_id,user_id,role,status,created_at")
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty().filter { it.status == "pending" }.map { it.communityId }.toSet())
    }

    suspend fun createCommunity(
        name: String,
        description: String,
        category: String,
        isPrivate: Boolean,
    ): Result<CommunityDto> = guardConfigured {
        val uid = requireUserId("create a community") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("create a community"))
        val cleanName = name.trim()
        if (cleanName.length < 2) {
            return@guardConfigured Result.failure(IllegalArgumentException("Community name must be at least 2 characters."))
        }
        val slugBase = cleanName.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "group" }
        val slug = "$slugBase-${(100..999).random()}"
        val resp = postgrestApi.createCommunity(
            CreateCommunityRequest(
                slug = slug,
                name = cleanName.take(80),
                description = description.trim().take(1000),
                category = category,
                isPrivate = isPrivate,
                creatorId = uid,
            ),
        )
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        val created = resp.body()?.firstOrNull()
            ?: return@guardConfigured Result.failure(IllegalStateException("The community was not returned after creation."))
        val membership = postgrestApi.joinCommunity(
            mapOf("community_id" to created.id, "user_id" to uid, "role" to "owner"),
        )
        if (!membership.isSuccessful) {
            return@guardConfigured Result.failure(
                IllegalStateException(
                    "Community created, but owner membership could not be confirmed. Refresh Communities and check your membership.",
                ),
            )
        }
        Result.success(created)
    }

    suspend fun joinCommunity(communityId: String): Result<Unit> = guardConfigured {
        val uid = requireUserId("join communities") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("join communities"))
        val resp = postgrestApi.joinCommunity(mapOf("community_id" to communityId, "user_id" to uid, "role" to "member", "status" to "active"))
        if (resp.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(resp.parseError()))
    }

    suspend fun requestCommunityJoin(communityId: String): Result<Unit> = guardConfigured {
        val uid = requireUserId("request access to a private community")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("request access to a private community"))
        val resp = postgrestApi.joinCommunity(
            mapOf("community_id" to communityId, "user_id" to uid, "role" to "member", "status" to "pending"),
        )
        if (resp.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(resp.parseError()))
    }

    suspend fun approveCommunityJoinRequest(communityId: String, userId: String): Result<Unit> = guardConfigured {
        val resp = postgrestApi.approveCommunityJoinRequest(
            communityIdEq = "eq.$communityId",
            userIdEq = "eq.$userId",
            updates = mapOf("status" to "active"),
        )
        if (resp.isSuccessful && !resp.body().isNullOrEmpty()) Result.success(Unit)
        else Result.failure(IllegalStateException(if (resp.isSuccessful) "The request is no longer pending." else resp.parseError()))
    }

    suspend fun rejectCommunityJoinRequest(communityId: String, userId: String): Result<Unit> = guardConfigured {
        val resp = postgrestApi.rejectCommunityJoinRequest(
            communityIdEq = "eq.$communityId",
            userIdEq = "eq.$userId",
        )
        if (resp.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(resp.parseError()))
    }

    suspend fun leaveCommunity(communityId: String): Result<Unit> = guardConfigured {
        val uid = requireUserId("leave communities") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("leave communities"))
        val resp = postgrestApi.leaveCommunity("eq.$communityId", "eq.$uid")
        if (resp.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(resp.parseError()))
    }

    suspend fun fetchCommunityMembers(communityId: String): Result<List<CommunityMemberDto>> = guardConfigured {
        val resp = postgrestApi.getCommunityMembers(communityIdEq = "eq.$communityId")
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty())
    }

    suspend fun fetchCommunityPosts(communityId: String): Result<List<PostDto>> = guardConfigured {
        val resp = postgrestApi.getPosts(
            communityIdFilter = "eq.$communityId",
            postTypeColumnFilter = "neq.quote",
            quotedPostIdFilter = "is.null",
        )
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resolveB2PostMedia(resp.body().orEmpty().map { it.normalizedForUi() }))
    }

    suspend fun fetchProjects(ownerId: String? = null): Result<List<ProjectDto>> = guardConfigured {
        val resp = postgrestApi.getProjects(ownerIdEq = ownerId?.let { "eq.$it" })
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty())
    }

    suspend fun createProject(request: CreateProjectRequest): Result<ProjectDto> = guardConfigured {
        val uid = requireUserId("showcase a project") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("showcase a project"))
        val title = request.title.trim()
        val desc = request.description.trim()
        if (title.isBlank() || desc.isBlank()) {
            return@guardConfigured Result.failure(IllegalArgumentException("Project title and description are required."))
        }
        val resp = postgrestApi.createProject(
            request.copy(
                ownerId = uid,
                title = title.take(120),
                description = desc.take(2000),
            ),
        )
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body()!!.first())
    }

    suspend fun deleteProject(projectId: String): Result<Unit> = guardConfigured {
        val uid = requireUserId("delete projects") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("delete projects"))
        val response = postgrestApi.deleteProject("eq.$projectId", "eq.$uid")
        if (response.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(response.parseError()))
    }

    suspend fun fetchSkills(): Result<List<SkillDto>> = guardConfigured {
        val resp = postgrestApi.getSkills()
        if (resp.code() == 404) {
            return@guardConfigured Result.success(
                listOf(
                    SkillDto("sk_kotlin", "Kotlin", "Technology"),
                    SkillDto("sk_design", "UI Design", "Design"),
                    SkillDto("sk_photo", "Photography", "Creative Arts"),
                    SkillDto("sk_ai", "AI & ML", "Technology"),
                    SkillDto("sk_writing", "Writing", "Words"),
                    SkillDto("sk_founder", "Entrepreneurship", "Business"),
                    SkillDto("sk_video", "Video Editing", "Media"),
                    SkillDto("sk_music", "Music Production", "Performing"),
                ),
            )
        }
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty())
    }

    suspend fun fetchExperiences(userId: String): Result<List<ExperienceDto>> = guardConfigured {
        val resp = postgrestApi.getExperiences("eq.$userId")
        if (resp.code() == 404) return@guardConfigured Result.success(emptyList())
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty())
    }

    suspend fun createExperience(request: CreateExperienceRequest): Result<ExperienceDto> = guardConfigured {
        val uid = requireUserId("add experience") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("add experience"))
        if (request.title.isBlank() || request.organization.isBlank()) {
            return@guardConfigured Result.failure(IllegalArgumentException("Role title and organization are required."))
        }
        val resp = postgrestApi.createExperience(request.copy(userId = uid))
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body()!!.first())
    }

    suspend fun deleteExperience(experienceId: String): Result<Unit> = guardConfigured {
        val uid = requireUserId("delete experience") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("delete experience"))
        val response = postgrestApi.deleteExperience("eq.$experienceId", "eq.$uid")
        if (response.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(response.parseError()))
    }

    suspend fun fetchAchievements(userId: String): Result<List<AchievementDto>> = guardConfigured {
        val resp = postgrestApi.getAchievements("eq.$userId")
        if (resp.code() == 404) return@guardConfigured Result.success(emptyList())
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty())
    }

    suspend fun createAchievement(
        title: String,
        issuer: String,
        awardedAt: String?,
        description: String,
    ): Result<AchievementDto> = guardConfigured {
        val uid = requireUserId("add achievements") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("add achievements"))
        if (title.isBlank()) {
            return@guardConfigured Result.failure(IllegalArgumentException("Achievement title is required."))
        }
        val resp = postgrestApi.createAchievement(
            CreateAchievementRequest(
                userId = uid,
                title = title.trim().take(120),
                issuer = issuer.trim().take(120),
                awardedAt = awardedAt?.trim()?.takeIf { it.isNotBlank() },
                description = description.trim().take(1000),
            ),
        )
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body()!!.first())
    }

    suspend fun deleteAchievement(achievementId: String): Result<Unit> = guardConfigured {
        val uid = requireUserId("delete achievement") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("delete achievement"))
        val response = postgrestApi.deleteAchievement("eq.$achievementId", "eq.$uid")
        if (response.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(response.parseError()))
    }

    suspend fun startDirectConversation(peerUserId: String): Result<String> = guardConfigured {
        val uid = requireUserId("start a private conversation")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("start a private conversation"))
        if (peerUserId.isBlank()) {
            return@guardConfigured Result.failure(IllegalArgumentException("Choose a valid profile before starting a conversation."))
        }
        if (uid == peerUserId) {
            return@guardConfigured Result.failure(IllegalArgumentException("This is your own profile. Open another member's profile to message them."))
        }
        conversationIdByPeerId[peerUserId]?.let { cachedId ->
            return@guardConfigured Result.success(cachedId)
        }
        val response = postgrestApi.startConversation(StartConversationRequest(recipientId = peerUserId))
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        }
        val result = response.body()
            ?: return@guardConfigured Result.failure(IllegalStateException("Your message couldn’t be sent. Please try again."))
        if (!result.recipientId.isNullOrBlank() && result.recipientId != peerUserId) {
            return@guardConfigured Result.failure(IllegalStateException("The messaging service returned a different recipient. Please reopen the member's profile and try again."))
        }
        when (result.status) {
            "created", "existing" -> {
                val conversationId = result.conversationId.orEmpty()
                if (conversationId.isBlank()) {
                    Result.failure(IllegalStateException("Conversation could not be created."))
                } else {
                    conversationIdByPeerId[peerUserId] = conversationId
                    Result.success(conversationId)
                }
            }
            "request_pending" -> Result.failure(IllegalStateException("Your message request is already pending."))
            "request_required" -> Result.failure(IllegalStateException("A message request is required before you can start this conversation."))
            else -> Result.failure(IllegalStateException(result.error ?: "Messaging could not be started."))
        }
    }

    suspend fun fetchIncomingFollowRequests(): Result<List<FollowRequestDto>> = guardConfigured {
        val uid = requireUserId("view connection requests") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("view connection requests"))
        val response = postgrestApi.getIncomingFollowRequests("eq.$uid")
        if (!response.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        Result.success(response.body().orEmpty())
    }

    suspend fun hasOutgoingFollowRequest(targetUserId: String): Result<Boolean> = guardConfigured {
        val uid = requireUserId("check connection request") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("check connection request"))
        val response = postgrestApi.getOutgoingFollowRequests("eq.$uid", "eq.$targetUserId")
        if (!response.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        Result.success(!response.body().isNullOrEmpty())
    }

    suspend fun fetchIncomingMessageRequests(): Result<List<MessageRequestDto>> = guardConfigured {
        val uid = requireUserId("view message requests")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("view message requests"))
        val response = postgrestApi.getIncomingMessageRequests("eq.$uid")
        if (!response.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        Result.success(response.body().orEmpty())
    }

    suspend fun createMessageRequest(recipientId: String, content: String): Result<Unit> = guardConfigured {
        requireUserId("send a message request")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("send a message request"))
        val clean = content.trim()
        if (clean.isBlank()) return@guardConfigured Result.failure(IllegalArgumentException("Write a short message first."))
        val response = postgrestApi.createMessageRequest(mapOf("recipient_id" to recipientId, "content" to clean.take(2000)))
        if (!response.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        Result.success(Unit)
    }

    suspend fun respondToMessageRequest(requestId: String, accept: Boolean): Result<String?> = guardConfigured {
        requireUserId("respond to message requests")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("respond to message requests"))
        val response = postgrestApi.respondMessageRequest(
            mapOf("request_id" to requestId, "action" to if (accept) "accept" else "decline"),
        )
        if (!response.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        Result.success(response.body()?.get("conversation_id"))
    }

    suspend fun fetchConversations(): Result<List<ConversationDto>> = guardConfigured {
        val uid = requireUserId("access private messages")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("access private messages"))
        val resp = postgrestApi.getConversations()
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        val conversations = resp.body().orEmpty()
        conversations.forEach { conversation ->
            conversation.participants.firstOrNull { it.userId != uid }?.userId?.let { peerId ->
                conversationIdByPeerId[peerId] = conversation.id
            }
        }
        Result.success(conversations)
    }

    suspend fun fetchMessages(conversationId: String): Result<List<MessageDto>> = guardConfigured {
        requireUserId("access private messages") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("access private messages"))
        val resp = postgrestApi.getMessages("eq.$conversationId")
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty())
    }

    suspend fun fetchRecentMessagesForConversations(conversationIds: List<String>): Result<Map<String, List<MessageDto>>> = guardConfigured {
        requireUserId("access private messages") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("access private messages"))
        val ids = conversationIds.distinct().filter { it.isNotBlank() }.take(100)
        if (ids.isEmpty()) return@guardConfigured Result.success(emptyMap())
        val response = postgrestApi.getMessages("in.(${ids.joinToString(",")})", order = "created_at.desc", limit = 250)
        if (!response.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        Result.success(response.body().orEmpty().groupBy { it.conversationId }.mapValues { (_, messages) -> messages.sortedBy { it.createdAt } })
    }

    suspend fun sendMessage(conversationId: String, content: String, mediaUrl: String? = null): Result<MessageDto> =
        guardConfigured {
            requireUserId("send private messages") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("send private messages"))
            val clean = content.trim()
            if (clean.isBlank()) return@guardConfigured Result.failure(IllegalArgumentException("Message content is required."))
            if (!mediaUrl.isNullOrBlank()) {
                return@guardConfigured Result.failure(IllegalArgumentException("Photos and videos aren’t available in private messages yet."))
            }
            val moderated = postgrestApi.moderateText(
                mapOf(
                    "type" to "message",
                    "content" to clean.take(AppConfig.MAX_MESSAGE_LENGTH),
                    "conversation_id" to conversationId,
                ),
            )
            if (!moderated.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(moderated.parseError()))
            val result = moderated.body()
                ?: return@guardConfigured Result.failure(IllegalStateException("Message could not be confirmed by Skillect safety screening."))
            val messageId = result.messageId ?: result.id
                ?: return@guardConfigured Result.failure(IllegalStateException("Message could not be confirmed by Skillect safety screening."))
            val savedConversationId = result.conversationId ?: conversationId
            val savedSenderId = result.senderId ?: requireUserId("send private messages").orEmpty()
            val savedContent = result.content ?: clean.take(AppConfig.MAX_MESSAGE_LENGTH)
            val savedCreatedAt = result.createdAt ?: com.example.core.util.TimeCompat.nowUtcIso()
            Result.success(
                MessageDto(
                    id = messageId,
                    conversationId = savedConversationId,
                    senderId = savedSenderId,
                    content = savedContent,
                    createdAt = savedCreatedAt,
                ),
            )
        }

    suspend fun fetchNotificationPreferences(): Result<UserPreferences?> = guardConfigured {
        val uid = requireUserId("load notification preferences")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("load notification preferences"))
        val response = postgrestApi.getMyNotificationPreferences("eq.$uid")
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        }
        val row = response.body().orEmpty().firstOrNull()
            ?: return@guardConfigured Result.success(null)
        Result.success(
            UserPreferences(
                pushLikes = row["notify_likes"] ?: true,
                pushComments = row["notify_comments"] ?: true,
                pushMessages = row["notify_messages"] ?: true,
                pushCommunities = row["notify_community_updates"] ?: true,
            ),
        )
    }

    suspend fun fetchMessagePrivacy(): Result<String> = guardConfigured {
        val uid = requireUserId("load message privacy") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("load message privacy"))
        val response = postgrestApi.getMyMessagePrivacy("eq.$uid")
        if (!response.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        Result.success(response.body()?.firstOrNull()?.get("message_privacy") ?: "everyone")
    }

    suspend fun updateMessagePrivacy(value: String): Result<Unit> = guardConfigured {
        val uid = requireUserId("update message privacy") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("update message privacy"))
        if (value !in setOf("everyone", "mutual_connections", "nobody")) return@guardConfigured Result.failure(IllegalArgumentException("Choose a valid message privacy option."))
        val response = postgrestApi.updateMyMessagePrivacy(mapOf("p_message_privacy" to value))
        if (response.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(response.parseError()))
    }

    suspend fun requestPrivateConnection(targetUserId: String): Result<Unit> = guardConfigured {
        requireUserId("request a connection") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("request a connection"))
        val response = postgrestApi.requestPrivateConnection(mapOf("p_target_id" to targetUserId))
        if (response.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(response.parseError()))
    }

    suspend fun respondPrivateConnection(requestId: String, accept: Boolean): Result<Unit> = guardConfigured {
        requireUserId("respond to a connection request") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("respond to a connection request"))
        val response = postgrestApi.respondPrivateConnection(mapOf("p_request_id" to requestId, "p_accept" to accept))
        if (response.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(response.parseError()))
    }

    suspend fun updateNotificationPreferences(
        likes: Boolean,
        comments: Boolean,
        messages: Boolean,
        communities: Boolean,
    ): Result<Unit> = guardConfigured {
        requireUserId("update notification preferences")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("update notification preferences"))
        val response = postgrestApi.upsertMyNotificationPreferences(
            mapOf(
                "p_notify_likes" to likes,
                "p_notify_comments" to comments,
                "p_notify_messages" to messages,
                "p_notify_community_updates" to communities,
            ),
        )
        if (response.isSuccessful) Result.success(Unit)
        else Result.failure(IllegalStateException(response.parseError()))
    }

    suspend fun fetchNotifications(): Result<List<NotificationDto>> = guardConfigured {
        val uid = requireUserId("view notifications") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("view notifications"))
        val resp = postgrestApi.getNotifications("eq.$uid")
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        val notifications = resp.body().orEmpty().filterNot { it.actorId == uid }
        notifications.mapNotNull { it.actor }.forEach { profileByIdCache[it.id] = it }
        val actorProfiles = resolveAuthorProfiles(notifications.mapNotNull { it.actorId })
        Result.success(notifications.map { notification ->
            notification.copy(actor = notification.actor ?: notification.actorId?.let(actorProfiles::get))
        })
    }

    suspend fun markNotificationRead(id: String): Result<Unit> = guardConfigured {
        val uid = sessionStore.currentSession().userId
        if (uid.isBlank()) return@guardConfigured Result.success(Unit)
        val resp = postgrestApi.markNotificationsRead("eq.$uid", "eq.$id", mapOf("read" to true))
        if (resp.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(resp.parseError()))
    }

    suspend fun markAllNotificationsRead(): Result<Unit> = guardConfigured {
        val uid = sessionStore.currentSession().userId
        if (uid.isBlank()) return@guardConfigured Result.success(Unit)
        val resp = postgrestApi.markNotificationsRead("eq.$uid", null, mapOf("read" to true))
        if (resp.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException(resp.parseError()))
    }

    suspend fun fetchSavedCollections(): Result<List<SavedCollectionDto>> = guardConfigured {
        val uid = sessionStore.currentSession().userId
        if (uid.isBlank()) return@guardConfigured Result.success(emptyList())
        val resp = postgrestApi.getSavedCollections("eq.$uid")
        if (resp.code() == 404) return@guardConfigured Result.success(emptyList())
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty())
    }

    suspend fun createSavedCollection(name: String): Result<SavedCollectionDto> = guardConfigured {
        val uid = requireUserId("create saved collections") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("create saved collections"))
        val clean = name.trim()
        if (clean.isBlank()) return@guardConfigured Result.failure(IllegalArgumentException("Collection name is required."))
        val resp = postgrestApi.createSavedCollection(mapOf("owner_id" to uid, "name" to clean.take(60), "is_private" to true))
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body()!!.first())
    }

    suspend fun fetchSavedPosts(): Result<List<SavedPostDto>> = guardConfigured {
        val uid = sessionStore.currentSession().userId
        if (uid.isBlank()) return@guardConfigured Result.success(emptyList())
        val resp = postgrestApi.getSavedPosts("eq.$uid")
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        val saved = resp.body().orEmpty().map { it.copy(post = it.post?.normalizedForUi()) }
        val posts = resolveB2PostMedia(saved.mapNotNull { it.post }).associateBy { it.id }
        Result.success(saved.map { row -> row.copy(post = row.post?.let { posts[it.id] ?: it }) })
    }

    suspend fun toggleSavePost(postId: String, currentlySaved: Boolean, collectionId: String? = null): Result<Boolean> =
        guardConfigured {
            val uid = requireUserId("save content") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("save content"))
            val resp = if (currentlySaved) {
                postgrestApi.unsavePost("eq.$uid", "eq.$postId")
            } else {
                postgrestApi.savePost(
                    body = mapOf(
                        "user_id" to uid,
                        "post_id" to postId,
                        "collection_id" to collectionId,
                    ),
                )
            }
            if (resp.isSuccessful) Result.success(!currentlySaved)
            else Result.failure(IllegalStateException(resp.parseError()))
        }

    suspend fun submitReport(
        targetType: String,
        targetId: String,
        reason: String,
        details: String,
        targetUserId: String? = null,
    ): Result<ReportDto> = guardConfigured {
            val uid = requireUserId("submit safety reports") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("submit safety reports"))
            val cleanReason = reason.trim()
            if (cleanReason.isBlank()) return@guardConfigured Result.failure(IllegalArgumentException("Choose a report reason."))
            val resp = postgrestApi.submitReport(
                CreateReportRequest(uid, targetType, targetId, cleanReason.take(120), details.trim().take(1000), targetUserId),
            )
            if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
            Result.success(resp.body()!!.first())
        }

    suspend fun currentUserCanModerate(): Boolean {
        val token = sessionStore.currentSession().accessToken
        val payload = token.split(".").getOrNull(1).orEmpty()
        if (payload.isBlank()) return false
        return try {
            val decoded = Base64.decode(
                payload,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
            )
            val appRole = JSONObject(String(decoded, Charsets.UTF_8))
                .optJSONObject("app_metadata")
                ?.optString("role")
            appRole == "admin" || appRole == "moderator"
        } catch (_: Exception) {
            false
        }
    }

    suspend fun fetchModerationMedia(): Result<List<ModerationMediaDto>> = guardConfigured {
        requireUserId("access media moderation queue")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("access media moderation queue"))
        val response = postgrestApi.getModerationMediaQueue()
        if (!response.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        Result.success(response.body().orEmpty())
    }

    suspend fun resolveModerationMedia(mediaAssetId: String, approved: Boolean): Result<Unit> = guardConfigured {
        requireUserId("review uploaded media")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("review uploaded media"))
        val response = postgrestApi.reviewModerationMedia(
            mapOf("media_asset_id" to mediaAssetId, "decision" to if (approved) "approve" else "reject"),
        )
        if (!response.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        Result.success(Unit)
    }

    suspend fun fetchModerationReports(): Result<List<ReportDto>> = guardConfigured {
        requireUserId("access moderation reports") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("access moderation reports"))
        val resp = postgrestApi.getReports()
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty())
    }

    suspend fun updateReportStatus(reportId: String, status: String): Result<Unit> = guardConfigured {
        val uid = requireUserId("update moderation reports") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("update moderation reports"))
        val resp = postgrestApi.updateReportStatus("eq.$reportId", mapOf("status" to status))
        if (resp.isSuccessful) {
            try {
                postgrestApi.createAuditLog(
                    CreateAuditLogRequest(
                        actorAdminId = uid,
                        action = "report_$status",
                        targetType = "report",
                        targetId = reportId,
                        notes = "Report status updated to $status",
                    ),
                )
            } catch (_: Exception) {
            }
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException(resp.parseError()))
        }
    }

    suspend fun fetchAuditLogs(): Result<List<ModerationAuditLogDto>> = guardConfigured {
        requireUserId("access moderation audit logs") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("access moderation audit logs"))
        val resp = postgrestApi.getAuditLogs()
        if (resp.code() == 404) return@guardConfigured Result.success(emptyList())
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty())
    }

    suspend fun fetchModerationAppeals(): Result<List<ModerationAppealDto>> = guardConfigured {
        requireUserId("view moderation appeals") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("view moderation appeals"))
        val resp = postgrestApi.getModerationAppeals()
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty())
    }

    suspend fun fetchMyEnforcement(): Result<AccountEnforcementDto?> = guardConfigured {
        val uid = requireUserId("check account status") ?: return@guardConfigured Result.success(null)
        val resp = postgrestApi.getMyEnforcement("eq.$uid")
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body().orEmpty().firstOrNull())
    }

    suspend fun resolveModerationAppeal(
        appealId: String,
        enforcementUserId: String,
        approved: Boolean,
        moderatorNote: String,
    ): Result<Unit> = guardConfigured {
        requireUserId("review account appeals")
            ?: return@guardConfigured Result.failure(AuthenticationRequiredException("review account appeals"))
        val response = postgrestApi.resolveModerationAppeal(
            ResolveModerationAppealRequest(
                appealId = appealId,
                accept = approved,
                moderatorNote = moderatorNote.trim().take(1000),
            ),
        )
        if (!response.isSuccessful) {
            return@guardConfigured Result.failure(IllegalStateException(response.parseError()))
        }
        Result.success(Unit)
    }

    suspend fun submitModerationAppeal(reason: String): Result<ModerationAppealDto> = guardConfigured {
        val uid = requireUserId("submit moderation appeals") ?: return@guardConfigured Result.failure(AuthenticationRequiredException("submit moderation appeals"))
        val clean = reason.trim()
        if (clean.length < 20) {
            return@guardConfigured Result.failure(IllegalArgumentException("Please explain your appeal in at least 20 characters."))
        }
        val resp = postgrestApi.submitModerationAppeal(CreateAppealRequest(uid, uid, clean.take(5000)))
        if (!resp.isSuccessful) return@guardConfigured Result.failure(IllegalStateException(resp.parseError()))
        Result.success(resp.body()!!.first())
    }

    suspend fun syncFcmToken(token: String) {
        if (!isConfiguredCheck()) return
        val uid = sessionStore.currentSession().userId
        if (uid.isBlank() || token.isBlank()) return
        try {
            val response = postgrestApi.upsertMyDeviceToken(
                mapOf("p_fcm_token" to token, "p_platform" to "android"),
            )
            if (!response.isSuccessful) {
                analyticsTracker.recordNonFatal(
                    IllegalStateException("Push notification registration could not be completed."),
                )
            }
        } catch (_: Exception) {
            // Notification setup is best-effort and never blocks sign-in.
        }
    }

    private fun syncFcmTokenAsync(token: String) {
        repoScope.launch {
            syncFcmToken(token)
        }
    }
}
