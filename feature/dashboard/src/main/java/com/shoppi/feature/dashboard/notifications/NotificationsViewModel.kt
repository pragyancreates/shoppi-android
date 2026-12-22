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
import kotlinx.coroutines.channels.Channel

class NotificationFailure(val message: String, val retry: () -> Unit, val dismiss: () -> Unit)

data class NotificationsUiState(
    val tab: NotificationTab = NotificationTab.ALL,
    val isLoading: Boolean = true,
    val loadError: Boolean = false,
    val notifications: List<Notification> = emptyList(),
    val unreadCount: Int = 0,
    val prefs: NotificationPrefs = NotificationPrefs.FACTORY,
    val prefsSavedMessage: String? = null,
    val failure: NotificationFailure? = null,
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
    private val failures = ArrayDeque<NotificationFailure>()
    private val pending = mutableListOf<Toggle>()
    private val changes = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private var stored = NotificationPrefs.FACTORY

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
            refreshPrefs()
            for (change in changes) change()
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

    private fun report(message: String, retry: () -> Unit) {
        lateinit var failure: NotificationFailure
        fun consume(): Boolean {
            if (failures.firstOrNull() !== failure) return false
            failures.removeFirst()
            _uiState.value = _uiState.value.copy(failure = failures.firstOrNull())
            return true
        }
        failure = NotificationFailure(message, { if (consume()) retry() }, { consume() })
        failures.addLast(failure)
        _uiState.value = _uiState.value.copy(failure = failures.first(), prefsSavedMessage = null)
    }

    private fun write(message: String, action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                report(message) { write(message, action) }
            }
        }
    }

    fun onMarkAllRead() {
        write("Couldn’t mark all notifications as read.") { notificationRepository.markAllRead(companyId) }
    }

    fun onDismiss(id: String) {
        write("Couldn’t dismiss notification.") { notificationRepository.dismiss(id) }
    }

    /** Tap: mark read, then navigate from the row's reference (web :44-51). */
    fun onNotificationTap(notification: Notification) {
        write("Couldn’t mark notification as read.") { notificationRepository.markRead(notification.id) }
        onNavigate(notification.referenceType, notification.referenceId)
    }

    /**
     * Immediate per-toggle persistence (Dv9): optimistic state update,
     * then save; the web toast copy confirms. SYSTEM has no shipped
     * toggle (NotificationPreferences.tsx:16-21) and is a no-op.
     */
    fun onPrefToggled(type: NotificationType, enabled: Boolean) {
        if (type == NotificationType.SYSTEM) return
        val change = Toggle(type, enabled)
        pending.add(change)
        publishPrefs()
        changes.trySend { save(change) }
    }

    private class Toggle(val type: NotificationType, val enabled: Boolean) {
        fun applyTo(current: NotificationPrefs) = when (type) {
            NotificationType.LOW_STOCK -> current.copy(lowStock = enabled)
            NotificationType.ZERO_STOCK -> current.copy(zeroStock = enabled)
            NotificationType.PO_REMINDER -> current.copy(poReminder = enabled)
            NotificationType.PO_OVERDUE -> current.copy(poOverdue = enabled)
            NotificationType.SYSTEM -> current
        }
    }

    private fun publishPrefs(saved: Boolean = false) {
        _uiState.value = _uiState.value.copy(
            prefs = pending.fold(stored) { prefs, change -> change.applyTo(prefs) },
            prefsSavedMessage = PREFS_SAVED_MESSAGE.takeIf { saved && pending.isEmpty() && failures.isEmpty() },
        )
    }

    private suspend fun refreshPrefs() {
        try {
            stored = notificationRepository.loadPrefs()
            publishPrefs()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            report("Couldn’t load notification preferences.") { changes.trySend { refreshPrefs() } }
        }
    }

    // Room stores one payload. Rebase each intent on disk, never on a failed optimistic edit.
    private suspend fun save(change: Toggle) {
        var saved = false
        try {
            stored = notificationRepository.loadPrefs()
            val updated = change.applyTo(stored)
            notificationRepository.savePrefs(updated)
            stored = updated
            saved = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            val latest = pending.last { it.type == change.type }
            report("Couldn’t save notification preferences.") {
                onPrefToggled(latest.type, latest.enabled)
            }
            refreshPrefs()
        }
        pending.remove(change)
        publishPrefs(saved)
    }

    fun onSnackbarShown() {
        _uiState.value = _uiState.value.copy(prefsSavedMessage = null)
    }

    private companion object {
        const val PREFS_SAVED_MESSAGE = "Notification preferences saved."
    }
}
