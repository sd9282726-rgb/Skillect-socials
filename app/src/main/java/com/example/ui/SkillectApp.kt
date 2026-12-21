package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddBox
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.rounded.AddBox
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.AppContainer
import com.example.SkillectAds
import com.example.core.config.ThemeMode
import com.example.core.designsystem.SkillectBrandBadge
import com.example.core.designsystem.SkillectSnackbarPill
import com.example.core.designsystem.SkillectTheme
import com.example.ui.auth.AuthMode
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.AuthViewModel
import com.example.ui.auth.OnboardingScreen
import com.example.ui.communities.CommunitiesScreen
import com.example.ui.communities.CommunityDetailScreen
import com.example.ui.composer.ComposerScreen
import com.example.ui.explore.ExploreCommunitiesViewModel
import com.example.ui.explore.ExploreScreen
import com.example.ui.feed.FeedScreen
import com.example.ui.feed.FeedViewModel
import com.example.ui.feed.ShortsScreen
import com.example.ui.messages.ChatDetailScreen
import com.example.ui.messages.MessagesInboxScreen
import com.example.ui.messages.MessagesNotificationsViewModel
import com.example.ui.navigation.SkillectRoute
import com.example.ui.notifications.NotificationsScreen
import com.example.ui.profile.ProfileScreen
import com.example.ui.profile.ProfileSettingsViewModel
import com.example.ui.settings.ModerationAdminScreen
import com.example.ui.settings.SettingsScreen

private data class TopNavItem(
    val route: SkillectRoute,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String,
)

