package com.shoppi.feature.catalog

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.catalog.ItemFailure
import com.shoppi.data.catalog.ItemResult
import com.shoppi.feature.catalog.bulk.bulkResultMessage
import com.shoppi.model.catalog.StockStatusFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Bulk execution logic (M8 Task 9, JVM): sequential per-item
 * updateItem patches with fromFormSave=false, web message composition
 * (app.catalog.tsx handleBulkUpdate), page-local select-all, and
 * selection clearing on query publish.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BulkExecutionTest {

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

    @Test
    fun bulkCategoryAppliesToSelectedOnlyAndClearsSelection() {
        val (viewModel, fake) = readyViewModel()
        val collector = EffectCollector(viewModel)
        viewModel.onEvent(CatalogEvent.SelectionToggled("item-1"))
        viewModel.onEvent(CatalogEvent.SelectionToggled("item-2"))
        assertThat(viewModel.uiState.value.selectedItemIds)
            .containsExactly("item-1", "item-2")

        viewModel.onEvent(CatalogEvent.BulkCategorySelected(catAc.id))
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.updateCalls.map { it.itemId })
            .containsExactly("item-1", "item-2").inOrder()
        assertThat(fake.updateCalls.map { it.patch.categoryId })
            .containsExactly(catAc.id, catAc.id).inOrder()
        assertThat(fake.updateCalls.map { it.fromFormSave })
            .containsExactly(false, false).inOrder()
        assertThat(viewModel.uiState.value.selectedItemIds).isEmpty()
        val bulk = collector.effects.filterIsInstance<CatalogEffect.BulkCompleted>().single()
        assertThat(bulk.message).isEqualTo("Updated 2 of 2 items; 0 failed")
        collector.cancel()
    }

    @Test
    fun bulkSupplierAssignsSupplierToSelectedOnly() {
        val (viewModel, fake) = readyViewModel()
        val collector = EffectCollector(viewModel)
        viewModel.onEvent(CatalogEvent.SelectionToggled("item-1"))
        viewModel.onEvent(CatalogEvent.SelectionToggled("item-2"))

        viewModel.onEvent(CatalogEvent.BulkSupplierSelected("sup-1"))
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.updateCalls.map { it.itemId })
            .containsExactly("item-1", "item-2").inOrder()
        assertThat(fake.updateCalls.map { it.patch.supplier })
            .containsExactly(
                com.shoppi.data.catalog.SupplierInput.Explicit("sup-1"),
                com.shoppi.data.catalog.SupplierInput.Explicit("sup-1"),
            ).inOrder()
        assertThat(fake.updateCalls.map { it.fromFormSave })
            .containsExactly(false, false).inOrder()
        assertThat(viewModel.uiState.value.selectedItemIds).isEmpty()
        val bulk = collector.effects.filterIsInstance<CatalogEffect.BulkCompleted>().single()
        assertThat(bulk.message).isEqualTo("Updated 2 of 2 items; 0 failed")
        collector.cancel()
    }

    @Test
    fun bulkPartialFailureCountsAndDedupesMessages() {
        val fake = FakeCatalogSeams()
        fake.updateHandler = { id, _ ->
            if (id == "item-1") {
                ItemResult.Success(id)
            } else {
                ItemResult.Failure(ItemFailure.NOT_FOUND, "Item not found for this company.")
            }
        }
        val (viewModel, _) = readyViewModel(fake)
        val collector = EffectCollector(viewModel)
        viewModel.onEvent(CatalogEvent.SelectAllOnPage(listOf("item-1", "item-2", "item-3")))

        viewModel.onEvent(CatalogEvent.BulkStatusSelected("discontinued"))
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.updateCalls.map { it.patch.status })
            .containsExactly("discontinued", "discontinued", "discontinued").inOrder()
        assertThat(fake.updateCalls.map { it.fromFormSave })
            .containsExactly(false, false, false).inOrder()
        val bulk = collector.effects.filterIsInstance<CatalogEffect.BulkCompleted>().single()
        assertThat(bulk.message).isEqualTo(
            "Updated 1 of 3 items; 2 failed. Item not found for this company.",
        )
        assertThat(viewModel.uiState.value.selectedItemIds).isEmpty()
        collector.cancel()
    }

    @Test
    fun bulkResultMessageMirrorsWebComposition() {
        // Web (app.catalog.tsx): "Updated X of Y item(s); Z failed" plus
        // ". " + deduped warnings when present.
        assertThat(bulkResultMessage(2, 2, emptyList())).isEqualTo("Updated 2 of 2 items; 0 failed")
        assertThat(bulkResultMessage(1, 1, emptyList())).isEqualTo("Updated 1 of 1 item; 0 failed")
        assertThat(bulkResultMessage(1, 3, listOf("Boom", "Boom", "Other")))
            .isEqualTo("Updated 1 of 3 items; 2 failed. Boom; Other")
    }

    @Test
    fun selectionClearedOnFilterAndSearchPublish() {
        val (viewModel, _) = readyViewModel()

        viewModel.onEvent(CatalogEvent.SelectionToggled("item-1"))
        viewModel.onEvent(CatalogEvent.CategorySelected(catAudio.id))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.selectedItemIds).isEmpty()

        viewModel.onEvent(CatalogEvent.SelectionToggled("item-2"))
        viewModel.onEvent(CatalogEvent.SearchChanged("LG"))
        // Raw typing has not published yet; debounce publishes the query.
        dispatcher.scheduler.advanceTimeBy(299)
        dispatcher.scheduler.runCurrent()
        dispatcher.scheduler.advanceTimeBy(1)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.selectedItemIds).isEmpty()

        viewModel.onEvent(CatalogEvent.SelectionToggled("item-3"))
        viewModel.onEvent(CatalogEvent.SortHeaderClicked(com.shoppi.model.catalog.CatalogSortKey.NAME))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.selectedItemIds).isEmpty()
        assertThat(viewModel.uiState.value.filters.stockStatus).isEqualTo(StockStatusFilter.ALL)
    }

    @Test
    fun selectAllOnPageSelectsCurrentPageOnlyAndTogglesOffWhenComplete() {
        val (viewModel, _) = readyViewModel()

        viewModel.onEvent(CatalogEvent.SelectionToggled("item-3"))
        viewModel.onEvent(CatalogEvent.SelectAllOnPage(listOf("item-1", "item-2")))
        // Web header checkbox sets exactly the paged ids.
        assertThat(viewModel.uiState.value.selectedItemIds)
            .containsExactly("item-1", "item-2")

        viewModel.onEvent(CatalogEvent.SelectAllOnPage(listOf("item-1", "item-2")))
        assertThat(viewModel.uiState.value.selectedItemIds).isEmpty()
    }

    @Test
    fun bulkAndSelectionIgnoredWithoutEditPermission() {
        val fake = FakeCatalogSeams(allowsEdit = { false })
        val (viewModel, _) = readyViewModel(fake)
        assertThat(viewModel.uiState.value.canEditItem).isFalse()

        viewModel.onEvent(CatalogEvent.SelectionToggled("item-1"))
        viewModel.onEvent(CatalogEvent.SelectAllOnPage(listOf("item-1", "item-2")))
        assertThat(viewModel.uiState.value.selectedItemIds).isEmpty()

        viewModel.onEvent(CatalogEvent.BulkCategorySelected(catAc.id))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.updateCalls).isEmpty()
    }

    @Test
    fun bulkArchivingOpenDetailClosesIt() {
        // Fix round 1 Important 2: bulk-archiving the item open in the
        // detail pane must close the pane, not strand it on Loading
        // (observeItem is live-only, archived reads as null).
        val (viewModel, fake) = readyViewModel()
        viewModel.onEvent(CatalogEvent.ItemClicked("item-1"))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.detailItem?.id).isEqualTo("item-1")

        viewModel.onEvent(CatalogEvent.SelectionToggled("item-1"))
        viewModel.onEvent(CatalogEvent.SelectionToggled("item-2"))
        viewModel.onEvent(CatalogEvent.BulkStatusSelected("archived"))
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.updateCalls.map { it.patch.status })
            .containsExactly("archived", "archived").inOrder()
        assertThat(viewModel.uiState.value.detailItemId).isNull()
        assertThat(viewModel.uiState.value.detailItem).isNull()
        assertThat(viewModel.uiState.value.selectedItemIds).isEmpty()
    }

    @Test
    fun refreshPreservesSelectionUntilQueryChanges() {
        // Fix round 1 Minor 2: refresh() (form-return / archive undo
        // republish) must not discard an unrelated tablet selection;
        // only an applied query change (new page set) clears it.
        val (viewModel, _) = readyViewModel()
        viewModel.onEvent(CatalogEvent.SelectionToggled("item-1"))
        assertThat(viewModel.uiState.value.selectedItemIds).containsExactly("item-1")

        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.selectedItemIds).containsExactly("item-1")

        viewModel.onEvent(CatalogEvent.CategorySelected(catAudio.id))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.selectedItemIds).isEmpty()
    }

}
