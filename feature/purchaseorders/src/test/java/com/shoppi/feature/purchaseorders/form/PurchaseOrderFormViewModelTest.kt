package com.shoppi.feature.purchaseorders.form

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.party.PartyFailure
import com.shoppi.data.party.PartyResult
import com.shoppi.data.party.SupplierInput
import com.shoppi.data.party.SupplierListItem
import com.shoppi.data.purchase.PurchaseFailure
import com.shoppi.data.purchase.PurchaseOrderCreateInput
import com.shoppi.data.purchase.PurchaseOrderResult
import com.shoppi.data.purchase.PurchaseOrderUpdateInput
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.purchaseOrderFormTotalPaise
import com.shoppi.model.purchase.validatePurchaseOrderForm
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * PurchaseOrderFormViewModel seam tests (M16 Task 8, spec Dv3/Dv4/
 * Dv7/Dv8/Dv10 form portion; web parity
 * `PurchaseOrderFormSheet.tsx`, `PurchaseOrderSupplierCombobox.tsx`,
 * `PurchaseOrderItemPicker.tsx` + `lib/item-code-match.ts`,
 * `LowStockSuggestions.tsx`).
 *
 * Faking decision (plan decision point): the repositories are
 * concrete final classes (PurchaseOrderRepository,
 * PartyRepository, CatalogRepository), so — InvoiceEditorViewModel
 * precedent (internal primary constructor with lambda seams; the
 * public constructor delegates to the concrete repositories) and
 * PurchaseOrderDetailViewModel (M16 Task 7) — tests drive fakes
 * through the internal seams while the real transactions/volumes
 * stay pinned in `:core:data` device tests. Nothing here is
 * subclassed.
 *
 * Pins: create idempotency key kept on failure and rotated only
 * after success (web PurchaseOrderFormSheet.tsx:60-62,103); edit
 * sends persisted line ids only and no key; unparseable qty text
 * maps to the 0 sentinel ("Quantity must be greater than zero.")
 * and unparseable cost text to the -1 sentinel ("Unit cost cannot
 * be negative."); whitespace itemId -> "Add at least one item."
 * (Task 1 ledger pin); exact-code resolution barcode -> model ->
 * SKU (web item-code-match); the inactive-exact-match rule blocks
 * combobox create; low-stock math (model suggested quantity) with
 * the in-PO flag.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PurchaseOrderFormViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private inner class FakeForm {
        val suppliersList = listOf(
            supplier(id = "supplier-1", name = "Alpha Suppliers", isActive = true),
            supplier(id = "supplier-2", name = "Beta Traders", isActive = true),
            supplier(id = "supplier-3", name = "Gamma Inactive Suppliers", isActive = false),
        )
        var createResult: PurchaseOrderResult = PurchaseOrderResult.Created(
            poId = "po-9",
            poNumber = "PO/9",
            totalCostPaise = 5_900L,
            duplicate = false,
        )
        var updateResult: PurchaseOrderResult = PurchaseOrderResult.Updated(
            poId = "po-1",
            poNumber = "PO/1",
            totalCostPaise = 11_800L,
        )
        val createInputs = mutableListOf<PurchaseOrderCreateInput>()
        val updateInputs = mutableListOf<PurchaseOrderUpdateInput>()
        var createSupplierResult: PartyResult = PartyResult.Success("party-new")
        val createSupplierInputs = mutableListOf<SupplierInput>()
        var supplierByIdResults = mapOf<String, SupplierListItem?>()
        var searchResults = listOf<StockItemEntity>()
        var snapshotLoads = 0
        var allItems = listOf<StockItemEntity>()
        var keySeq = 0
        var lineSeq = 0

        fun newViewModel(): PurchaseOrderFormViewModel = PurchaseOrderFormViewModel(
            companyId = "company-1",
            role = Role.ADMIN,
            createOrder = { _, _, input ->
                createInputs += input
                createResult
            },
            updateOrder = { _, _, input ->
                updateInputs += input
                updateResult
            },
            observeSuppliersFlow = { flowOf(suppliersList) },
            createSupplier = { _, _, input ->
                createSupplierInputs += input
                createSupplierResult
            },
            supplierById = { _, partyId -> supplierByIdResults[partyId] },
            loadPicker = {
                snapshotLoads++
                { query: String -> if (query.isEmpty()) allItems else searchResults }
            },
            idempotencyKeyProvider = { "key-${++keySeq}" },
            newLineIdProvider = { "line-new-${++lineSeq}" },
        )
    }

    private fun supplier(id: String, name: String, isActive: Boolean) = SupplierListItem(
        partyId = id,
        name = name,
        contactPerson = null,
        email = null,
        phone = null,
        address = null,
        city = null,
        state = null,
        stateCode = null,
        gstin = null,
        paymentTerms = null,
        leadTimeDays = null,
        minOrderQtyMilli = null,
        notes = null,
        isActive = isActive,
        itemCount = 0,
    )

    private fun item(
        id: String,
        name: String = "Widget $id",
        sku: String = "SKU-$id",
        barcode: String? = null,
        modelNo: String? = null,
        supplierId: String? = null,
        stockMilli: Long = 10_000L,
        reorderMilli: Long = 0L,
        costPaise: Long = 5_900L,
    ) = StockItemEntity(
        id = id,
        companyId = "company-1",
        sku = sku,
        barcode = barcode,
        barcodeKey = barcode?.trim()?.lowercase(),
        name = name,
        brand = null,
        modelNo = modelNo,
        categoryId = "category-1",
        sourceName = name,
        hsnSac = null,
        gstRateBp = 1_800L,
        unit = "Nos",
        currentStockMilli = stockMilli,
        reorderPointMilli = reorderMilli,
        costPricePaise = costPaise,
        sellingPricePaise = 0L,
        supplierId = supplierId,
        status = "active",
        isStockTracked = true,
        attributesJson = "{}",
        presetKey = null,
        modelNoNotApplicable = false,
        needsReview = false,
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun line(
        id: String = "poi-1",
        itemId: String? = "item-1",
        orderedMilli: Long = 10_000L,
        unitCostPaise: Long = 5_900L,
    ) = PurchaseOrderLine(
        id = id,
        purchaseOrderId = "po-1",
        itemId = itemId,
        itemName = "Widget A",
        sku = "SKU-A",
        modelNo = "Model A",
        quantityOrderedMilli = orderedMilli,
        quantityReceivedMilli = 0L,
        unitCostPaise = unitCostPaise,
        lineTotalPaise = 59_000L,
    )

    private fun order(
        id: String = "po-1",
        poNumber: String = "PO/1",
        supplierId: String = "supplier-1",
        supplierName: String = "Alpha Suppliers",
        items: List<PurchaseOrderLine> = listOf(line()),
    ) = PurchaseOrder(
        id = id,
        poNumber = poNumber,
        supplierId = supplierId,
        supplierName = supplierName,
        status = PurchaseOrderStatus.SUBMITTED,
        expectedDeliveryDateIso = "2026-12-20",
        notes = "Handle with care",
        totalCostPaise = 59_000L,
        createdAtMillis = 1_000L,
        updatedAtMillis = 1_000L,
        receivedAtMillis = null,
        cancelledAtMillis = null,
        items = items,
        receipts = emptyList(),
    )

    private fun collectEvents(
        @Suppress("UNUSED_PARAMETER") scope: kotlinx.coroutines.test.TestScope,
        viewModel: PurchaseOrderFormViewModel,
    ): MutableList<PurchaseOrderFormEvent> {
        // SuppliersViewModelTest collectEffects precedent: a
        // standalone scope on the shared test dispatcher (the
        // test-scope backgroundScope collector is not advanced by
        // advanceUntilIdle in this harness).
        val collected = mutableListOf<PurchaseOrderFormEvent>()
        val collectScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + dispatcher,
        )
        collectScope.launch { viewModel.events.collect { collected += it } }
        // Subscribe eagerly: validation/supplier toasts emit
        // synchronously inside submit()/createSupplierFromCombobox
        // and SharedFlow drops emissions with no active collector.
        dispatcher.scheduler.runCurrent()
        return collected
    }

    @Test
    fun createKeyRetainedAfterFailureAndRotatedAfterSuccess() = runTest(dispatcher) {
        val fake = FakeForm()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()
        val events = collectEvents(this, viewModel)
        viewModel.onSupplierSelected("supplier-1")
        viewModel.onAddItem(item(id = "item-1"))
        val lineId = viewModel.uiState.value.formState.lines.single().id

        // Failed submit: key retained, form stays, error toast.
        fake.createResult = PurchaseOrderResult.Failure(
            kind = PurchaseFailure.VALIDATION,
            message = "Supplier not found.",
        )
        viewModel.submit()
        advanceUntilIdle()
        assertThat(fake.createInputs.map { it.idempotencyKey })
            .containsExactly("key-1")
        assertThat(viewModel.idempotencyKey).isEqualTo("key-1")
        assertThat(viewModel.uiState.value.saving).isFalse()
        assertThat(events.filterIsInstance<PurchaseOrderFormEvent.Toast>().map { it.message })
            .containsExactly("Supplier not found.")
        assertThat(events.filterIsInstance<PurchaseOrderFormEvent.Close>()).isEmpty()

        // Retry with the same key succeeds: rotated only now.
        fake.createResult = PurchaseOrderResult.Created(
            poId = "po-9",
            poNumber = "PO/9",
            totalCostPaise = 5_900L,
            duplicate = false,
        )
        viewModel.submit()
        advanceUntilIdle()
        assertThat(fake.createInputs.map { it.idempotencyKey })
            .containsExactly("key-1", "key-1")
        assertThat(viewModel.idempotencyKey).isEqualTo("key-2")
        assertThat(events.filterIsInstance<PurchaseOrderFormEvent.Toast>().map { it.message })
            .containsExactly("Supplier not found.", "PO/9 created")
        val close = events.filterIsInstance<PurchaseOrderFormEvent.Close>().single()
        assertThat(close.savedPoId).isEqualTo("po-9")
        assertThat(close.poNumber).isEqualTo("PO/9")
        assertThat(close.created).isTrue()
        // The seeded line id came from the VM's line-id provider.
        assertThat(lineId).isEqualTo("line-new-1")
    }

    @Test
    fun editSubmitSendsPersistedIdsOnlyAndNoKey() = runTest(dispatcher) {
        val fake = FakeForm()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()
        val events = collectEvents(this, viewModel)
        viewModel.openEdit(
            order(
                items = listOf(
                    line(id = "poi-1", itemId = "item-1"),
                    line(id = "poi-2", itemId = "item-2"),
                ),
            ),
        )
        // Change the first persisted quantity; add one new item.
        viewModel.onQuantityTextChange("poi-1", "20")
        viewModel.onAddItem(item(id = "item-3", costPaise = 7_000L))

        assertThat(viewModel.idempotencyKey).isNull()

        viewModel.submit()
        advanceUntilIdle()

        val input = fake.updateInputs.single()
        assertThat(input.poId).isEqualTo("po-1")
        assertThat(input.lines.map { it.id })
            .containsExactly("poi-1", "poi-2", null)
            .inOrder()
        assertThat(input.lines.map { it.itemId })
            .containsExactly("item-1", "item-2", "item-3")
            .inOrder()
        assertThat(input.lines[0].quantityOrderedMilli).isEqualTo(20_000L)
        assertThat(input.lines[2].quantityOrderedMilli).isEqualTo(1_000L)
        assertThat(input.lines[2].unitCostPaise).isEqualTo(7_000L)
        assertThat(events.filterIsInstance<PurchaseOrderFormEvent.Toast>().map { it.message })
            .containsExactly("PO/1 updated")
        val close = events.filterIsInstance<PurchaseOrderFormEvent.Close>().single()
        assertThat(close.savedPoId).isEqualTo("po-1")
        assertThat(close.created).isFalse()
        assertThat(fake.createInputs).isEmpty()
    }

    @Test
    fun unparseableQuantityTextBecomesZeroAndShowsVerbatimMessage() = runTest(dispatcher) {
        val fake = FakeForm()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()
        val events = collectEvents(this, viewModel)
        viewModel.onSupplierSelected("supplier-1")
        viewModel.onAddItem(item(id = "item-1"))
        val lineId = viewModel.uiState.value.formState.lines.single().id

        viewModel.onQuantityTextChange(lineId, "abc")
        assertThat(viewModel.uiState.value.formState.lines.single().quantityOrderedMilli)
            .isEqualTo(0L)

        viewModel.submit()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.validationError)
            .isEqualTo("Quantity must be greater than zero.")
        assertThat(events.filterIsInstance<PurchaseOrderFormEvent.Toast>().map { it.message })
            .containsExactly("Quantity must be greater than zero.")
        assertThat(fake.createInputs).isEmpty()
    }

    @Test
    fun unparseableCostTextBecomesMinusOneSentinelAndShowsVerbatimMessage() =
        runTest(dispatcher) {
            val fake = FakeForm()
            val viewModel = fake.newViewModel()
            advanceUntilIdle()
            val events = collectEvents(this, viewModel)
            viewModel.onSupplierSelected("supplier-1")
            viewModel.onAddItem(item(id = "item-1"))
            val lineId = viewModel.uiState.value.formState.lines.single().id

            viewModel.onUnitCostTextChange(lineId, "")
            assertThat(viewModel.uiState.value.formState.lines.single().unitCostPaise)
                .isEqualTo(-1L)

            viewModel.submit()
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.validationError)
                .isEqualTo("Unit cost cannot be negative.")
            assertThat(events.filterIsInstance<PurchaseOrderFormEvent.Toast>().map { it.message })
                .containsExactly("Unit cost cannot be negative.")
            assertThat(fake.createInputs).isEmpty()

            // A parseable cost still lands in paise.
            viewModel.onUnitCostTextChange(lineId, "12.50")
            assertThat(viewModel.uiState.value.formState.lines.single().unitCostPaise)
                .isEqualTo(1_250L)
        }

    @Test
    fun invalidCostSentinelNotRenderedAsNegative() = runTest(dispatcher) {
        // Unparseable cost text is stored as -1 so validation can
        // report "Unit cost cannot be negative." That sentinel must
        // never render as "-0.01" nor leak a negative line/grand total.
        val fake = FakeForm()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()
        viewModel.onSupplierSelected("supplier-1")
        viewModel.onAddItem(item(id = "item-1", costPaise = 5_900L))
        val lineId = viewModel.uiState.value.formState.lines.single().id

        viewModel.onUnitCostTextChange(lineId, "not-a-number")
        val state = viewModel.uiState.value.formState
        assertThat(state.lines.single().unitCostPaise).isEqualTo(-1L)
        assertThat(unitCostTextFieldValue(-1L)).isEmpty()
        assertThat(unitCostTextFieldValue(state.lines.single().unitCostPaise)).isEmpty()
        assertThat(purchaseOrderFormTotalPaise(state)).isEqualTo(0L)

        // A valid second line still contributes to the total; the
        // sentinel line is excluded rather than subtracting value.
        viewModel.onAddItem(item(id = "item-2", costPaise = 10_000L))
        val mixed = viewModel.uiState.value.formState
        assertThat(purchaseOrderFormTotalPaise(mixed)).isEqualTo(10_000L)
        assertThat(validatePurchaseOrderForm(mixed)).isEqualTo("Unit cost cannot be negative.")
    }

    @Test
    fun whitespaceItemIdFailsWithAddAtLeastOneItem() = runTest(dispatcher) {
        // Task 1 ledger pin: model isBlank strictness through the VM.
        val fake = FakeForm()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()
        // Whitespace (not just empty) must fail: seeds the
        // isBlank pin an isEmpty() regression would miss.
        viewModel.openEdit(order(items = listOf(line(itemId = "   "))))
        assertThat(viewModel.uiState.value.formState.lines.single().itemId)
            .isEqualTo("   ")

        viewModel.submit()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.validationError)
            .isEqualTo("Add at least one item.")
        assertThat(fake.updateInputs).isEmpty()
    }

    @Test
    fun validationOrderIsSupplierBeforeItems() = runTest(dispatcher) {
        val fake = FakeForm()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.submit()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.validationError).isEqualTo("Select a supplier.")

        viewModel.onSupplierSelected("supplier-1")
        viewModel.submit()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.validationError)
            .isEqualTo("Add at least one item.")
        assertThat(fake.createInputs).isEmpty()
    }

    @Test
    fun addItemIncrementsKeepingExistingCostAndPersistedFlag() = runTest(dispatcher) {
        val fake = FakeForm()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()
        viewModel.openEdit(order(items = listOf(line(unitCostPaise = 500L))))

        // Same item at a different catalog cost: increment only.
        viewModel.onAddItem(item(id = "item-1", costPaise = 999L))

        val lines = viewModel.uiState.value.formState.lines
        assertThat(lines).hasSize(1)
        assertThat(lines[0].id).isEqualTo("poi-1")
        assertThat(lines[0].persisted).isTrue()
        assertThat(lines[0].unitCostPaise).isEqualTo(500L)
        assertThat(lines[0].quantityOrderedMilli).isEqualTo(11_000L)
    }

    @Test
    fun lowStockSuggestionsFilterMathAndInPoFlag() = runTest(dispatcher) {
        val fake = FakeForm()
        fake.allItems = listOf(
            // Negative stock: deficit 6000 -> ceil(6000 x 1.2) = 7200.
            item(
                id = "item-low",
                supplierId = "supplier-1",
                stockMilli = -1_000L,
                reorderMilli = 5_000L,
            ),
            // Stock exactly at reorder: suggested minimum 1000.
            item(
                id = "item-edge",
                supplierId = "supplier-1",
                stockMilli = 5_000L,
                reorderMilli = 5_000L,
            ),
            // Above reorder: excluded.
            item(
                id = "item-ok",
                supplierId = "supplier-1",
                stockMilli = 6_000L,
                reorderMilli = 5_000L,
            ),
            // Another supplier's low item: excluded.
            item(
                id = "item-other",
                supplierId = "supplier-2",
                stockMilli = 0L,
                reorderMilli = 5_000L,
            ),
        )
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        val suggestions = viewModel.lowStockSuggestions("supplier-1", emptySet())
        assertThat(suggestions.map { it.itemId })
            .containsExactly("item-low", "item-edge")
            .inOrder()
        assertThat(suggestions[0].stockMilli).isEqualTo(-1_000L)
        assertThat(suggestions[0].reorderMilli).isEqualTo(5_000L)
        // Web integer units: ceil(6 x 1.2) = 8 whole units = 8000 milli.
        assertThat(suggestions[0].suggestedQuantityMilli).isEqualTo(8_000L)
        assertThat(suggestions[0].inPurchaseOrder).isFalse()
        assertThat(suggestions[1].suggestedQuantityMilli).isEqualTo(1_000L)

        // The auto-refreshed state after selecting the supplier
        // carries the same rows.
        viewModel.onSupplierSelected("supplier-1")
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.lowStockSuggestions.map { it.itemId })
            .containsExactly("item-low", "item-edge")
            .inOrder()

        // Adding flips the in-PO marker (recomputed) and adds the
        // suggested quantity at the item's catalog cost.
        viewModel.onAddLowStockItem("item-low", 8_000L)
        advanceUntilIdle()
        val line = viewModel.uiState.value.formState.lines.single()
        assertThat(line.itemId).isEqualTo("item-low")
        assertThat(line.quantityOrderedMilli).isEqualTo(8_000L)
        assertThat(line.unitCostPaise).isEqualTo(5_900L)
        val flagged = viewModel.lowStockSuggestions(
            "supplier-1",
            viewModel.uiState.value.formState.lines.map { it.itemId }.toSet(),
        )
        assertThat(flagged.first { it.itemId == "item-low" }.inPurchaseOrder).isTrue()
        assertThat(flagged.first { it.itemId == "item-edge" }.inPurchaseOrder).isFalse()
        assertThat(
            viewModel.uiState.value.lowStockSuggestions
                .first { it.itemId == "item-low" }.inPurchaseOrder,
        ).isTrue()
    }

    @Test
    fun exactCodeResolutionMatrix() = runTest(dispatcher) {
        val fake = FakeForm()
        val viewModel = fake.newViewModel()
        val a = item(id = "a", barcode = "111", modelNo = "M1", sku = "S1")
        val b = item(id = "b", barcode = "222", modelNo = "M1", sku = "S2")
        val c = item(id = "c", barcode = null, modelNo = "MX", sku = "111")
        val candidates = listOf(a, b, c)

        // Barcode beats another item's SKU.
        val byBarcode = viewModel.resolveExactCode("111", candidates)
        assertThat(byBarcode).isInstanceOf(ExactResolution.Picked::class.java)
        assertThat((byBarcode as ExactResolution.Picked).item.id).isEqualTo("a")

        // Two model matches (case-insensitive) -> Candidates.
        val byModel = viewModel.resolveExactCode("m1", candidates)
        assertThat(byModel).isInstanceOf(ExactResolution.Candidates::class.java)
        assertThat((byModel as ExactResolution.Candidates).items.map { it.id })
            .containsExactly("a", "b")
            .inOrder()

        // Unique SKU -> Picked.
        val bySku = viewModel.resolveExactCode("S2", candidates)
        assertThat((bySku as ExactResolution.Picked).item.id).isEqualTo("b")

        // Trimming applies; unknown and blank codes -> None.
        assertThat(viewModel.resolveExactCode(" 222 ", candidates))
            .isInstanceOf(ExactResolution.Picked::class.java)
        assertThat(viewModel.resolveExactCode("zzz", candidates))
            .isEqualTo(ExactResolution.None)
        assertThat(viewModel.resolveExactCode("   ", candidates))
            .isEqualTo(ExactResolution.None)

        // Model beats SKU: the code is E's model number and F's
        // SKU — the model field wins before SKU is consulted.
        val e = item(id = "e", barcode = null, modelNo = "SHARED", sku = "S-E")
        val f = item(id = "f", barcode = null, modelNo = "MF", sku = "SHARED")
        val byModelOverSku = viewModel.resolveExactCode("SHARED", listOf(e, f))
        assertThat(byModelOverSku).isInstanceOf(ExactResolution.Picked::class.java)
        assertThat((byModelOverSku as ExactResolution.Picked).item.id).isEqualTo("e")

        // Duplicate barcodes (case-insensitive) -> Candidates.
        val g = item(id = "g", barcode = "DUP", modelNo = "MG", sku = "SG")
        val h = item(id = "h", barcode = "dup", modelNo = "MH", sku = "SH")
        val duplicateBarcode = viewModel.resolveExactCode("DUP", listOf(g, h))
        assertThat(duplicateBarcode).isInstanceOf(ExactResolution.Candidates::class.java)
        assertThat((duplicateBarcode as ExactResolution.Candidates).items.map { it.id })
            .containsExactly("g", "h")
            .inOrder()
    }

    @Test
    fun typedCodeResolvesAgainstFullCatalogNotSearchResults() = runTest(dispatcher) {
        val fake = FakeForm()
        fake.searchResults = emptyList()
        fake.allItems = listOf(item(id = "item-1", barcode = "8901234"))
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        val resolution = viewModel.resolveTypedCode("8901234")
        assertThat(resolution).isInstanceOf(ExactResolution.Picked::class.java)
        assertThat((resolution as ExactResolution.Picked).item.id).isEqualTo("item-1")
    }

    @Test
    fun inactiveExactMatchReturnsInactiveSupplierAndBlocksCreatePath() = runTest(dispatcher) {
        val fake = FakeForm()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        val inactive = viewModel.inactiveExactMatch(
            " gamma inactive suppliers ",
            fake.suppliersList,
        )
        assertThat(inactive?.partyId).isEqualTo("supplier-3")
        assertThat(viewModel.inactiveExactMatch("Alpha Suppliers", fake.suppliersList)).isNull()
        assertThat(viewModel.inactiveExactMatch("Gamma", fake.suppliersList)).isNull()
        assertThat(
            findActiveExactSupplier("alpha suppliers", fake.suppliersList)?.partyId,
        ).isEqualTo("supplier-1")
        assertThat(findActiveExactSupplier("Gamma Inactive Suppliers", fake.suppliersList))
            .isNull()
    }

    @Test
    fun supplierSearchReturnsActiveContainsMatchesOnly() = runTest(dispatcher) {
        val fake = FakeForm()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        assertThat(viewModel.searchSuppliers("alp").map { it.partyId })
            .containsExactly("supplier-1")
        // Both active names contain "a"; the inactive one never does.
        assertThat(viewModel.searchSuppliers("a").map { it.partyId })
            .containsExactly("supplier-1", "supplier-2")
            .inOrder()
        assertThat(viewModel.searchSuppliers("gamma")).isEmpty()
    }

    @Test
    fun searchItemsCapsAtEight() = runTest(dispatcher) {
        val fake = FakeForm()
        fake.searchResults = (1..10).map { item(id = "item-$it") }
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        assertThat(viewModel.searchItems("Widget")).hasSize(8)
        assertThat(viewModel.searchItems("Wid")).isEqualTo(fake.searchResults.take(8))
        viewModel.resolveTypedCode("missing")
        assertThat(fake.snapshotLoads).isEqualTo(1)
        viewModel.openCreate()
        viewModel.searchItems("Widget")
        assertThat(fake.snapshotLoads).isEqualTo(2)
    }

    @Test
    fun comboboxCreateSuccessSelectsNewSupplierAndEmitsEvent() = runTest(dispatcher) {
        val fake = FakeForm()
        fake.supplierByIdResults = mapOf(
            "party-new" to supplier(id = "party-new", name = "New Co", isActive = true),
        )
        val viewModel = fake.newViewModel()
        advanceUntilIdle()
        val events = collectEvents(this, viewModel)

        val result = viewModel.createSupplierFromCombobox("New Co")
        advanceUntilIdle()

        assertThat(result).isEqualTo(PartyResult.Success("party-new"))
        assertThat(fake.createSupplierInputs.single().name).isEqualTo("New Co")
        assertThat(viewModel.uiState.value.formState.supplierId).isEqualTo("party-new")
        assertThat(viewModel.uiState.value.selectedSupplierName).isEqualTo("New Co")
        assertThat(viewModel.uiState.value.creatingSupplier).isFalse()
        assertThat(events.filterIsInstance<PurchaseOrderFormEvent.SupplierCreated>())
            .hasSize(1)
        assertThat(
            events.filterIsInstance<PurchaseOrderFormEvent.SupplierCreated>().single().name,
        ).isEqualTo("New Co")
    }

    @Test
    fun comboboxCreateFailureToastsRepositoryMessageAndKeepsSelection() = runTest(dispatcher) {
        val fake = FakeForm()
        fake.createSupplierResult = PartyResult.Failure(
            reason = PartyFailure.DUPLICATE_NAME,
            message = "A supplier with this name already exists.",
        )
        val viewModel = fake.newViewModel()
        advanceUntilIdle()
        val events = collectEvents(this, viewModel)
        viewModel.onSupplierSelected("supplier-1")

        val result = viewModel.createSupplierFromCombobox("Alpha Suppliers")
        advanceUntilIdle()

        assertThat(result).isInstanceOf(PartyResult.Failure::class.java)
        assertThat(viewModel.uiState.value.formState.supplierId).isEqualTo("supplier-1")
        assertThat(viewModel.uiState.value.creatingSupplier).isFalse()
        assertThat(events.filterIsInstance<PurchaseOrderFormEvent.Toast>().map { it.message })
            .containsExactly("A supplier with this name already exists.")
        assertThat(events.filterIsInstance<PurchaseOrderFormEvent.SupplierCreated>()).isEmpty()
    }

    @Test
    fun openEditSeedsStateDisplaysAndSupplierNameThenOpenCreateResets() = runTest(dispatcher) {
        val fake = FakeForm()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.openEdit(order())
        val seeded = viewModel.uiState.value
        assertThat(seeded.mode).isEqualTo(FormMode.Edit("po-1"))
        assertThat(seeded.existingPoNumber).isEqualTo("PO/1")
        assertThat(seeded.formState.supplierId).isEqualTo("supplier-1")
        assertThat(seeded.formState.expectedDeliveryDateIso).isEqualTo("2026-12-20")
        assertThat(seeded.formState.notes).isEqualTo("Handle with care")
        assertThat(seeded.formState.lines.single().persisted).isTrue()
        assertThat(seeded.selectedSupplierName).isEqualTo("Alpha Suppliers")
        val display = seeded.itemDisplays.getValue("poi-1")
        assertThat(display.name).isEqualTo("Widget A")
        assertThat(display.sku).isEqualTo("SKU-A")
        assertThat(display.modelNo).isEqualTo("Model A")
        // Low-stock suggestions stay hidden in edit mode (web parity).
        assertThat(seeded.lowStockSuggestions).isEmpty()

        viewModel.openCreate()
        val reset = viewModel.uiState.value
        assertThat(reset.mode).isEqualTo(FormMode.Create)
        assertThat(reset.formState.supplierId).isEqualTo("")
        assertThat(reset.formState.lines).isEmpty()
        assertThat(reset.selectedSupplierName).isEqualTo("")
        assertThat(reset.itemDisplays).isEmpty()
    }

    @Test
    fun removeLineDropsItAndClearsInPoFlag() = runTest(dispatcher) {
        val fake = FakeForm()
        fake.allItems = listOf(
            item(id = "item-1", supplierId = "supplier-1", stockMilli = 0L, reorderMilli = 5_000L),
        )
        val viewModel = fake.newViewModel()
        advanceUntilIdle()
        viewModel.onSupplierSelected("supplier-1")
        viewModel.onAddItem(item(id = "item-1", supplierId = "supplier-1"))
        advanceUntilIdle()
        assertThat(
            viewModel.uiState.value.lowStockSuggestions.single().inPurchaseOrder,
        ).isTrue()

        val lineId = viewModel.uiState.value.formState.lines.single().id
        viewModel.onRemoveLine(lineId)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.formState.lines).isEmpty()
        assertThat(
            viewModel.uiState.value.lowStockSuggestions.single().inPurchaseOrder,
        ).isFalse()
        assertThat(viewModel.uiState.value.itemDisplays).isEmpty()
    }
}
