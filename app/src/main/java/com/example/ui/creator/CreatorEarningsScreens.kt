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
    var showPayoutDialog by remember { mutableStateOf(false) }
    var amountText by remember { mutableStateOf("") }
    var upiVpa by remember { mutableStateOf("") }
    var method by remember { mutableStateOf("india_manual_upi") }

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
                        label = { Text("Amount in paise") },
                        supportingText = { Text("Enter paise for INR payouts (for example 50000 = ₹500).") },
                        singleLine = true,
                    )
                    OutlinedTextField(value = upiVpa, onValueChange = { upiVpa = it.trim().take(200) }, label = { Text("UPI ID") }, supportingText = { Text("Example: name@bank. Never share your UPI PIN or OTP.") }, singleLine = true)
                    Text("Payout method: India UPI", fontWeight = FontWeight.SemiBold)
                    Text("International payouts are not available yet.", style = MaterialTheme.typography.bodySmall)
                    Text("Your payout request reserves the amount while it is reviewed. A failed request releases the reservation.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        amountText.toLongOrNull()?.takeIf { it > 0 }?.let { onRequestPayout(it, method, upiVpa.trim()) }
                        showPayoutDialog = false
                    },
                    enabled = (amountText.toLongOrNull() ?: 0L) > 0L && Regex("^[A-Za-z0-9][A-Za-z0-9._-]{1,127}@[A-Za-z0-9][A-Za-z0-9.-]{1,63}$").matches(upiVpa.trim()),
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
            Text("Review creator eligibility and manual payout status. Never mark a transfer paid before confirming it in the banking app.", style = MaterialTheme.typography.bodyMedium)
        }
        item { Text("Payout requests", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold) }
        if (payouts.isEmpty()) item { Text("No payout requests waiting for review.") }
        items(payouts, key = { it.id }) { payout ->
            Card {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(payout.creatorLabel, fontWeight = FontWeight.SemiBold)
                    Text("${payout.amountLabel} · ${payout.methodLabel}")
                    if (payout.upiVpa.isNotBlank()) Text("UPI ID: ${payout.upiVpa}", style = MaterialTheme.typography.bodySmall)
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
                        Text("Confirm paid must be called only after a successful external transfer and provider reference or UTR are recorded.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    confirmingPaidRequestId?.let { requestId ->
        AlertDialog(
            onDismissRequest = { confirmingPaidRequestId = null },
            title = { Text("Confirm successful transfer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Only continue after the external transfer has succeeded. This records the payment; it does not send money.")
                    OutlinedTextField(
                        value = paymentReference,
                        onValueChange = { paymentReference = it.take(200) },
                        label = { Text("Transfer reference / UTR") },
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
    var showDialog by remember { mutableStateOf(false) }
    var amount by remember { mutableStateOf("") }
    var upiVpa by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    var payoutError by remember { mutableStateOf<String?>(null) }
    val method = "india_manual_upi"
    val currency = "INR"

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
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Reward and payout history", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (wallet.monetizationStatus.eligible) Button(onClick = { payoutError = null; showDialog = true }) { Text("Request payout") }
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
    if (showDialog) {
        AlertDialog(
            onDismissRequest = { if (!isSubmitting) showDialog = false },
            title = { Text("Request a payout") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = amount, onValueChange = { amount = it.filter(Char::isDigit).take(12) },
                        label = { Text("Amount in paise") },
                        supportingText = { Text("INR uses paise. Example: 50000 = ₹500.") })
                    OutlinedTextField(value = upiVpa, onValueChange = { upiVpa = it.trim().take(200) }, label = { Text("UPI ID") }, supportingText = { Text("Example: name@bank. Never share your UPI PIN or OTP.") }, singleLine = true)
                    Text("Payout method: India UPI (INR)", fontWeight = FontWeight.Medium)
                    Text("Never share your UPI PIN, OTP or account password.")
                    payoutError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                Button(enabled = !isSubmitting && (amount.toLongOrNull() ?: 0L) > 0L && wallet?.monetizationStatus?.eligible == true && Regex("^[A-Za-z0-9][A-Za-z0-9._-]{1,127}@[A-Za-z0-9][A-Za-z0-9.-]{1,63}$").matches(upiVpa.trim()),
                    onClick = {
                        val amountMinor = amount.toLongOrNull()?.takeIf { it > 0L } ?: return@Button
                        isSubmitting = true
                        payoutError = null
                        onRequestPayout(amountMinor, method, currency, upiVpa.trim()) { error ->
                            isSubmitting = false
                            if (error == null) {
                                showDialog = false
                                amount = ""
                                upiVpa = ""
                            } else {
                                payoutError = error
                            }
                        }
                    }) { Text(if (isSubmitting) "Submitting..." else "Submit request") }
            },
            dismissButton = { TextButton(enabled = !isSubmitting, onClick = { showDialog = false }) { Text("Cancel") } },
        )
    }
}

/** Admin-only payout queue section. Authorization and transitions are enforced by Supabase RPCs. */
@Composable
fun CreatorWalletPanel(
    wallet: com.example.data.repository.CreatorWalletData?,
    isLoading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onRequestPayout: (amountMinor: Long, method: String, currency: String, upiVpa: String, onResult: (String?) -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showDialog by remember { mutableStateOf(false) }
    var amount by remember { mutableStateOf("") }
    var upiVpa by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    var payoutError by remember { mutableStateOf<String?>(null) }
    val method = "india_manual_upi"
    val currency = "INR"

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Creator wallet", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = onRefresh, enabled = transitioningRequestId == null) { Text("Refresh") }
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
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Reward and payout history", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (wallet.monetizationStatus.eligible) Button(onClick = { payoutError = null; showDialog = true }) { Text("Request payout") }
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
    if (showDialog) {
        AlertDialog(
            onDismissRequest = { if (!isSubmitting) showDialog = false },
            title = { Text("Request a payout") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = amount, onValueChange = { amount = it.filter(Char::isDigit).take(12) },
                        label = { Text("Amount in paise") },
                        supportingText = { Text("INR uses paise. Example: 50000 = ₹500.") })
                    OutlinedTextField(value = upiVpa, onValueChange = { upiVpa = it.trim().take(200) }, label = { Text("UPI ID") }, supportingText = { Text("Example: name@bank. Never share your UPI PIN or OTP.") }, singleLine = true)
                    Text("Payout method: India UPI (INR)", fontWeight = FontWeight.Medium)
                    Text("Never share your UPI PIN, OTP or account password.")
                    payoutError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                Button(enabled = !isSubmitting && (amount.toLongOrNull() ?: 0L) > 0L && wallet?.monetizationStatus?.eligible == true && Regex("^[A-Za-z0-9][A-Za-z0-9._-]{1,127}@[A-Za-z0-9][A-Za-z0-9.-]{1,63}$").matches(upiVpa.trim()),
                    onClick = {
                        val amountMinor = amount.toLongOrNull()?.takeIf { it > 0L } ?: return@Button
                        isSubmitting = true
                        payoutError = null
                        onRequestPayout(amountMinor, method, currency, upiVpa.trim()) { error ->
                            isSubmitting = false
                            if (error == null) {
                                showDialog = false
                                amount = ""
                                upiVpa = ""
                            } else {
                                payoutError = error
                            }
                        }
                    }) { Text(if (isSubmitting) "Submitting..." else "Submit request") }
            },
            dismissButton = { TextButton(enabled = !isSubmitting, onClick = { showDialog = false }) { Text("Cancel") } },
        )
    }
}

/** Admin-only payout queue section. Authorization and transitions are enforced by Supabase RPCs. */
@Composable
fun CreatorWalletPanel(
    wallet: com.example.data.repository.CreatorWalletData?,
    isLoading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onRequestPayout: (amountMinor: Long, method: String, currency: String, upiVpa: String, onResult: (String?) -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showDialog by remember { mutableStateOf(false) }
    var amount by remember { mutableStateOf("") }
    var upiVpa by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    var payoutError by remember { mutableStateOf<String?>(null) }
    val method = "india_manual_upi"
    val currency = "INR"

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
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Reward and payout history", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (wallet.monetizationStatus.eligible) Button(onClick = { payoutError = null; showDialog = true }) { Text("Request payout") }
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
    if (showDialog) {
        AlertDialog(
            onDismissRequest = { if (!isSubmitting) showDialog = false },
            title = { Text("Request a payout") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = amount, onValueChange = { amount = it.filter(Char::isDigit).take(12) },
                        label = { Text("Amount in paise") },
                        supportingText = { Text("INR uses paise. Example: 50000 = ₹500.") })
                    OutlinedTextField(value = upiVpa, onValueChange = { upiVpa = it.trim().take(200) }, label = { Text("UPI ID") }, supportingText = { Text("Example: name@bank. Never share your UPI PIN or OTP.") }, singleLine = true)
                    Text("Payout method: India UPI (INR)", fontWeight = FontWeight.Medium)
                    Text("Never share your UPI PIN, OTP or account password.")
                    payoutError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                Button(enabled = !isSubmitting && (amount.toLongOrNull() ?: 0L) > 0L && wallet?.monetizationStatus?.eligible == true && Regex("^[A-Za-z0-9][A-Za-z0-9._-]{1,127}@[A-Za-z0-9][A-Za-z0-9.-]{1,63}$").matches(upiVpa.trim()),
                    onClick = {
                        val amountMinor = amount.toLongOrNull()?.takeIf { it > 0L } ?: return@Button
                        isSubmitting = true
                        payoutError = null
                        onRequestPayout(amountMinor, method, currency, upiVpa.trim()) { error ->
                            isSubmitting = false
                            if (error == null) {
                                showDialog = false
                                amount = ""
                                upiVpa = ""
                            } else {
                                payoutError = error
                            }
                        }
                    }) { Text(if (isSubmitting) "Submitting..." else "Submit request") }
            },
            dismissButton = { TextButton(enabled = !isSubmitting, onClick = { showDialog = false }) { Text("Cancel") } },
        )
    }
}

/** Admin-only payout queue section. Authorization and transitions are enforced by Supabase RPCs. */
@Composable
fun CreatorWalletPanel(
    wallet: com.example.data.repository.CreatorWalletData?,
    isLoading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onRequestPayout: (amountMinor: Long, method: String, currency: String, upiVpa: String, onResult: (String?) -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showDialog by remember { mutableStateOf(false) }
    var amount by remember { mutableStateOf("") }
    var upiVpa by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    var payoutError by remember { mutableStateOf<String?>(null) }
    val method = "india_manual_upi"
    val currency = "INR"

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Creator wallet", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = onRefresh, enabled = transitioningRequestId == null) { Text("Refresh") }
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
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Reward and payout history", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (wallet.monetizationStatus.eligible) Button(onClick = { payoutError = null; showDialog = true }) { Text("Request payout") }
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
    if (showDialog) {
        AlertDialog(
            onDismissRequest = { if (!isSubmitting) showDialog = false },
            title = { Text("Request a payout") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = amount, onValueChange = { amount = it.filter(Char::isDigit).take(12) },
                        label = { Text("Amount in paise") },
                        supportingText = { Text("INR uses paise. Example: 50000 = ₹500.") })
                    OutlinedTextField(value = upiVpa, onValueChange = { upiVpa = it.trim().take(200) }, label = { Text("UPI ID") }, supportingText = { Text("Example: name@bank. Never share your UPI PIN or OTP.") }, singleLine = true)
                    Text("Payout method: India UPI (INR)", fontWeight = FontWeight.Medium)
                    Text("Never share your UPI PIN, OTP or account password.")
                    payoutError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                Button(enabled = !isSubmitting && (amount.toLongOrNull() ?: 0L) > 0L && wallet?.monetizationStatus?.eligible == true && Regex("^[A-Za-z0-9][A-Za-z0-9._-]{1,127}@[A-Za-z0-9][A-Za-z0-9.-]{1,63}$").matches(upiVpa.trim()),
                    onClick = {
                        val amountMinor = amount.toLongOrNull()?.takeIf { it > 0L } ?: return@Button
                        isSubmitting = true
                        payoutError = null
                        onRequestPayout(amountMinor, method, currency, upiVpa.trim()) { error ->
                            isSubmitting = false
                            if (error == null) {
                                showDialog = false
                                amount = ""
                                upiVpa = ""
                            } else {
                                payoutError = error
                            }
                        }
                    }) { Text(if (isSubmitting) "Submitting..." else "Submit request") }
            },
            dismissButton = { TextButton(enabled = !isSubmitting, onClick = { showDialog = false }) { Text("Cancel") } },
        )
    }
}

/** Admin-only payout queue section. Authorization and transitions are enforced by Supabase RPCs. */
@Composable
fun CreatorPayoutAdminSection(
    payouts: List<CreatorPayoutRow>,
    isLoading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onAdvancePayout: (requestId: String, nextStatus: String, paymentReference: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmingPaidRequestId by remember { mutableStateOf<String?>(null) }
    var paymentReference by remember { mutableStateOf("") }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Creator payout queue", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = onRefresh) { Text("Refresh") }
        }
        Text("Admin-only manual review. Approving or processing a request does not transfer money.")
        transitionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        transitioningRequestId?.let { Text("Updating payout request…", style = MaterialTheme.typography.bodySmall) }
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
                        if (payout.upiVpa.isNotBlank()) Text("UPI ID: ${payout.upiVpa}", style = MaterialTheme.typography.bodySmall)
                        Text("Status: ${payout.statusLabel}", style = MaterialTheme.typography.bodySmall)
                        when (payout.statusLabel) {
                            "requested" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { onAdvancePayout(payout.id, "approved", null) }) { Text("Approve") }
                                OutlinedButton(enabled = transitioningRequestId == null, onClick = { submitTransition(payout.id, "failed") }) { Text("Fail") }
                                OutlinedButton(enabled = transitioningRequestId == null, onClick = { submitTransition(payout.id, "cancelled") }) { Text("Cancel") }
                            }
                            "approved" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { onAdvancePayout(payout.id, "processing", null) }) { Text("Processing") }
                                OutlinedButton(onClick = { onAdvancePayout(payout.id, "failed", null) }) { Text("Fail") }
                                OutlinedButton(onClick = { onAdvancePayout(payout.id, "cancelled", null) }) { Text("Cancel") }
                            }
                            "processing" -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    confirmingPaidRequestId = payout.id
                                    paymentReference = ""
                                }, enabled = transitioningRequestId == null) { Text("Confirm paid") }
                                OutlinedButton(onClick = { onAdvancePayout(payout.id, "failed", null) }) { Text("Fail") }
                            }
                        }
                        if (!payout.isTerminal) {
                            Text("Confirm payment only after a successful external transfer and a valid transfer reference.",
                                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }

    confirmingPaidRequestId?.let { requestId ->
        AlertDialog(
            onDismissRequest = { confirmingPaidRequestId = null },
            title = { Text("Confirm successful manual transfer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This records a transfer that has already succeeded outside Skillect. It does not send money.")
                    OutlinedTextField(
                        value = paymentReference,
                        onValueChange = { paymentReference = it.take(200) },
                        label = { Text("Transfer reference / UTR") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = transitioningRequestId == null && paymentReference.isNotBlank(),
                    onClick = { submitTransition(requestId, "paid", paymentReference.trim(), closePaidDialog = true) },
                ) { Text(if (transitioningRequestId == requestId) "Recording…" else "Record payout") }
            },
            dismissButton = { TextButton(enabled = transitioningRequestId == null, onClick = { confirmingPaidRequestId = null }) { Text("Cancel") } },
        )
    }
}
