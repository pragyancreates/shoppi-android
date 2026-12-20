
package com.shoppi.app.shell

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.auth.SessionState
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ShellUiState(
    val currentUserName: String?,
    val currentUserRole: Role?,
    val sidebarCollapsed: Boolean = false,
    val visibleDestinations: List<ShellDestination> = emptyList(),
) {
    val groupedVisibleDestinations: List<VisibleDestinationGroup>
        get() = ShellDestinations.groupedVisibleFor(currentUserRole)
}

/**
 * Shell session state. [loadRole] is the role-loader seam wired from
 * AppGraph in MainActivity (stored roles are lowercase;
 * Role.fromStorage in :core:model parses them). A null or failed load
 * yields no role and no destinations, so the shell never renders Home
 * for an unresolvable user; MainActivity additionally locks the
 * session before composing the shell when the user row is missing.
 *
 * [loadDisplayName] resolves the profile-menu display name (the
 * LocalUser display_name); when it returns null/blank the session
 * user id is surfaced instead, matching the Task 2 fallback.
 * [loadSidebarCollapsed]/[saveSidebarCollapsed] persist the sidebar
 * preference (best-effort); [savedStateHandle] keeps the value across
 * recreation within a ViewModel lifetime and wins over the persisted
 * load when present.
 */
class ShellViewModel(
    private val sessionManager: SessionManager,
    private val loadRole: suspend (String) -> Role?,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    private val loadDisplayName: suspend (String) -> String? = { null },
    private val loadSidebarCollapsed: (suspend () -> Boolean)? = null,
    private val saveSidebarCollapsed: suspend (Boolean) -> Unit = {},
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ShellUiState(
            currentUserName = null,
            currentUserRole = null,
            sidebarCollapsed = savedStateHandle[SIDEBAR_COLLAPSED_KEY] ?: false,
            visibleDestinations = emptyList(),
        ),
    )
    val uiState: StateFlow<ShellUiState> = _uiState.asStateFlow()

    // Set by onToggleSidebarCollapsed so a slow persisted load cannot
    // overwrite an explicit toggle made while it was in flight.
    private var sidebarToggled = false

    init {
        if (loadSidebarCollapsed != null && SIDEBAR_COLLAPSED_KEY !in savedStateHandle.keys()) {
            viewModelScope.launch {
                val persisted = try {
                    loadSidebarCollapsed()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (persisted != null && !sidebarToggled) {
                    _uiState.value = _uiState.value.copy(sidebarCollapsed = persisted)
                }
            }
        }
        viewModelScope.launch {
            sessionManager.state.collect { session ->
                when (session) {
                    is SessionState.Locked -> {
                        _uiState.value = ShellUiState(
                            currentUserName = null,
                            currentUserRole = null,
                            sidebarCollapsed = _uiState.value.sidebarCollapsed,
                            visibleDestinations = emptyList(),
                        )
                    }
                    is SessionState.Unlocked -> {
                        val role = try {
                            loadRole(session.userId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                        val displayName = try {
                            loadDisplayName(session.userId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                        val current = sessionManager.state.value
                        if (current is SessionState.Unlocked && current.userId == session.userId) {
                            _uiState.value = _uiState.value.copy(
                                currentUserName = displayName?.takeIf { it.isNotBlank() }
                                    ?: session.userId,
                                currentUserRole = role,
                                visibleDestinations = ShellDestinations.visibleFor(role),
                            )
                        }
                    }
                }
            }
        }
    }

    fun onToggleSidebarCollapsed() {
        val collapsed = !_uiState.value.sidebarCollapsed
        sidebarToggled = true
        savedStateHandle[SIDEBAR_COLLAPSED_KEY] = collapsed
        _uiState.value = _uiState.value.copy(sidebarCollapsed = collapsed)
        viewModelScope.launch {
            try {
                saveSidebarCollapsed(collapsed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Persistence is best-effort: the in-memory toggle stands.
            }
        }
    }

    private companion object {
        const val SIDEBAR_COLLAPSED_KEY = "sidebarCollapsed"
    }
}
