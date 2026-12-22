package com.shoppi.feature.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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

private data class LayoutState(
    val greeting: String,
    val permissions: DashboardPermissions,
    val error: Boolean,
    val ready: Boolean,
    val anomalies: Boolean,
    val reorder: Boolean,
)

// Keep projections current while the screen is mounted, including when a
// section leaves the viewport. Re-entry starts from the retained snapshot.
private class Sections(private val source: StateFlow<DashboardUiState>, private val scope: CoroutineScope) {
    private fun <T> select(read: (DashboardUiState) -> T) =
        source.map { read(it) }.stateIn(scope, SharingStarted.Eagerly, read(source.value))

    val layout = select { s ->
        LayoutState(
            s.greeting, s.permissions,
            s.metrics is DashboardSectionState.Error || s.needsAttention is DashboardSectionState.Error ||
                s.poCounts is DashboardSectionState.Error || s.recentActivity is DashboardSectionState.Error ||
                s.quickAdd is DashboardSectionState.Error || s.reorderSuggestions is DashboardSectionState.Error ||
                s.anomalies is DashboardSectionState.Error,
            BuildConfig.DASHBOARD_PERF_PROBES && s.metrics is DashboardSectionState.Ready &&
                s.needsAttention is DashboardSectionState.Ready && s.poCounts is DashboardSectionState.Ready,
            (s.anomalies as? DashboardSectionState.Ready)?.value?.top?.isNotEmpty() == true,
            (s.reorderSuggestions as? DashboardSectionState.Ready)?.value?.top?.isNotEmpty() == true,
        )
    }
    val message = select { it.message }
    val metrics = select { it.metrics }
    val attention = select { Triple(it.needsAttention, it.poCounts, it.needsAttentionHealthy) }
    val activity = select { it.recentActivity }
    val quickAdd = select { it.quickAdd }
    val anomalies = select { it.anomalies }
    val reorder = select { it.reorderSuggestions }
}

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
    state: StateFlow<DashboardUiState>,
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
    val sections = androidx.compose.runtime.key(state) {
        val scope = rememberCoroutineScope()
        remember { Sections(state, scope) }
    }
    val layout by sections.layout.collectAsStateWithLifecycle()
    val currentMessage by sections.message.collectAsStateWithLifecycle()
    val scroll = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(currentMessage) {
        val message = currentMessage ?: return@LaunchedEffect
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
    val readiness = if (layout.ready) {
        Modifier.semantics {
            testTagsAsResourceId = true
            testTag = if (layout.permissions.canViewAnalytics) "benchmarkDashboardReady"
                else "benchmarkDashboardDenied"
        }
    } else Modifier
    BoxWithConstraints(modifier = modifier.fillMaxSize().then(readiness)) {
        val expanded = maxWidth >= ExpandedBreakpoint
        LazyColumn(
            state = scroll,
            modifier = Modifier.fillMaxSize().testTag("dashboard-list"),
            contentPadding = PaddingValues(
                horizontal = if (expanded) ShoppiSpacing.screenHorizontalTablet else ShoppiSpacing.screenHorizontalPhone,
                vertical = ShoppiSpacing.large,
            ),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
        ) {
            item("greeting") {
                DashboardGreetingHeader(greeting = layout.greeting, modifier = Modifier.fillMaxWidth())
            }
            if (layout.error) item("error") {
                DashboardErrorBanner(onRetry = onRetry, modifier = Modifier.fillMaxWidth())
            }
            item("metrics") {
                DashboardMetricCards(
                    metrics = sections.metrics.collectAsStateWithLifecycle().value,
                    compact = !expanded,
                    onMetricTap = onMetricTap,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item("attention") {
                @Composable
                fun Attention(modifier: Modifier) {
                    val (needs, counts, healthy) = sections.attention.collectAsStateWithLifecycle().value
                    DashboardNeedsAttentionSection(
                        needs = needs,
                        poCounts = counts,
                        healthy = healthy,
                        permissions = layout.permissions,
                        onMetricTap = onMetricTap,
                        onItemTap = onItemTap,
                        onCreatePo = onCreatePo,
                        onLogReceipt = onLogReceipt,
                        onOpenPurchaseOrders = onOpenPurchaseOrders,
                        onRetry = onRetry,
                        modifier = modifier,
                    )
                }
                if (expanded) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
                    ) {
                        Attention(Modifier.weight(1.25f))
                        DashboardRecentActivitySection(
                            recent = sections.activity.collectAsStateWithLifecycle().value,
                            onOpenDaybook = onOpenDaybook,
                            onRetry = onRetry,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    Attention(Modifier.fillMaxWidth())
                }
            }
            if (!expanded) item("activity") {
                DashboardRecentActivitySection(
                    recent = sections.activity.collectAsStateWithLifecycle().value,
                    onOpenDaybook = onOpenDaybook,
                    onRetry = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (layout.permissions.canCreateItem) item("quick-add") {
                DashboardQuickAddSection(
                    quickAdd = sections.quickAdd.collectAsStateWithLifecycle().value,
                    onQuickAddPreset = onQuickAddPreset,
                    onRetry = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // M19 insight sections (spec 5.4): after Quick Add, anomaly
            // before reorder (builder-verified web order); gated
            // fail-closed on VIEW_ANALYTICS, hidden when empty/pending.
            if (layout.permissions.canViewAnalytics && layout.anomalies) item("anomalies") {
                DashboardAnomalySection(
                    section = sections.anomalies.collectAsStateWithLifecycle().value,
                    onDismissAnomaly = onDismissAnomaly,
                    onItemTap = onItemTap,
                    onOpenInsights = onOpenInsights,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (layout.permissions.canViewAnalytics && layout.reorder) item("reorder") {
                DashboardReorderSection(
                    section = sections.reorder.collectAsStateWithLifecycle().value,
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
