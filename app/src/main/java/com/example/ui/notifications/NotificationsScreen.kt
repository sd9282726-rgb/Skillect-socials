package com.example.ui.notifications

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.example.R
import com.example.core.config.AppConfig
import com.example.core.designsystem.BackendConfigBanner
import com.example.core.designsystem.EmptyStateCard
import com.example.core.designsystem.ErrorRetryCard
import com.example.core.designsystem.SkillectAvatar
import com.example.core.designsystem.SkillectGradientIconTile
import com.example.core.designsystem.SkillectOutlinedButton
import com.example.core.designsystem.SkillectPrimaryButton
import com.example.ui.messages.MessagesNotificationsUiState
import com.example.ui.messages.MessagesNotificationsViewModel

@Composable
fun NotificationsScreen(
    uiState: MessagesNotificationsUiState,
    currentUserId: String,
    viewModel: MessagesNotificationsViewModel,
    onBack: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onOpenPost: (String) -> Unit = {},
    onOpenCommunity: (String) -> Unit = {},
    onOpenConversation: (String) -> Unit = {},
    onOpenMessageRequests: () -> Unit = {},
    onRequireAuth: (createAccount: Boolean, reason: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(currentUserId) {
        if (currentUserId.isNotBlank()) viewModel.refreshNotifications()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(modifier = Modifier.widthIn(max = 720.dp).fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                    Text(stringResource(R.string.notifications_screen_title), style = MaterialTheme.typography.titleLarge)
                }
                if (currentUserId.isNotBlank() && uiState.unreadNotificationsCount > 0) {
                    TextButton(onClick = viewModel::markAllNotificationsRead) {
                        Icon(Icons.Rounded.DoneAll, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.notifications_mark_all_read))
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)

            if (currentUserId.isBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp)
                        .testTag("guest_notifications_gate"),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        SkillectGradientIconTile(icon = Icons.Rounded.NotificationsNone)
                        Spacer(modifier = Modifier.height(20.dp))
                        Text(
                            text = stringResource(R.string.notifications_guest_title),
                            style = MaterialTheme.typography.headlineSmall,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.notifications_guest_description),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(22.dp))
                        SkillectPrimaryButton(
                            text = "Create an account",
                            onClick = { onRequireAuth(true, "Create an account to receive activity notifications.") },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        SkillectOutlinedButton(
                            text = "Sign in",
                            onClick = { onRequireAuth(false, "Sign in to view your notifications.") },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                return@Column
            }

            LaunchedEffect(currentUserId) {
                viewModel.refreshNotifications()
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                if (!AppConfig.isSupabaseConfigured) {
                    item {
                        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                            BackendConfigBanner()
                        }
                    }
                }

                if (uiState.errorMessage != null) {
                    item {
                        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                            ErrorRetryCard(
                                message = uiState.errorMessage,
                                onRetry = viewModel::refreshNotifications,
                            )
                        }
                    }
                }

                if (uiState.incomingFollowRequests.isNotEmpty()) {
                    item {
                        Text(
                            text = "Connection requests",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                    items(uiState.incomingFollowRequests, key = { "follow-request-" + it.id }) { request ->
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = (request.requester?.displayName ?: request.requester?.username ?: "Someone") + " wants to connect with you",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SkillectPrimaryButton(
                                    text = "Approve",
                                    onClick = { viewModel.respondToFollowRequest(request.id, true) },
                                )
                                SkillectOutlinedButton(
                                    text = "Decline",
                                    onClick = { viewModel.respondToFollowRequest(request.id, false) },
                                )
                                request.requesterId.let { id ->
                                    SkillectOutlinedButton(text = "View profile", onClick = { onOpenProfile(id) })
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }

                if (uiState.notifications.isEmpty() && uiState.incomingFollowRequests.isEmpty()) {
                    item {
                        EmptyStateCard(
                            icon = Icons.Rounded.NotificationsNone,
                            title = stringResource(R.string.notifications_empty_title),
                            subtitle = stringResource(R.string.notifications_empty_description),
                        )
                    }
                } else {
                    items(uiState.notifications, key = { it.id }) { notif ->
                        val rowBg = if (notif.isRead) {
                            MaterialTheme.colorScheme.background
                        } else {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.24f)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(rowBg)
                                .clickable {
                                    viewModel.markNotificationRead(notif.id)
                                    when (notif.entityType) {
                                        "post" -> notif.entityId?.let(onOpenPost)
                                        "community" -> notif.entityId?.let(onOpenCommunity)
                                        "conversation" -> notif.entityId?.let(onOpenConversation)
                                        "message_request" -> onOpenMessageRequests()
                                        "profile" -> (notif.entityId ?: notif.actorId)?.let(onOpenProfile)
                                        else -> when (notif.type.lowercase()) {
                                            "follow" -> notif.actorId?.let(onOpenProfile)
                                            "message" -> notif.entityId?.let(onOpenConversation)
                                            "like", "comment", "reply", "repost" -> notif.entityId?.let(onOpenPost)
                                            "community" -> notif.entityId?.let(onOpenCommunity)
                                            else -> notif.actorId?.let(onOpenProfile)
                                        }
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                SkillectAvatar(
                                    avatarUrl = notif.actor?.avatarUrl,
                                    contentDescription = "Actor avatar",
                                    size = 42.dp,
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    val displayTitle = when (notif.entityType) {
                                        "follow_request" -> "Connection request"
                                        "message_request" -> "Message request"
                                        "profile" -> if (notif.type == "connection_request_accepted") "Connection request approved" else "Profile update"
                                        "community_join_request" -> "Community join request"
                                        "community_join_approved" -> "Community request approved"
                                        "community_join_rejected" -> "Community request declined"
                                        "community_post" -> "New community post"
                                        "community" -> "Community update"
                                        else -> when (notif.type.lowercase()) {
                                        "follow", "new_follower" -> "New connection"
                                        "new_message" -> "New message"
                                        "post_like" -> "New like"
                                        "post_comment" -> "New comment"
                                        "community_post", "community_update" -> "Community update"
                                        "safety" -> "Account update"
                                        else -> notif.type.replaceFirstChar { it.uppercase() }
                                        }
                                    }
                                    val actorName = notif.actor?.displayName?.takeIf { it.isNotBlank() }
                                        ?: notif.actor?.username?.takeIf { it.isNotBlank() }?.let { "@$it" }
                                    if (actorName != null) {
                                        Text(
                                            text = actorName,
                                            style = MaterialTheme.typography.titleSmall,
                                        )
                                    }
                                    Text(
                                        text = displayTitle,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    val visibleBody = notif.message
                                    if (visibleBody.isNotBlank()) {
                                        Text(
                                            text = visibleBody,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Text(
                                        text = AppConfig.formatRelativeTimestamp(notif.createdAt),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
