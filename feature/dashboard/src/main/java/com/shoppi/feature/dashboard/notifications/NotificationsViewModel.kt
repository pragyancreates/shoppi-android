package com.shoppi.feature.dashboard.notifications

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.clock.Clock
import com.shoppi.data.notification.NotificationRepository
import com.shoppi.model.dashboard.Notification
import com.shoppi.model.dashboard.NotificationPrefs
import com.shoppi.model.dashboard.NotificationReferenceType
import com.shoppi.model.dashboard.NotificationType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Filter tabs (web NotificationCenter.tsx FilterTab :19, labels :84-87). */
enum class NotificationTab(val label: String) {
    ALL("All"),
    UNREAD("Unread"),
    STOCK("Stock"),
    PO("PO"),
}

internal fun NotificationTab.matches(notification: Notification): Boolean = when (this) {
    NotificationTab.ALL -> true
    NotificationTab.UNREAD -> !notification.isRead
    NotificationTab.STOCK ->
        notification.type == NotificationType.LOW_STOCK || notification.type == NotificationType.ZERO_STOCK
    NotificationTab.PO ->
        notification.type == NotificationType.PO_REMINDER || notification.type == NotificationType.PO_OVERDUE
}

data class NotificationsUiState(
    val tab: NotificationTab = NotificationTab.ALL,
    val isLoading: Boolean = true,
    val loadError: Boolean = false,
    val notifications: List<Notification> = emptyList(),
    val unreadCount: Int = 0,
    val prefs: NotificationPrefs = NotificationPrefs.FACTORY,
    val prefsSavedMessage: String? = null,
)

/**
 * Notification center ViewModel (M18 spec 5.7): collects the
 * per-company repository flow behind the four web filter tabs
 * (SYSTEM rows surface only in All/Unread), delegates mark-all /
 * dismiss (hard delete) / tap (markRead + navigate), and persists
 * preference toggles immediately with the web toast copy (Dv9).
 * Init runs the generator once, best-effort (dashboard precedent):
 * a failure logs one line and never blocks the list.
 */
class NotificationsViewModel internal constructor(
    private val notificationRepository: NotificationRepository,
    private val clock: Clock,
    private val companyId: String,
    private val userId: String,
    private val todayKeyProvider: () -> String,
    private val onNavigate: (NotificationReferenceType, String?) -> Unit,
) : ViewModel() {

    private val _uiState = MutableStateFlow(NotificationsUiState())
    val uiState: StateFlow<NotificationsUiState> = _uiState

    private var allNotifications: List<Notification> = emptyList()

    private var observeJob: kotlinx.coroutines.Job? = null

    init {
        viewModelScope.launch {
            try {
                notificationRepository.generateAlerts(
                    companyId = companyId,
                    userId = userId,
                    todayKey = todayKeyProvider(),
                    nowMillis = clock.nowMillis(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("Notifications: generateAlerts failed: " + e.message)
            }
        }
        viewModelScope.launch {
            try {
                val prefs = notificationRepository.loadPrefs()
                _uiState.value = _uiState.value.copy(prefs = prefs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("Notifications: loadPrefs failed: " + e.message)
            }
        }
        startObserving()
    }

    private fun startObserving() {
        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            try {
                notificationRepository.observeNotifications(companyId).collect { rows ->
                    allNotifications = rows
                    _uiState.value = _uiState.value.copy(isLoading = false, loadError = false)
                    publish()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(isLoading = false, loadError = true)
            }
        }
    }

    /** Retry after a load failure: restart the observe collection. */
    fun onRetry() {
        _uiState.value = _uiState.value.copy(isLoading = true, loadError = false)
        startObserving()
    }

    fun onTabSelected(tab: NotificationTab) {
        _uiState.value = _uiState.value.copy(tab = tab)
        publish()
    }

    fun onMarkAllRead() {
        viewModelScope.launch { notificationRepository.markAllRead(companyId) }
    }

    fun onDismiss(id: String) {
        viewModelScope.launch { notificationRepository.dismiss(id) }
    }

    /** Tap: mark read, then navigate from the row's reference (web :44-51). */
    fun onNotificationTap(notification: Notification) {
        viewModelScope.launch { notificationRepository.markRead(notification.id) }
        onNavigate(notification.referenceType, notification.referenceId)
    }

    /**
     * Immediate per-toggle persistence (Dv9): optimistic state update,
     * then save; the web toast copy confirms. SYSTEM has no shipped
     * toggle (NotificationPreferences.tsx:16-21) and is a no-op.
     */
    fun onPrefToggled(type: NotificationType, enabled: Boolean) {
        val current = _uiState.value.prefs
        val updated = when (type) {
            NotificationType.LOW_STOCK -> current.copy(lowStock = enabled)
            NotificationType.ZERO_STOCK -> current.copy(zeroStock = enabled)
            NotificationType.PO_REMINDER -> current.copy(poReminder = enabled)
            NotificationType.PO_OVERDUE -> current.copy(poOverdue = enabled)
            NotificationType.SYSTEM -> return
        }
        _uiState.value = _uiState.value.copy(prefs = updated)
        viewModelScope.launch {
            try {
                notificationRepository.savePrefs(updated)
                _uiState.value = _uiState.value.copy(prefsSavedMessage = PREFS_SAVED_MESSAGE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("Notifications: savePrefs failed: " + e.message)
            }
        }
    }

    fun onSnackbarShown() {
        _uiState.value = _uiState.value.copy(prefsSavedMessage = null)
    }

    private fun publish() {
        val state = _uiState.value
        _uiState.value = state.copy(
            notifications = allNotifications.filter { state.tab.matches(it) },
            unreadCount = allNotifications.count { !it.isRead },
        )
    }

    private companion object {
        const val PREFS_SAVED_MESSAGE = "Notification preferences saved."
    }
}