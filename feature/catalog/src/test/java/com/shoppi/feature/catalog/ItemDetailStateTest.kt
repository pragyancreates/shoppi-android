package com.shoppi.feature.catalog

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.catalog.ItemResult
import com.shoppi.feature.catalog.detail.formatMovementDate
import com.shoppi.feature.catalog.detail.formatSignedQuantityText
import com.shoppi.feature.catalog.detail.movementTypeLabel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.TimeZone

/**
 * Item-detail ViewModel logic (M8 Task 9, JVM): barcode inline-edit
 * semantics (web BarcodeDisplay.tsx saveEdit), archive effect +
 * restore status patch, detail derived flags, and movement timeline
 * pure helpers (web MovementTimeline.tsx label/date mapping).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ItemDetailStateTest {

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
    fun detailLoadsItemMovementsAndDerivedFlags() {
        val fake = FakeCatalogSeams()
        fake.fakeMovements = mapOf(
            "item-3" to listOf(
                testMovement("m2", "item-3", "adjustment", -1000L, createdAt = 2L),
                testMovement("m1", "item-3", "opening", 1500L, createdAt = 1L),
            ),
        )
        val (viewModel, _) = readyViewModel(fake)

        viewModel.onEvent(CatalogEvent.ItemClicked("item-3"))
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailItem?.id).isEqualTo("item-3")
        assertThat(state.detailMovements.map { it.id }).containsExactly("m2", "m1").inOrder()
        assertThat(state.detailIsCustom).isTrue()
        assertThat(state.detailIsCustomArchived).isTrue()
        assertThat(state.detailNeedsDetails).isFalse()

        viewModel.onEvent(CatalogEvent.ItemClicked("item-2"))
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(viewModel.uiState.value.detailNeedsDetails).isTrue()
        assertThat(viewModel.uiState.value.detailIsCustom).isFalse()
    }

    @Test
    fun barcodeEmptyTrimmedSaveIsNoOp() {
        // Web BarcodeDisplay.tsx saveEdit: trimmed empty never calls
        // onBarcodeChange.
        val (viewModel, fake) = readyViewModel()
        viewModel.onEvent(CatalogEvent.ItemClicked("item-1"))
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CatalogEvent.DetailBarcodeSave("   "))
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.updateCalls).isEmpty()
    }

    @Test
    fun barcodeSaveTrimsAndUsesNonFormPatch() {
        val (viewModel, fake) = readyViewModel()
        viewModel.onEvent(CatalogEvent.ItemClicked("item-1"))
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CatalogEvent.DetailBarcodeSave("  BC-9  "))
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.updateCalls).hasSize(1)
        val call = fake.updateCalls.single()
        assertThat(call.itemId).isEqualTo("item-1")
        assertThat(call.patch.barcode).isEqualTo("BC-9")
        assertThat(call.fromFormSave).isFalse()
    }

    @Test
    fun archiveSuccessClosesDetailAndEmitsEffect() {
        val (viewModel, fake) = readyViewModel()
        val collector = EffectCollector(viewModel)
        viewModel.onEvent(CatalogEvent.ItemClicked("item-1"))
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onEvent(CatalogEvent.DetailArchiveConfirmed)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.archiveCalls).containsExactly("item-1")
        assertThat(viewModel.uiState.value.detailItemId).isNull()
        assertThat(viewModel.uiState.value.detailItem).isNull()
        val archived = collector.effects.filterIsInstance<CatalogEffect.ArchiveCompleted>().single()
        assertThat(archived.itemId).isEqualTo("item-1")
        assertThat(archived.itemName).isEqualTo("LG TV X100")
        collector.cancel()
    }

    @Test
    fun restoreUsesActiveStatusPatchWithoutFormSave() {
        val (viewModel, fake) = readyViewModel()
        var result: ItemResult? = null
        val scope = CoroutineScope(Dispatchers.Main)
        scope.launch { result = viewModel.restoreItem("item-2") }
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(result).isInstanceOf(ItemResult.Success::class.java)
        assertThat(fake.updateCalls).hasSize(1)
        val call = fake.updateCalls.single()
        assertThat(call.itemId).isEqualTo("item-2")
        assertThat(call.patch.status).isEqualTo("active")
        assertThat(call.fromFormSave).isFalse()
        scope.cancel()
    }

    @Test
    fun movementTypeLabelsFollowWebTimelineMapping() {
        // Web MovementTimeline LABEL_MAP (Received/Shipped/Adjusted);
        // Android ledger types map onto it (Plan 07 Task 9).
        assertThat(movementTypeLabel("opening")).isEqualTo("Adjusted")
        assertThat(movementTypeLabel("adjustment")).isEqualTo("Adjusted")
        assertThat(movementTypeLabel("sale")).isEqualTo("Shipped")
        assertThat(movementTypeLabel("purchase")).isEqualTo("Received")
        assertThat(movementTypeLabel("return")).isEqualTo("Received")
        assertThat(movementTypeLabel("invoice_reversal")).isEqualTo("Received")
        assertThat(movementTypeLabel("something_else")).isEqualTo("Adjusted")
    }

    @Test
    fun movementSignedQuantityAndDateFormatting() {
        assertThat(formatSignedQuantityText(5000L)).isEqualTo("+5")
        assertThat(formatSignedQuantityText(1500L)).isEqualTo("+1.5")
        assertThat(formatSignedQuantityText(-2000L)).isEqualTo("-2")
        assertThat(formatSignedQuantityText(0L)).isEqualTo("0")

        val previous = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            // 2026-01-15T12:00:00Z -> dd-MMM-yyyy
            assertThat(formatMovementDate(1768478400000L)).isEqualTo("15-Jan-2026")
        } finally {
            TimeZone.setDefault(previous)
        }
    }
}
