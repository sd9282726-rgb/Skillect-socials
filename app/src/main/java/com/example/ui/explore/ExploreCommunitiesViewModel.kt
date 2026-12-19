package com.example.ui.explore

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.config.AppConfig
import com.example.core.network.CommunityDto
import com.example.core.network.CommunityMemberDto
import com.example.core.network.CreateProjectRequest
import com.example.core.network.PostDto
import com.example.core.network.ProfileDto
import com.example.core.network.ProjectDto
import com.example.core.network.SkillDto
import com.example.data.repository.SkillectRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ExploreFilter { ALL, PEOPLE, POSTS, HASHTAGS, COMMUNITIES, PROJECTS, SKILLS }
enum class ExploreSort { TRENDING, LATEST }

data class ExploreUiState(
    val query: String = "",
    val filter: ExploreFilter = ExploreFilter.ALL,
    val sort: ExploreSort = ExploreSort.TRENDING,
    val selectedCategory: String = "All",
    val people: List<ProfileDto> = emptyList(),
    val posts: List<PostDto> = emptyList(),
    val communities: List<CommunityDto> = emptyList(),
    val projects: List<ProjectDto> = emptyList(),
    val skills: List<SkillDto> = emptyList(),
    val joinedCommunityIds: Set<String> = emptySet(),
    val pendingCommunityIds: Set<String> = emptySet(),
    val communityActionsInProgress: Set<String> = emptySet(),
    val isCreatingCommunity: Boolean = false,
    val selectedCommunity: CommunityDto? = null,
    val selectedCommunityId: String? = null,
    val communityMembers: List<CommunityMemberDto> = emptyList(),
    val communityPosts: List<PostDto> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
)

