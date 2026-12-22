package com.shoppi.feature.dashboard.search

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.search.GlobalSearchRepository
import com.shoppi.model.auth.Role
import com.shoppi.model.dashboard.SearchCustomerResult
import com.shoppi.model.dashboard.SearchInvoiceResult
import com.shoppi.model.dashboard.SearchItemResult
import com.shoppi.model.dashboard.SearchPoResult
import com.shoppi.model.dashboard.SearchSupplierResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * M18 Task 7 VM pins: 300ms debounce coalescing, stale-response
 * discard via flatMapLatest, blank query -> pages/actions only,
 * permission shaping (ADMIN vs INVENTOR differ only on the
 * MANAGE_SETTINGS pages), label substring filtering, and
 * per-section error degradation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GlobalSearchViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { kotlinx.coroutines.Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { kotlinx.coroutines.Dispatchers.resetMain() }

    private class FakeGlobalSearchRepository : GlobalSearchRepository {
        val itemQueries = mutableListOf<String>()
        val otherSections = mutableListOf<String>()
        var items: List<SearchItemResult> = listOf(SearchItemResult("i1", "Alpha", "ALP-1"))
        var customers: List<SearchCustomerResult> =
            listOf(SearchCustomerResult("c1", "Asha", "9876543210"))
        var invoices: List<SearchInvoiceResult> =
            listOf(SearchInvoiceResult("inv1", "INV/1", "Asha"))
        var suppliers: List<SearchSupplierResult> =
            listOf(SearchSupplierResult("s1", "Beta", "9000011111"))
        var purchaseOrders: List<SearchPoResult> =
            listOf(SearchPoResult("po1", "PO/1", "Beta"))
        var itemsGate: CompletableDeferred<Unit>? = null
        var gatedItems: List<SearchItemResult> = emptyList()
        var failCustomers: Boolean = false

        override suspend fun searchItems(companyId: String, query: String): List<SearchItemResult> {
            itemQueries += query
            itemsGate?.await()
            return if (itemsGate != null) gatedItems else items
        }

        override suspend fun searchCustomers(
            companyId: String,
            query: String,
        ): List<SearchCustomerResult> {
            otherSections += "customers"
            if (failCustomers) throw IllegalStateException("customers boom")
            return customers
        }

        override suspend fun searchInvoices(
            companyId: String,
            query: String,
        ): List<SearchInvoiceResult> = invoices.also { otherSections += "invoices" }

        override suspend fun searchSuppliers(
            companyId: String,
            query: String,
        ): List<SearchSupplierResult> = suppliers.also { otherSections += "suppliers" }

        override suspend fun searchPurchaseOrders(
            companyId: String,
            query: String,
        ): List<SearchPoResult> = purchaseOrders.also { otherSections += "orders" }
    }

    private fun newViewModel(
        fake: FakeGlobalSearchRepository = FakeGlobalSearchRepository(),
        role: Role = Role.ADMIN,
    ): GlobalSearchViewModel = GlobalSearchViewModel(fake, "company-1", role)

    @Test
    fun slowItemsDoNotBlockOtherSectionsButResultsPublishTogether() {
        val gate = CompletableDeferred<Unit>()
        val fake = FakeGlobalSearchRepository().apply { itemsGate = gate }
        val vm = newViewModel(fake)
        vm.onQueryChange("alpha")
        dispatcher.scheduler.advanceTimeBy(300)
        dispatcher.scheduler.runCurrent()
        assertThat(fake.itemQueries).containsExactly("alpha")
        assertThat(fake.otherSections).containsExactly("customers", "invoices", "suppliers", "orders")
        assertThat(vm.uiState.value.query).isEmpty()
        gate.complete(Unit)
        dispatcher.scheduler.runCurrent()
        assertThat(vm.uiState.value.purchaseOrders).isEqualTo(fake.purchaseOrders)
    }

    @Test
    fun blankQueryShowsAllPagesAndActionsWithoutCallingRepository() {
        val fake = FakeGlobalSearchRepository()
        val viewModel = newViewModel(fake)
        // Initial (blank) state is available before any debounce.
        assertThat(viewModel.uiState.value.pages).hasSize(13)
        assertThat(viewModel.uiState.value.actions).hasSize(4)
        assertThat(viewModel.uiState.value.items).isEmpty()
        assertThat(viewModel.uiState.value.customers).isEmpty()
        dispatcher.scheduler.advanceTimeBy(1_000)
        dispatcher.scheduler.runCurrent()
        assertThat(fake.itemQueries).isEmpty()
        assertThat(viewModel.uiState.value.pages).hasSize(13)
        assertThat(viewModel.uiState.value.showNoResults).isFalse()
    }

    @Test
    fun inventorLosesManageSettingsPagesAdminKeepsThem() {
        val admin = newViewModel(role = Role.ADMIN)
        val inventorFake = FakeGlobalSearchRepository()
        val inventor = newViewModel(inventorFake, Role.INVENTOR)
        assertThat(inventor.uiState.value.pages).containsNoneOf(
            SearchPageKind.TALLY_IMPORT,
            SearchPageKind.SETTINGS,
        )
        assertThat(inventor.uiState.value.pages).hasSize(11)
        assertThat(admin.uiState.value.pages).contains(SearchPageKind.SETTINGS)
        assertThat(inventor.uiState.value.actions).hasSize(4)
        // Entity permission sets are identical for both roles.
        assertThat(inventor.uiState.value.pages)
            .containsExactlyElementsIn(admin.uiState.value.pages.filter {
                it != SearchPageKind.TALLY_IMPORT && it != SearchPageKind.SETTINGS
            })
            .inOrder()
    }

    @Test
    fun pageAndActionLabelsFilterBySubstringCaseInsensitively() {
        val fake = FakeGlobalSearchRepository()
        val viewModel = newViewModel(fake)
        viewModel.onQueryChange("SETTINGS")
        dispatcher.scheduler.advanceTimeBy(300)
        dispatcher.scheduler.runCurrent()
        assertThat(viewModel.uiState.value.pages)
            .containsExactly(SearchPageKind.SETTINGS)
        assertThat(viewModel.uiState.value.actions).isEmpty()

        viewModel.onQueryChange("new item")
        dispatcher.scheduler.advanceTimeBy(300)
        dispatcher.scheduler.runCurrent()
        assertThat(viewModel.uiState.value.actions)
            .containsExactly(SearchActionKind.NEW_ITEM)
    }

    @Test
    fun debounceCoalescesRapidTypingIntoOneRepositoryCall() {
        val fake = FakeGlobalSearchRepository()
        val viewModel = newViewModel(fake)
        viewModel.onQueryChange("a")
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        viewModel.onQueryChange("ab")
        dispatcher.scheduler.advanceTimeBy(100)
        dispatcher.scheduler.runCurrent()
        viewModel.onQueryChange("abc")
        dispatcher.scheduler.advanceTimeBy(299)
        dispatcher.scheduler.runCurrent()
        assertThat(fake.itemQueries).isEmpty()
        dispatcher.scheduler.advanceTimeBy(1)
        dispatcher.scheduler.runCurrent()
        assertThat(fake.itemQueries).containsExactly("abc")
        assertThat(viewModel.uiState.value.items).hasSize(1)
    }

    @Test
    fun staleResponseIsDiscardedAfterNewerQueryWins() {
        val fake = FakeGlobalSearchRepository()
        val viewModel = newViewModel(fake)
        val gate = CompletableDeferred<Unit>()
        fake.itemsGate = gate
        fake.gatedItems = listOf(SearchItemResult("slow", "Slow", "SLOW"))
        viewModel.onQueryChange("slow")
        dispatcher.scheduler.advanceTimeBy(300)
        dispatcher.scheduler.runCurrent()
        assertThat(fake.itemQueries).containsExactly("slow")

        // Newer query completes while the first is still gated.
        fake.itemsGate = null
        fake.items = listOf(SearchItemResult("fast", "Fast", "FAST"))
        viewModel.onQueryChange("fast")
        dispatcher.scheduler.advanceTimeBy(300)
        dispatcher.scheduler.runCurrent()
        assertThat(viewModel.uiState.value.items.map { it.id })
            .containsExactly("fast")

        // Releasing the stale gate must not overwrite the newer state.
        gate.complete(Unit)
        dispatcher.scheduler.advanceTimeBy(1_000)
        dispatcher.scheduler.runCurrent()
        assertThat(viewModel.uiState.value.items.map { it.id })
            .containsExactly("fast")
    }

    @Test
    fun sectionErrorDegradesToEmptySectionWithoutCrashing() {
        val fake = FakeGlobalSearchRepository()
        fake.failCustomers = true
        val viewModel = newViewModel(fake)
        viewModel.onQueryChange("a")
        dispatcher.scheduler.advanceTimeBy(300)
        dispatcher.scheduler.runCurrent()
        assertThat(viewModel.uiState.value.customers).isEmpty()
        assertThat(viewModel.uiState.value.items).hasSize(1)
        assertThat(viewModel.uiState.value.invoices).hasSize(1)
        assertThat(viewModel.uiState.value.showNoResults).isFalse()
    }

    @Test
    fun nonBlankZeroTotalShowsNoResultsFlag() {
        val fake = FakeGlobalSearchRepository()
        fake.items = emptyList()
        fake.customers = emptyList()
        fake.invoices = emptyList()
        fake.suppliers = emptyList()
        fake.purchaseOrders = emptyList()
        val viewModel = newViewModel(fake)
        viewModel.onQueryChange("zzzznomatch")
        dispatcher.scheduler.advanceTimeBy(300)
        dispatcher.scheduler.runCurrent()
        assertThat(viewModel.uiState.value.pages).isEmpty()
        assertThat(viewModel.uiState.value.actions).isEmpty()
        assertThat(viewModel.uiState.value.showNoResults).isTrue()
    }

    @Test
    fun whitespaceOnlyQueryBehavesAsBlank() {
        val fake = FakeGlobalSearchRepository()
        val viewModel = newViewModel(fake)
        viewModel.onQueryChange("   ")
        dispatcher.scheduler.advanceTimeBy(1_000)
        dispatcher.scheduler.runCurrent()
        assertThat(fake.itemQueries).isEmpty()
        assertThat(viewModel.uiState.value.items).isEmpty()
        assertThat(viewModel.uiState.value.pages).hasSize(13)
    }
}
