package com.shoppi.feature.dashboard.notifications

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.notification.NotificationRepository
import com.shoppi.model.dashboard.Notification
import com.shoppi.model.dashboard.NotificationPrefs
import com.shoppi.model.dashboard.NotificationReferenceType
import com.shoppi.model.dashboard.NotificationType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.paging.PagingData
import com.shoppi.data.notification.NotificationTab
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * NotificationsViewModel pins (M18 Task 6): tab filtering incl.
 * SYSTEM placement (web NotificationCenter.tsx TAB_FILTER), mark-all
 * / dismiss delegation, tap = markRead + navigate for item/PO/none
 * references, one best-effort generateAlerts on init, and immediate
 * prefs persistence with the web toast copy (Dv9).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { kotlinx.coroutines.Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { kotlinx.coroutines.Dispatchers.resetMain() }

    private class FakeClock(private val millis: Long) : Clock {
        override fun nowMillis(): Long = millis
    }

    private class FakeNotificationRepository(
        initial: List<Notification> = FIXTURE,
    ) : NotificationRepository {
        val rows = MutableStateFlow(initial)
        var markReadIds = mutableListOf<String>()
        var markAllCompanyIds = mutableListOf<String>()
        var dismissIds = mutableListOf<String>()
        var savedPrefs = mutableListOf<NotificationPrefs>()
        var storedPrefs: NotificationPrefs = NotificationPrefs.FACTORY
        data class GenerateCall(val companyId: String, val userId: String, val todayKey: String, val nowMillis: Long)
        val generateCalls = mutableListOf<GenerateCall>()
        var generateFails = false
        var observeAttempts = 0
        var failObserveAttempts = 0

        val requests = mutableListOf<Pair<String, NotificationTab>>()
        override fun pages(companyId: String, tab: NotificationTab): Flow<PagingData<Notification>> {
            requests += companyId to tab
            return rows.map { PagingData.from(it) }
        }
        override fun observeUnreadCount(companyId: String): Flow<Int> = flow {
            observeAttempts++
            if (observeAttempts <= failObserveAttempts) throw IllegalStateException("observe boom")
            rows.collect { list -> emit(list.count { !it.isRead }) }
        }
        var failWrites = false
        var slowSave = false
        override suspend fun markRead(id: String) {
            check(!failWrites)
            markReadIds += id
            rows.value = rows.value.map { if (it.id == id) it.copy(isRead = true) else it }
        }
        override suspend fun markAllRead(companyId: String) {
            check(!failWrites)
            markAllCompanyIds += companyId
            rows.value = rows.value.map { it.copy(isRead = true) }
        }
        override suspend fun dismiss(id: String) {
            check(!failWrites)
            dismissIds += id
            rows.value = rows.value.filterNot { it.id == id }
        }
        override suspend fun loadPrefs(): NotificationPrefs = storedPrefs
        override suspend fun savePrefs(prefs: NotificationPrefs) {
            if (slowSave) {
                slowSave = false
                kotlinx.coroutines.delay(100)
            }
            if (failWrites || failNextSave) {
                failNextSave = false
                error("injected save failure")
            }
            savedPrefs += prefs
            storedPrefs = prefs
        }
        var failNextSave = false
        override suspend fun generateAlerts(companyId: String, userId: String, todayKey: String, nowMillis: Long): Int {
            generateCalls += GenerateCall(companyId, userId, todayKey, nowMillis)
            if (generateFails) throw IllegalStateException("generator boom")
            return 0
        }
    }

    private data class Nav(val type: NotificationReferenceType, val id: String?)

    private fun newViewModel(
        fake: FakeNotificationRepository = FakeNotificationRepository(),
        navigations: MutableList<Nav> = mutableListOf(),
        nowMillis: Long = NOW,
    ): NotificationsViewModel = NotificationsViewModel(
        notificationRepository = fake,
        clock = FakeClock(nowMillis),
        companyId = "company-1",
        userId = "user-1",
        todayKeyProvider = { "2026-01-15" },
        onNavigate = { type, id -> navigations += Nav(type, id) },
    )

    @Test fun failedActionsRetryIndividuallyWithoutRepeatingNavigationOrGeneration() {
        val fake = FakeNotificationRepository().apply { failWrites = true }
        val nav = mutableListOf<Nav>()
        val vm = newViewModel(fake, nav)
        vm.onNotificationTap(FIXTURE.first())
        assertThat(nav).hasSize(1)
        vm.onDismiss("n-low")
        vm.onMarkAllRead()
        vm.onPrefToggled(NotificationType.LOW_STOCK, false)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.prefs).isEqualTo(fake.storedPrefs)
        assertThat(vm.uiState.value.prefsSavedMessage).isNull()
        fake.failWrites = false
        repeat(4) {
            vm.uiState.value.failure!!.retry()
            dispatcher.scheduler.advanceUntilIdle()
        }
        assertThat(vm.uiState.value.failure).isNull()
        assertThat(fake.markReadIds).containsExactly(FIXTURE.first().id)
        assertThat(fake.dismissIds).containsExactly("n-low")
        assertThat(fake.markAllCompanyIds).containsExactly("company-1")
        assertThat(fake.storedPrefs.lowStock).isFalse()
        assertThat(nav).hasSize(1)
        assertThat(fake.generateCalls).hasSize(1)
    }

    @Test fun laterSaveExcludesFailedFieldAndRetryPreservesLaterSave() {
        val fake = FakeNotificationRepository().apply { failNextSave = true }
        val vm = newViewModel(fake)
        vm.onPrefToggled(NotificationType.LOW_STOCK, false)
        vm.onPrefToggled(NotificationType.ZERO_STOCK, false)
        dispatcher.scheduler.advanceUntilIdle()
        val partial = NotificationPrefs.FACTORY.copy(zeroStock = false)
        assertThat(fake.storedPrefs).isEqualTo(partial)
        assertThat(vm.uiState.value.prefs).isEqualTo(partial)
        val failure = vm.uiState.value.failure!!
        failure.retry()
        failure.retry()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.savedPrefs).containsExactly(partial, partial.copy(lowStock = false)).inOrder()
    }

    @Test fun rapidChangesBeforeLoadRespectStoredFieldsAndSurviveRecreation() {
        val initial = NotificationPrefs.FACTORY.copy(poReminder = false)
        val fake = FakeNotificationRepository().apply { storedPrefs = initial; slowSave = true }
        val vm = newViewModel(fake)
        vm.onPrefToggled(NotificationType.LOW_STOCK, false)
        vm.onPrefToggled(NotificationType.LOW_STOCK, true)
        vm.onPrefToggled(NotificationType.ZERO_STOCK, false)
        dispatcher.scheduler.runCurrent()
        assertThat(fake.savedPrefs).isEmpty()
        val expected = initial.copy(zeroStock = false)
        assertThat(vm.uiState.value.prefs).isEqualTo(expected)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.savedPrefs).containsExactly(initial.copy(lowStock = false), initial, expected).inOrder()
        val reopened = newViewModel(fake)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(reopened.uiState.value.prefs).isEqualTo(expected)
    }

    @Test fun onlySelectedTabsRequestPagesAndReuseTheCompanyCount() {
        val fake = FakeNotificationRepository(List(300) { FIXTURE.first().copy(id = "$it") })
        val viewModel = newViewModel(fake)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.tab).isEqualTo(NotificationTab.ALL)
        assertThat(fake.requests).containsExactly("company-1" to NotificationTab.ALL)
        val original = viewModel.pages
        viewModel.onTabSelected(NotificationTab.ALL)
        assertThat(viewModel.pages).isSameInstanceAs(original)
        viewModel.onTabSelected(NotificationTab.UNREAD)
        viewModel.onTabSelected(NotificationTab.STOCK)
        viewModel.onTabSelected(NotificationTab.PO)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.requests).containsExactlyElementsIn(NotificationTab.entries.map { "company-1" to it }).inOrder()
        assertThat(fake.observeAttempts).isEqualTo(1)
        assertThat(viewModel.uiState.value.unreadCount).isEqualTo(300)

        // Tab labels are the exact shipped web labels.
        assertThat(NotificationTab.entries.map { it.label })
            .containsExactly("All", "Unread", "Stock", "PO").inOrder()
    }

    @Test fun markAllAndDismissDelegateToRepository() {
        val fake = FakeNotificationRepository()
        val viewModel = newViewModel(fake = fake)
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onMarkAllRead()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.markAllCompanyIds).containsExactly("company-1")
        assertThat(viewModel.uiState.value.unreadCount).isEqualTo(0)

        viewModel.onDismiss("n-low")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.dismissIds).containsExactly("n-low")
        assertThat(fake.rows.value.map { it.id }).doesNotContain("n-low")
    }

    @Test fun tapMarksReadAndNavigatesForItemPoAndNone() {
        val fake = FakeNotificationRepository()
        val navigations = mutableListOf<Nav>()
        val viewModel = newViewModel(fake = fake, navigations = navigations)
        dispatcher.scheduler.advanceUntilIdle()

        fun byId(id: String) = FIXTURE.single { it.id == id }

        viewModel.onNotificationTap(byId("n-low"))
        viewModel.onNotificationTap(byId("n-po-over"))
        viewModel.onNotificationTap(byId("n-system"))
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.markReadIds).containsExactly("n-low", "n-po-over", "n-system").inOrder()
        assertThat(navigations).containsExactly(
            Nav(NotificationReferenceType.ITEM, "item-1"),
            Nav(NotificationReferenceType.PURCHASE_ORDER, "po-9"),
            Nav(NotificationReferenceType.NONE, null),
        ).inOrder()
    }

    @Test fun initGeneratesAlertsOnceBestEffort() {
        val fake = FakeNotificationRepository()
        newViewModel(fake = fake)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.generateCalls).hasSize(1)
        val call = fake.generateCalls.single()
        assertThat(call.companyId).isEqualTo("company-1")
        assertThat(call.userId).isEqualTo("user-1")
        assertThat(call.todayKey).isEqualTo("2026-01-15")
        assertThat(call.nowMillis).isEqualTo(NOW)

        val failing = FakeNotificationRepository().apply { generateFails = true }
        val viewModel = newViewModel(fake = failing)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(failing.generateCalls).hasSize(1)
        assertThat(viewModel.uiState.value.unreadCount).isEqualTo(4)
    }

    @Test fun prefTogglePersistsImmediatelyWithWebCopy() {
        val fake = FakeNotificationRepository()
        val viewModel = newViewModel(fake = fake)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.prefs).isEqualTo(NotificationPrefs.FACTORY)

        viewModel.onPrefToggled(NotificationType.LOW_STOCK, enabled = false)
        dispatcher.scheduler.advanceUntilIdle()

        val expected = NotificationPrefs.FACTORY.copy(lowStock = false)
        assertThat(fake.savedPrefs).containsExactly(expected)
        assertThat(viewModel.uiState.value.prefs).isEqualTo(expected)
        assertThat(viewModel.uiState.value.prefsSavedMessage)
            .isEqualTo("Notification preferences saved.")

        viewModel.onSnackbarShown()
        assertThat(viewModel.uiState.value.prefsSavedMessage).isNull()

        // SYSTEM has no shipped web toggle: never persisted.
        viewModel.onPrefToggled(NotificationType.SYSTEM, enabled = false)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.savedPrefs).hasSize(1)
        assertThat(viewModel.uiState.value.prefsSavedMessage).isNull()
    }

    @Test fun initialStateIsLoadingUntilFirstEmission() {
        val viewModel = newViewModel()
        assertThat(viewModel.uiState.value.isLoading).isTrue()
        assertThat(viewModel.uiState.value.loadError).isFalse()
        assertThat(viewModel.uiState.value.notifications).isEmpty()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.isLoading).isFalse()
        assertThat(viewModel.uiState.value.unreadCount).isEqualTo(4)
    }

    @Test fun observeFailureSurfacesLoadErrorAndRetryRecovers() {
        val fake = FakeNotificationRepository()
        fake.failObserveAttempts = 1
        val viewModel = newViewModel(fake = fake)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.isLoading).isFalse()
        assertThat(viewModel.uiState.value.loadError).isTrue()
        viewModel.onRetry()
        assertThat(viewModel.uiState.value.isLoading).isTrue()
        assertThat(viewModel.uiState.value.loadError).isFalse()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.isLoading).isFalse()
        assertThat(viewModel.uiState.value.loadError).isFalse()
        assertThat(viewModel.uiState.value.unreadCount).isEqualTo(4)
    }

    private companion object {
        const val NOW = 1_767_000_000_000L
        val FIXTURE = listOf(
            Notification(id = "n-low", type = NotificationType.LOW_STOCK, title = "Low Stock: Widget", message = "low", isRead = false, referenceType = NotificationReferenceType.ITEM, referenceId = "item-1", createdAtMillis = NOW),
            Notification(id = "n-zero", type = NotificationType.ZERO_STOCK, title = "Out of Stock: Gadget", message = "zero", isRead = true, referenceType = NotificationReferenceType.ITEM, referenceId = "item-2", createdAtMillis = NOW),
            Notification(id = "n-po-rem", type = NotificationType.PO_REMINDER, title = "PO Arriving Soon: PO/2", message = "rem", isRead = false, referenceType = NotificationReferenceType.PURCHASE_ORDER, referenceId = "po-2", createdAtMillis = NOW),
            Notification(id = "n-po-over", type = NotificationType.PO_OVERDUE, title = "PO Overdue: PO/9", message = "over", isRead = false, referenceType = NotificationReferenceType.PURCHASE_ORDER, referenceId = "po-9", createdAtMillis = NOW),
            Notification(id = "n-system", type = NotificationType.SYSTEM, title = "System notice", message = "sys", isRead = false, referenceType = NotificationReferenceType.NONE, referenceId = null, createdAtMillis = NOW),
        )
    }
}
