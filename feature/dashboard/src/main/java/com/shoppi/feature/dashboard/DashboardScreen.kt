package com.shoppi.feature.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.analytics.AnomalyAlert
import com.shoppi.model.analytics.ReorderAnalysis
import com.shoppi.model.catalog.StockStatusFilter

// Shell adaptive precedent (ShoppiShell.kt): expanded width >= 840dp
// gets the two-column needs-attention/activity arrangement (web
// lg:grid-cols-[1.25fr_1fr]); below it the phone stack.
private val ExpandedBreakpoint = 840.dp

/**
 * Stateless dashboard home screen (M18 spec 5.2-5.5, M19 spec
 * 5.4): greeting, metric cards, needs attention with restock
 * actions, recent activity, preset quick-add, then the insight
 * sections (unusual movements, suggested orders). All navigation
 * leaves through
 * the callbacks below; restock buttons only emit
 * [DashboardRestockTarget] / item-id intents (PO prefill lands in T5).
 */
@Composable
fun DashboardScreen(
    state: DashboardUiState,
    onMetricTap: (StockStatusFilter?) -> Unit,
    onItemTap: (String) -> Unit,
    onCreatePo: (DashboardRestockTarget) -> Unit,
    onLogReceipt: (String) -> Unit,
    onOpenPurchaseOrders: () -> Unit,
    onOpenDaybook: () -> Unit,
    onQuickAddPreset: (String?) -> Unit,
    onRetry: () -> Unit,
    onOpenInsights: () -> Unit = {},
    onApplyReorder: suspend (ReorderAnalysis) -> Boolean = { false },
    onDismissReorder: (ReorderAnalysis) -> Unit = {},
    onDismissAnomaly: (AnomalyAlert) -> Unit = {},
    onUndo: () -> Unit = {},
    onMessageShown: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = message.text,
            actionLabel = if (message.hasUndo) "Undo" else null,
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) {
            onUndo()
        } else {
            onMessageShown()
        }
    }
    // Compact screens place Needs Attention below the fold. Expose its state
    // to the benchmark without scrolling or changing the visible layout.
    val readiness = if (BuildConfig.DASHBOARD_PERF_PROBES &&
        state.metrics is DashboardSectionState.Ready &&
        state.needsAttention is DashboardSectionState.Ready &&
        state.poCounts is DashboardSectionState.Ready
    ) {
        Modifier.semantics {
            testTagsAsResourceId = true
            testTag = if (state.permissions.canViewAnalytics) "benchmarkDashboardReady"
                else "benchmarkDashboardDenied"
        }
    } else Modifier
    BoxWithConstraints(modifier = modifier.fillMaxSize().then(readiness)) {
        val expanded = maxWidth >= ExpandedBreakpoint
        val hasError = state.metrics is DashboardSectionState.Error ||
            state.needsAttention is DashboardSectionState.Error ||
            state.poCounts is DashboardSectionState.Error ||
            state.recentActivity is DashboardSectionState.Error ||
            state.quickAdd is DashboardSectionState.Error ||
            state.reorderSuggestions is DashboardSectionState.Error ||
            state.anomalies is DashboardSectionState.Error
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    horizontal = if (expanded) ShoppiSpacing.screenHorizontalTablet else ShoppiSpacing.screenHorizontalPhone,
                    vertical = ShoppiSpacing.large,
                ),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
        ) {
            DashboardGreetingHeader(greeting = state.greeting, modifier = Modifier.fillMaxWidth())
            if (hasError) {
                DashboardErrorBanner(onRetry = onRetry, modifier = Modifier.fillMaxWidth())
            }
            DashboardMetricCards(
                metrics = state.metrics,
                compact = !expanded,
                onMetricTap = onMetricTap,
                modifier = Modifier.fillMaxWidth(),
            )
            if (expanded) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
                ) {
                    DashboardNeedsAttentionSection(
                        needs = state.needsAttention,
                        poCounts = state.poCounts,
                        healthy = state.needsAttentionHealthy,
                        permissions = state.permissions,
                        onMetricTap = onMetricTap,
                        onItemTap = onItemTap,
                        onCreatePo = onCreatePo,
                        onLogReceipt = onLogReceipt,
                        onOpenPurchaseOrders = onOpenPurchaseOrders,
                        onRetry = onRetry,
                        modifier = Modifier.weight(1.25f),
                    )
                    DashboardRecentActivitySection(
                        recent = state.recentActivity,
                        onOpenDaybook = onOpenDaybook,
                        onRetry = onRetry,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                DashboardNeedsAttentionSection(
                    needs = state.needsAttention,
                    poCounts = state.poCounts,
                    healthy = state.needsAttentionHealthy,
                    permissions = state.permissions,
                    onMetricTap = onMetricTap,
                    onItemTap = onItemTap,
                    onCreatePo = onCreatePo,
                    onLogReceipt = onLogReceipt,
                    onOpenPurchaseOrders = onOpenPurchaseOrders,
                    onRetry = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                )
                DashboardRecentActivitySection(
                    recent = state.recentActivity,
                    onOpenDaybook = onOpenDaybook,
                    onRetry = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (state.permissions.canCreateItem) {
                DashboardQuickAddSection(
                    quickAdd = state.quickAdd,
                    onQuickAddPreset = onQuickAddPreset,
                    onRetry = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // M19 insight sections (spec 5.4): after Quick Add, anomaly
            // before reorder (builder-verified web order); gated
            // fail-closed on VIEW_ANALYTICS, hidden when empty/pending.
            if (state.permissions.canViewAnalytics) {
                DashboardAnomalySection(
                    section = state.anomalies,
                    onDismissAnomaly = onDismissAnomaly,
                    onItemTap = onItemTap,
                    onOpenInsights = onOpenInsights,
                    modifier = Modifier.fillMaxWidth(),
                )
                DashboardReorderSection(
                    section = state.reorderSuggestions,
                    onApplyReorder = onApplyReorder,
                    onDismissReorder = onDismissReorder,
                    onOpenInsights = onOpenInsights,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(ShoppiSpacing.large),
        ) { snackbarData ->
            ShoppiSnackbar(
                text = snackbarData.visuals.message,
                actionLabel = snackbarData.visuals.actionLabel,
                onAction = { snackbarData.performAction() },
            )
        }
    }
}
