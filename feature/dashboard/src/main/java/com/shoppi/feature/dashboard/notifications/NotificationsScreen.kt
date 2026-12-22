package com.shoppi.feature.dashboard.notifications

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import com.shoppi.data.notification.NotificationTab
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.shoppi.data.clock.Clock
import com.shoppi.data.notification.NotificationRepository
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.shoppiListImePadding
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiTabRow
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.shoppiHeading
import com.shoppi.designsystem.components.shoppiMinTouchTarget
import com.shoppi.designsystem.theme.ShoppiLayout
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.dashboard.Notification
import com.shoppi.model.dashboard.NotificationReferenceType
import com.shoppi.model.dashboard.NotificationType
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

// DS medium breakpoint (Dialogs.kt ShoppiAdaptiveSheet precedent).
private val MediumBreakpoint = 600.dp

// Relative-time buckets are minute-granular (formatRelativeTime), so a UI-local
// minute tick keeps the visible times and row descriptions current.
private const val RelativeTimeTickMillis = 60_000L

/**
 * Notification center host (M18 spec 5.7): creates the
 * [NotificationsViewModel] keyed "notifications-{companyId}-{userId}"
 * and renders [NotificationsScreen]; the gear opens the preferences
 * sheet. Adaptive presentation (builder pin): this host is a shell
 * destination with no dismiss owner, so ShoppiAdaptiveSheet (which
 * requires caller-owned dismissal) does not apply to the center
 * itself -- on medium/expanded widths the center renders as a
 * 400dp end-aligned panel (ShoppiLayout.sideSheetWidth, the web
 * sheet width), and full-width on compact. The preferences sheet
 * uses ShoppiAdaptiveSheet proper.
 */
