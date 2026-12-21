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
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text("Creator earnings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("A better creator earnings experience is on the way.", style = MaterialTheme.typography.bodyMedium)
        }
        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                )
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Coming Soon", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        "Creator earnings, wallet balances, payout history and withdrawals are being prepared for a future release. They are not available in Skillect 2.2.9.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "Your existing account and community features are not affected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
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
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Creator payout management", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Card {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Coming Soon", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("The updated creator payment and payout system is planned for Skillect 2.3.0. Payout actions are unavailable in 2.2.9.")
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
    onRequestPayout: (amountMinor: Long, method: String, currency: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Creator earnings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            )
        ) {
            Column(
                Modifier.fillMaxWidth().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Coming Soon", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "The creator earnings dashboard, wallet balances, payout history and withdrawals are being prepared for a future release. These features are unavailable in Skillect 2.2.9.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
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
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Creator payout management", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Card {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Coming Soon", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("The updated creator payment and payout system is planned for Skillect 2.3.0. Payout approvals and status changes are unavailable in 2.2.9.")
            }
        }
    }
}
