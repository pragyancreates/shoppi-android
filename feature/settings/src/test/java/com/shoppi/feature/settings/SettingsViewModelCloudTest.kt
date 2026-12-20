package com.shoppi.feature.settings

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.clock.Clock
import com.shoppi.data.settings.SettingsResult
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.model.auth.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/** M22 Task 7: Settings cloud link derivation and C7 sign-out semantics. */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelCloudTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var sessionManager: SessionManager

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        })
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newVm(
        role: Role? = Role.ADMIN,
        link: CloudLinkSnapshot = CloudLinkSnapshot(),
        signOutResult: Boolean = true,
        signOutThrows: Boolean = false,
        linkCalls: MutableList<Int> = mutableListOf(),
    ): SettingsViewModel = SettingsViewModel(
        sessionManager = sessionManager,
        loadCompanyId = { "company-1" },
        loadRole = { role },
        observeCompany = { flowOf(sampleCompany()) },
        saveShopOwner = { id, _ -> SettingsResult.Success(id) },
        loadCloudLink = {
            linkCalls += 1
            link
        },
        cloudSignOut = {
            if (signOutThrows) throw IllegalStateException("offline revoke failed")
            signOutResult
        },
    )

    private fun unlockAdmin() = sessionManager.unlock("admin-1")

    @Test
    fun `linked state derives from cloud link snapshot and local company name`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newVm(
            link = CloudLinkSnapshot(
                configured = true,
                linked = true,
                status = "suspended",
                email = "owner@example.invalid",
            ),
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.access).isEqualTo(SettingsAccess.Ready)
        assertThat(state.cloud.configured).isTrue()
        assertThat(state.cloud.linked).isTrue()
        assertThat(state.cloud.companyName).isEqualTo("Synthetic Cloud Store")
        assertThat(state.cloud.email).isEqualTo("owner@example.invalid")
        assertThat(state.cloud.suspended).isTrue()
    }

    @Test
    fun `unconfigured cloud stays hidden even when a stale link snapshot arrives`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newVm(
            link = CloudLinkSnapshot(
                configured = false,
                linked = true,
                status = "active",
                email = "stale@example.invalid",
            ),
        )
        advanceUntilIdle()

        assertThat(vm.uiState.value.cloud.configured).isFalse()
        assertThat(vm.uiState.value.cloud.linked).isFalse()
        assertThat(vm.uiState.value.cloud.visible).isFalse()
    }

    @Test
    fun `inventor never gets a cloud state entry`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newVm(
            role = Role.INVENTOR,
            link = CloudLinkSnapshot(configured = true, linked = true, email = "owner@example.invalid"),
        )
        advanceUntilIdle()

        assertThat(vm.uiState.value.access).isEqualTo(SettingsAccess.Restricted)
        assertThat(vm.uiState.value.cloud).isEqualTo(SettingsCloudState())
    }

    @Test
    fun `authenticated but not imported link snapshot stays unlinked`() = runTest(dispatcher) {
        unlockAdmin()
        // AppGraph supplies linked=false when the session exists but the
        // import-written cloud_company_id is absent (BlockedChoice dismissed).
        val vm = newVm(
            link = CloudLinkSnapshot(
                configured = true,
                linked = false,
                status = "suspended",
                email = "signer@example.invalid",
            ),
        )
        advanceUntilIdle()

        assertThat(vm.uiState.value.cloud.linked).isFalse()
        assertThat(vm.uiState.value.cloud.email).isEqualTo("signer@example.invalid")
    }

    @Test
    fun `cloud sign out clears linked state when revoke reports offline failure`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newVm(
            link = CloudLinkSnapshot(configured = true, linked = true, email = "owner@example.invalid"),
            signOutResult = false,
        )
        advanceUntilIdle()
        assertThat(vm.uiState.value.cloud.linked).isTrue()

        vm.onEvent(SettingsEvent.CloudSignOutRequested)
        advanceUntilIdle()

        assertThat(vm.uiState.value.cloud.linked).isFalse()
        assertThat(vm.uiState.value.cloud.email).isNull()
        assertThat(vm.uiState.value.cloud.message).isEqualTo(CLOUD_OFFLINE_SIGNOUT_NOTICE)
        assertThat(vm.uiState.value.cloud.busy).isFalse()
    }

    @Test
    fun `cloud sign out clears linked state even when revoke throws`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newVm(
            link = CloudLinkSnapshot(configured = true, linked = true, email = "owner@example.invalid"),
            signOutThrows = true,
        )
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.CloudSignOutRequested)
        advanceUntilIdle()

        assertThat(vm.uiState.value.cloud.linked).isFalse()
        assertThat(vm.uiState.value.cloud.message).isEqualTo(CLOUD_OFFLINE_SIGNOUT_NOTICE)
    }

    @Test
    fun `cloud sign in entry is a one-shot request`() = runTest(dispatcher) {
        unlockAdmin()
        val vm = newVm(link = CloudLinkSnapshot(configured = true, linked = false))
        advanceUntilIdle()

        vm.onEvent(SettingsEvent.CloudSignInRequested)
        assertThat(vm.uiState.value.cloudSignInRequested).isTrue()
        vm.onEvent(SettingsEvent.CloudSignInConsumed)
        assertThat(vm.uiState.value.cloudSignInRequested).isFalse()
    }

    private companion object {
        fun sampleCompany(): CompanyEntity = CompanyEntity(
            id = "company-1",
            name = "Synthetic Cloud Store",
            gstin = null,
            phone = null,
            email = null,
            addressLine1 = null,
            addressLine2 = null,
            city = null,
            state = null,
            stateCode = null,
            pincode = null,
            invoicePrefix = "SYN",
            bankName = null,
            bankAccountHolder = null,
            bankAccountNumber = null,
            bankBranch = null,
            bankIfsc = null,
            shopType = "retail",
            onboardingCompletedAt = 1L,
            cloudCompanyId = "synthetic-cloud-company",
            createdAt = 100L,
            updatedAt = 100L,
            rowVersion = 1L,
            deletedAt = null,
        )
    }
}
