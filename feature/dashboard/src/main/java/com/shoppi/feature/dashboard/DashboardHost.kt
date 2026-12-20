package com.shoppi.feature.dashboard

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.shoppi.data.analytics.AnalyticsRepository
import com.shoppi.data.analytics.DismissedInsightsRepository
import com.shoppi.data.catalog.CustomPresetRepository
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.clock.Clock
import com.shoppi.data.clock.WallClock
import com.shoppi.data.dashboard.DashboardRepository
import com.shoppi.data.notification.NotificationRepository
import com.shoppi.model.auth.Role
import com.shoppi.model.catalog.StockStatusFilter
import kotlinx.coroutines.flow.map

/**
 * Dashboard feature host (M18 Task 4): creates the
 * [DashboardViewModel] keyed "dashboard-{companyId}-{userId}" for
 * the host lifetime and renders [DashboardScreen]. Repositories
 * are threaded from the app graph (shell wiring is T8; this host
 * is exercised directly by the dashboard device suite).
 *
 * Null-role discipline (PurchaseOrdersNavHost precedent): the
 * ViewModel creation and the role effect sit ABOVE the null-role
 * gate so hook order is unconditional across gate oscillation;
 * only the UI branch is conditional. While [role] is null the
 * host shows a loading surface; when it arrives,
 * [DashboardViewModel.updateRole] grants the permission flags.
 */
@Composable
fun DashboardHost(
    dashboardRepository: DashboardRepository,
    notificationRepository: NotificationRepository,
    customPresetRepository: CustomPresetRepository,
    presetResolver: PresetResolver,
    companyId: String,
    userId: String,
    displayName: String?,
    role: Role?,
    onMetricTap: (StockStatusFilter?) -> Unit,
    onItemTap: (String) -> Unit,
    onCreatePo: (DashboardRestockTarget) -> Unit,
    onLogReceipt: (String) -> Unit,
    onOpenPurchaseOrders: () -> Unit,
    onOpenDaybook: () -> Unit,
    onQuickAddPreset: (String?) -> Unit,
    analyticsRepository: AnalyticsRepository? = null,
    dismissedInsightsRepository: DismissedInsightsRepository? = null,
    onOpenInsights: () -> Unit = {},
    modifier: Modifier = Modifier,
    clock: Clock = WallClock,
) {
    val dashboardViewModel: DashboardViewModel = viewModel(
        key = "dashboard-" + companyId + "-" + userId,
        factory = viewModelFactory {
            initializer {
                DashboardViewModel(
                    dashboardRepository = dashboardRepository,
                    notificationRepository = notificationRepository,
                    clock = clock,
                    companyId = companyId,
                    userId = userId,
                    displayName = displayName,
                    role = role,
                    systemDefinitions = presetResolver.systemDefinitions,
                    analyticsRepository = analyticsRepository,
                    dismissedInsightsRepository = dismissedInsightsRepository,
                    observeCustomPresetLabels = {
                        customPresetRepository.observeCustomPresets(companyId, includeArchived = true).map { customs ->
                            customs.associate { it.key to it.label }
                        }
                    },
                )
            }
        },
    )
    LaunchedEffect(role) {
        dashboardViewModel.updateRole(role)
    }
    // Resume reload (M19 final-review fix 2): this host's VM is
    // retained across saveState navigation, so a dismissal made on
    // the Insights surface must be re-read when the Dashboard
    // destination resumes instead of resurrecting the card.
    LifecycleResumeEffect(dashboardViewModel) {
        dashboardViewModel.reloadDismissals()
        dashboardViewModel.onResume()
        onPauseOrDispose { }
    }
    val state by dashboardViewModel.uiState.collectAsStateWithLifecycle()

    if (role == null) {
        Box(
            modifier = modifier.fillMaxSize().testTag("dashboard-loading"),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }
        return
    }

    DashboardScreen(
        state = state,
        onMetricTap = onMetricTap,
        onItemTap = onItemTap,
        onCreatePo = onCreatePo,
        onLogReceipt = onLogReceipt,
        onOpenPurchaseOrders = onOpenPurchaseOrders,
        onOpenDaybook = onOpenDaybook,
        onQuickAddPreset = onQuickAddPreset,
        onRetry = dashboardViewModel::refresh,
        onOpenInsights = onOpenInsights,
        onApplyReorder = dashboardViewModel::onApplyReorder,
        onDismissReorder = dashboardViewModel::onDismissReorder,
        onDismissAnomaly = dashboardViewModel::onDismissAnomaly,
        onUndo = dashboardViewModel::onUndo,
        onMessageShown = dashboardViewModel::onMessageShown,
        modifier = modifier.fillMaxSize(),
    )
}