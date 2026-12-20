package com.shoppi.feature.catalog

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.catalog.ItemFailure
import com.shoppi.data.catalog.ItemResult
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.Quantity
import com.shoppi.model.auth.Role
import com.shoppi.model.catalog.CatalogFilters
import com.shoppi.model.catalog.CatalogSort
import com.shoppi.model.catalog.CatalogSortKey
import com.shoppi.model.catalog.StockStatusFilter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun readyViewModel(
        fake: FakeCatalogSeams = FakeCatalogSeams(),
    ): Pair<CatalogViewModel, FakeCatalogSeams> {
        val viewModel = fake.newViewModel(fake.newSessionManager())
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.access).isEqualTo(CatalogAccess.READY)
        return viewModel to fake
    }

    @Test
    fun loadsReadyStateWithCountsAndCreatePermission() {
        val (viewModel, _) = readyViewModel()
        val state = viewModel.uiState.value

        assertThat(state.canCreateItem).isTrue()
        assertThat(state.visibleCount).isEqualTo(testItems.size)
        assertThat(state.needsDetailsCount).isEqualTo(1)
        assertThat(state.brands).containsExactlyElementsIn(testBrands).inOrder()
        assertThat(state.categories.map { it.id })
            .containsExactlyElementsIn(testCategories.map { it.id }).inOrder()
        assertThat(state.headerCountsText()).isEqualTo("4 items \u00b7 1 need details")
    }

    @Test
    fun exportSnapshotFailurePropagatesInsteadOfSilentEmpty() = kotlinx.coroutines.test.runTest(dispatcher) {
        val (viewModel, fake) = readyViewModel()
        fake.visibleSnapshotOverride = { _, _, _, _ -> throw IllegalStateException("db gone") }
        var caught: Throwable? = null
        try {
            viewModel.exportSnapshotRows()
        } catch (e: Throwable) {
            caught = e
        }
        assertThat(caught).isInstanceOf(IllegalStateException::class.java)
        assertThat(caught?.message).isEqualTo("db gone")
    }

    @Test
    fun inventorAlsoReceivesCreatePermissionFromMatrix() {
        val (viewModel, _) = readyViewModel(FakeCatalogSeams(role = Role.INVENTOR))
        // Default seam in this fixture delegates to RolePermissions, whose
        // inventor set holds CREATE_ITEM (T1 mapping).
        assertThat(viewModel.uiState.value.canCreateItem).isTrue()
    }

    @Test
    fun createPermissionSeamDenialStillLoadsReadyWithoutFlag() {
        val (viewModel, _) = readyViewModel(FakeCatalogSeams(allowsCreate = { false }))
        assertThat(viewModel.uiState.value.access).isEqualTo(CatalogAccess.READY)
        assertThat(viewModel.uiState.value.canCreateItem).isFalse()
    }

    @Test
    fun searchIsDebounced300msThenChipsAppear() {
        val (viewModel, fake) = readyViewModel()
        val queriesBefore = fake.pagingQueries.size

        viewModel.onEvent(CatalogEvent.SearchChanged("LG 43 inch"))
        // Raw text updates immediately; the applied query waits 300ms.
        assertThat(viewModel.uiState.value.rawSearch).isEqualTo("LG 43 inch")
        assertThat(viewModel.uiState.value.debouncedSearch).isEmpty()

        dispatcher.scheduler.advanceTimeBy(299)
        dispatcher.scheduler.runCurrent()
        assertThat(viewModel.uiState.value.debouncedSearch).isEmpty()
        assertThat(
            fake.pagingQueries.drop(queriesBefore).any { it.first == "LG 43 inch" },
        ).isFalse()

        dispatcher.scheduler.advanceTimeBy(1)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.debouncedSearch).isEqualTo("LG 43 inch")
        assertThat(fake.pagingQueries.last().first).isEqualTo("LG 43 inch")
        assertThat(state.parsedChips.map { it.facet }).containsExactly(
            CatalogChipFacet.BRAND,
            CatalogChipFacet.SIZE,
        ).inOrder()
        assertThat(state.parsedChips.map { it.label }).containsExactly("LG", "43 inch").inOrder()
    }

    @Test
    fun removingBrandChipClearsThatFacetFromSearch() {
        val (viewModel, _) = readyViewModel()
        viewModel.onEvent(CatalogEvent.SearchChanged("LG 43 inch"))
        dispatcher.scheduler.advanceUntilIdle()
        val brandChip = viewModel.uiState.value.parsedChips.first { it.facet == CatalogChipFacet.BRAND }

        viewModel.onEvent(CatalogEvent.ChipRemoved(brandChip))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.rawSearch.lowercase()).doesNotContain("lg")
        assertThat(state.rawSearch).contains("43")
        assertThat(state.debouncedSearch).isEqualTo(state.rawSearch)
        assertThat(state.parsedChips.map { it.facet })
            .doesNotContain(CatalogChipFacet.BRAND)
        assertThat(state.parsedChips.map { it.facet }).contains(CatalogChipFacet.SIZE)
    }

    @Test
    fun filterEventsDriveStateAndPagingQuery() {
        val (viewModel, fake) = readyViewModel()

        viewModel.onEvent(CatalogEvent.CategorySelected(catAudio.id))
        viewModel.onEvent(CatalogEvent.BrandSelected("Sony"))
        viewModel.onEvent(CatalogEvent.StockStatusSelected(StockStatusFilter.OUT))
        viewModel.onEvent(CatalogEvent.NeedsDetailsToggled)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.filters).isEqualTo(
            CatalogFilters(
                categoryId = catAudio.id,
                brand = "Sony",
                stockStatus = StockStatusFilter.OUT,
                needsDetailsOnly = true,
            ),
        )
        val last = fake.pagingQueries.last()
        assertThat(last.second).isEqualTo(state.filters)
        // Every filter narrows to the single out-of-stock Sony speaker,
        // which is also the one needs-details item.
        assertThat(state.visibleCount).isEqualTo(1)
        assertThat(state.needsDetailsCount).isEqualTo(1)
        // Web pin: the needs suffix hides while the toggle is on.
        assertThat(state.headerCountsText()).isEqualTo("1 items")
    }

    @Test
    fun needsToggleFlipsBackOff() {
        val (viewModel, _) = readyViewModel()
        viewModel.onEvent(CatalogEvent.NeedsDetailsToggled)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.filters.needsDetailsOnly).isTrue()
        assertThat(viewModel.uiState.value.visibleCount).isEqualTo(1)

        viewModel.onEvent(CatalogEvent.NeedsDetailsToggled)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.filters.needsDetailsOnly).isFalse()
        assertThat(viewModel.uiState.value.visibleCount).isEqualTo(testItems.size)
    }

    @Test
    fun sortHeaderCyclesAscDescUnsortedAndNewKeyStartsAsc() {
        val (viewModel, fake) = readyViewModel()

        viewModel.onEvent(CatalogEvent.SortHeaderClicked(CatalogSortKey.NAME))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.sort).isEqualTo(CatalogSort(CatalogSortKey.NAME, true))
        assertThat(fake.pagingQueries.last().third).isEqualTo(CatalogSort(CatalogSortKey.NAME, true))

        viewModel.onEvent(CatalogEvent.SortHeaderClicked(CatalogSortKey.NAME))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.sort).isEqualTo(CatalogSort(CatalogSortKey.NAME, false))

        viewModel.onEvent(CatalogEvent.SortHeaderClicked(CatalogSortKey.NAME))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.sort).isEqualTo(CatalogSort(null, true))

        viewModel.onEvent(CatalogEvent.SortHeaderClicked(CatalogSortKey.CURRENT_STOCK))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.sort)
            .isEqualTo(CatalogSort(CatalogSortKey.CURRENT_STOCK, true))
    }

    @Test
    fun clearAllClearsSupplierFilterAndBadgeCount() {
        val (viewModel, _) = readyViewModel()
        viewModel.onEvent(CatalogEvent.SupplierSelected("sup-1"))
        dispatcher.scheduler.advanceUntilIdle()
        val withSupplier = viewModel.uiState.value
        assertThat(withSupplier.filters.supplierId).isEqualTo("sup-1")
        assertThat(withSupplier.activeFilterCount).isEqualTo(1)

        viewModel.onEvent(CatalogEvent.ClearAll)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.filters.supplierId).isNull()
        assertThat(state.activeFilterCount).isEqualTo(0)
        assertThat(state.visibleCount).isEqualTo(testItems.size)
    }

    @Test
    fun clearAllResetsSearchAndFiltersButKeepsNeedsAndSort() {
        val (viewModel, _) = readyViewModel()
        viewModel.onEvent(CatalogEvent.SortHeaderClicked(CatalogSortKey.NAME))
        viewModel.onEvent(CatalogEvent.CategorySelected(catTv.id))
        viewModel.onEvent(CatalogEvent.BrandSelected("LG"))
        viewModel.onEvent(CatalogEvent.NeedsDetailsToggled)
        viewModel.onEvent(CatalogEvent.SearchChanged("LG"))
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CatalogEvent.ClearAll)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.rawSearch).isEmpty()
        assertThat(state.debouncedSearch).isEmpty()
        // Web parity: Clear Filters resets the filter object but the
        // needs param survives (controller ruling, fix round 1).
        assertThat(state.filters).isEqualTo(CatalogFilters(needsDetailsOnly = true))
        assertThat(state.parsedChips).isEmpty()
        assertThat(state.visibleCount).isEqualTo(1)
        assertThat(state.sort).isEqualTo(CatalogSort(CatalogSortKey.NAME, true))
    }

    @Test
    fun itemClickedSetsDetailIdForFutureDetailPane() {
        val (viewModel, _) = readyViewModel()
        viewModel.onEvent(CatalogEvent.ItemClicked("item-2"))
        assertThat(viewModel.uiState.value.detailItemId).isEqualTo("item-2")
    }

    @Test
    fun staleUniverseCountsDoNotOverwriteNewerQuery() {
        val fake = FakeCatalogSeams()
        val gate = CompletableDeferred<Unit>()
        var armGate = false
        var gatedCalls = 0
        fake.countsOverride = { _, search, filters, sort ->
            val result = fakeCounts(fake.items, search, filters, sort)
            if (armGate && search.isEmpty() && filters == CatalogFilters()) {
                gatedCalls++
                if (gatedCalls == 1) {
                    // Simulate a slow universe pass that completes
                    // despite its job being superseded/cancelled.
                    withContext(NonCancellable) { gate.await() }
                }
            }
            result
        }
        val (viewModel, _) = readyViewModel(fake)
        assertThat(viewModel.uiState.value.visibleCount).isEqualTo(testItems.size)

        armGate = true
        viewModel.onEvent(CatalogEvent.SearchChanged("zzzz"))
        dispatcher.scheduler.advanceUntilIdle()
        // Empty-result counts now suspend in the universe pass.

        viewModel.onEvent(CatalogEvent.SearchChanged(""))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.visibleCount).isEqualTo(testItems.size)

        gate.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()
        // The stale universe result must not overwrite the newer query.
        assertThat(viewModel.uiState.value.visibleCount).isEqualTo(testItems.size)
        assertThat(viewModel.uiState.value.totalItemCount).isEqualTo(testItems.size)
    }

    @Test
    fun refreshRepublishesPagingAndCounts() {
        val fake = FakeCatalogSeams()
        val (viewModel, _) = readyViewModel(fake)
        val queriesBefore = fake.pagingQueries.size
        val countsBefore = viewModel.uiState.value.visibleCount
        assertThat(countsBefore).isEqualTo(testItems.size)

        // A form save lands a new row behind the list; refresh() (Task 8
        // controller pointer) must republish paging + counts for the
        // same query instead of conflating the equal QueryKey.
        fake.items = testItems + testItem(id = "item-5", name = "New Widget")
        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.pagingQueries.size).isGreaterThan(queriesBefore)
        assertThat(viewModel.uiState.value.visibleCount).isEqualTo(testItems.size + 1)
        assertThat(viewModel.uiState.value.totalItemCount).isEqualTo(testItems.size + 1)
    }

    @Test
    fun catalogRoleLossClearsOldItems() = kotlinx.coroutines.test.runTest(dispatcher) {
        val fake = FakeCatalogSeams()
        val sessionManager = fake.newSessionManager()
        val viewModel = fake.newViewModel(sessionManager)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.access).isEqualTo(CatalogAccess.READY)
        assertThat(viewModel.exportSnapshotRows()).isNotEmpty()
        val queriesBefore = fake.pagingQueries.size

        // The session unlocks again with a null role (role revoked or
        // company gone). The old company's rows must not survive.
        fake.role = null
        sessionManager.lock()
        dispatcher.scheduler.advanceUntilIdle()
        sessionManager.unlock("user-1")
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.access).isEqualTo(CatalogAccess.RESTRICTED)
        assertThat(viewModel.exportSnapshotRows()).isEmpty()
        // No stale query key: refresh must not republish the old page.
        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.pagingQueries.size).isEqualTo(queriesBefore)
    }

    @Test
    fun supplierFilterNarrowsPagingQueryAndVisibleCount() {
        val supplierItems = testItems.mapIndexed { index, item ->
            item.copy(supplierId = if (index == 0) "sup-1" else "sup-2")
        }
        val fake = FakeCatalogSeams(items = supplierItems)
        val viewModel = fake.newViewModel(fake.newSessionManager())
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CatalogEvent.SupplierSelected("sup-1"))
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.filters.supplierId).isEqualTo("sup-1")
        assertThat(fake.pagingQueries.last().second.supplierId).isEqualTo("sup-1")
        assertThat(viewModel.uiState.value.visibleCount).isEqualTo(1)
        assertThat(viewModel.uiState.value.headerCountsText()).isEqualTo("1 items")
    }

    @Test
    fun lockedSessionNeverPublishesReady() {
        val fake = FakeCatalogSeams()
        val sessionManager = fake.newSessionManager()
        val viewModel = fake.newViewModel(sessionManager)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.access).isEqualTo(CatalogAccess.READY)

        sessionManager.lock()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.access).isEqualTo(CatalogAccess.RESTRICTED)
        assertThat(viewModel.uiState.value.canCreateItem).isFalse()
    }

    // ---------- adjust stock (M9 Task 6) ----------

    private class EffectCollector(viewModel: CatalogViewModel) {
        val effects = mutableListOf<CatalogEffect>()
        private val scope = CoroutineScope(Dispatchers.Main)
        private val job: Job = scope.launch {
            viewModel.effects.collect { effects += it }
        }

        fun cancel() {
            job.cancel()
            scope.cancel()
        }
    }

    private fun adjustFake(tracked: Boolean = true): FakeCatalogSeams = FakeCatalogSeams(
        items = listOf(
            testItem(id = "adjust-1", name = "Adjust TV", stockMilli = 15_000L)
                .copy(isStockTracked = tracked),
        ),
    )

    private fun openAdjustSheet(viewModel: CatalogViewModel) {
        viewModel.onEvent(CatalogEvent.ItemClicked("adjust-1"))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.detailItem?.currentStockMilli).isEqualTo(15_000L)
        viewModel.onEvent(CatalogEvent.DetailAdjustStockRequested)
        dispatcher.scheduler.runCurrent()
        assertThat(viewModel.uiState.value.adjustSheetOpen).isTrue()
    }

    @Test
    fun adjustSaveBlankShowsFieldErrorAndSkipsSeam() {
        val fake = adjustFake()
        val (viewModel, _) = readyViewModel(fake)
        openAdjustSheet(viewModel)

        viewModel.onEvent(CatalogEvent.DetailAdjustStockSave("", null))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.adjustSheetOpen).isTrue()
        assertThat(state.adjustBusy).isFalse()
        assertThat(state.adjustFieldErrors)
            .containsExactly("currentStock", "Enter the new stock quantity.")
        assertThat(fake.adjustCalls).isEmpty()
    }

    @Test
    fun adjustSaveInvalidScaleAndNegativeShowFieldErrorsAndSkipSeam() {
        val fake = adjustFake()
        val (viewModel, _) = readyViewModel(fake)
        openAdjustSheet(viewModel)

        viewModel.onEvent(CatalogEvent.DetailAdjustStockSave("abc", null))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.adjustFieldErrors)
            .containsExactly("currentStock", "Enter a valid quantity.")
        assertThat(viewModel.uiState.value.adjustSheetOpen).isTrue()

        viewModel.onEvent(CatalogEvent.DetailAdjustStockSave("1.2345", null))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.adjustFieldErrors)
            .containsExactly("currentStock", "Enter a valid quantity.")
        assertThat(viewModel.uiState.value.adjustSheetOpen).isTrue()

        viewModel.onEvent(CatalogEvent.DetailAdjustStockSave("-2", null))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.adjustFieldErrors)
            .containsExactly("currentStock", "Current stock cannot be negative")
        assertThat(viewModel.uiState.value.adjustSheetOpen).isTrue()
        assertThat(viewModel.uiState.value.adjustBusy).isFalse()
        assertThat(fake.adjustCalls).isEmpty()
    }

    @Test
    fun adjustSaveTooLongNoteShowsFieldErrorAndSkipsSeam() {
        val fake = adjustFake()
        val (viewModel, _) = readyViewModel(fake)
        openAdjustSheet(viewModel)

        viewModel.onEvent(
            CatalogEvent.DetailAdjustStockSave("20", "x".repeat(501)),
        )
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.adjustSheetOpen).isTrue()
        assertThat(state.adjustFieldErrors).containsExactly("note", "Note is too long.")
        assertThat(fake.adjustCalls).isEmpty()
    }

    @Test
    fun adjustSaveSuccessChangedClosesAndEmitsStockAdjustedEffect() {
        val fake = adjustFake()
        val (viewModel, _) = readyViewModel(fake)
        val collector = EffectCollector(viewModel)
        openAdjustSheet(viewModel)

        viewModel.onEvent(CatalogEvent.DetailAdjustStockSave("20", "  recount  "))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.adjustSheetOpen).isFalse()
        assertThat(state.adjustBusy).isFalse()
        assertThat(state.adjustFieldErrors).isEmpty()
        assertThat(state.adjustError).isNull()
        assertThat(fake.adjustCalls).hasSize(1)
        val call = fake.adjustCalls.single()
        assertThat(call.companyId).isEqualTo(TEST_COMPANY_ID)
        assertThat(call.role).isEqualTo(Role.ADMIN)
        assertThat(call.itemId).isEqualTo("adjust-1")
        assertThat(call.newStock).isEqualTo(Quantity(20_000L))
        assertThat(call.note).isEqualTo("recount")
        val adjusted = collector.effects.filterIsInstance<CatalogEffect.StockAdjusted>().single()
        assertThat(adjusted.itemName).isEqualTo("Adjust TV")
        collector.cancel()
    }

    @Test
    fun adjustSaveChangedRepublishesPagingAndCounts() {
        val fake = adjustFake()
        val (viewModel, _) = readyViewModel(fake)
        openAdjustSheet(viewModel)
        val queriesBefore = fake.pagingQueries.size

        viewModel.onEvent(CatalogEvent.DetailAdjustStockSave("20", null))
        dispatcher.scheduler.advanceUntilIdle()

        // CandidatePagingSource only recomputes on a new Pager
        // generation, so a changed adjust must refresh() or the
        // tablet list row keeps its old quantity/badge.
        assertThat(viewModel.uiState.value.adjustSheetOpen).isFalse()
        assertThat(fake.pagingQueries.size).isGreaterThan(queriesBefore)
    }

    @Test
    fun adjustSaveSuccessUnchangedClosesSilentlyWithoutEffect() {
        val fake = adjustFake()
        fake.adjustHandler = { itemId, _, _ -> ItemResult.Success(itemId, changed = false) }
        val (viewModel, _) = readyViewModel(fake)
        val collector = EffectCollector(viewModel)
        openAdjustSheet(viewModel)
        val queriesBefore = fake.pagingQueries.size

        viewModel.onEvent(CatalogEvent.DetailAdjustStockSave("15", null))
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.adjustSheetOpen).isFalse()
        assertThat(viewModel.uiState.value.adjustBusy).isFalse()
        assertThat(fake.adjustCalls).hasSize(1)
        // Current behaviour: unchanged saves do not republish.
        assertThat(fake.pagingQueries.size).isEqualTo(queriesBefore)
        assertThat(collector.effects.filterIsInstance<CatalogEffect.StockAdjusted>()).isEmpty()
        collector.cancel()
    }

    @Test
    fun adjustSaveFailureFieldErrorsStayOpenWithoutGeneralError() {
        val fake = adjustFake()
        fake.adjustHandler = { _, _, _ ->
            ItemResult.Failure(
                ItemFailure.VALIDATION,
                "Validation failed.",
                mapOf("note" to "Note is too long."),
            )
        }
        val (viewModel, _) = readyViewModel(fake)
        val collector = EffectCollector(viewModel)
        openAdjustSheet(viewModel)

        viewModel.onEvent(CatalogEvent.DetailAdjustStockSave("20", "recount"))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.adjustSheetOpen).isTrue()
        assertThat(state.adjustBusy).isFalse()
        assertThat(state.adjustFieldErrors).containsExactly("note", "Note is too long.")
        assertThat(state.adjustError).isNull()
        assertThat(collector.effects.filterIsInstance<CatalogEffect.StockAdjusted>()).isEmpty()
        collector.cancel()
    }

    @Test
    fun adjustSaveFailureWithoutFieldErrorsShowsGeneralError() {
        val fake = adjustFake()
        fake.adjustHandler = { _, _, _ ->
            ItemResult.Failure(ItemFailure.VALIDATION, "Stock is not tracked for this item.")
        }
        val (viewModel, _) = readyViewModel(fake)
        val collector = EffectCollector(viewModel)
        openAdjustSheet(viewModel)

        viewModel.onEvent(CatalogEvent.DetailAdjustStockSave("20", null))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.adjustSheetOpen).isTrue()
        assertThat(state.adjustBusy).isFalse()
        assertThat(state.adjustFieldErrors).isEmpty()
        assertThat(state.adjustError).isEqualTo("Stock is not tracked for this item.")
        assertThat(collector.effects.filterIsInstance<CatalogEffect.StockAdjusted>()).isEmpty()
        collector.cancel()
    }

    @Test
    fun adjustRequestOnUntrackedItemStaysClosed() {
        val fake = adjustFake(tracked = false)
        val (viewModel, _) = readyViewModel(fake)

        viewModel.onEvent(CatalogEvent.ItemClicked("adjust-1"))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.detailItem?.isStockTracked).isFalse()

        viewModel.onEvent(CatalogEvent.DetailAdjustStockRequested)
        dispatcher.scheduler.runCurrent()

        assertThat(viewModel.uiState.value.adjustSheetOpen).isFalse()
        assertThat(fake.adjustCalls).isEmpty()
    }

    @Test
    fun adjustSaveWhileBusyCallsSeamOnceAndDismissIsIgnored() {
        val fake = adjustFake()
        val gate = CompletableDeferred<Unit>()
        fake.adjustHandler = { itemId, _, _ ->
            gate.await()
            ItemResult.Success(itemId)
        }
        val (viewModel, _) = readyViewModel(fake)
        openAdjustSheet(viewModel)

        viewModel.onEvent(CatalogEvent.DetailAdjustStockSave("20", null))
        dispatcher.scheduler.runCurrent()
        assertThat(fake.adjustCalls).hasSize(1)
        assertThat(viewModel.uiState.value.adjustBusy).isTrue()
        assertThat(viewModel.uiState.value.adjustSheetOpen).isTrue()

        viewModel.onEvent(CatalogEvent.DetailAdjustStockSave("21", null))
        dispatcher.scheduler.runCurrent()
        assertThat(fake.adjustCalls).hasSize(1)

        viewModel.onEvent(CatalogEvent.DetailAdjustStockDismissed)
        dispatcher.scheduler.runCurrent()
        assertThat(viewModel.uiState.value.adjustSheetOpen).isTrue()
        assertThat(viewModel.uiState.value.adjustBusy).isTrue()

        gate.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.adjustCalls).hasSize(1)
        assertThat(viewModel.uiState.value.adjustSheetOpen).isFalse()
        assertThat(viewModel.uiState.value.adjustBusy).isFalse()
    }

    @Test
    fun adjustSaveCompletionIgnoredWhenDetailSwitchedMidSave() {
        val fake = FakeCatalogSeams(
            items = listOf(
                testItem(id = "adjust-1", name = "Adjust TV", stockMilli = 15_000L),
                testItem(id = "adjust-2", name = "Other TV", stockMilli = 7_000L),
            ),
        )
        val gate = CompletableDeferred<Unit>()
        fake.adjustHandler = { itemId, _, _ ->
            gate.await()
            ItemResult.Success(itemId)
        }
        val (viewModel, _) = readyViewModel(fake)
        val collector = EffectCollector(viewModel)
        openAdjustSheet(viewModel)

        viewModel.onEvent(CatalogEvent.DetailAdjustStockSave("20", null))
        dispatcher.scheduler.runCurrent()
        assertThat(fake.adjustCalls).hasSize(1)
        assertThat(viewModel.uiState.value.adjustBusy).isTrue()

        // Detail moves to another item while the save is in flight.
        viewModel.onEvent(CatalogEvent.ItemClicked("adjust-2"))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.detailItemId).isEqualTo("adjust-2")
        assertThat(viewModel.uiState.value.adjustSheetOpen).isTrue()

        gate.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()

        // Stale completion must not close the new item's sheet nor
        // emit for the old item; only the busy flag clears.
        assertThat(viewModel.uiState.value.detailItemId).isEqualTo("adjust-2")
        assertThat(viewModel.uiState.value.adjustSheetOpen).isTrue()
        assertThat(viewModel.uiState.value.adjustBusy).isFalse()
        assertThat(collector.effects.filterIsInstance<CatalogEffect.StockAdjusted>()).isEmpty()
        collector.cancel()
    }

    @Test
    fun closeDetailResetsAdjustSheetState() {
        val fake = adjustFake()
        val (viewModel, _) = readyViewModel(fake)
        openAdjustSheet(viewModel)
        viewModel.onEvent(CatalogEvent.DetailAdjustStockSave("", null))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.adjustFieldErrors).isNotEmpty()

        viewModel.onEvent(CatalogEvent.DetailClosed)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.adjustSheetOpen).isFalse()
        assertThat(state.adjustFieldErrors).isEmpty()
        assertThat(state.adjustError).isNull()
        assertThat(state.adjustBusy).isFalse()
    }

    // ---------- scan resolution (M17 Task 4, spec 5.1 exact codes) ----------

    private fun scanItems(): List<StockItemEntity> = listOf(
        // Barcode hit whose barcode differs from its SKU; another
        // item carries the same text as its model (barcode field
        // must win over model field across the whole universe).
        testItem(id = "scan-barcode", name = "Barcode TV", modelNo = "MODEL-BC")
            .copy(sku = "SKU-BC-ONLY", barcode = "BC-100", barcodeKey = "bc-100"),
        testItem(id = "scan-modeltrap", name = "Model Trap TV", modelNo = "BC-100"),
        testItem(id = "scan-m1", name = "Shared Model One", modelNo = "SHARED-MODEL"),
        testItem(id = "scan-m2", name = "Shared Model Two", modelNo = "SHARED-MODEL"),
        testItem(id = "scan-archived", name = "Archived Widget", modelNo = "ARCH-MODEL", status = "archived")
            .copy(barcode = "ARCH-BC", barcodeKey = "arch-bc"),
    )

    private fun scanViewModel(): Pair<CatalogViewModel, FakeCatalogSeams> =
        readyViewModel(FakeCatalogSeams(items = scanItems()))

    @Test
    fun scannedBarcodeOpensDetailForBarcodeItem() {
        val (viewModel, _) = scanViewModel()

        viewModel.onEvent(CatalogEvent.ScannedCode("BC-100"))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailItemId).isEqualTo("scan-barcode")
        assertThat(state.scanCandidates).isEmpty()
    }

    @Test
    fun scannedSharedModelSetsCandidatesWithoutOpeningDetail() {
        val (viewModel, _) = scanViewModel()

        // Lowercase input pins exact-match normalization (trim/case).
        viewModel.onEvent(CatalogEvent.ScannedCode("  shared-model  "))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.scanCandidates.map { it.id })
            .containsExactly("scan-m1", "scan-m2").inOrder()
        assertThat(state.detailItemId).isNull()
    }

    @Test
    fun scanCandidatePickedOpensDetailAndClearsCandidates() {
        val (viewModel, _) = scanViewModel()
        viewModel.onEvent(CatalogEvent.ScannedCode("SHARED-MODEL"))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.scanCandidates).hasSize(2)

        viewModel.onEvent(CatalogEvent.ScanCandidatePicked("scan-m2"))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailItemId).isEqualTo("scan-m2")
        assertThat(state.scanCandidates).isEmpty()
    }

    @Test
    fun scanCandidatesDismissedClearsWithoutOpeningDetail() {
        val (viewModel, _) = scanViewModel()
        viewModel.onEvent(CatalogEvent.ScannedCode("SHARED-MODEL"))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.scanCandidates).hasSize(2)

        viewModel.onEvent(CatalogEvent.ScanCandidatesDismissed)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.scanCandidates).isEmpty()
        assertThat(state.detailItemId).isNull()
    }

    @Test
    fun scannedUniqueMatchClearsExistingCandidates() {
        val (viewModel, _) = scanViewModel()
        viewModel.onEvent(CatalogEvent.ScannedCode("SHARED-MODEL"))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.scanCandidates).hasSize(2)

        viewModel.onEvent(CatalogEvent.ScannedCode("BC-100"))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailItemId).isEqualTo("scan-barcode")
        assertThat(state.scanCandidates).isEmpty()
    }

    @Test
    fun scannedUnknownEmitsScanNoMatchWithTrimmedCode() {
        val (viewModel, _) = scanViewModel()
        val collector = EffectCollector(viewModel)

        viewModel.onEvent(CatalogEvent.ScannedCode("  NOPE-9  "))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailItemId).isNull()
        assertThat(state.scanCandidates).isEmpty()
        assertThat(collector.effects.filterIsInstance<CatalogEffect.ScanNoMatch>())
            .containsExactly(CatalogEffect.ScanNoMatch("NOPE-9"))
        collector.cancel()
    }

    @Test
    fun scannedArchivedOnlyMatchEmitsScanNoMatch() {
        val (viewModel, _) = scanViewModel()
        val collector = EffectCollector(viewModel)

        viewModel.onEvent(CatalogEvent.ScannedCode("ARCH-BC"))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailItemId).isNull()
        assertThat(state.scanCandidates).isEmpty()
        assertThat(collector.effects.filterIsInstance<CatalogEffect.ScanNoMatch>())
            .containsExactly(CatalogEffect.ScanNoMatch("ARCH-BC"))
        collector.cancel()
    }

    @Test
    fun scannedBlankCodeIsIgnoredWithoutLoadingUniverse() {
        val (viewModel, fake) = scanViewModel()
        val collector = EffectCollector(viewModel)
        val snapshotSearches = mutableListOf<String>()
        fake.visibleSnapshotOverride = { _, search, filters, sort ->
            snapshotSearches += search
            fakePipeline(fake.items, search, filters, sort)
        }

        viewModel.onEvent(CatalogEvent.ScannedCode("   "))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailItemId).isNull()
        assertThat(state.scanCandidates).isEmpty()
        assertThat(collector.effects.filterIsInstance<CatalogEffect.ScanNoMatch>()).isEmpty()
        assertThat(snapshotSearches).isEmpty()
        collector.cancel()
    }

    @Test
    fun scannedResolutionFailureEmitsScanNoMatchInsteadOfCrashing() {
        val (viewModel, fake) = scanViewModel()
        val collector = EffectCollector(viewModel)
        fake.visibleSnapshotOverride = { _, _, _, _ -> throw IllegalStateException("db gone") }

        viewModel.onEvent(CatalogEvent.ScannedCode("BC-100"))
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value.detailItemId).isNull()
        assertThat(collector.effects.filterIsInstance<CatalogEffect.ScanNoMatch>())
            .containsExactly(CatalogEffect.ScanNoMatch("BC-100"))
        collector.cancel()
    }

    // ---------- cold scan delivery (Task 4 fix round 1) ----------
    // The shell host fires ScannedCode from a LaunchedEffect on first
    // composition, which can beat loadForUser settling (cold catalog).
    // The code must queue and resolve once the load succeeds, not fail
    // spuriously against a null company.

    @Test
    fun scannedCodeDeliveredBeforeCompanyLoadsReplaysOnceReady() {
        val gate = CompletableDeferred<String?>()
        val fake = FakeCatalogSeams(items = scanItems())
        fake.loadCompanyIdOverride = { gate.await() }
        val viewModel = fake.newViewModel(fake.newSessionManager())
        dispatcher.scheduler.runCurrent()
        // Load suspended in loadCompanyId: the VM is still cold.
        assertThat(viewModel.uiState.value.access).isEqualTo(CatalogAccess.LOADING)
        val collector = EffectCollector(viewModel)
        dispatcher.scheduler.runCurrent()

        viewModel.onEvent(CatalogEvent.ScannedCode("BC-100"))
        dispatcher.scheduler.runCurrent()

        // Queued, not failed: no detail, no candidates, no effect yet.
        val cold = viewModel.uiState.value
        assertThat(cold.detailItemId).isNull()
        assertThat(cold.scanCandidates).isEmpty()
        assertThat(collector.effects.filterIsInstance<CatalogEffect.ScanNoMatch>()).isEmpty()

        gate.complete(TEST_COMPANY_ID)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.access).isEqualTo(CatalogAccess.READY)
        assertThat(state.detailItemId).isEqualTo("scan-barcode")
        assertThat(state.scanCandidates).isEmpty()
        assertThat(collector.effects.filterIsInstance<CatalogEffect.ScanNoMatch>()).isEmpty()
        collector.cancel()
    }

    @Test
    fun scannedCodeQueuedBeforeLoadFailsEmitsScanNoMatchWhenLoadSettlesRestricted() {
        val gate = CompletableDeferred<String?>()
        val fake = FakeCatalogSeams(items = scanItems())
        fake.loadCompanyIdOverride = { gate.await() }
        val viewModel = fake.newViewModel(fake.newSessionManager())
        dispatcher.scheduler.runCurrent()
        val collector = EffectCollector(viewModel)
        dispatcher.scheduler.runCurrent()

        viewModel.onEvent(CatalogEvent.ScannedCode("BC-100"))
        dispatcher.scheduler.runCurrent()
        assertThat(collector.effects.filterIsInstance<CatalogEffect.ScanNoMatch>()).isEmpty()

        // Load settles with no company: the queued code fails exactly
        // once, with stale candidates cleared (RESTRICTED state).
        gate.complete(null)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.access).isEqualTo(CatalogAccess.RESTRICTED)
        assertThat(state.detailItemId).isNull()
        assertThat(state.scanCandidates).isEmpty()
        assertThat(collector.effects.filterIsInstance<CatalogEffect.ScanNoMatch>())
            .containsExactly(CatalogEffect.ScanNoMatch("BC-100"))
        collector.cancel()
    }
}
