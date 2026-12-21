package com.example.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.config.AppConfig
import com.example.core.config.ThemeMode
import com.example.core.network.AchievementDto
import com.example.core.network.BlockRowDto
import com.example.core.network.CreateExperienceRequest
import com.example.core.network.CreateProjectRequest
import com.example.core.network.ExperienceDto
import com.example.core.network.ModerationAppealDto
import com.example.core.network.ModerationMediaDto
import com.example.core.network.ModerationAuditLogDto
import com.example.core.network.PostDto
import com.example.core.network.CreatorAnalyticsSummaryDto
import com.example.core.network.ProfileDto
import com.example.core.network.ProfileCountsDto
import com.example.core.network.ProjectDto
import com.example.core.network.ReportDto
import com.example.core.network.SavedCollectionDto
import com.example.core.network.SavedPostDto
import com.example.core.network.UserPreferences
import com.example.data.repository.SkillectRepository
import com.example.data.repository.CreatorWalletData
import com.example.core.network.AdminCreatorPayoutRequestDto
import com.example.core.network.CreatorPayoutAutomationStatusDto
import com.example.core.network.CreatorPayoutBatchDto
import com.example.core.network.CreatorPayoutBatchItemDto
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong

data class ProfileSettingsUiState(
    val viewedProfile: ProfileDto? = null,
    val myProfile: ProfileDto? = null,
    val posts: List<PostDto> = emptyList(),
    val projects: List<ProjectDto> = emptyList(),
    val experiences: List<ExperienceDto> = emptyList(),
    val achievements: List<AchievementDto> = emptyList(),
    val savedCollections: List<SavedCollectionDto> = emptyList(),
    val creatorAnalytics: CreatorAnalyticsSummaryDto? = null,
    val isLoadingCreatorAnalytics: Boolean = false,
    val creatorAnalyticsError: String? = null,
    val creatorWallet: CreatorWalletData? = null,
    val isLoadingCreatorWallet: Boolean = false,
    val creatorWalletError: String? = null,
    val isMonetizationAdmin: Boolean = false,
    val adminCreatorPayouts: List<AdminCreatorPayoutRequestDto> = emptyList(),
    val isLoadingAdminCreatorPayouts: Boolean = false,
    val adminCreatorPayoutError: String? = null,
    val creatorPayoutAutomationStatus: CreatorPayoutAutomationStatusDto? = null,
    val adminCreatorPayoutBatches: List<CreatorPayoutBatchDto> = emptyList(),
    val selectedCreatorPayoutBatchId: String? = null,
    val selectedCreatorPayoutBatchItems: List<CreatorPayoutBatchItemDto> = emptyList(),
    val isLoadingCreatorPayoutBatchItems: Boolean = false,
    val isLoadingCreatorPayoutAutomation: Boolean = false,
    val isSavingCreatorPayoutAutomation: Boolean = false,
    val creatorPayoutAutomationError: String? = null,
    val savedPosts: List<SavedPostDto> = emptyList(),
    val blockedAccounts: List<BlockRowDto> = emptyList(),
    val networkProfiles: List<ProfileDto> = emptyList(),
    val networkTitle: String = "",
    val isLoadingNetwork: Boolean = false,
    val moderationReports: List<ReportDto> = emptyList(),
    val auditLogs: List<ModerationAuditLogDto> = emptyList(),
    val moderationAppeals: List<ModerationAppealDto> = emptyList(),
    val moderationMedia: List<ModerationMediaDto> = emptyList(),
    val isModerator: Boolean = false,
    val preferences: UserPreferences = UserPreferences(),
    val messagePrivacy: String = "everyone",
    val isFollowing: Boolean = false,
    val isFollowActionPending: Boolean = false,
    val isFollowRequestPending: Boolean = false,
    val postsCount: Int? = null,
    val followersCount: Int? = null,
    val followingCount: Int? = null,
    val isLoading: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

private data class ProfileSectionsResult(
    val posts: Result<List<PostDto>>,
    val projects: Result<List<ProjectDto>>,
    val experiences: Result<List<ExperienceDto>>,
    val achievements: Result<List<AchievementDto>>,
    val counts: Result<ProfileCountsDto>,
)

private data class CachedProfileSections(
    val posts: List<PostDto>,
    val projects: List<ProjectDto>,
    val experiences: List<ExperienceDto>,
    val achievements: List<AchievementDto>,
    val isFollowing: Boolean,
    val postsCount: Int?,
    val followersCount: Int?,
    val followingCount: Int?,
)

class ProfileSettingsViewModel(
    private val repository: SkillectRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ProfileSettingsUiState())
    private var profileLoadJob: Job? = null
    private var creatorAnalyticsJob: Job? = null
    private var creatorWalletJob: Job? = null
    private val creatorWalletRequestGeneration = AtomicLong(0L)
    private val creatorAnalyticsRequestGeneration = AtomicLong(0L)
    private val adminCreatorPayoutRequestGeneration = AtomicLong(0L)
    private val profileCache = mutableMapOf<String, ProfileDto>()
    private val profileSectionsCache = mutableMapOf<String, CachedProfileSections>()
    private val networkListCache = mutableMapOf<Pair<String, Boolean>, List<ProfileDto>>()
    val uiState: StateFlow<ProfileSettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.sessionStore.preferencesFlow.collect { prefs ->
                _uiState.update { it.copy(preferences = prefs) }
            }
        }
        loadMyProfileAndSaved()
    }

    fun loadMyProfileAndSaved() {
        if (!AppConfig.isSupabaseConfigured) return
        viewModelScope.launch {
            if (!repository.sessionStore.currentSession().isAuthenticated) {
                clearPrivateState()
                return@launch
            }
            viewModelScope.launch { repository.fetchConversations() }
            val myTask = async { repository.fetchMyProfile().getOrNull() }
            val collectionsTask = async { repository.fetchSavedCollections().getOrDefault(emptyList()) }
            val savedTask = async { repository.fetchSavedPosts().getOrDefault(emptyList()) }
            val blocksTask = async { repository.fetchBlockedAccounts().getOrDefault(emptyList()) }
            val notificationPreferencesTask = async { repository.fetchNotificationPreferences() }
            val messagePrivacyTask = async { repository.fetchMessagePrivacy() }
            val my = myTask.await()
            if (my != null) repository.sessionStore.saveCachedProfile(my)
            val collections = collectionsTask.await()
            val saved = savedTask.await()
            val blocks = blocksTask.await()
            val notificationPreferencesResult = notificationPreferencesTask.await()
            val messagePrivacyResult = messagePrivacyTask.await()
            if (notificationPreferencesResult.isSuccess) {
                val serverPrefs = notificationPreferencesResult.getOrNull()
                if (serverPrefs != null) {
                    repository.sessionStore.updateNotificationPrefs(
                        serverPrefs.pushLikes,
                        serverPrefs.pushComments,
                        serverPrefs.pushMessages,
                        serverPrefs.pushCommunities,
                    )
                } else {
                    val localPrefs = repository.sessionStore.preferencesFlow.first()
                    repository.updateNotificationPreferences(
                        localPrefs.pushLikes,
                        localPrefs.pushComments,
                        localPrefs.pushMessages,
                        localPrefs.pushCommunities,
                    )
                }
            }
            _uiState.update {
                it.copy(
                    myProfile = my,
                    messagePrivacy = messagePrivacyResult.getOrDefault("everyone"),
                    savedCollections = collections,
                    savedPosts = saved,
                    blockedAccounts = blocks,
                )
            }
        }
    }


    fun refreshCreatorWallet() {
        creatorWalletJob?.cancel()
        val generation = creatorWalletRequestGeneration.incrementAndGet()
        creatorWalletJob = viewModelScope.launch {
            val requestedUserId = repository.sessionStore.currentSession().userId
            if (requestedUserId.isBlank()) {
                _uiState.update { it.copy(creatorWallet = null, isLoadingCreatorWallet = false, creatorWalletError = "Sign in to view your creator wallet.") }
                return@launch
            }
            _uiState.update { it.copy(isLoadingCreatorWallet = true, creatorWalletError = null) }
            repository.fetchCreatorWallet(requestedUserId).fold(
                onSuccess = { wallet ->
                    if (creatorWalletRequestGeneration.get() == generation &&
                        repository.sessionStore.currentSession().userId == requestedUserId
                    ) _uiState.update { it.copy(creatorWallet = wallet, isLoadingCreatorWallet = false, creatorWalletError = null) }
                },
                onFailure = { error ->
                    if (creatorWalletRequestGeneration.get() == generation &&
                        repository.sessionStore.currentSession().userId == requestedUserId
                    ) _uiState.update { it.copy(isLoadingCreatorWallet = false, creatorWalletError = error.message ?: "Creator wallet could not be loaded.") }
                },
            )
        }
    }

    fun cancelCreatorWalletRefresh() {
        creatorWalletRequestGeneration.incrementAndGet()
        creatorWalletJob?.cancel()
        creatorWalletJob = null
        _uiState.update { it.copy(isLoadingCreatorWallet = false) }
    }

    fun requestCreatorWalletPayout(
        amountMinor: Long,
        method: String,
        currency: String,
        upiVpa: String,
        onResult: (String?) -> Unit,
    ) {
        val message = "UPI payouts are currently unavailable. No payout execution method has been approved, so withdrawals remain disabled."
        _uiState.update { it.copy(statusMessage = message) }
        onResult(message)
    }

    fun cancelCreatorAnalyticsRefresh() {
        creatorAnalyticsRequestGeneration.incrementAndGet()
        creatorAnalyticsJob?.cancel()
        creatorAnalyticsJob = null
        _uiState.update { state ->
            if (state.isLoadingCreatorAnalytics) state.copy(isLoadingCreatorAnalytics = false) else state
        }
    }

    fun clearCreatorAnalyticsForAccountChange() {
        cancelCreatorWalletRefresh()
        adminCreatorPayoutRequestGeneration.incrementAndGet()
        _uiState.update {
            it.copy(
                creatorWallet = null,
                creatorWalletError = null,
                isMonetizationAdmin = false,
                adminCreatorPayouts = emptyList(),
                isLoadingAdminCreatorPayouts = false,
                adminCreatorPayoutError = null,
                creatorPayoutAutomationStatus = null,
                adminCreatorPayoutBatches = emptyList(),
                selectedCreatorPayoutBatchId = null,
                selectedCreatorPayoutBatchItems = emptyList(),
                isLoadingCreatorPayoutBatchItems = false,
                isLoadingCreatorPayoutAutomation = false,
                isSavingCreatorPayoutAutomation = false,
                creatorPayoutAutomationError = null,
            )
        }
        creatorAnalyticsRequestGeneration.incrementAndGet()
        creatorAnalyticsJob?.cancel()
        creatorAnalyticsJob = null
        _uiState.update {
            it.copy(
                creatorAnalytics = null,
                isLoadingCreatorAnalytics = false,
                creatorAnalyticsError = null,
            )
        }
    }

    fun refreshCreatorAnalytics() {
        creatorAnalyticsJob?.cancel()
        val requestGeneration = creatorAnalyticsRequestGeneration.incrementAndGet()
        creatorAnalyticsJob = viewModelScope.launch {
            val requestedUserId = repository.sessionStore.currentSession().userId
            if (requestedUserId.isBlank()) {
                _uiState.update { it.copy(creatorAnalytics = null, isLoadingCreatorAnalytics = false, creatorAnalyticsError = "Sign in to view creator insights.") }
                return@launch
            }
            _uiState.update { it.copy(isLoadingCreatorAnalytics = true, creatorAnalyticsError = null) }
            repository.fetchCreatorAnalytics(requestedUserId).fold(
                onSuccess = { summary ->
                    val stillOwnProfile = creatorAnalyticsRequestGeneration.get() == requestGeneration &&
                        repository.sessionStore.currentSession().userId == requestedUserId &&
                        (_uiState.value.viewedProfile == null || _uiState.value.viewedProfile?.id == requestedUserId)
                    if (stillOwnProfile) {
                        _uiState.update { it.copy(creatorAnalytics = summary, isLoadingCreatorAnalytics = false, creatorAnalyticsError = null) }
                    }
                },
                onFailure = { error ->
                    val stillOwnProfile = creatorAnalyticsRequestGeneration.get() == requestGeneration &&
                        repository.sessionStore.currentSession().userId == requestedUserId &&
                        (_uiState.value.viewedProfile == null || _uiState.value.viewedProfile?.id == requestedUserId)
                    if (stillOwnProfile) {
                        _uiState.update { it.copy(isLoadingCreatorAnalytics = false, creatorAnalyticsError = error.message ?: "Creator analytics are temporarily unavailable.") }
                    }
                },
            )
        }
    }

    fun refreshSavedContent() {
        if (!AppConfig.isSupabaseConfigured) return
        viewModelScope.launch {
            if (!repository.sessionStore.currentSession().isAuthenticated) return@launch
            val (collections, saved) = coroutineScope {
                val collectionsTask = async { repository.fetchSavedCollections() }
                val savedTask = async { repository.fetchSavedPosts() }
                collectionsTask.await() to savedTask.await()
            }
            _uiState.update { state ->
                state.copy(
                    savedCollections = collections.getOrDefault(state.savedCollections),
                    savedPosts = saved.getOrDefault(state.savedPosts),
                )
            }
        }
    }

    fun clearPrivateState() {
        profileLoadJob?.cancel()
        profileLoadJob = null
        creatorAnalyticsJob?.cancel()
        creatorAnalyticsJob = null
        creatorWalletRequestGeneration.incrementAndGet()
        creatorWalletJob?.cancel()
        creatorWalletJob = null
        adminCreatorPayoutRequestGeneration.incrementAndGet()
        profileCache.clear()
        profileSectionsCache.clear()
        networkListCache.clear()
        _uiState.update {
            it.copy(
                myProfile = null,
                creatorAnalytics = null,
                isLoadingCreatorAnalytics = false,
                creatorAnalyticsError = null,
                creatorWallet = null,
                isLoadingCreatorWallet = false,
                creatorWalletError = null,
                isMonetizationAdmin = false,
                adminCreatorPayouts = emptyList(),
                isLoadingAdminCreatorPayouts = false,
                adminCreatorPayoutError = null,
                creatorPayoutAutomationStatus = null,
                adminCreatorPayoutBatches = emptyList(),
                selectedCreatorPayoutBatchId = null,
                selectedCreatorPayoutBatchItems = emptyList(),
                isLoadingCreatorPayoutBatchItems = false,
                isLoadingCreatorPayoutAutomation = false,
                isSavingCreatorPayoutAutomation = false,
                creatorPayoutAutomationError = null,
                savedCollections = emptyList(),
                savedPosts = emptyList(),
                blockedAccounts = emptyList(),
                moderationReports = emptyList(),
                auditLogs = emptyList(),
                moderationAppeals = emptyList(),
                isModerator = false,
                isFollowing = false,
                isFollowActionPending = false,
                isFollowRequestPending = false,
                postsCount = null,
                followersCount = null,
                followingCount = null,
                statusMessage = null,
                errorMessage = null,
            )
        }
    }

    fun loadProfile(targetUserId: String?) {
        if (!AppConfig.isSupabaseConfigured) return
        profileLoadJob?.cancel()
        profileLoadJob = viewModelScope.launch {
            val myId = repository.sessionStore.currentSession().userId
            val effectiveId = targetUserId?.takeIf { it.isNotBlank() } ?: myId
            if (effectiveId.isBlank()) {
                _uiState.update { it.copy(isLoading = false) }
                return@launch
            }

            val isOwnProfile = effectiveId == myId
            if (!isOwnProfile) {
                creatorAnalyticsJob?.cancel()
                creatorAnalyticsJob = null
                _uiState.update {
                    it.copy(
                        creatorAnalytics = null,
                        isLoadingCreatorAnalytics = false,
                        creatorAnalyticsError = null,
                    )
                }
            }
            val current = _uiState.value
            val persistedProfile = if (isOwnProfile) {
                repository.sessionStore.cachedProfile(effectiveId)
            } else {
                null
            }
            val cachedProfile = profileCache[effectiveId]
                ?: persistedProfile
                ?: repository.cachedProfileById(effectiveId)
                ?: if (isOwnProfile) current.myProfile else current.viewedProfile?.takeIf { it.id == effectiveId }
            _uiState.update { state ->
                state.copy(
                    isLoading = cachedProfile == null,
                    creatorAnalytics = if (isOwnProfile) state.creatorAnalytics else null,
                    isLoadingCreatorAnalytics = if (isOwnProfile) state.isLoadingCreatorAnalytics else false,
                    creatorAnalyticsError = null,
                    isFollowActionPending = if (state.viewedProfile?.id == effectiveId) state.isFollowActionPending else false,
                    isFollowRequestPending = if (state.viewedProfile?.id == effectiveId) state.isFollowRequestPending else false,
                    errorMessage = null,
                    viewedProfile = cachedProfile,
                    posts = if (state.viewedProfile?.id == effectiveId) state.posts else emptyList(),
                    postsCount = if (state.viewedProfile?.id == effectiveId) state.postsCount else cachedProfile?.postsCount,
                    followersCount = if (state.viewedProfile?.id == effectiveId) state.followersCount else cachedProfile?.followersCount,
                    followingCount = if (state.viewedProfile?.id == effectiveId) state.followingCount else cachedProfile?.followingCount,
                )
            }

            // Only reuse private profile sections for the signed-in owner's own profile.
            // Another member's privacy/follow permissions may have changed since the cache was filled.
            val cachedSections = if (isOwnProfile) profileSectionsCache[effectiveId] else null
            _uiState.update { state ->
                // Compare against the profile that was visible before this load.
                // The earlier cache update may already have replaced viewedProfile.
                val sameProfile = current.viewedProfile?.id == effectiveId
                state.copy(
                    isLoading = cachedProfile == null && cachedSections == null,
                    isFollowActionPending = if (sameProfile) state.isFollowActionPending else false,
                    errorMessage = null,
                    viewedProfile = cachedProfile,
                    posts = cachedSections?.posts ?: if (sameProfile) state.posts else emptyList(),
                    projects = cachedSections?.projects ?: if (sameProfile) state.projects else emptyList(),
                    experiences = cachedSections?.experiences ?: if (sameProfile) state.experiences else emptyList(),
                    achievements = cachedSections?.achievements ?: if (sameProfile) state.achievements else emptyList(),
                    isFollowing = cachedSections?.isFollowing ?: if (sameProfile) state.isFollowing else false,
                    postsCount = cachedSections?.postsCount ?: if (sameProfile) state.postsCount else cachedProfile?.postsCount,
                    followersCount = cachedSections?.followersCount ?: if (sameProfile) state.followersCount else cachedProfile?.followersCount,
                    followingCount = cachedSections?.followingCount ?: if (sameProfile) state.followingCount else cachedProfile?.followingCount,
                )
            }

            // Load the profile header and its sections at the same time. Cached sections
            // remain visible while the fresh values arrive in the background.
            var profileResult: Result<ProfileDto?>? = null
            val profileDeferred = async { repository.fetchProfileById(effectiveId) }
            val profileHeaderJob = launch {
                val result = profileDeferred.await()
                profileResult = result
                val loadedProfile = result.getOrNull() ?: cachedProfile
                if (loadedProfile != null) {
                    if (isOwnProfile && result.isSuccess) repository.sessionStore.saveCachedProfile(loadedProfile)
                    profileCache[effectiveId] = loadedProfile
                    _uiState.update { state ->
                        state.copy(
                            viewedProfile = loadedProfile,
                            myProfile = if (isOwnProfile) loadedProfile else state.myProfile,
                            postsCount = state.postsCount ?: loadedProfile.postsCount,
                            followersCount = state.followersCount ?: loadedProfile.followersCount,
                            followingCount = state.followingCount ?: loadedProfile.followingCount,
                            isLoading = false,
                        )
                    }
                }
            }

            val sections = coroutineScope {
                val posts = async { repository.fetchPostsByAuthor(effectiveId) }
                val projects = async { repository.fetchProjects(effectiveId) }
                val experiences = async { repository.fetchExperiences(effectiveId) }
                val achievements = async { repository.fetchAchievements(effectiveId) }
                val counts = async { repository.fetchProfileCounts(effectiveId) }
                ProfileSectionsResult(
                    posts = posts.await(),
                    projects = projects.await(),
                    experiences = experiences.await(),
                    achievements = achievements.await(),
                    counts = counts.await(),
                )
            }
            profileHeaderJob.join()
            val resolvedProfileResult = profileResult ?: Result.failure<ProfileDto?>(IllegalStateException("Profile could not be loaded."))
            val profile = resolvedProfileResult.getOrNull() ?: cachedProfile
            val postsResult = sections.posts
            val projectsResult = sections.projects
            val experiencesResult = sections.experiences
            val achievementsResult = sections.achievements
            val profileCountsResult = sections.counts
            val profileCounts = profileCountsResult.getOrNull()

            val loadedPosts = postsResult.getOrDefault(cachedSections?.posts ?: emptyList())
            val loadedProjects = projectsResult.getOrDefault(cachedSections?.projects ?: emptyList())
            val loadedExperiences = experiencesResult.getOrDefault(cachedSections?.experiences ?: emptyList())
            val loadedAchievements = achievementsResult.getOrDefault(cachedSections?.achievements ?: emptyList())
            val loadedFollowing = profileCounts?.isFollowing ?: cachedSections?.isFollowing ?: false
            val followRequestPending = !isOwnProfile && profile?.isPrivate == true && !loadedFollowing && repository.hasOutgoingFollowRequest(effectiveId).getOrDefault(false)
            val loadedPostCount = profileCounts?.postsCount ?: cachedSections?.postsCount ?: profile?.postsCount
            val loadedFollowersCount = profileCounts?.followersCount ?: cachedSections?.followersCount ?: profile?.followersCount
            val loadedFollowingCount = profileCounts?.followingCount ?: cachedSections?.followingCount ?: profile?.followingCount
            if (isOwnProfile) {
                profileSectionsCache[effectiveId] = CachedProfileSections(
                    posts = loadedPosts,
                    projects = loadedProjects,
                    experiences = loadedExperiences,
                    achievements = loadedAchievements,
                    // A profile refresh can finish after the user taps Connect/Disconnect.
                    // Keep the immediate button state until that action returns.
                    isFollowing = loadedFollowing,
                    postsCount = loadedPostCount,
                    followersCount = loadedFollowersCount,
                    followingCount = loadedFollowingCount,
                )
            }

            val loadError = listOfNotNull(
                resolvedProfileResult.exceptionOrNull()?.message,
                postsResult.exceptionOrNull()?.message,
                projectsResult.exceptionOrNull()?.message,
                experiencesResult.exceptionOrNull()?.message,
                achievementsResult.exceptionOrNull()?.message,
                profileCountsResult.exceptionOrNull()?.message,
            ).firstOrNull()

            _uiState.update { state ->
                state.copy(
                    viewedProfile = profile ?: state.viewedProfile,
                    myProfile = if (isOwnProfile) profile ?: state.myProfile else state.myProfile,
                    posts = loadedPosts,
                    projects = loadedProjects,
                    experiences = loadedExperiences,
                    achievements = loadedAchievements,
                    // Keep the immediate Connect/Disconnect state if its save is still pending.
                    isFollowing = if (state.isFollowActionPending) state.isFollowing else loadedFollowing,
                    isFollowRequestPending = followRequestPending,
                    postsCount = loadedPostCount,
                    followersCount = loadedFollowersCount,
                    followingCount = loadedFollowingCount,
                    isLoading = false,
                    errorMessage = loadError,
                )
            }
        }
    }

    fun updateProfile(
        displayName: String,
        website: String,
        bio: String,
        countryCode: String,
        regionLabel: String,
        interestsCsv: String,
        skillsCsv: String,
        avatarUrl: String? = null,
        coverUrl: String? = null,
        onComplete: (Boolean) -> Unit = {},
    ) {
        viewModelScope.launch {
            val uid = repository.sessionStore.currentSession().userId
            if (uid.isBlank()) {
                _uiState.update { it.copy(statusMessage = "Sign in to update your profile.") }
                onComplete(false)
                return@launch
            }
            val interests = interestsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }
            val skills = skillsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }.distinct()
            val updates = mutableMapOf<String, Any?>(
                "skills" to skills,
                "display_name" to displayName.trim(),
                "website" to website.trim(),
                "bio" to bio.trim(),
                "country" to countryCode.trim().uppercase(),
                "location" to regionLabel.trim(),
                "interests" to interests,
            )
            if (avatarUrl != null) updates["avatar_url"] = avatarUrl
            if (coverUrl != null) updates["cover_url"] = coverUrl

            repository.updateProfileFields(uid, updates).fold(
                onSuccess = { updated ->
                    profileCache[uid] = updated
                    _uiState.update {
                        it.copy(
                            myProfile = updated,
                            viewedProfile = updated,
                            statusMessage = "Profile updated.",
                        )
                    }
                    onComplete(true)
                },
                onFailure = { err ->
                    _uiState.update { it.copy(statusMessage = err.message) }
                    onComplete(false)
                },
            )
        }
    }

    private fun invalidateOwnProfileSections(uid: String) {
        if (uid.isNotBlank()) profileSectionsCache.remove(uid)
    }

    fun addProject(title: String, description: String, category: String, skillsCsv: String, collaborators: String, link: String) {
        viewModelScope.launch {
            val uid = repository.sessionStore.currentSession().userId
            if (uid.isBlank()) return@launch
            val skills = skillsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }
            repository.createProject(
                CreateProjectRequest(
                    ownerId = uid,
                    title = title.trim(),
                    description = description.trim(),
                    category = category,
                    skillsUsed = skills,
                    collaboratorsNote = collaborators.trim(),
                    link = link.trim().takeIf { it.isNotBlank() },
                ),
            ).fold(
                onSuccess = { created ->
                    invalidateOwnProfileSections(uid)
                    _uiState.update { state ->
                        state.copy(
                            projects = listOf(created) + state.projects,
                            statusMessage = "Project added to showcase.",
                        )
                    }
                },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } },
            )
        }
    }

    fun addExperience(
        title: String,
        organization: String,
        startDate: String,
        description: String,
        isCurrent: Boolean,
        endDate: String,
    ) {
        viewModelScope.launch {
            val uid = repository.sessionStore.currentSession().userId
            if (uid.isBlank()) return@launch
            val parsedStart = runCatching { LocalDate.parse(startDate.trim()) }.getOrNull()
            val parsedEnd = if (isCurrent) null else runCatching { LocalDate.parse(endDate.trim()) }.getOrNull()
            if (parsedStart == null || (!isCurrent && parsedEnd == null)) {
                _uiState.update { it.copy(statusMessage = "Enter dates in YYYY-MM-DD format.") }
                return@launch
            }
            if (parsedEnd != null && parsedEnd.isBefore(parsedStart)) {
                _uiState.update { it.copy(statusMessage = "End date cannot be before the start date.") }
                return@launch
            }
            repository.createExperience(
                CreateExperienceRequest(
                    userId = uid,
                    title = title.trim(),
                    organization = organization.trim(),
                    startDate = parsedStart.toString(),
                    endDate = parsedEnd?.toString(),
                    isCurrent = isCurrent,
                    description = description.trim(),
                ),
            ).fold(
                onSuccess = { created ->
                    invalidateOwnProfileSections(uid)
                    _uiState.update { state ->
                        state.copy(
                            experiences = listOf(created) + state.experiences,
                            statusMessage = "Experience added.",
                        )
                    }
                },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } },
            )
        }
    }

    fun addAchievement(title: String, issuer: String, awardedAt: String?, description: String) {
        viewModelScope.launch {
            val uid = repository.sessionStore.currentSession().userId
            if (uid.isBlank()) return@launch
            val cleanDate = awardedAt?.trim()?.takeIf { it.isNotBlank() }
            if (cleanDate != null && runCatching { LocalDate.parse(cleanDate) }.isFailure) {
                _uiState.update { it.copy(statusMessage = "Enter the achievement date in YYYY-MM-DD format.") }
                return@launch
            }
            repository.createAchievement(title, issuer, cleanDate, description).fold(
                onSuccess = { created ->
                    invalidateOwnProfileSections(uid)
                    _uiState.update { state ->
                        state.copy(
                            achievements = listOf(created) + state.achievements,
                            statusMessage = "Achievement added.",
                        )
                    }
                },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } },
            )
        }
    }

    fun deletePost(postId: String) {
        viewModelScope.launch {
            repository.deletePost(postId).fold(
                onSuccess = {
                    _uiState.update { it.copy(posts = it.posts.filterNot { post -> post.id == postId }, statusMessage = "Post deleted.") }
                },
                onFailure = { error -> _uiState.update { it.copy(statusMessage = error.message) } },
            )
        }
    }

    fun deleteProject(projectId: String) {
        viewModelScope.launch {
            val uid = repository.sessionStore.currentSession().userId
            repository.deleteProject(projectId).fold(
                onSuccess = {
                    invalidateOwnProfileSections(uid)
                    _uiState.update { it.copy(projects = it.projects.filterNot { project -> project.id == projectId }, statusMessage = "Project deleted.") }
                },
                onFailure = { error -> _uiState.update { it.copy(statusMessage = error.message) } },
            )
        }
    }

    fun deleteExperience(experienceId: String) {
        viewModelScope.launch {
            val uid = repository.sessionStore.currentSession().userId
            repository.deleteExperience(experienceId).fold(
                onSuccess = {
                    invalidateOwnProfileSections(uid)
                    _uiState.update { it.copy(experiences = it.experiences.filterNot { experience -> experience.id == experienceId }, statusMessage = "Experience deleted.") }
                },
                onFailure = { error -> _uiState.update { it.copy(statusMessage = error.message) } },
            )
        }
    }

    fun deleteAchievement(achievementId: String) {
        viewModelScope.launch {
            val uid = repository.sessionStore.currentSession().userId
            repository.deleteAchievement(achievementId).fold(
                onSuccess = {
                    invalidateOwnProfileSections(uid)
                    _uiState.update { it.copy(achievements = it.achievements.filterNot { achievement -> achievement.id == achievementId }, statusMessage = "Achievement deleted.") }
                },
                onFailure = { error -> _uiState.update { it.copy(statusMessage = error.message) } },
            )
        }
    }

    fun sendMessageRequest(recipientId: String, message: String) {
        viewModelScope.launch {
            repository.createMessageRequest(recipientId, message).fold(
                onSuccess = { _uiState.update { it.copy(statusMessage = "Message request sent.") } },
                onFailure = { error -> _uiState.update { it.copy(statusMessage = error.message ?: "Could not send the message request.") } },
            )
        }
    }

    fun startDirectConversation(
        peerUserId: String,
        onSuccess: (String) -> Unit,
        onRequestRequired: () -> Unit = {},
    ) {
        viewModelScope.launch {
            repository.startDirectConversation(peerUserId).fold(
                onSuccess = { conversationId -> onSuccess(conversationId) },
                onFailure = { err ->
                    val message = err.message.orEmpty()
                    if (message.contains("Follow this private profile", ignoreCase = true)) {
                        onRequestRequired()
                    } else {
                        _uiState.update { it.copy(statusMessage = message) }
                    }
                },
            )
        }
    }

    fun createSavedCollection(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repository.createSavedCollection(name).fold(
                onSuccess = { created ->
                    _uiState.update { state ->
                        state.copy(
                            savedCollections = state.savedCollections + created,
                            statusMessage = "Private collection '${created.name}' created.",
                        )
                    }
                },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } },
            )
        }
    }

    fun requestPrivateConnection(targetUserId: String) {
        if (_uiState.value.isFollowActionPending || _uiState.value.isFollowRequestPending) return
        _uiState.update { it.copy(isFollowActionPending = true, statusMessage = null) }
        viewModelScope.launch {
            repository.requestPrivateConnection(targetUserId).fold(
                onSuccess = {
                    _uiState.update { it.copy(isFollowActionPending = false, isFollowRequestPending = true, statusMessage = "Connection request sent. Waiting for approval.") }
                },
                onFailure = { error ->
                    _uiState.update { it.copy(isFollowActionPending = false, statusMessage = error.message ?: "Could not send connection request.") }
                },
            )
        }
    }

    fun toggleFollow(targetUserId: String) {
        val before = _uiState.value
        if (before.isFollowActionPending) return
        val wasFollowing = before.isFollowing
        val baseCount = before.followersCount ?: before.viewedProfile?.followersCount ?: 0
        val optimisticCount = (baseCount + if (wasFollowing) -1 else 1).coerceAtLeast(0)
        _uiState.update {
            it.copy(
                isFollowing = !wasFollowing,
                isFollowActionPending = true,
                followersCount = optimisticCount,
                statusMessage = null,
            )
        }
        viewModelScope.launch {
            repository.toggleFollow(targetUserId, wasFollowing).fold(
                onSuccess = { result ->
                    _uiState.update { state ->
                        val corrected = optimisticCount + when {
                            result.isFollowing == !wasFollowing -> 0
                            result.isFollowing -> 1
                            else -> -1
                        }
                        state.copy(
                            isFollowing = result.isFollowing,
                            isFollowActionPending = false,
                            followersCount = corrected.coerceAtLeast(0),
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isFollowing = wasFollowing,
                            isFollowActionPending = false,
                            followersCount = baseCount,
                            statusMessage = error.message,
                        )
                    }
                },
            )
        }
    }

    fun loadNetworkList(userId: String, followers: Boolean) {
        val key = userId to followers
        val cached = networkListCache[key].orEmpty()
        _uiState.update {
            it.copy(
                networkProfiles = cached,
                networkTitle = if (followers) "Networks" else "Connected",
                isLoadingNetwork = cached.isEmpty(),
            )
        }
        viewModelScope.launch {
            repository.fetchNetworkProfiles(userId, followers).fold(
                onSuccess = { profiles ->
                    networkListCache[key] = profiles
                    _uiState.update {
                        it.copy(networkProfiles = profiles, isLoadingNetwork = false)
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(isLoadingNetwork = false, statusMessage = error.message ?: "Could not load this list.")
                    }
                },
            )
        }
    }

    fun blockUser(targetUserId: String) {
        viewModelScope.launch {
            repository.blockUser(targetUserId).fold(
                onSuccess = {
                    loadMyProfileAndSaved()
                    _uiState.update { it.copy(statusMessage = "Account blocked.") }
                },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } },
            )
        }
    }

    fun unblockUser(targetUserId: String) {
        viewModelScope.launch {
            repository.unblockUser(targetUserId).fold(
                onSuccess = {
                    loadMyProfileAndSaved()
                    _uiState.update { it.copy(statusMessage = "Account unblocked.") }
                },
                onFailure = { error -> _uiState.update { it.copy(statusMessage = error.message ?: "Could not unblock this account.") } },
            )
        }
    }

    fun muteUser(targetUserId: String) {
        viewModelScope.launch {
            repository.muteUser(targetUserId).onSuccess {
                _uiState.update { it.copy(statusMessage = "Account muted.") }
            }
        }
    }

    fun adjustPostCommentCount(postId: String, delta: Int) {
        _uiState.update { state ->
            state.copy(posts = state.posts.map { post ->
                if (post.id == postId) post.copy(commentsCount = (post.commentsCount + delta).coerceAtLeast(0)) else post
            })
        }
    }

    fun editPost(postId: String, newContent: String) {
        val clean = newContent.trim()
        if (clean.isBlank()) return
        viewModelScope.launch {
            repository.editPost(postId, clean).fold(
                onSuccess = { updated ->
                    _uiState.update { state ->
                        state.copy(
                            posts = state.posts.map { post -> if (post.id == postId) updated.copy(author = post.author) else post },
                            statusMessage = "Post updated.",
                        )
                    }
                },
                onFailure = { error -> _uiState.update { it.copy(statusMessage = error.message) } },
            )
        }
    }

    fun adjustPostLikeCount(postId: String, delta: Int) {
        _uiState.update { state ->
            state.copy(posts = state.posts.map { post ->
                if (post.id == postId) post.copy(likesCount = (post.likesCount + delta).coerceAtLeast(0)) else post
            })
        }
    }

    fun reportPost(postId: String, reason: String, details: String) {
        viewModelScope.launch {
            repository.submitReport("post", postId, reason, details).fold(
                onSuccess = { _uiState.update { it.copy(statusMessage = "Post reported for safety review.") } },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } },
            )
        }
    }

    fun reportProfile(targetUserId: String, reason: String, details: String) {
        viewModelScope.launch {
            repository.submitReport("profile", targetUserId, reason, details, targetUserId = targetUserId).fold(
                onSuccess = { _uiState.update { it.copy(statusMessage = "Profile reported for safety review.") } },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } },
            )
        }
    }

    fun updatePrivacySettings(isPrivate: Boolean, allowDmsFrom: String) {
        viewModelScope.launch {
            val uid = repository.sessionStore.currentSession().userId
            if (uid.isBlank()) return@launch
            repository.updateProfileFields(uid, mapOf("is_private" to isPrivate)).fold(
                onSuccess = { updated ->
                    repository.updateMessagePrivacy(allowDmsFrom).fold(
                        onSuccess = {
                            _uiState.update { it.copy(myProfile = updated, messagePrivacy = allowDmsFrom, statusMessage = "Privacy preferences saved.") }
                        },
                        onFailure = { err ->
                            _uiState.update { it.copy(myProfile = updated, statusMessage = err.message ?: "Message privacy could not be saved.") }
                        },
                    )
                },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } },
            )
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { repository.sessionStore.setThemeMode(mode) }
    }

    fun setLanguageCode(code: String) {
        viewModelScope.launch { repository.sessionStore.setLanguageCode(code) }
    }

    fun updateNotificationPrefs(likes: Boolean, comments: Boolean, messages: Boolean, communities: Boolean) {
        viewModelScope.launch {
            if (repository.sessionStore.currentSession().userId.isBlank()) {
                repository.sessionStore.updateNotificationPrefs(likes, comments, messages, communities)
                return@launch
            }
            repository.updateNotificationPreferences(likes, comments, messages, communities).fold(
                onSuccess = {
                    repository.sessionStore.updateNotificationPrefs(likes, comments, messages, communities)
                    _uiState.update { it.copy(statusMessage = "Notification preferences saved.") }
                },
                onFailure = {
                    _uiState.update { it.copy(statusMessage = "We couldn’t save your notification preferences. Please try again.") }
                },
            )
        }
    }

    fun loadModerationDashboard() {
        if (!AppConfig.isSupabaseConfigured) return
        _uiState.update {
            it.copy(
                isModerator = false,
                moderationReports = emptyList(),
                auditLogs = emptyList(),
                moderationAppeals = emptyList(),
                moderationMedia = emptyList(),
                isMonetizationAdmin = false,
                adminCreatorPayouts = emptyList(),
                isLoadingAdminCreatorPayouts = true,
                adminCreatorPayoutError = null,
                creatorPayoutAutomationStatus = null,
                adminCreatorPayoutBatches = emptyList(),
                selectedCreatorPayoutBatchId = null,
                selectedCreatorPayoutBatchItems = emptyList(),
                isLoadingCreatorPayoutBatchItems = false,
                isLoadingCreatorPayoutAutomation = true,
                creatorPayoutAutomationError = null,
            )
        }
        viewModelScope.launch {
            // The payout automation RPC independently checks the admin app_metadata claim
            // and active-account status. Moderation permissions never grant financial access.
            val automationStatus = repository.fetchCreatorPayoutAutomationStatus()
            val legacyQueue = repository.fetchAdminCreatorPayouts()
            automationStatus.fold(
                onSuccess = { status ->
                    val batches = repository.fetchCreatorPayoutBatches()
                    _uiState.update { state ->
                        state.copy(
                            isMonetizationAdmin = true,
                            creatorPayoutAutomationStatus = status,
                            adminCreatorPayoutBatches = batches.getOrDefault(emptyList()),
                            creatorPayoutAutomationError = batches.exceptionOrNull()?.message,
                            isLoadingCreatorPayoutAutomation = false,
                            adminCreatorPayouts = legacyQueue.getOrDefault(emptyList()),
                            isLoadingAdminCreatorPayouts = false,
                            adminCreatorPayoutError = null,
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isMonetizationAdmin = false,
                            creatorPayoutAutomationStatus = null,
                            adminCreatorPayoutBatches = emptyList(),
                            isLoadingCreatorPayoutAutomation = false,
                            creatorPayoutAutomationError = error.message ?: "Payout automation is unavailable.",
                            adminCreatorPayouts = emptyList(),
                            isLoadingAdminCreatorPayouts = false,
                            adminCreatorPayoutError = null,
                        )
                    }
                },
            )
            val canModerate = repository.currentUserCanModerate()
            if (!canModerate) return@launch
            val reports = repository.fetchModerationReports().getOrDefault(emptyList())
            val logs = repository.fetchAuditLogs().getOrDefault(emptyList())
            val appeals = repository.fetchModerationAppeals().getOrDefault(emptyList())
            val media = repository.fetchModerationMedia().getOrDefault(emptyList())
            _uiState.update {
                it.copy(
                    isModerator = true,
                    moderationReports = reports,
                    auditLogs = logs,
                    moderationAppeals = appeals,
                    moderationMedia = media,
                )
            }
        }
    }

    fun refreshCreatorPayoutAutomation() {
        val requestedAdminId = repository.sessionStore.currentSession().userId
        if (requestedAdminId.isBlank()) {
            _uiState.update { it.copy(isMonetizationAdmin = false, creatorPayoutAutomationError = "Sign in as an administrator.") }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingCreatorPayoutAutomation = true,
                    creatorPayoutAutomationError = null,
                    selectedCreatorPayoutBatchId = null,
                    selectedCreatorPayoutBatchItems = emptyList(),
                    isLoadingCreatorPayoutBatchItems = false,
                )
            }
            val status = repository.fetchCreatorPayoutAutomationStatus()
            val batches: Result<List<CreatorPayoutBatchDto>> = if (status.isSuccess) {
                repository.fetchCreatorPayoutBatches()
            } else {
                Result.failure(status.exceptionOrNull() ?: IllegalStateException("Not authorized"))
            }
            if (repository.sessionStore.currentSession().userId != requestedAdminId) return@launch
            status.fold(
                onSuccess = { value ->
                    _uiState.update {
                        it.copy(
                            isMonetizationAdmin = true,
                            creatorPayoutAutomationStatus = value,
                            adminCreatorPayoutBatches = batches.getOrDefault(emptyList()),
                            isLoadingCreatorPayoutAutomation = false,
                            creatorPayoutAutomationError = batches.exceptionOrNull()?.message,
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isMonetizationAdmin = false,
                            creatorPayoutAutomationStatus = null,
                            adminCreatorPayoutBatches = emptyList(),
                            isLoadingCreatorPayoutAutomation = false,
                            creatorPayoutAutomationError = error.message ?: "Payout automation could not be refreshed.",
                        )
                    }
                },
            )
        }
    }

    fun loadCreatorPayoutBatchItems(batchId: String) {
        val requestedAdminId = repository.sessionStore.currentSession().userId
        if (requestedAdminId.isBlank() || batchId.isBlank()) return
        _uiState.update {
            it.copy(
                selectedCreatorPayoutBatchId = batchId,
                selectedCreatorPayoutBatchItems = emptyList(),
                isLoadingCreatorPayoutBatchItems = true,
                creatorPayoutAutomationError = null,
            )
        }
        viewModelScope.launch {
            val result = repository.fetchCreatorPayoutBatchItems(batchId)
            if (repository.sessionStore.currentSession().userId != requestedAdminId) return@launch
            if (_uiState.value.selectedCreatorPayoutBatchId != batchId) return@launch
            result.fold(
                onSuccess = { items ->
                    _uiState.update {
                        it.copy(
                            selectedCreatorPayoutBatchItems = items,
                            isLoadingCreatorPayoutBatchItems = false,
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            selectedCreatorPayoutBatchItems = emptyList(),
                            isLoadingCreatorPayoutBatchItems = false,
                            creatorPayoutAutomationError = error.message ?: "Batch recipients could not be loaded.",
                        )
                    }
                },
            )
        }
    }

    fun saveCreatorPayoutAutomationConfig(
        enabled: Boolean,
        maxItemAmountMinor: Long,
        maxBatchAmountMinor: Long,
        maxBatchItems: Int,
    ) {
        if (!_uiState.value.isMonetizationAdmin) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSavingCreatorPayoutAutomation = true, creatorPayoutAutomationError = null) }
            repository.updateCreatorPayoutAutoApprovalConfig(
                enabled, maxItemAmountMinor, maxBatchAmountMinor, maxBatchItems,
            ).fold(
                onSuccess = {
                    _uiState.update { it.copy(isSavingCreatorPayoutAutomation = false, statusMessage = "Automatic payout approval settings saved.") }
                    refreshCreatorPayoutAutomation()
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isSavingCreatorPayoutAutomation = false,
                            creatorPayoutAutomationError = error.message ?: "Settings could not be saved.",
                        )
                    }
                },
            )
        }
    }

    fun approveHeldCreatorPayoutBatch(batchId: String) {
        if (!_uiState.value.isMonetizationAdmin) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSavingCreatorPayoutAutomation = true, creatorPayoutAutomationError = null) }
            repository.approveCreatorPayoutBatch(batchId).fold(
                onSuccess = {
                    _uiState.update { it.copy(isSavingCreatorPayoutAutomation = false, statusMessage = "Batch approved. No payment has been sent.") }
                    refreshCreatorPayoutAutomation()
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isSavingCreatorPayoutAutomation = false,
                            creatorPayoutAutomationError = error.message ?: "Batch could not be approved.",
                        )
                    }
                },
            )
        }
    }

    fun runGeminiModerationTest(
        mimeType: String,
        videoBase64: String,
        onComplete: (Result<String>) -> Unit,
    ) {
        if (!_uiState.value.isMonetizationAdmin) {
            onComplete(Result.failure(IllegalStateException("Only an authorized admin can run this test.")))
            return
        }
        viewModelScope.launch {
            onComplete(repository.runGeminiModerationTest(mimeType, videoBase64))
        }
    }

    fun refreshAdminCreatorPayouts() {
        val requestedAdminId = repository.sessionStore.currentSession().userId
        val generation = adminCreatorPayoutRequestGeneration.incrementAndGet()
        if (requestedAdminId.isBlank()) {
            _uiState.update {
                it.copy(
                    isMonetizationAdmin = false,
                    adminCreatorPayouts = emptyList(),
                    isLoadingAdminCreatorPayouts = false,
                    adminCreatorPayoutError = "Sign in as an administrator to view creator payouts.",
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingAdminCreatorPayouts = true, adminCreatorPayoutError = null) }
            repository.fetchAdminCreatorPayouts().fold(
                onSuccess = { rows ->
                    if (adminCreatorPayoutRequestGeneration.get() == generation &&
                        repository.sessionStore.currentSession().userId == requestedAdminId
                    ) {
                        _uiState.update {
                            it.copy(
                                isMonetizationAdmin = true,
                                adminCreatorPayouts = rows,
                                isLoadingAdminCreatorPayouts = false,
                                adminCreatorPayoutError = null,
                            )
                        }
                    }
                },
                onFailure = { error ->
                    if (adminCreatorPayoutRequestGeneration.get() == generation &&
                        repository.sessionStore.currentSession().userId == requestedAdminId
                    ) {
                        _uiState.update {
                            it.copy(
                                isLoadingAdminCreatorPayouts = false,
                                adminCreatorPayoutError = error.message ?: "Payout queue could not be refreshed.",
                            )
                        }
                    }
                },
            )
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun transitionAdminCreatorPayout(
        requestId: String,
        nextStatus: String,
        paymentReference: String?,
        onResult: (String?) -> Unit,
    ) {
        // Fail closed even if a legacy caller still invokes this method.
        val message = "UPI payouts are disabled. Manual payout changes and bank integrations are not supported."
        _uiState.update { it.copy(statusMessage = message) }
        onResult(message)
    }

    fun resolveMedia(mediaAssetId: String, approved: Boolean) {
        viewModelScope.launch {
            repository.resolveModerationMedia(mediaAssetId, approved).fold(
                onSuccess = {
                    loadModerationDashboard()
                    _uiState.update {
                        it.copy(statusMessage = if (approved) "Media approved and published." else "Media rejected.")
                    }
                },
                onFailure = { error ->
                    _uiState.update { it.copy(statusMessage = error.message ?: "Could not review this media.") }
                },
            )
        }
    }

    fun submitModerationAppeal(reason: String) {
        viewModelScope.launch {
            repository.submitModerationAppeal(reason).fold(
                onSuccess = { created ->
                    _uiState.update { state ->
                        state.copy(
                            moderationAppeals = listOf(created) + state.moderationAppeals,
                            statusMessage = "Appeal submitted for moderation review.",
                        )
                    }
                },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } },
            )
        }
    }

    fun resolveAppeal(appeal: ModerationAppealDto, approved: Boolean, note: String = "") {
        viewModelScope.launch {
            repository.resolveModerationAppeal(
                appealId = appeal.id,
                enforcementUserId = appeal.enforcementUserId,
                approved = approved,
                moderatorNote = note,
            ).fold(
                onSuccess = {
                    loadModerationDashboard()
                    _uiState.update {
                        it.copy(statusMessage = if (approved) "Appeal approved and account restored." else "Appeal declined.")
                    }
                },
                onFailure = { error ->
                    _uiState.update { it.copy(statusMessage = error.message ?: "Could not update this appeal.") }
                },
            )
        }
    }

    fun resolveReport(reportId: String, status: String) {
        viewModelScope.launch {
            repository.updateReportStatus(reportId, status).fold(
                onSuccess = {
                    loadModerationDashboard()
                    _uiState.update { it.copy(statusMessage = "Report updated to $status.") }
                },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } },
            )
        }
    }

    fun signOut() {
        viewModelScope.launch {
            repository.signOut()
            clearPrivateState()
        }
    }

    fun deleteAccount() {
        viewModelScope.launch {
            repository.requestAccountDeletion().fold(
                onSuccess = { _uiState.update { it.copy(statusMessage = "Account deletion requested.") } },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } },
            )
        }
    }

    fun clearStatus() {
        _uiState.update { it.copy(statusMessage = null) }
    }
}
