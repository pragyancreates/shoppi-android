package com.shoppi.app

import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.dao.ShellAccount
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TabSessionTest {
    @get:Rule val compose = createComposeRule()

    private val account = ShellAccount("user", "company", "admin", "Owner")

    @Test fun retainedSessionRejectsChangedScopeOrLostAccess() {
        val ready = TabSession.Loading.update(account, "user", Role.ADMIN)
        assertThat(ready).isInstanceOf(TabSession.Ready::class.java)
        for (invalid in listOf(null, account.copy(userId = "other"), account.copy(companyId = "other"),
            account.copy(role = "inventor"), account.copy(role = "unknown"))) {
            assertThat(ready.update(invalid, "user", Role.ADMIN)).isEqualTo(TabSession.Denied)
        }
    }

    @Test fun coldLoadingAndFirstCompositionAfterTabDisposal() {
        val tab = mutableStateOf("Dashboard")
        val session = mutableStateOf<TabSession>(TabSession.Loading)
        val commits = mutableListOf<String>()
        compose.setContent {
            ShoppiTheme {
                if (tab.value.isNotEmpty()) {
                    val name = tab.value
                    SessionGate(SessionDestination.valueOf(name), session.value) {
                        SideEffect { commits.add("content") }
                        Text("Content $name")
                    }
                    // A loading-only first composition would commit the gate before content.
                    SideEffect { commits.add("gate") }
                }
            }
        }
        for (name in listOf("Dashboard", "Invoices")) {
            compose.runOnIdle { tab.value = name }
            compose.onNodeWithText("Loading ${name.lowercase()}").assertExists()
        }
        compose.runOnIdle { session.value = TabSession.Loading.update(account, "user", Role.ADMIN) }
        for (name in listOf("Dashboard", "Invoices", "Dashboard", "Invoices")) {
            compose.runOnIdle { tab.value = "" }
            compose.runOnIdle {
                commits.clear()
                tab.value = name
            }
            compose.runOnIdle { assertThat(commits.first()).isEqualTo("content") }
            compose.onNodeWithText("Loading ${name.lowercase()}").assertDoesNotExist()
            compose.onNodeWithText("Content $name").assertExists()
        }
    }
}
