package com.shoppi.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.shoppi.database.dao.ShellAccount
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.auth.Role

/** Lives for one unlocked shell. Never switch a retained ViewModel to another company. */
internal sealed interface TabSession {
    data object Loading : TabSession
    data object Denied : TabSession
    data object Failed : TabSession
    data class Ready(val userId: String, val companyId: String, val displayName: String, val role: Role) : TabSession

    fun update(account: ShellAccount?, userId: String, role: Role): TabSession {
        if (this == Denied || account == null || account.userId != userId ||
            (this is Ready && companyId != account.companyId)
        ) return Denied
        val active = try {
            Role.fromStorage(account.role)
        } catch (_: IllegalArgumentException) {
            return Denied
        }
        return if (active == role) Ready(userId, account.companyId, account.displayName, active) else Denied
    }
}

internal enum class SessionDestination(val loading: String, val subject: String) {
    Dashboard("Loading dashboard", "Dashboard is"),
    Invoices("Loading invoices", "Invoices are"),
}

@Composable
internal fun SessionGate(tab: SessionDestination, session: TabSession, content: @Composable (TabSession.Ready) -> Unit) {
    when (session) {
        is TabSession.Ready -> content(session)
        TabSession.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            ShoppiLoadingState(message = tab.loading)
        }
        else -> Box(Modifier.fillMaxSize().padding(ShoppiSpacing.large), contentAlignment = Alignment.Center) {
            Text(
                if (session == TabSession.Failed) "${tab.subject} unavailable right now. Please try again."
                else "${tab.subject} unavailable until you sign in.",
            )
        }
    }
}
