package com.shoppi.feature.dashboard.notifications

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.paging.cachedIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.clock.Clock
import com.shoppi.data.notification.NotificationTab
import com.shoppi.data.notification.NotificationRepository
import com.shoppi.model.dashboard.Notification
import com.shoppi.model.dashboard.NotificationPrefs
import com.shoppi.model.dashboard.NotificationReferenceType
import com.shoppi.model.dashboard.NotificationType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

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

    private fun pageScope() = CoroutineScope(
        viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]),
    )

    private var generation = pageScope()
    // A rapid All -> Stock -> All can conflate to the same tab before composition.
    // Observe the generation itself so the cancelled cache is never reused.
    internal var pages by mutableStateOf(notificationRepository.pages(companyId, NotificationTab.ALL).cachedIn(generation))
        private set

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
                notificationRepository.observeUnreadCount(companyId).collect { count ->
                    _uiState.value = _uiState.value.copy(isLoading = false, loadError = false, unreadCount = count)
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
        if (tab == _uiState.value.tab) return
        generation.cancel()
        generation = pageScope()
        pages = notificationRepository.pages(companyId, tab).cachedIn(generation)
        _uiState.value = _uiState.value.copy(tab = tab)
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

    private companion object {
        const val PREFS_SAVED_MESSAGE = "Notification preferences saved."
    }
}
