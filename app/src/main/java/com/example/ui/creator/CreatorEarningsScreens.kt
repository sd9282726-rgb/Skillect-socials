package com.example.ui.creator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.example.core.network.CreatorPayoutBatchItemDto
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Display-only wallet models. Values must come from authenticated, RLS-protected queries. */
data class CreatorWalletSummary(
    val availableLabel: String,
    val pendingLabel: String,
    val lifetimeEarnedLabel: String,
    val isVerifiedAdult: Boolean,
    val payoutEnabled: Boolean,
)

data class CreatorEarningRow(
    val id: String,
    val title: String,
    val detail: String,
    val amountLabel: String,
    val isPending: Boolean,
)

data class CreatorPayoutRow(
    val id: String,
    val creatorLabel: String,
    val amountLabel: String,
    val methodLabel: String,
    val statusLabel: String,
    val isTerminal: Boolean,
    val upiVpa: String = "",
)

/**
 * Creator-facing wallet. The caller owns all network work and must enforce the 18+ gate
 * again on the server; this UI gate is only explanatory, never an authorization boundary.
 */
@Composable
fun CreatorWalletScreen(
    summary: CreatorWalletSummary,
    entries: List<CreatorEarningRow>,
    onRequestPayout: (amountMinor: Long, method: String, upiVpa: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text("Creator wallet", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Your eligible Skillect platform rewards and payout history.", style = MaterialTheme.typography.bodyMedium)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(Modifier.fillMaxWidth().padding(18.dp)) {
                    Text("Available balance", style = MaterialTheme.typography.labelLarge)
                    Text(summary.availableLabel, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("Pending: ${summary.pendingLabel}")
                    Text("Lifetime earned: ${summary.lifetimeEarnedLabel}")
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Reward and payout history", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "UPI payouts are temporarily unavailable while Skillect completes verified payout-country onboarding and its automated direct-bank payout setup. Your rewards balance remains visible.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!summary.isVerifiedAdult) {
                    Text("Creator rewards and withdrawals are available only after verified 18+ eligibility.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { Text("Earning history", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold) }
        if (entries.isEmpty()) {
            item { Text("Your approved platform rewards will appear here.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else {
            items(entries, key = { it.id }) { entry ->
                Card {
                    Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(entry.title, fontWeight = FontWeight.SemiBold)
                            Text(entry.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (entry.isPending) Text("Pending", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelSmall)
                        }
                        Text(entry.amountLabel, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }


}

/**
 * Legacy read-only admin payout list. Manual payout state transitions are intentionally disabled.
 */
@Composable
fun CreatorMonetizationAdminScreen(
    payouts: List<CreatorPayoutRow>,
    onAdvancePayout: (requestId: String, nextStatus: String, paymentReference: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmingPaidRequestId by remember { mutableStateOf<String?>(null) }
    var paymentReference by remember { mutableStateOf("") }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Creator monetization", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Read-only legacy payout history. Manual transfer actions are disabled until automated direct-bank UPI payouts are implemented.", style = MaterialTheme.typography.bodyMedium)
        }
        item { Text("Payout requests", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold) }
        if (payouts.isEmpty()) item { Text("No payout requests waiting for review.") }
        items(payouts, key = { it.id }) { payout ->
            Card {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(payout.creatorLabel, fontWeight = FontWeight.SemiBold)
                    Text("${payout.amountLabel} · ${payout.methodLabel}")

                    Text("Status: ${payout.statusLabel}", style = MaterialTheme.typography.bodySmall)
                    if (!payout.isTerminal) {
                        Text(
                            "Manual payout actions are disabled. Payout processing will resume only after the approved automated direct-bank UPI workflow is available.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }


}

/** Compact wallet panel for the creator analytics tab. */
@Composable
fun CreatorWalletPanel(
    wallet: com.example.data.repository.CreatorWalletData?,
    isLoading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onRequestPayout: (amountMinor: Long, method: String, currency: String, upiVpa: String, onResult: (String?) -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Creator wallet", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = onRefresh) { Text("Refresh") }
        }
        if (isLoading) {
            androidx.compose.material3.CircularProgressIndicator()
        } else if (error != null) {
            Text(error, color = MaterialTheme.colorScheme.error)
        } else if (wallet == null) {
            Text("Your wallet information will appear here when available.")
        } else {
            val credits = wallet.earnings.filter { it.balanceStatus == "available" }
                .groupBy { it.currency }
                .mapValues { item -> item.value.sumOf { if (it.entryKind == "credit") it.amountMinor else -it.amountMinor } }
            val lifetimeEarned = wallet.earnings.filter { it.balanceStatus == "available" && it.entryKind == "credit" }
                .groupBy { it.currency }.mapValues { item -> item.value.sumOf { it.amountMinor } }
            val reserved = wallet.payouts.filter { it.status == "requested" || it.status == "approved" || it.status == "processing" }
                .groupBy { it.currency }.mapValues { item -> item.value.sumOf { it.amountMinor } }
            Card {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (wallet.monetizationStatus.eligible) "Verified 18+ creator" else "18+ verification required",
                        color = if (wallet.monetizationStatus.eligible) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    Text("Available balance", fontWeight = FontWeight.SemiBold)
                    if (credits.isEmpty()) Text("No approved rewards yet")
                    credits.forEach { item ->
                        val available = item.value - (reserved[item.key] ?: 0L)
                        Text(item.key + " " + String.format(java.util.Locale.US, "%.2f", available / 100.0))
                    }
                    Text("Pending payout reservations", fontWeight = FontWeight.SemiBold)
                    Text(reserved.entries.joinToString { it.key + " " + String.format(java.util.Locale.US, "%.2f", it.value / 100.0) }.ifBlank { "None" })
                    Text("Lifetime rewards", fontWeight = FontWeight.SemiBold)
                    if (lifetimeEarned.isEmpty()) Text("None yet")
                    lifetimeEarned.forEach { item ->
                        Text(item.key + " " + String.format(java.util.Locale.US, "%.2f", item.value / 100.0))
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Reward and payout history", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "UPI payouts are temporarily unavailable while Skillect completes verified payout-country onboarding and its automated bank payout setup. Your rewards balance remains visible.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            wallet.earnings.take(10).forEach { entry ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(entry.description, fontWeight = FontWeight.Medium)
                        Text(entry.earningSource.replace('_', ' ') + " · " + entry.createdAt.take(10),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text((if (entry.entryKind == "debit") "−" else "+") + entry.currency + " " + String.format(java.util.Locale.US, "%.2f", entry.amountMinor / 100.0))
                }
            }
            wallet.payouts.take(10).forEach { payout ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text("Payout request", fontWeight = FontWeight.Medium)
                        Text(payout.payoutMethod.replace('_', ' ') + " · " + payout.requestedAt.take(10),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(payout.currency + " " + String.format(java.util.Locale.US, "%.2f", payout.amountMinor / 100.0) + " · " + payout.status)
                }
            }
        }
    }

}

/** Admin-only read-only payout queue. Automated batch controls are not available yet. */
@Composable
fun CreatorPayoutAdminSection(
    payouts: List<CreatorPayoutRow>,
    isLoading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onAdvancePayout: (requestId: String, nextStatus: String, paymentReference: String?, onResult: (String?) -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Legacy payout requests (read-only)", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = onRefresh) { Text("Refresh") }
        }
        Text(
            "This is the old request-based payout record list. It is read-only and is not used by the new automated batch workflow above.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        if (isLoading) {
            androidx.compose.material3.CircularProgressIndicator()
        } else if (error != null) {
            Text(error, color = MaterialTheme.colorScheme.error)
        } else if (payouts.isEmpty()) {
            Text("No creator payout requests.")
        } else {
            payouts.forEach { payout ->
                Card {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Creator ${payout.creatorLabel}", fontWeight = FontWeight.SemiBold)
                        Text("${payout.amountLabel} · ${payout.methodLabel}")
                        Text("Status: ${payout.statusLabel}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}


@Composable
fun CreatorPayoutAutomationAdminSection(
    status: com.example.core.network.CreatorPayoutAutomationStatusDto?,
    batches: List<com.example.core.network.CreatorPayoutBatchDto>,
    batchItems: List<CreatorPayoutBatchItemDto>,
    selectedBatchId: String?,
    isLoadingBatchItems: Boolean,
    isLoading: Boolean,
    isSaving: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onSavePolicy: (enabled: Boolean, maxItemAmountMinor: Long, maxBatchAmountMinor: Long, maxBatchItems: Int) -> Unit,
    onLoadBatchItems: (String) -> Unit,
    onApproveHeldBatch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var autoApprovalEnabled by remember(status) { mutableStateOf(status?.autoApprovalEnabled ?: false) }
    var maxItemText by remember(status) { mutableStateOf(status?.maxItemAmountMinor?.toString().orEmpty()) }
    var maxBatchText by remember(status) { mutableStateOf(status?.maxBatchAmountMinor?.toString().orEmpty()) }
    var maxItemsText by remember(status) { mutableStateOf(status?.maxBatchItems?.toString().orEmpty()) }
    var selectedBatch by remember { mutableStateOf<com.example.core.network.CreatorPayoutBatchDto?>(null) }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Creator payout automation", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = onRefresh, enabled = !isLoading && !isSaving) { Text("Refresh") }
        }
        Card {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (status?.autoApprovalEnabled == true) "Automatic approval is enabled" else "Automatic approval is disabled",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "When enabled, routine batches can be approved automatically within these limits. When disabled, prepared batches stay in the admin review queue. Batches that fail checks remain held. Decentro execution is implemented in source but remains disabled until provider onboarding and deployment. Approval alone never sends money.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Allow automatic batch approvals", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = autoApprovalEnabled, onCheckedChange = { autoApprovalEnabled = it }, enabled = !isSaving)
                }
                OutlinedTextField(
                    value = maxItemText,
                    onValueChange = { maxItemText = it.filter(Char::isDigit) },
                    label = { Text("Maximum per creator (minor units)") },
                    supportingText = { Text("For INR, 100 minor units = ₹1") },
                    singleLine = true,
                    enabled = !isSaving,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = maxBatchText,
                    onValueChange = { maxBatchText = it.filter(Char::isDigit) },
                    label = { Text("Maximum per batch (minor units)") },
                    singleLine = true,
                    enabled = !isSaving,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = maxItemsText,
                    onValueChange = { maxItemsText = it.filter(Char::isDigit) },
                    label = { Text("Maximum creators per batch") },
                    singleLine = true,
                    enabled = !isSaving,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        val itemLimit = maxItemText.toLongOrNull()
                        val batchLimit = maxBatchText.toLongOrNull()
                        val countLimit = maxItemsText.toIntOrNull()
                        if (itemLimit != null && batchLimit != null && countLimit != null &&
                            itemLimit > 0 && batchLimit > 0 && countLimit > 0
                        ) onSavePolicy(autoApprovalEnabled, itemLimit, batchLimit, countLimit)
                    },
                    enabled = !isSaving &&
                        maxItemText.toLongOrNull()?.let { it > 0 } == true &&
                        maxBatchText.toLongOrNull()?.let { it > 0 } == true &&
                        maxItemsText.toIntOrNull()?.let { it > 0 } == true,
                ) {
                    Text(if (isSaving) "Saving…" else "Save automation policy")
                }
                Text(
                    "Waiting for review: ${status?.batchesWaitingForReview ?: 0}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                status?.lastDecisionAt?.let {
                    Text("Last automated decision: $it", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Text("Payout batches", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (isLoading) {
            CircularProgressIndicator()
        } else if (batches.isEmpty()) {
            Text("No payout batches have been prepared yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            batches.forEach { batch ->
                Card {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("${batch.payoutRoute.replace('_', ' ')} · ${batch.currency}", fontWeight = FontWeight.SemiBold)
                        Text("Total: ${batch.totalAmountMinor} minor units")
                        Text("${batch.itemCount} creators · ${batch.status.replace('_', ' ')}")
                        val decisionLabel = when {
                            batch.status == "awaiting_admin_approval" -> batch.lastDecision ?: "pending"
                            batch.approvalMode == "manual" -> "manual approval recorded"
                            else -> "automatic approval recorded"
                        }
                        Text(
                            "Approval: ${batch.approvalMode} · Decision: $decisionLabel",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (batch.status == "awaiting_admin_approval") {
                            batch.lastReasonCode?.let {
                                Text("Review reason: ${it.replace('_', ' ')}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                selectedBatch = batch
                                onLoadBatchItems(batch.batchId)
                            },
                            enabled = !isSaving && !(isLoadingBatchItems && selectedBatchId == batch.batchId),
                        ) {
                            Text(if (batch.status == "awaiting_admin_approval") "Review recipients and approve" else "View recipients")
                        }
                    }
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }

    selectedBatch?.let { batch ->
        AlertDialog(
            onDismissRequest = { selectedBatch = null },
            title = { Text(if (batch.status == "awaiting_admin_approval") "Review payout batch" else "Payout batch details") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${batch.itemCount} creator payouts · ${batch.totalAmountMinor} ${batch.currency} minor units",
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (isLoadingBatchItems && selectedBatchId == batch.batchId) {
                        CircularProgressIndicator()
                    } else if (selectedBatchId != batch.batchId || batchItems.isEmpty()) {
                        Text("No recipient details were returned. Refresh or check administrator access.")
                    } else {
                        LazyColumn(
                            modifier = Modifier.height(260.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(batchItems, key = { it.batchItemId }) { item ->
                                Column(Modifier.fillMaxWidth()) {
                                    Text("@${item.username} · ${item.displayName}", fontWeight = FontWeight.SemiBold)
                                    Text("${item.amountMinor} ${item.currency} minor units · ${item.itemStatus.replace('_', ' ')}")
                                    item.providerStatus?.let { Text("Provider: ${it.lowercase()}") }
                                    item.bankReferenceNumber?.let { Text("Bank reference: $it") }
                                }
                            }
                        }
                    }
                    if (batch.status == "awaiting_admin_approval") {
                        Text(
                            "Approval records authorization only. No transfer is submitted and no creator is marked paid.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                if (batch.status == "awaiting_admin_approval") {
                    Button(
                        onClick = {
                            onApproveHeldBatch(batch.batchId)
                            selectedBatch = null
                        },
                        enabled = !isSaving && !isLoadingBatchItems &&
                            selectedBatchId == batch.batchId && batchItems.size == batch.itemCount,
                    ) { Text("Approve batch") }
                }
            },
            dismissButton = {
                TextButton(onClick = { selectedBatch = null }) { Text("Close") }
            },
        )
    }
}