@Composable
fun NotificationsHost(
    notificationRepository: NotificationRepository,
    companyId: String,
    userId: String,
    todayKeyProvider: () -> String,
    clock: Clock,
    onNavigate: (NotificationReferenceType, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val notificationsViewModel: NotificationsViewModel = viewModel(
        key = "notifications-" + companyId + "-" + userId,
        factory = viewModelFactory {
            initializer {
                NotificationsViewModel(
                    notificationRepository = notificationRepository,
                    clock = clock,
                    companyId = companyId,
                    userId = userId,
                    todayKeyProvider = todayKeyProvider,
                    onNavigate = onNavigate,
                )
            }
        },
    )
    val state by notificationsViewModel.uiState.collectAsStateWithLifecycle()
    val pages = androidx.compose.runtime.key(notificationsViewModel.pages) {
        notificationsViewModel.pages.collectAsLazyPagingItems()
    }
    val loads = pages.loadState
    val failed = loads.refresh is LoadState.Error || loads.append is LoadState.Error || loads.prepend is LoadState.Error
    var showPreferences by rememberSaveable { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screen: @Composable () -> Unit = {
            NotificationsScreen(
                state = state.copy(
                    notifications = pages.itemSnapshotList.items,
                    isLoading = !state.loadError && (state.isLoading ||
                        (pages.itemCount == 0 && loads.refresh is LoadState.Loading)),
                    loadError = state.loadError || failed,
                ),
                onAccess = { index -> if (index < pages.itemCount) pages[index] },
                onTabSelected = notificationsViewModel::onTabSelected,
                onMarkAllRead = notificationsViewModel::onMarkAllRead,
                onDismiss = notificationsViewModel::onDismiss,
                onNotificationTap = notificationsViewModel::onNotificationTap,
                onRetry = {
                    if (state.loadError) notificationsViewModel.onRetry()
                    pages.retry()
                },
                onOpenPreferences = { showPreferences = true },
                nowMillis = clock.nowMillis(),
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (maxWidth >= MediumBreakpoint) {
            Surface(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(ShoppiLayout.sideSheetWidth)
                    .fillMaxHeight(),
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                screen()
            }
        } else {
            screen()
        }
    }

    if (showPreferences) {
        NotificationPreferencesSheet(
            prefs = state.prefs,
            savedMessage = state.prefsSavedMessage,
            onPrefToggled = notificationsViewModel::onPrefToggled,
            onSnackbarShown = notificationsViewModel::onSnackbarShown,
            onDismiss = { showPreferences = false },
        )
    }
    state.failure?.let { failure ->
        androidx.compose.runtime.key(failure) {
            AlertDialog(
                onDismissRequest = failure.dismiss,
                text = {
                    androidx.compose.material3.Text(
                        failure.message,
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                },
                confirmButton = {
                    TextButton(onClick = failure.retry) { androidx.compose.material3.Text("Retry") }
                },
                dismissButton = {
                    TextButton(onClick = failure.dismiss) { androidx.compose.material3.Text("Cancel") }
                },
            )
        }
    }
}

/**
 * Stateless notification center (web NotificationCenter.tsx parity,
 * native presentation): header with unread badge (hidden at 0) and
 * mark-all (hidden at 0), the four filter tabs, rows with type icon /
 * title / 2-line message / relative time / unread dot / dismiss, and
 * the single "No notifications" empty state for every tab. Row tap
 * and dismiss leave through the callbacks. Relative times refresh on a
 * UI-local minute tick; [nowMillis] remains the host/VM data source.
 */
@Composable
fun NotificationsScreen(
    state: NotificationsUiState,
    onTabSelected: (NotificationTab) -> Unit,
    onMarkAllRead: () -> Unit,
    onDismiss: (String) -> Unit,
    onNotificationTap: (Notification) -> Unit,
    onOpenPreferences: () -> Unit,
    onRetry: () -> Unit = {},
    nowMillis: Long,
    modifier: Modifier = Modifier,
    onAccess: (Int) -> Unit = {},
) {
    val listState = androidx.compose.runtime.key(state.tab) { rememberLazyListState() }
    // UI state only: the VM clock is untouched. The effect is scoped to this
    // composition and cancels itself on dispose (or when the host's nowMillis
    // changes), and there is no animation to honour reduced-motion here.
    var tickNowMillis by remember { mutableLongStateOf(nowMillis) }
    LaunchedEffect(nowMillis) {
        tickNowMillis = nowMillis
        while (isActive) {
            delay(RelativeTimeTickMillis)
            tickNowMillis += RelativeTimeTickMillis
        }
    }
    Column(modifier = modifier.testTag("notifications-screen")) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ShoppiSpacing.large, vertical = ShoppiSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "Notifications", style = MaterialTheme.typography.titleMedium, modifier = Modifier.shoppiHeading())
            if (state.unreadCount > 0) {
                Spacer(modifier = Modifier.width(ShoppiSpacing.small))
                ShoppiBadge(
                    text = state.unreadCount.toString(),
                    tone = ShoppiBadgeTone.Error,
                    modifier = Modifier.testTag("notifications-unread-badge"),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            if (state.unreadCount > 0) {
                ShoppiTextButton(
                    text = "Mark All as Read",
                    onClick = onMarkAllRead,
                    modifier = Modifier.testTag("notifications-mark-all"),
                )
            }
            ShoppiIconButton(
                icon = ShoppiIcons.Settings,
                contentDescription = "Notification settings",
                onClick = onOpenPreferences,
                modifier = Modifier.testTag("notifications-settings"),
            )
        }
        HorizontalDivider()
        ShoppiTabRow(
            tabs = NotificationTab.entries.map { it.label },
            selectedIndex = state.tab.ordinal,
            onSelect = { onTabSelected(NotificationTab.entries[it]) },
            modifier = Modifier.padding(horizontal = ShoppiSpacing.small),
        )
        HorizontalDivider()
        if (state.isLoading) {
            ShoppiLoadingState(
                message = "Loading notifications...",
                modifier = Modifier.fillMaxSize().testTag("notifications-loading"),
            )
        } else if (state.loadError) {
            // The shared error state owns the only live region for this failure.
            ShoppiErrorState(
                title = "Failed to load notifications",
                message = "Your notifications could not be loaded. Please try again.",
                onRetry = onRetry,
                modifier = Modifier.fillMaxSize().testTag("notifications-error"),
            )
        } else if (state.notifications.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(ShoppiSpacing.large)
                    .testTag("notifications-empty"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = ShoppiIcons.Notifications,
                    contentDescription = null,
                    modifier = Modifier.size(ShoppiSpacing.extraLarge),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "No notifications",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = ShoppiSpacing.small),
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().shoppiListImePadding(),
            ) {
                itemsIndexed(state.notifications, key = { _, row -> row.id }) { index, notification ->
                    onAccess(index)
                    NotificationRow(
                        notification = notification,
                        nowMillis = tickNowMillis,
                        onClick = { onNotificationTap(notification) },
                        onDismiss = { onDismiss(notification.id) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

/**
 * Type icon mapping (web notification-icons.tsx): low_stock Package/
 * amber, zero_stock AlertTriangle/destructive, po_reminder cart/blue,
 * po_overdue cart/destructive, system Info/muted. The locked DS icon
 * set has no cart/triangle vectors, so Inventory2 (Package sibling),
 * Error, and Assignment (the shipped PO destination icon) stand in;
 * colors carry the web distinction.
 */
@Composable
private fun NotificationRow(
    notification: Notification,
    nowMillis: Long,
    onClick: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val (icon, tint) = when (notification.type) {
        NotificationType.LOW_STOCK -> ShoppiIcons.Inventory2 to scheme.secondary
        NotificationType.ZERO_STOCK -> ShoppiIcons.Error to scheme.error
        NotificationType.PO_REMINDER -> ShoppiIcons.Assignment to scheme.primary
        NotificationType.PO_OVERDUE -> ShoppiIcons.Assignment to scheme.error
        NotificationType.SYSTEM -> ShoppiIcons.Info to scheme.onSurfaceVariant
    }
    val container = if (notification.isRead) {
        scheme.surface
    } else {
        scheme.primary.copy(alpha = 0.05f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(container)
            .clickable(onClick = onClick)
            .shoppiMinTouchTarget()
            .padding(horizontal = ShoppiSpacing.large, vertical = ShoppiSpacing.small)
            .testTag("notification-row-" + notification.id)
            .semantics {
                // Clickable already merges the title, message and time text.
                stateDescription = if (notification.isRead) "Read" else "Unread"
            },
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier.size(ShoppiSpacing.medium),
            contentAlignment = Alignment.Center,
        ) {
            if (!notification.isRead) {
                Box(
                    modifier = Modifier
                        .size(ShoppiSpacing.small)
                        .background(scheme.primary, CircleShape)
                        .testTag("notification-unread-" + notification.id),
                )
            }
        }
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .padding(horizontal = ShoppiSpacing.small)
                .size(ShoppiSpacing.large)
                .testTag("notification-icon-" + notification.type.wireValue),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = notification.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = notification.message,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = formatRelativeTime(notification.createdAtMillis, nowMillis),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(top = ShoppiSpacing.extraSmall),
            )
        }
        ShoppiIconButton(
            icon = ShoppiIcons.Close,
            contentDescription = "Dismiss notification: ${notification.title}",
            onClick = onDismiss,
            modifier = Modifier.testTag("notification-dismiss-" + notification.id),
        )
    }
}