private class SkillectViewModelFactory(
    private val container: AppContainer,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return when {
            modelClass.isAssignableFrom(AuthViewModel::class.java) -> AuthViewModel(container.repository) as T
            modelClass.isAssignableFrom(FeedViewModel::class.java) -> FeedViewModel(container.repository) as T
            modelClass.isAssignableFrom(ExploreCommunitiesViewModel::class.java) -> ExploreCommunitiesViewModel(container.repository) as T
            modelClass.isAssignableFrom(MessagesNotificationsViewModel::class.java) -> MessagesNotificationsViewModel(container.repository) as T
            modelClass.isAssignableFrom(ProfileSettingsViewModel::class.java) -> ProfileSettingsViewModel(container.repository) as T
            else -> throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}

@Composable
fun SkillectApp(
    container: AppContainer,
    deepLinkType: String? = null,
    deepLinkEntityId: String? = null,
    deepLinkEntityType: String? = null,
    onNotificationDeepLinkConsumed: () -> Unit = {},
    authDeepLinkUri: String? = null,
    onAuthDeepLinkConsumed: () -> Unit = {},
) {
    val factory = remember(container) { SkillectViewModelFactory(container) }
    val authVm: AuthViewModel = viewModel(factory = factory)
    val feedVm: FeedViewModel = viewModel(factory = factory)
    val exploreVm: ExploreCommunitiesViewModel = viewModel(factory = factory)
    val msgVm: MessagesNotificationsViewModel = viewModel(factory = factory)
    val profileVm: ProfileSettingsViewModel = viewModel(factory = factory)

    val authState by authVm.uiState.collectAsStateWithLifecycle()
    val feedState by feedVm.uiState.collectAsStateWithLifecycle()
    val exploreState by exploreVm.uiState.collectAsStateWithLifecycle()
    val msgState by msgVm.uiState.collectAsStateWithLifecycle()
    val profileState by profileVm.uiState.collectAsStateWithLifecycle()
    val adsCanRequest by SkillectAds.canRequestAds.collectAsStateWithLifecycle()
    val adsSdkReady by SkillectAds.adsSdkReady.collectAsStateWithLifecycle()
    val adsContext = LocalContext.current

    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingComposerSnackbar by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pendingComposerSnackbar) {
        val message = pendingComposerSnackbar
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            pendingComposerSnackbar = null
        }
    }

    val currentUserId = if (authState.isAuthenticated) {
        authState.currentProfile?.id ?: profileState.myProfile?.id ?: ""
    } else {
        ""
    }

    val isAdultForAds = currentUserId.isNotBlank() &&
        ((authState.currentProfile ?: profileState.myProfile)?.birthDate?.let { com.example.core.config.AppConfig.calculateAgeYears(it) } ?: 0) >= 18
    val showFeedAds = isAdultForAds && adsCanRequest && adsSdkReady

    LaunchedEffect(isAdultForAds) {
        if (isAdultForAds) SkillectAds.requestConsent(adsContext)
        else SkillectAds.clearAdEligibility()
    }

    // Re-register the current device after a persisted session is restored.
    // Sign-in callbacks alone miss returning users who never sign out.
    LaunchedEffect(currentUserId) {
        if (currentUserId.isNotBlank()) {
            container.repository.syncTelemetryAndPushToken(currentUserId)
        }
    }

    var previousUserId by remember { mutableStateOf<String?>(null) }

    val requireAuth: (Boolean, String) -> Unit = remember(authVm) {
        { createAccount, reason ->
            authVm.openAuthPrompt(
                mode = if (createAccount) AuthMode.SIGN_UP else AuthMode.SIGN_IN,
                reason = reason,
            )
        }
    }

    // Handle password-recovery deep link URIs (skillect://auth-callback#...)
    LaunchedEffect(authDeepLinkUri) {
        if (!authDeepLinkUri.isNullOrBlank()) {
            authVm.handleDeepLinkUri(authDeepLinkUri)
            onAuthDeepLinkConsumed()
        }
    }

    // Smooth Guest <-> Account transitions without restarting the app
    LaunchedEffect(currentUserId, authState.isAuthenticated, authState.isRestoringSession) {
        if (authState.isRestoringSession) return@LaunchedEffect
        if (previousUserId == null) {
            previousUserId = currentUserId
            // Load the feed once after the initial session has been restored.
            feedVm.refreshAll()
            if (currentUserId.isNotBlank()) {
                exploreVm.refreshExplore()
                msgVm.refreshInbox()
                msgVm.refreshNotifications()
                profileVm.loadMyProfileAndSaved()
            }
            return@LaunchedEffect
        }
        if (previousUserId != currentUserId) {
            previousUserId = currentUserId
            feedVm.cancelCreatorAnalyticsForOtherViewers(currentUserId)
            profileVm.clearCreatorAnalyticsForAccountChange()
            // Refresh the public feed for both sign-in and sign-out transitions.
            feedVm.refreshAll()
            if (currentUserId.isNotBlank()) {
                exploreVm.refreshExplore()
                msgVm.refreshInbox()
                msgVm.refreshNotifications()
                profileVm.loadMyProfileAndSaved()
            } else {
                msgVm.clearPrivateState()
                profileVm.clearPrivateState()
                exploreVm.clearPrivateState()
                feedVm.clearUserSpecificState(currentUserId)
            }
        }
    }

    // Aggregate snackbars cleanly
    val activeSnackbar = feedState.snackbarMessage
        ?: exploreState.statusMessage
        ?: msgState.statusMessage
        ?: profileState.statusMessage

    LaunchedEffect(activeSnackbar) {
        if (!activeSnackbar.isNullOrBlank()) {
            snackbarHostState.showSnackbar(activeSnackbar)
            feedVm.clearSnackbar()
            exploreVm.clearStatus()
            msgVm.clearStatus()
            profileVm.clearStatus()
        }
    }

    LaunchedEffect(deepLinkType, deepLinkEntityId, deepLinkEntityType, authState.isAuthenticated, authState.isRestoringSession) {
        if (!authState.isRestoringSession && deepLinkType != null) {
            if (deepLinkType == "post" && !deepLinkEntityId.isNullOrBlank()) {
                feedVm.openSharedPost(deepLinkEntityId)
                navController.navigate(SkillectRoute.Feed) { launchSingleTop = true }
                onNotificationDeepLinkConsumed()
            } else if (!authState.isAuthenticated) {
                authVm.openAuthPrompt(AuthMode.SIGN_IN, "Sign in to view notifications and private messages.")
            } else {
                when {
                    (deepLinkEntityType == "community" || deepLinkType == "community") && !deepLinkEntityId.isNullOrBlank() ->
                        navController.navigate(SkillectRoute.CommunityDetail(deepLinkEntityId))
                    (deepLinkEntityType == "conversation" || deepLinkType == "message") && !deepLinkEntityId.isNullOrBlank() ->
                        navController.navigate(SkillectRoute.ChatDetail(deepLinkEntityId))
                    (deepLinkEntityType == "profile" || deepLinkType == "profile") && !deepLinkEntityId.isNullOrBlank() ->
                        navController.navigate(SkillectRoute.Profile(deepLinkEntityId))
                    else -> navController.navigate(SkillectRoute.Notifications)
                }
                onNotificationDeepLinkConsumed()
            }
        }
    }

    val isDarkActive = when (profileState.preferences.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val toggleTheme: () -> Unit = {
        profileVm.setThemeMode(if (isDarkActive) ThemeMode.LIGHT else ThemeMode.DARK)
    }

    SkillectTheme(themeMode = profileState.preferences.themeMode) {
        // Never render guest/sign-in UI until the persisted session has been read.
        // The branded holding frame prevents a returning member seeing Sign in before their account.
        if (authState.isRestoringSession) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .testTag("session_restore_splash"),
                contentAlignment = Alignment.Center,
            ) {
                SkillectBrandBadge(size = 76.dp)
            }
            return@SkillectTheme
        }

        if (authState.isAuthenticated && authState.needsOnboarding) {
            OnboardingScreen(
                uiState = authState,
                viewModel = authVm,
                mediaUploadManager = container.mediaUploadManager,
                isDarkMode = isDarkActive,
                onToggleTheme = toggleTheme,
            )
            return@SkillectTheme
        }

        if (authState.authSheetOpen) {
            BackHandler { authVm.closeAuthPrompt() }
            AuthScreen(
                uiState = authState,
                viewModel = authVm,
                onContinueGuestExplorer = { authVm.closeAuthPrompt() },
                isDarkMode = isDarkActive,
                onToggleTheme = toggleTheme,
            )
            return@SkillectTheme
        }

        val navItems = listOf(
            TopNavItem(SkillectRoute.Feed, "Feed", Icons.Rounded.Home, Icons.Outlined.Home, "nav_feed"),
            TopNavItem(SkillectRoute.Explore, "Explore", Icons.Rounded.Explore, Icons.Outlined.Explore, "nav_explore"),
            TopNavItem(SkillectRoute.Composer(), "Create", Icons.Rounded.AddBox, Icons.Outlined.AddBox, "nav_create"),
            TopNavItem(SkillectRoute.Messages, "Messages", Icons.Rounded.ChatBubble, Icons.Outlined.ChatBubbleOutline, "nav_messages"),
            TopNavItem(SkillectRoute.Profile(), "Profile", Icons.Rounded.Person, Icons.Outlined.PersonOutline, "nav_profile"),
        )

        val onSelectNavItem: (TopNavItem) -> Unit = { item ->
            if (item.route is SkillectRoute.Composer && currentUserId.isBlank()) {
                authVm.openAuthPrompt(
                    mode = AuthMode.SIGN_UP,
                    reason = "Create an account or sign in to publish posts and short videos.",
                )
            } else {
                navController.navigate(item.route) {
                    launchSingleTop = true
                }
            }
        }

        val backStackEntry by navController.currentBackStackEntryAsState()
        val dest = backStackEntry?.destination
        val showChrome = dest?.hasRoute<SkillectRoute.Shorts>() != true &&
            dest?.hasRoute<SkillectRoute.ChatDetail>() != true &&
            dest?.hasRoute<SkillectRoute.Composer>() != true

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isWide = maxWidth >= 600.dp

            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = {
                    SnackbarHost(hostState = snackbarHostState) { data ->
                        SkillectSnackbarPill(data = data)
                    }
                },
                bottomBar = {
                    if (showChrome && !isWide) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.background,
                                tonalElevation = 0.dp,
                                modifier = Modifier.navigationBarsPadding(),
                            ) {
                                navItems.forEach { item ->
                                    val selected = dest?.hasRoute(item.route::class) == true
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = { onSelectNavItem(item) },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.primary,
                                            selectedTextColor = MaterialTheme.colorScheme.primary,
                                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            indicatorColor = Color.Transparent,
                                        ),
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                                contentDescription = item.label,
                                                modifier = Modifier.size(24.dp),
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = item.label,
                                                style = MaterialTheme.typography.labelSmall,
                                            )
                                        },
                                        alwaysShowLabel = true,
                                        modifier = Modifier.testTag(item.tag),
                                    )
                                }
                            }
                        }
                    }
                },
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    if (showChrome && isWide) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.background,
                            header = {
                                SkillectBrandBadge(
                                    size = 36.dp,
                                    modifier = Modifier.padding(vertical = 12.dp),
                                )
                            },
                            modifier = Modifier
                                .fillMaxHeight()
                                .statusBarsPadding()
                                .navigationBarsPadding(),
                        ) {
                            navItems.forEach { item ->
                                val selected = dest?.hasRoute(item.route::class) == true
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { onSelectNavItem(item) },
                                    colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                                    ),
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                            contentDescription = item.label,
                                        )
                                    },
                                    label = { Text(item.label) },
                                    modifier = Modifier.testTag(item.tag),
                                )
                            }
                        }
                        VerticalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }

                    val contentModifier = if (dest?.hasRoute<SkillectRoute.Shorts>() == true) {
                        Modifier.fillMaxSize()
                    } else {
                        Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                    }

                    Box(modifier = contentModifier) {
                        NavHost(
                            navController = navController,
                            startDestination = SkillectRoute.Feed,
                            enterTransition = { EnterTransition.None },
                            exitTransition = { ExitTransition.None },
                        ) {
                            composable<SkillectRoute.Feed> {
                                FeedScreen(
                                    uiState = feedState,
                                    currentUserId = currentUserId,
                                    showAds = showFeedAds,
                                    unreadNotificationCount = msgState.unreadNotificationsCount,
                                    viewModel = feedVm,
                                    isDarkMode = isDarkActive,
                                    onToggleTheme = toggleTheme,
                                    onOpenShorts = { navController.navigate(SkillectRoute.Shorts) },
                                    onOpenCommunities = { navController.navigate(SkillectRoute.Communities) },
                                    onOpenNotifications = { navController.navigate(SkillectRoute.Notifications) },
                                    onOpenSettings = { navController.navigate(SkillectRoute.Settings) },
                                    onOpenComposer = {
                                        if (currentUserId.isBlank()) {
                                            requireAuth(true, "Create an account or sign in to publish posts.")
                                        } else {
                                            navController.navigate(SkillectRoute.Composer())
                                        }
                                    },
                                    onOpenProfile = { uid -> navController.navigate(SkillectRoute.Profile(uid)) },
                                    onSearchHashtag = { tag ->
                                        exploreVm.updateQuery(tag)
                                        exploreVm.refreshExplore()
                                        navController.navigate(SkillectRoute.Explore)
                                    },
                                    onRequireAuth = requireAuth,
                                    onEligiblePostView = { postId, visibleTimeMs ->
                                        feedVm.recordEligiblePostView(currentUserId, postId, visibleTimeMs)
                                    },
                                )
                            }

                            composable<SkillectRoute.Shorts> {
                                ShortsScreen(
                                    uiState = feedState,
                                    currentUserId = currentUserId,
                                    showAds = showFeedAds,
                                    viewModel = feedVm,
                                    onBack = { navController.popBackStack() },
                                    onOpenProfile = { uid -> navController.navigate(SkillectRoute.Profile(uid)) },
                                    onOpenComposer = {
                                        if (currentUserId.isBlank()) {
                                            requireAuth(true, "Create an account or sign in to upload short videos.")
                                        } else {
                                            navController.navigate(SkillectRoute.Composer())
                                        }
                                    },
                                    onRequireAuth = requireAuth,
                                    onEligibleShortView = { viewerId, postId, watchTimeMs ->
                                        feedVm.recordEligibleShortView(viewerId, postId, watchTimeMs)
                                    },
                                )
                            }

                            composable<SkillectRoute.Explore> {
                                ExploreScreen(
                                    uiState = exploreState,
                                    viewModel = exploreVm,
                                    onOpenProfile = { uid -> navController.navigate(SkillectRoute.Profile(uid)) },
                                    onOpenCommunity = { cid -> navController.navigate(SkillectRoute.CommunityDetail(cid)) },
                                )
                            }

                            composable<SkillectRoute.Composer> { backStack ->
                                val route = backStack.toRoute<SkillectRoute.Composer>()
                                ComposerScreen(
                                    currentUserId = currentUserId,
                                    currentUserAvatarUrl = profileState.myProfile?.avatarUrl ?: authState.currentProfile?.avatarUrl,
                                    communityId = route.communityId,
                                    repository = container.repository,
                                    mediaUploadManager = container.mediaUploadManager,
                                    onPostCreated = { successMessage ->
                                        feedVm.refreshFeed(reset = true)
                                        pendingComposerSnackbar = successMessage
                                        navController.popBackStack()
                                    },
                                    onBack = { navController.popBackStack() },
                                )
                            }

                            composable<SkillectRoute.Communities> {
                                CommunitiesScreen(
                                    uiState = exploreState,
                                    currentUserId = currentUserId,
                                    viewModel = exploreVm,
                                    onOpenCommunity = { cid -> navController.navigate(SkillectRoute.CommunityDetail(cid)) },
                                    onBack = { navController.popBackStack() },
                                    onRequireAuth = requireAuth,
                                )
                            }

                            composable<SkillectRoute.CommunityDetail> { backStack ->
                                val route = backStack.toRoute<SkillectRoute.CommunityDetail>()
                                CommunityDetailScreen(
                                    communityId = route.communityId,
                                    currentUserId = currentUserId,
                                    uiState = exploreState,
                                    viewModel = exploreVm,
                                    onCreateCommunityPost = { cid ->
                                        if (currentUserId.isBlank()) {
                                            requireAuth(true, "Create an account or sign in to post in communities.")
                                        } else {
                                            navController.navigate(SkillectRoute.Composer(cid))
                                        }
                                    },
                                    onOpenProfile = { uid -> navController.navigate(SkillectRoute.Profile(uid)) },
                                    onBack = { navController.popBackStack() },
                                    onRequireAuth = requireAuth,
                                )
                            }

                            composable<SkillectRoute.Messages> {
                                MessagesInboxScreen(
                                    uiState = msgState,
                                    currentUserId = currentUserId,
                                    viewModel = msgVm,
                                    onOpenConversation = { cid, peerName ->
                                        navController.navigate(SkillectRoute.ChatDetail(cid, peerName))
                                    },
                                    onRequireAuth = requireAuth,
                                )
                            }

                            composable<SkillectRoute.ChatDetail> { backStack ->
                                val route = backStack.toRoute<SkillectRoute.ChatDetail>()
                                ChatDetailScreen(
                                    conversationId = route.conversationId,
                                    peerName = route.peerName,
                                    currentUserId = currentUserId,
                                    uiState = msgState,
                                    viewModel = msgVm,
                                    onBack = { navController.popBackStack() },
                                )
                            }

                            composable<SkillectRoute.Notifications> {
                                NotificationsScreen(
                                    uiState = msgState,
                                    currentUserId = currentUserId,
                                    viewModel = msgVm,
                                    onBack = { navController.popBackStack() },
                                    onOpenProfile = { uid -> navController.navigate(SkillectRoute.Profile(uid)) },
                                    onOpenPost = { postId ->
                                        feedVm.openSharedPost(postId)
                                        navController.navigate(SkillectRoute.Feed) { launchSingleTop = true }
                                    },
                                    onOpenCommunity = { communityId -> navController.navigate(SkillectRoute.CommunityDetail(communityId)) },
                                    onOpenConversation = { conversationId -> navController.navigate(SkillectRoute.ChatDetail(conversationId)) },
                                    onOpenMessageRequests = { navController.navigate(SkillectRoute.Messages) { launchSingleTop = true } },
                                    onRequireAuth = requireAuth,
                                )
                            }

                            composable<SkillectRoute.Profile> { backStack ->
                                val route = backStack.toRoute<SkillectRoute.Profile>()
                                ProfileScreen(
                                    targetUserId = route.userId,
                                    currentUserId = currentUserId,
                                    uiState = profileState,
                                    viewModel = profileVm,
                                    feedUiState = feedState,
                                    feedViewModel = feedVm,
                                    onSearchHashtag = { tag ->
                                        exploreVm.updateQuery(tag)
                                        exploreVm.refreshExplore()
                                        navController.navigate(SkillectRoute.Explore)
                                    },
                                    mediaUploadManager = container.mediaUploadManager,
                                    onOpenSettings = { navController.navigate(SkillectRoute.Settings) },
                                    onOpenConversation = { cid, peerName ->
                                        navController.navigate(SkillectRoute.ChatDetail(cid, peerName))
                                    },
                                    onRequireAuth = requireAuth,
                                    onBack = if (route.userId != null) {
                                        { navController.popBackStack() }
                                    } else {
                                        null
                                    },
                                )
                            }

                            composable<SkillectRoute.Settings> {
                                SettingsScreen(
                                    uiState = profileState,
                                    currentUserId = currentUserId,
                                    viewModel = profileVm,
                                    onOpenAdminModeration = { navController.navigate(SkillectRoute.ModerationAdmin) },
                                    onBack = { navController.popBackStack() },
                                    onRequireAuth = requireAuth,
                                )
                            }

                            composable<SkillectRoute.ModerationAdmin> {
                                ModerationAdminScreen(
                                    uiState = profileState,
                                    viewModel = profileVm,
                                    onBack = { navController.popBackStack() },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
