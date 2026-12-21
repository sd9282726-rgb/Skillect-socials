package com.example.ui.feed

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.config.AppConfig
import com.example.core.designsystem.EmptyStateCard
import com.example.core.designsystem.SkillectAvatar
import com.example.core.designsystem.SkillectCrimson
import com.example.core.designsystem.SkillectPrimaryButton
import com.example.core.media.VideoPlayerBox
import com.example.core.analytics.content.PlaybackWatchTimeTracker
import com.example.core.network.PostDto
import com.example.SkillectNativeAd

@Composable
fun ShortsScreen(
    uiState: FeedUiState,
    currentUserId: String,
    showAds: Boolean = false,
    viewModel: FeedViewModel,
    onBack: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onOpenComposer: () -> Unit,
    onRequireAuth: (createAccount: Boolean, reason: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    onEligibleShortView: ((viewerId: String, postId: String, watchTimeMs: Long) -> Unit)? = null,
) {
    val isGuest = currentUserId.isBlank()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isAppInForeground by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isAppInForeground = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var reportTarget by remember { mutableStateOf<PostDto?>(null) }
    var quoteTarget by remember { mutableStateOf<PostDto?>(null) }
    var saveTarget by remember { mutableStateOf<PostDto?>(null) }
    var showNewCollectionDialog by remember { mutableStateOf(false) }
    var newCollectionName by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        viewModel.loadShortVideos()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (uiState.shortVideos.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                EmptyStateCard(
                    icon = Icons.Rounded.PlayCircleOutline,
                    title = "No Shorts yet",
                    subtitle = if (uiState.isBackendConfigured) {
                        "Short videos shared by the community will appear here."
                    } else {
                        "Short videos are temporarily unavailable. Please try again soon."
                    },
                    actionLabel = "Upload Short Video",
                    onAction = {
                        if (isGuest) onRequireAuth(true, "Create an account or sign in to upload short videos.")
                        else onOpenComposer()
                    },
                )
            }
        } else {
            val adPageCount = if (showAds) uiState.shortVideos.size / 8 else 0
            val pagerPageCount = uiState.shortVideos.size + adPageCount
            val pagerState = rememberPagerState(pageCount = { pagerPageCount })
            VerticalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                beyondViewportPageCount = 1,
            ) { page ->
                val isAdPage = showAds && (page + 1) % 9 == 0
                if (isAdPage) {
                    Box(
                        modifier = Modifier.fillMaxSize().background(Color.Black).padding(20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            // Native Advanced ad is a normal swipe-through Shorts page.
                            // No forced click, countdown, interstitial, or blocking dialog.
                            SkillectNativeAd(modifier = Modifier.fillMaxWidth())
                            Text(
                                text = "Swipe up to continue",
                                color = Color.White.copy(alpha = 0.72f),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                } else {
                val adsBeforePage = if (showAds) (page + 1) / 9 else 0
                val videoIndex = page - adsBeforePage
                val videoPost = uiState.shortVideos[videoIndex]
                val isLiked = videoPost.id in uiState.likedPostIds
                val mediaUrl = videoPost.mediaUrls.firstOrNull().orEmpty()
                val watchTimeTracker = remember(currentUserId, videoPost.id) { PlaybackWatchTimeTracker() }
                var eligibleViewReported by remember(currentUserId, videoPost.id) { mutableStateOf(false) }
                val reportEligibleShortView by rememberUpdatedState(onEligibleShortView)

                androidx.compose.runtime.DisposableEffect(currentUserId, videoPost.id) {
                    onDispose {
                        // Flush the final active playback interval when the pager page leaves composition.
                        watchTimeTracker.onPlaybackChanged(false)
                        if (!isGuest && !eligibleViewReported && reportEligibleShortView != null && watchTimeTracker.hasReachedThreshold()) {
                            eligibleViewReported = true
                            reportEligibleShortView?.invoke(currentUserId, videoPost.id, watchTimeTracker.totalPlaybackMs())
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    // Only the visible page owns an ExoPlayer. Preloading players
                    // for neighboring pages was opening multiple video streams at once.
                    if (mediaUrl.isNotBlank() && pagerState.currentPage == page) {
                        VideoPlayerBox(
                            videoUrl = mediaUrl,
                            isActive = isAppInForeground,
                            modifier = Modifier.fillMaxSize(),
                            onPlaybackStateChanged = { isPlaying ->
                                if (!isGuest && reportEligibleShortView != null) {
                                    watchTimeTracker.onPlaybackChanged(isPlaying)
                                    if (!isPlaying && !eligibleViewReported && watchTimeTracker.hasReachedThreshold()) {
                                        eligibleViewReported = true
                                        reportEligibleShortView?.invoke(currentUserId, videoPost.id, watchTimeTracker.totalPlaybackMs())
                                    }
                                }
                            },
                        )
                    }

                    // Bottom gradient overlay
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)),
                                ),
                            ),
                    )

                    // Creator caption & handle
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 12.dp, end = 82.dp, bottom = 18.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.Black.copy(alpha = 0.42f))
                            .padding(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { onOpenProfile(videoPost.authorId) },
                        ) {
                            SkillectAvatar(
                                avatarUrl = videoPost.author?.avatarUrl,
                                contentDescription = "Creator avatar",
                                size = 38.dp,
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = videoPost.author?.displayName?.ifBlank { "Creator" } ?: "Creator",
                                color = Color.White,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        if (videoPost.content.isNotBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = videoPost.content,
                                color = Color.White.copy(alpha = 0.92f),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }

                    // Right-side vertical interaction column
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 12.dp, bottom = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            IconButton(
                                enabled = videoPost.id !in uiState.pendingLikePostIds,
                                onClick = {
                                    if (isGuest) onRequireAuth(false, "Sign in to like short videos.")
                                    else viewModel.toggleLike(videoPost)
                                },
                            ) {
                                Icon(
                                    imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                                    contentDescription = "Like video",
                                    tint = if (isLiked) SkillectCrimson else Color.White,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                            Text(
                                text = AppConfig.formatCompactCount(videoPost.likesCount),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            IconButton(onClick = {
                                viewModel.openComments(videoPost)
                            }) {
                                Icon(
                                    imageVector = Icons.Outlined.ChatBubbleOutline,
                                    contentDescription = "Comments",
                                    tint = Color.White,
                                    modifier = Modifier.size(28.dp),
                                )
                            }
                            Text(
                                text = AppConfig.formatCompactCount(videoPost.commentsCount),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        IconButton(onClick = {
                            if (isGuest) onRequireAuth(false, "Sign in to quote a video.")
                            else quoteTarget = videoPost
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.Repeat,
                                contentDescription = "Quote video",
                                tint = Color.White,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                if (isGuest) {
                                    onRequireAuth(false, "Sign in to save short videos.")
                                } else if (videoPost.id in uiState.savedPostIds) {
                                    viewModel.toggleSave(videoPost)
                                } else {
                                    viewModel.refreshSavedCollections()
                                    saveTarget = videoPost
                                }
                            },
                        ) {
                            Icon(
                                imageVector = if (videoPost.id in uiState.savedPostIds) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                                contentDescription = "Save short video",
                                tint = Color.White,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                        IconButton(onClick = {
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(
                                    Intent.EXTRA_TEXT,
                                    AppConfig.externalShareText(
                                        title = "Watch this Short on Skillect",
                                        description = videoPost.content,
                                    ),
                                )
                            }
                            context.startActivity(Intent.createChooser(shareIntent, "Share Short"))
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = "Share short video",
                                tint = Color.White,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        IconButton(onClick = {
                            if (isGuest) onRequireAuth(false, "Sign in to report short videos.")
                            else reportTarget = videoPost
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.Flag,
                                contentDescription = "Report video",
                                tint = Color.White,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
                }
            }
        }

        // Top Back Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("shorts_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White,
                )
            }
            Text(
                text = "Skillect Shorts",
                color = Color.White,
                style = MaterialTheme.typography.titleLarge,
            )
            IconButton(
                onClick = { viewModel.refreshShortVideos() },
                enabled = !uiState.isRefreshingShorts,
                modifier = Modifier.testTag("shorts_refresh_button"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Refresh Shorts",
                    tint = Color.White,
                )
            }
        }
    }

    CommentsBottomSheet(
        uiState = uiState,
        isGuest = isGuest,
        viewModel = viewModel,
        onOpenProfile = onOpenProfile,
        onRequireAuth = onRequireAuth,
    )

    saveTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { saveTarget = null },
            title = { Text("Save video to") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            viewModel.toggleSave(target, null)
                            saveTarget = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Saved items") }
                    uiState.savedCollections.forEach { collection ->
                        TextButton(
                            onClick = {
                                viewModel.toggleSave(target, collection.id)
                                saveTarget = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(collection.name) }
                    }
                    TextButton(
                        onClick = {
                            newCollectionName = ""
                            showNewCollectionDialog = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("＋ Create a new collection") }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { saveTarget = null }) { Text("Cancel") } },
        )
    }

    if (showNewCollectionDialog) {
        AlertDialog(
            onDismissRequest = { showNewCollectionDialog = false },
            title = { Text("Create collection") },
            text = {
                OutlinedTextField(
                    value = newCollectionName,
                    onValueChange = { newCollectionName = it },
                    label = { Text("Collection name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                SkillectPrimaryButton(
                    text = "Create and save",
                    enabled = newCollectionName.isNotBlank(),
                    onClick = {
                        val target = saveTarget
                        viewModel.createSavedCollection(newCollectionName) { created ->
                            if (target != null) viewModel.toggleSave(target, created.id)
                            saveTarget = null
                        }
                        showNewCollectionDialog = false
                    },
                )
            },
            dismissButton = { TextButton(onClick = { showNewCollectionDialog = false }) { Text("Cancel") } },
        )
    }

    quoteTarget?.let { target ->
        var quoteText by remember(target.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { quoteTarget = null },
            title = { Text("Quote this video") },
            text = {
                OutlinedTextField(
                    value = quoteText,
                    onValueChange = { quoteText = it },
                    label = { Text("Add your thoughts") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                SkillectPrimaryButton(
                    text = "Publish quote",
                    enabled = quoteText.isNotBlank(),
                    onClick = {
                        viewModel.repost(target, quoteText)
                        quoteTarget = null
                    },
                )
            },
            dismissButton = { TextButton(onClick = { quoteTarget = null }) { Text("Cancel") } },
        )
    }

    reportTarget?.let { target ->
        ReportContentDialog(
            title = "Report Short Video",
            onDismiss = { reportTarget = null },
            onSubmit = { reason, details ->
                viewModel.reportPost(target.id, reason, details)
                reportTarget = null
            },
        )
    }
}