class ExploreCommunitiesViewModel(
    private val repository: SkillectRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ExploreUiState())
    val uiState: StateFlow<ExploreUiState> = _uiState.asStateFlow()
    private var searchJob: Job? = null
    private var exploreJob: Job? = null
    private var communityDetailJob: Job? = null

    init {
        refreshExplore()
    }

    fun updateQuery(q: String) {
        _uiState.update { it.copy(query = q) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            // Debounce typing so Explore searches once the user pauses, not on every keystroke.
            delay(150L)
            refreshExplore()
        }
    }

    fun setFilter(filter: ExploreFilter) {
        searchJob?.cancel()
        _uiState.update { it.copy(filter = filter) }
        refreshExplore()
    }

    fun setSort(sort: ExploreSort) {
        searchJob?.cancel()
        _uiState.update { it.copy(sort = sort) }
        refreshExplore()
    }

    fun searchNow() {
        searchJob?.cancel()
        refreshExplore()
    }

    fun selectCategory(category: String) {
        searchJob?.cancel()
        _uiState.update { it.copy(selectedCategory = category) }
        // Use the same cancellable refresh pipeline as Explore search so an older
        // category request cannot overwrite a newer selection.
        refreshExplore()
    }

    fun refreshExplore() {
        if (!AppConfig.isSupabaseConfigured) return
        val state = _uiState.value
        val sortParam = if (state.sort == ExploreSort.TRENDING) "likes_count.desc,created_at.desc" else "created_at.desc"
        val needsPeople = state.filter == ExploreFilter.ALL || state.filter == ExploreFilter.PEOPLE
        val needsPosts = state.filter in setOf(ExploreFilter.ALL, ExploreFilter.POSTS, ExploreFilter.HASHTAGS)
        val needsCommunities = state.filter == ExploreFilter.ALL || state.filter == ExploreFilter.COMMUNITIES
        val needsProjects = state.filter == ExploreFilter.ALL || state.filter == ExploreFilter.PROJECTS
        val needsSkills = state.filter == ExploreFilter.ALL || state.filter == ExploreFilter.SKILLS

        exploreJob?.cancel()
        exploreJob = viewModelScope.launch {
            val currentUserId = repository.sessionStore.currentSession().userId
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            coroutineScope {
                val peopleTask = if (needsPeople) async { repository.searchProfiles(state.query) } else null
                val postsTask = if (needsPosts) async { repository.searchPosts(state.query, sortParam) } else null
                val communitiesTask = if (needsCommunities) {
                    async { repository.fetchCommunities(state.selectedCategory, state.query) }
                } else null
                val projectsTask = if (needsProjects) async { repository.fetchProjects() } else null
                val skillsTask = if (needsSkills) async { repository.fetchSkills() } else null
                val joinedTask = if (needsCommunities) async { repository.fetchMyJoinedCommunityIds() } else null
                val pendingTask = if (needsCommunities) async { repository.fetchMyPendingCommunityIds() } else null

                val peopleRes = peopleTask?.await()
                val postsRes = postsTask?.await()
                val communitiesRes = communitiesTask?.await()
                val projectsRes = projectsTask?.await()
                val skillsRes = skillsTask?.await()
                val joinedRes = joinedTask?.await()
                val pendingRes = pendingTask?.await()

                _uiState.update {
                    it.copy(
                        people = peopleRes?.getOrDefault(emptyList()).orEmpty().filterNot { person -> person.id == currentUserId },
                        posts = postsRes?.getOrDefault(emptyList()).orEmpty(),
                        communities = communitiesRes?.getOrDefault(emptyList()).orEmpty(),
                        projects = projectsRes?.getOrDefault(emptyList()).orEmpty(),
                        skills = skillsRes?.getOrDefault(emptyList()).orEmpty(),
                        // Preserve membership state when the active Explore filter does not fetch communities.
                        // Also retain the last known state on transient fetch errors instead of hiding member actions.
                        joinedCommunityIds = joinedRes?.getOrNull() ?: it.joinedCommunityIds,
                        pendingCommunityIds = pendingRes?.getOrNull() ?: it.pendingCommunityIds,
                        isLoading = false,
                        errorMessage = listOfNotNull(
                            peopleRes?.exceptionOrNull()?.message,
                            postsRes?.exceptionOrNull()?.message,
                            communitiesRes?.exceptionOrNull()?.message,
                            projectsRes?.exceptionOrNull()?.message,
                            skillsRes?.exceptionOrNull()?.message,
                            joinedRes?.exceptionOrNull()?.message,
                            pendingRes?.exceptionOrNull()?.message,
                        ).firstOrNull(),
                    )
                }
            }
        }
    }

    fun clearPrivateState() {
        searchJob?.cancel()
        exploreJob?.cancel()
        communityDetailJob?.cancel()
        searchJob = null
        exploreJob = null
        communityDetailJob = null
        _uiState.update {
            it.copy(
                joinedCommunityIds = emptySet(),
                pendingCommunityIds = emptySet(),
                communityActionsInProgress = emptySet(),
                isCreatingCommunity = false,
                isLoading = false,
                selectedCommunity = null,
                selectedCommunityId = null,
                communityMembers = emptyList(),
                communityPosts = emptyList(),
                statusMessage = null,
            )
        }
    }

    fun refreshCommunitiesOnly() {
        if (!AppConfig.isSupabaseConfigured) return
        val state = _uiState.value
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            repository.fetchCommunities(state.selectedCategory, state.query).fold(
                onSuccess = { list -> _uiState.update { it.copy(communities = list, isLoading = false) } },
                onFailure = { err -> _uiState.update { it.copy(isLoading = false, errorMessage = err.message) } },
            )
        }
    }

    fun createCommunity(
        name: String,
        description: String,
        category: String,
        isPrivate: Boolean,
        onComplete: (Boolean) -> Unit = {},
    ) {
        if (_uiState.value.isCreatingCommunity) return
        _uiState.update { it.copy(isCreatingCommunity = true, statusMessage = null) }
        viewModelScope.launch {
            repository.createCommunity(name, description, category, isPrivate).fold(
                onSuccess = { created ->
                    _uiState.update { state ->
                        state.copy(
                            communities = listOf(created) + state.communities,
                            joinedCommunityIds = state.joinedCommunityIds + created.id,
                            isCreatingCommunity = false,
                            statusMessage = "Community '${created.name}' created.",
                        )
                    }
                    onComplete(true)
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(isCreatingCommunity = false, statusMessage = err.message)
                    }
                    onComplete(false)
                    refreshExplore()
                },
            )
        }
    }

    fun toggleJoinCommunity(communityId: String) {
        val initial = _uiState.value
        if (communityId in initial.communityActionsInProgress) return
        val joined = communityId in initial.joinedCommunityIds
        val community = initial.selectedCommunity?.takeIf { it.id == communityId }
            ?: initial.communities.firstOrNull { it.id == communityId }
        if (!joined && community?.isPrivate == true) {
            _uiState.update {
                it.copy(statusMessage = "This is a private community. Ask an owner or moderator for access.")
            }
            return
        }
        _uiState.update {
            it.copy(communityActionsInProgress = it.communityActionsInProgress + communityId)
        }
        viewModelScope.launch {
            val res = if (joined) repository.leaveCommunity(communityId) else repository.joinCommunity(communityId)
            res.fold(
                onSuccess = {
                    _uiState.update { state ->
                        val updated = state.joinedCommunityIds.toMutableSet()
                        if (joined) updated.remove(communityId) else updated.add(communityId)
                        val memberDelta = if (joined) -1 else 1
                        val updatedCommunities = state.communities.map { community ->
                            if (community.id == communityId) {
                                community.copy(membersCount = (community.membersCount + memberDelta).coerceAtLeast(0))
                            } else community
                        }
                        val updatedSelected = state.selectedCommunity?.let { community ->
                            if (community.id == communityId) {
                                community.copy(membersCount = (community.membersCount + memberDelta).coerceAtLeast(0))
                            } else community
                        }
                        state.copy(
                            joinedCommunityIds = updated,
                            communities = updatedCommunities,
                            selectedCommunity = updatedSelected,
                            communityActionsInProgress = state.communityActionsInProgress - communityId,
                            statusMessage = if (joined) "Left community." else "Joined community.",
                        )
                    }
                    // Refresh the member list and authoritative community details after the action.
                    openCommunityDetail(communityId)
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            communityActionsInProgress = it.communityActionsInProgress - communityId,
                            statusMessage = err.message,
                        )
                    }
                },
            )
        }
    }

    fun requestCommunityJoin(communityId: String) {
        val initial = _uiState.value
        if (communityId in initial.communityActionsInProgress || communityId in initial.pendingCommunityIds) return
        val community = initial.communities.firstOrNull { it.id == communityId }
            ?: initial.selectedCommunity?.takeIf { it.id == communityId }
        if (community?.isPrivate != true) {
            _uiState.update { it.copy(statusMessage = "This community does not require a private access request.") }
            return
        }
        _uiState.update {
            it.copy(communityActionsInProgress = it.communityActionsInProgress + communityId, statusMessage = null)
        }
        viewModelScope.launch {
            repository.requestCommunityJoin(communityId).fold(
                onSuccess = {
                    _uiState.update { state ->
                        state.copy(
                            pendingCommunityIds = state.pendingCommunityIds + communityId,
                            communityActionsInProgress = state.communityActionsInProgress - communityId,
                            statusMessage = "Your request has been sent to the community owners.",
                        )
                    }
                    openCommunityDetail(communityId)
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            communityActionsInProgress = it.communityActionsInProgress - communityId,
                            statusMessage = err.message,
                        )
                    }
                },
            )
        }
    }

    fun reviewCommunityJoinRequest(communityId: String, userId: String, approve: Boolean) {
        if (communityId in _uiState.value.communityActionsInProgress) return
        _uiState.update {
            it.copy(communityActionsInProgress = it.communityActionsInProgress + communityId, statusMessage = null)
        }
        viewModelScope.launch {
            val result = if (approve) {
                repository.approveCommunityJoinRequest(communityId, userId)
            } else {
                repository.rejectCommunityJoinRequest(communityId, userId)
            }
            result.fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(
                            communityActionsInProgress = it.communityActionsInProgress - communityId,
                            statusMessage = if (approve) "Join request approved." else "Join request declined.",
                        )
                    }
                    openCommunityDetail(communityId)
                    refreshExplore()
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            communityActionsInProgress = it.communityActionsInProgress - communityId,
                            statusMessage = err.message,
                        )
                    }
                },
            )
        }
    }

    fun openCommunityDetail(communityId: String) {
        communityDetailJob?.cancel()
        val found = _uiState.value.communities.firstOrNull { it.id == communityId }
            ?: _uiState.value.selectedCommunity?.takeIf { it.id == communityId }
        _uiState.update {
            it.copy(
                selectedCommunity = found,
                selectedCommunityId = communityId,
                communityMembers = emptyList(),
                communityPosts = emptyList(),
                isLoading = AppConfig.isSupabaseConfigured,
                errorMessage = null,
            )
        }
        if (!AppConfig.isSupabaseConfigured) return
        communityDetailJob = viewModelScope.launch {
            val communitiesResult = repository.fetchCommunities()
            val membersResult = repository.fetchCommunityMembers(communityId)
            val postsResult = repository.fetchCommunityPosts(communityId)
            val latestCommunity = communitiesResult.getOrNull()?.firstOrNull { it.id == communityId } ?: found
            // Ignore late responses if the user has already opened a different community.
            _uiState.update { state ->
                if (state.selectedCommunityId != communityId) state
                else state.copy(
                    selectedCommunity = latestCommunity,
                    communities = communitiesResult.getOrNull()?.let { latest ->
                        latest + state.communities.filterNot { old -> latest.any { it.id == old.id } }
                    } ?: state.communities,
                    communityMembers = membersResult.getOrDefault(emptyList()),
                    communityPosts = postsResult.getOrDefault(emptyList()),
                    isLoading = false,
                    errorMessage = membersResult.exceptionOrNull()?.message
                        ?: postsResult.exceptionOrNull()?.message
                        ?: state.errorMessage,
                )
            }
        }
    }

    fun createProject(title: String, description: String, category: String, skillsCsv: String) {
        viewModelScope.launch {
            val uid = repository.sessionStore.currentSession().userId
            if (uid.isBlank()) {
                _uiState.update { it.copy(statusMessage = "Sign in to showcase a project.") }
                return@launch
            }
            val skills = skillsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }
            repository.createProject(
                CreateProjectRequest(
                    ownerId = uid,
                    title = title.trim(),
                    description = description.trim(),
                    category = category,
                    skillsUsed = skills,
                ),
            ).fold(
                onSuccess = { created ->
                    _uiState.update { state ->
                        state.copy(
                            projects = listOf(created) + state.projects,
                            statusMessage = "Project '${created.title}' published.",
                        )
                    }
                },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } },
            )
        }
    }

    fun clearStatus() {
        _uiState.update { it.copy(statusMessage = null) }
    }
}
