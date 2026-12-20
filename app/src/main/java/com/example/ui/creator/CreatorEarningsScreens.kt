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
)

data class CreatorAssignmentRow(
    val id: String,
    val creatorLabel: String,
    val title: String,
    val amountLabel: String,
    val statusLabel: String,
)

/**
 * Creator-facing wallet. The caller owns all network work and must enforce the 18+ gate
 * again on the server; this UI gate is only explanatory, never an authorization boundary.
 */
@Composable
fun CreatorWalletScreen(
    summary: CreatorWalletSummary,
    entries: List<CreatorEarningRow>,
    onRequestPayout: (amountMinor: Long, method: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showPayoutDialog by remember { mutableStateOf(false) }
    var amountText by remember { mutableStateOf("") }
    var method by remember { mutableStateOf("india_manual_upi") }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text("Creator wallet", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Platform rewards and paid content work are tracked separately.", style = MaterialTheme.typography.bodyMedium)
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
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { showPayoutDialog = true },
                    enabled = summary.payoutEnabled && summary.isVerifiedAdult,
                    modifier = Modifier.weight(1f),
                ) { Text("Request payout") }
                OutlinedButton(onClick = {}, enabled = false) { Text("History") }
            }
            if (!summary.isVerifiedAdult) {
                Text("Creator earnings and withdrawals are available only after verified 18+ eligibility.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
        item { Text("Earning history", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold) }
        if (entries.isEmpty()) {
            item { Text("Your approved rewards and assignments will appear here.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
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

    if (showPayoutDialog) {
        AlertDialog(
            onDismissRequest = { showPayoutDialog = false },
            title = { Text("Request a payout") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Choose the manual payout route. Skillect will never ask for your UPI PIN, OTP or account password.")
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { amountText = it.filter(Char::isDigit).take(12) },
                        label = { Text("Amount in minor units") },
                        supportingText = { Text("Enter paise for INR payouts (for example 50000 = ₹500).") },
                        singleLine = true,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { method = "india_manual_upi" }) { Text(if (method == "india_manual_upi") "✓ India UPI" else "India UPI") }
                        OutlinedButton(onClick = { method = "international_manual_payoneer" }) { Text(if (method == "international_manual_payoneer") "✓ Payoneer" else "Payoneer") }
                    }
                    Text("Your payout request reserves the amount while it is reviewed. A failed request releases the reservation.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        amountText.toLongOrNull()?.takeIf { it > 0 }?.let { onRequestPayout(it, method) }
                        showPayoutDialog = false
                    },
                    enabled = (amountText.toLongOrNull() ?: 0L) > 0L,
                ) { Text("Submit request") }
            },
            dismissButton = { TextButton(onClick = { showPayoutDialog = false }) { Text("Cancel") } },
        )
    }
}

/**
 * Admin queue UI. It intentionally does not collect or display payout destination details.
 * The host must provide admin-authorized data/actions and confirm transfers out-of-band.
 */
@Composable
fun CreatorMonetizationAdminScreen(
    payouts: List<CreatorPayoutRow>,
    assignments: List<CreatorAssignmentRow>,
    onAdvancePayout: (requestId: String, nextStatus: String, paymentReference: String?) -> Unit,
    onApproveAssignment: (assignmentId: String) -> Unit,
    onRejectAssignment: (assignmentId: String) -> Unit,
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
            Text("Review eligibility, assignment approvals and manual payout status. Never mark a transfer paid before confirming it in the banking app.", style = MaterialTheme.typography.bodyMedium)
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
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onAdvancePayout(payout.id, "approved", null) }) { Text("Approve") }
                            OutlinedButton(onClick = { onAdvancePayout(payout.id, "processing", null) }) { Text("Processing") }
                            Button(onClick = {
                                confirmingPaidRequestId = payout.id
                                paymentReference = ""
                            }) { Text("Confirm paid") }
                        }
                        Text("Confirm paid must be called only after a successful manual transfer and transaction reference are recorded.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        item { Text("Paid content assignments", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold) }
        if (assignments.isEmpty()) item { Text("No assignments waiting for review.") }
        items(assignments, key = { it.id }) { assignment ->
            Card {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(assignment.title, fontWeight = FontWeight.SemiBold)
                    Text("${assignment.creatorLabel} · ${assignment.amountLabel}")
                    Text("Status: ${assignment.statusLabel}", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onApproveAssignment(assignment.id) }) { Text("Approve work") }
                        OutlinedButton(onClick = { onRejectAssignment(assignment.id) }) { Text("Reject") }
                    }
                }
            }
        }
    }

    confirmingPaidRequestId?.let { requestId ->
        AlertDialog(
            onDismissRequest = { confirmingPaidRequestId = null },
            title = { Text("Confirm manual transfer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Only continue after the transfer has succeeded in your UPI or Payoneer account. This records the payment; it does not send money.")
                    OutlinedTextField(
                        value = paymentReference,
                        onValueChange = { paymentReference = it.take(200) },
                        label = { Text("Transaction reference / UTR") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = paymentReference.isNotBlank(),
                    onClick = {
                        onAdvancePayout(requestId, "paid", paymentReference.trim())
                        confirmingPaidRequestId = null
                    },
                ) { Text("Record successful payout") }
            },
            dismissButton = {
                TextButton(onClick = { confirmingPaidRequestId = null }) { Text("Cancel") }
            },
        )
    }
}
