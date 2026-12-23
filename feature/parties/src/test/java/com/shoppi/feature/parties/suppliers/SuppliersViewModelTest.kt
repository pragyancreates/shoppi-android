package com.shoppi.feature.parties.suppliers

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.party.PartyFailure
import com.shoppi.data.party.PartyResult
import com.shoppi.data.party.SupplierInput
import com.shoppi.data.party.SupplierListItem
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.Quantity
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * SuppliersViewModel seam tests (M10 Task 7). The fake store backs
 * the observe/supplierById/write seams with MutableStateFlows so
 * directory derivation, form saves, and confirm flows run end to
 * end without a database; real repository pins (reactive counts,
 * linkedItems universe) live in :core:data PartyRepositoryTest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SuppliersViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ---------- fakes ----------

    private class FakeSuppliers {
        private val flows = mutableMapOf<String, MutableStateFlow<List<SupplierListItem>>>()
        val linkedBySupplier = mutableMapOf<String, List<StockItemEntity>>()
        val purchaseOrdersBySupplier = mutableMapOf<String, List<PurchaseOrder>>()
        var createCalls = 0
        var updateCalls = 0
        var deleteCalls = 0
        var setActiveCalls = mutableListOf<Pair<String, Boolean>>()
        var createSeq = 0
        var createException: Throwable? = null
        var createWithActiveFailure: PartyResult.Failure? = null
        var setActiveFailure: PartyResult.Failure? = null
        var deleteFailure: PartyResult.Failure? = null
        var detailException: Throwable? = null

        fun flow(companyId: String): MutableStateFlow<List<SupplierListItem>> =
            flows.getOrPut(companyId) { MutableStateFlow(emptyList()) }

        fun seed(companyId: String, suppliers: List<SupplierListItem>) {
            flow(companyId).value = suppliers
        }

        fun emit(companyId: String, suppliers: List<SupplierListItem>) {
            flow(companyId).value = suppliers
        }

        fun newViewModel(
            companyId: String = "company-1",
            role: Role = Role.ADMIN,
        ): SuppliersViewModel = SuppliersViewModel(
            companyId = companyId,
            role = role,
            observeSuppliers = { cid -> flow(cid) },
            supplierById = { cid, partyId ->
                detailException?.let { throw it }
                val item = flow(cid).value.firstOrNull { it.partyId == partyId }
                // Recount at read time, like the repository: the list
                // row's itemCount can be stale next to linkedItems.
                item?.copy(itemCount = linkedBySupplier[partyId]?.size ?: item.itemCount)
            },
            linkedItems = { _, supplierId -> linkedBySupplier[supplierId].orEmpty().take(10) },
            linkedItemCount = { _, supplierId -> linkedBySupplier[supplierId].orEmpty().size },
            supplierPurchaseOrders = { _, supplierId ->
                val orders = purchaseOrdersBySupplier[supplierId].orEmpty()
                val recent = orders.sortedWith(compareByDescending<PurchaseOrder> { it.createdAtMillis }
                    .thenByDescending { it.id }).take(10)
                com.shoppi.data.purchase.PurchaseOrderRepository.SupplierPreview(
                    recent.map { po ->
                        com.shoppi.data.purchase.PurchaseOrderListItem(
                            po.id, po.poNumber, po.supplierId, po.supplierName, po.status,
                            po.expectedDeliveryDateIso, po.totalCostPaise, po.items.size, po.createdAtMillis,
                        )
                    },
                    orders.size,
                    orders.takeIf { it.isNotEmpty() }?.let { com.shoppi.model.purchase.computeSupplierPerformance(it) },
                )
            },
            createSupplier = { cid, _, input ->
                createCalls++
                createException?.let { throw it }
                val list = flow(cid).value
                val key = input.name.trim().lowercase(Locale.ROOT)
                if (list.any { it.name.trim().lowercase(Locale.ROOT) == key }) {
                    PartyResult.Failure(PartyFailure.DUPLICATE_NAME, "Supplier already exists")
                } else {
                    val partyId = "sup-new-${++createSeq}"
                    flow(cid).value = list + itemFromInput(partyId, input, base = null)
                    PartyResult.Success(partyId)
                }
            },
            createSupplierWithActive = { cid, _, input, active ->
                createCalls++
                createException?.let { throw it }
                createWithActiveFailure?.let { return@SuppliersViewModel it }
                val list = flow(cid).value
                val key = input.name.trim().lowercase(Locale.ROOT)
                if (list.any { it.name.trim().lowercase(Locale.ROOT) == key }) {
                    PartyResult.Failure(PartyFailure.DUPLICATE_NAME, "Supplier already exists")
                } else {
                    val partyId = "sup-new-${++createSeq}"
                    val created = itemFromInput(partyId, input, base = null).copy(isActive = active)
                    flow(cid).value = list + created
                    PartyResult.Success(partyId)
                }
            },
            updateSupplier = { cid, _, partyId, input ->
                updateCalls++
                val list = flow(cid).value
                val index = list.indexOfFirst { it.partyId == partyId }
                if (index < 0) {
                    PartyResult.Failure(PartyFailure.NOT_FOUND, "Supplier not found.")
                } else {
                    val key = input.name.trim().lowercase(Locale.ROOT)
                    val duplicate = list.firstOrNull {
                        it.partyId != partyId && it.name.trim().lowercase(Locale.ROOT) == key
                    }
                    if (duplicate != null) {
                        PartyResult.Failure(PartyFailure.DUPLICATE_NAME, "Supplier already exists")
                    } else {
                        val updated = list.toMutableList()
                        updated[index] = itemFromInput(partyId, input, base = list[index])
                        flow(cid).value = updated
                        PartyResult.Success(partyId)
                    }
                }
            },
            setSupplierActive = { cid, _, partyId, active ->
                setActiveCalls += partyId to active
                setActiveFailure?.let { return@SuppliersViewModel it }
                val list = flow(cid).value
                val index = list.indexOfFirst { it.partyId == partyId }
                if (index < 0) {
                    PartyResult.Failure(PartyFailure.NOT_FOUND, "Supplier not found.")
                } else {
                    val updated = list.toMutableList()
                    updated[index] = updated[index].copy(isActive = active)
                    flow(cid).value = updated
                    PartyResult.Success(partyId)
                }
            },
            deleteSupplier = { cid, _, partyId ->
                deleteCalls++
                val failureResult = deleteFailure
                if (failureResult != null) {
                    failureResult
                } else {
                    flow(cid).value = flow(cid).value.filter { it.partyId != partyId }
                    PartyResult.Success(partyId)
                }
            },
        )

        private fun trimmedOrNull(value: String): String? =
            value.trim().takeIf { it.isNotEmpty() }

        private fun itemFromInput(
            partyId: String,
            input: SupplierInput,
            base: SupplierListItem?,
        ): SupplierListItem = SupplierListItem(
            partyId = partyId,
            name = input.name.trim(),
            contactPerson = trimmedOrNull(input.contactName),
            email = trimmedOrNull(input.email),
            phone = trimmedOrNull(input.phone),
            address = trimmedOrNull(input.address),
            city = trimmedOrNull(input.city),
            state = trimmedOrNull(input.state),
            stateCode = trimmedOrNull(input.stateCode),
            gstin = trimmedOrNull(input.gstin),
            paymentTerms = trimmedOrNull(input.paymentTerms),
            leadTimeDays = input.leadTimeDays,
            minOrderQtyMilli = input.minOrderQty?.milli,
            notes = trimmedOrNull(input.notes),
            isActive = base?.isActive ?: true,
            itemCount = base?.itemCount ?: 0,
        )
    }

    private fun supplier(
        id: String,
        name: String,
        isActive: Boolean = true,
        contactPerson: String? = null,
        email: String? = null,
        phone: String? = null,
        address: String? = null,
        city: String? = null,
        state: String? = null,
        stateCode: String? = null,
        gstin: String? = null,
        paymentTerms: String? = null,
        leadTimeDays: Int? = null,
        minOrderQtyMilli: Long? = null,
        notes: String? = null,
        itemCount: Int = 0,
    ): SupplierListItem = SupplierListItem(
        partyId = id,
        name = name,
        contactPerson = contactPerson,
        email = email,
        phone = phone,
        address = address,
        city = city,
        state = state,
        stateCode = stateCode,
        gstin = gstin,
        paymentTerms = paymentTerms,
        leadTimeDays = leadTimeDays,
        minOrderQtyMilli = minOrderQtyMilli,
        notes = notes,
        isActive = isActive,
        itemCount = itemCount,
    )

    private fun stockItem(
        id: String,
        supplierId: String,
        sku: String = "SKU-$id",
        name: String = id,
        status: String = "active",
        currentStockMilli: Long = 0L,
        reorderPointMilli: Long = 5_000L,
    ): StockItemEntity = StockItemEntity(
        id = id, companyId = "company-1", sku = sku, barcode = null, barcodeKey = null,
        name = name, brand = null, modelNo = null, categoryId = "cat-1",
        sourceName = name, hsnSac = null, gstRateBp = 1800L, unit = "Nos",
        currentStockMilli = currentStockMilli, reorderPointMilli = reorderPointMilli,
        costPricePaise = 0L, sellingPricePaise = 0L, supplierId = supplierId,
        status = status, isStockTracked = true, attributesJson = "{}",
        presetKey = null, modelNoNotApplicable = false, needsReview = false,
        tallyGuid = null, createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun riderLine(
        id: String,
        poId: String,
        orderedMilli: Long,
        receivedMilli: Long,
    ): PurchaseOrderLine = PurchaseOrderLine(
        id = id,
        purchaseOrderId = poId,
        itemId = "item-$id",
        itemName = "Widget $id",
        sku = null,
        modelNo = null,
        quantityOrderedMilli = orderedMilli,
        quantityReceivedMilli = receivedMilli,
        unitCostPaise = 1_000,
        lineTotalPaise = orderedMilli,
    )

    private fun riderPo(
        index: Int,
        status: PurchaseOrderStatus = PurchaseOrderStatus.SUBMITTED,
        createdAtMillis: Long,
        receivedAtMillis: Long? = null,
        expectedDeliveryDateIso: String? = null,
        lines: List<PurchaseOrderLine> = emptyList(),
    ): PurchaseOrder = PurchaseOrder(
        id = "po-$index",
        poNumber = "PO/$index",
        supplierId = "sup-alpha",
        supplierName = "alpha Traders",
        status = status,
        expectedDeliveryDateIso = expectedDeliveryDateIso,
        notes = null,
        totalCostPaise = index * 1_000L,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = receivedAtMillis ?: createdAtMillis,
        receivedAtMillis = receivedAtMillis,
        cancelledAtMillis = null,
        items = lines,
        receipts = emptyList(),
    )

    private fun alpha() = supplier(
        id = "sup-alpha",
        name = "alpha Traders",
        contactPerson = "Rahul",
        email = "alpha@example.com",
        phone = "9000011111",
        address = "1 Park Street",
        city = "Kolkata",
        state = "West Bengal",
        stateCode = "19",
        gstin = "19AAAAA0000A1Z5",
        paymentTerms = "30 days",
        leadTimeDays = 7,
        minOrderQtyMilli = 5_000L,
        notes = "preferred",
        itemCount = 99,
    )

    private fun bravo() = supplier(id = "sup-bravo", name = "Bravo Supplies", isActive = false)

    private fun readyFake(): FakeSuppliers {
        val fake = FakeSuppliers()
        fake.seed("company-1", listOf(alpha(), bravo()))
        return fake
    }

    private fun collectEffects(viewModel: SuppliersViewModel): MutableList<String> {
        val effects = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        scope.launch { viewModel.effects.collect { effects += it } }
        return effects
    }

    // ---------- directory derivation (pure) ----------

    @Test
    fun resumeRefreshReloadsUpdatedSupplierDetail() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.detailSupplier?.name).isEqualTo("alpha Traders")

        // Another destination changed the supplier while this screen was
        // covered; the source of truth now reports a different name/count.
        fake.emit(
            "company-1",
            fake.flow("company-1").value.map { supplier ->
                if (supplier.partyId == "sup-alpha") {
                    supplier.copy(name = "alpha Traders Updated", itemCount = 7)
                } else {
                    supplier
                }
            },
        )
        viewModel.onResume()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.detailSupplier?.name)
            .isEqualTo("alpha Traders Updated")
        // readyFake has no linkedItems for this supplier, so supplierById
        // keeps the freshly emitted list-row count (recount is pinned in
        // the separate detail-load test).
        assertThat(viewModel.uiState.value.detailSupplier?.itemCount).isEqualTo(7)
    }

    @Test
    fun derivationSortsByNamePagesTwentyAndShowsWindowText() {
        val all = (25 downTo 1).map { i ->
            supplier(id = "sup-%02d".format(i), name = "Supplier %02d".format(i))
        }

        val firstPage = SupplierDirectory.derive(all, "", SupplierStatusFilter.ALL, page = 0)
        assertThat(firstPage.pageItems.map { it.name }).containsExactlyElementsIn(
            (1..20).map { "Supplier %02d".format(it) },
        ).inOrder()
        assertThat(firstPage.filteredCount).isEqualTo(25)
        assertThat(firstPage.totalCount).isEqualTo(25)
        assertThat(firstPage.totalPages).isEqualTo(2)
        assertThat(firstPage.safePage).isEqualTo(0)
        assertThat(firstPage.showingText).isEqualTo("Showing 1\u201320 of 25 suppliers")
        assertThat(firstPage.emptyKind).isEqualTo(SupplierEmptyKind.NONE)

        val secondPage = SupplierDirectory.derive(all, "", SupplierStatusFilter.ALL, page = 1)
        assertThat(secondPage.pageItems.map { it.name }).containsExactlyElementsIn(
            (21..25).map { "Supplier %02d".format(it) },
        ).inOrder()
        assertThat(secondPage.showingText).isEqualTo("Showing 21\u201325 of 25 suppliers")
    }

    @Test
    fun derivationComposesStatusFilterThenNameSearch() {
        val all = listOf(
            supplier(id = "sup-1", name = "Zeta Traders"),
            supplier(id = "sup-2", name = "alpha Traders"),
            supplier(id = "sup-3", name = "Alpha Foods", isActive = false),
            supplier(id = "sup-4", name = "Beta Supplies"),
        )

        val activeAlpha = SupplierDirectory.derive(all, "ALPHA", SupplierStatusFilter.ACTIVE, page = 0)
        assertThat(activeAlpha.pageItems.map { it.partyId }).containsExactly("sup-2").inOrder()
        assertThat(activeAlpha.showingText).isEqualTo("Showing 1\u20131 of 1 suppliers")

        val inactive = SupplierDirectory.derive(all, "", SupplierStatusFilter.INACTIVE, page = 0)
        assertThat(inactive.pageItems.map { it.partyId }).containsExactly("sup-3").inOrder()

        val searched = SupplierDirectory.derive(all, " traders ", SupplierStatusFilter.ALL, page = 0)
        assertThat(searched.pageItems.map { it.partyId }).containsExactly("sup-2", "sup-1").inOrder()
    }

    @Test
    fun derivationSplitsEmptyStatesAndClampsPage() {
        val all = listOf(alpha(), bravo())

        val noSuppliers = SupplierDirectory.derive(emptyList(), "", SupplierStatusFilter.ALL, page = 0)
        assertThat(noSuppliers.emptyKind).isEqualTo(SupplierEmptyKind.NO_SUPPLIERS)
        assertThat(noSuppliers.showingText).isNull()
        assertThat(noSuppliers.pageItems).isEmpty()

        val noSearchMatch = SupplierDirectory.derive(all, "zzz", SupplierStatusFilter.ALL, page = 0)
        assertThat(noSearchMatch.emptyKind).isEqualTo(SupplierEmptyKind.SEARCH)
        assertThat(noSearchMatch.showingText).isNull()

        val noFilterMatch = SupplierDirectory.derive(
            listOf(alpha()), "", SupplierStatusFilter.INACTIVE, page = 0,
        )
        assertThat(noFilterMatch.emptyKind).isEqualTo(SupplierEmptyKind.FILTER)

        val clamped = SupplierDirectory.derive(all, "", SupplierStatusFilter.ALL, page = 9)
        assertThat(clamped.safePage).isEqualTo(0)
        assertThat(clamped.pageItems.map { it.partyId })
            .containsExactly("sup-alpha", "sup-bravo").inOrder()
    }

    // ---------- ViewModel directory state ----------

    @Test
    fun searchChangeResetsPageAndStatusFilterDoesNot() = runTest(dispatcher) {
        val fake = FakeSuppliers()
        fake.seed("company-1", (1..25).map { i ->
            supplier(id = "sup-%02d".format(i), name = "Supplier %02d".format(i))
        })
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.NextPageClicked)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.page).isEqualTo(1)

        viewModel.onEvent(SuppliersEvent.SearchChanged("Supplier 1"))
        dispatcher.scheduler.advanceTimeBy(100)
        viewModel.onEvent(SuppliersEvent.SearchChanged("Supplier 2"))
        assertThat(viewModel.uiState.value.searchText).isEqualTo("Supplier 2")
        dispatcher.scheduler.advanceTimeBy(250)
        assertThat(viewModel.uiState.value.searchQuery).isEmpty()
        dispatcher.scheduler.advanceTimeBy(51)
        assertThat(viewModel.uiState.value.searchQuery).isEqualTo("Supplier 2")
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.searchQuery).isEqualTo("Supplier 2")
        assertThat(viewModel.uiState.value.page).isEqualTo(0)

        viewModel.onEvent(SuppliersEvent.NextPageClicked)
        advanceUntilIdle()
        // Web pin: the route-level status filter never touched the
        // table page; derivation clamps the display page instead.
        viewModel.onEvent(SuppliersEvent.StatusFilterChanged(SupplierStatusFilter.INACTIVE))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.statusFilter).isEqualTo(SupplierStatusFilter.INACTIVE)
        assertThat(viewModel.uiState.value.page).isEqualTo(1)
        val derived = SupplierDirectory.derive(
            viewModel.uiState.value.allSuppliers,
            viewModel.uiState.value.searchQuery,
            viewModel.uiState.value.statusFilter,
            viewModel.uiState.value.page,
        )
        assertThat(derived.safePage).isEqualTo(0)
        assertThat(derived.emptyKind).isEqualTo(SupplierEmptyKind.SEARCH)
    }

    // ---------- form validation (pure) ----------

    @Test
    fun supplierDraftValidationUsesWebZodMessages() {
        assertThat(validateSupplierDraft(SupplierFormDraft(name = "  ")))
            .containsEntry("name", "Name is required")
        assertThat(validateSupplierDraft(SupplierFormDraft(name = "Alpha", email = "not-an-email")))
            .containsEntry("email", "Invalid email")
        assertThat(validateSupplierDraft(SupplierFormDraft(name = "Alpha", email = "")))
            .isEmpty()
        assertThat(validateSupplierDraft(SupplierFormDraft(name = "Alpha", email = "a@b.co")))
            .isEmpty()
    }

    @Test
    fun leadTimeValidationCoversWholeNumberAndBounds() {
        fun errorsFor(raw: String) =
            validateSupplierDraft(SupplierFormDraft(name = "Alpha", leadTimeDaysRaw = raw))

        assertThat(errorsFor("")).doesNotContainKey("leadTimeDays")
        assertThat(errorsFor("0")).doesNotContainKey("leadTimeDays")
        assertThat(errorsFor("365")).doesNotContainKey("leadTimeDays")
        assertThat(errorsFor("abc")).containsEntry("leadTimeDays", "Must be a whole number")
        assertThat(errorsFor("1.5")).containsEntry("leadTimeDays", "Must be a whole number")
        assertThat(errorsFor("-1")).containsEntry("leadTimeDays", "Must be 0 or more")
        assertThat(errorsFor("366")).containsEntry("leadTimeDays", "Must be 365 or less")
    }

    @Test
    fun minOrderQtyValidationPinsUnparseableMessage() {
        fun errorsFor(raw: String) =
            validateSupplierDraft(SupplierFormDraft(name = "Alpha", minOrderQtyRaw = raw))

        assertThat(errorsFor("")).doesNotContainKey("minOrderQty")
        assertThat(errorsFor("2.5")).doesNotContainKey("minOrderQty")
        assertThat(errorsFor("0")).doesNotContainKey("minOrderQty")
        // Plan-pinned Android message: the web number input makes
        // NaN unreachable there, so "Must be 0 or more" would lie.
        assertThat(errorsFor("abc")).containsEntry("minOrderQty", "Enter a valid number.")
        assertThat(errorsFor("-2")).containsEntry("minOrderQty", "Must be 0 or more")
    }

    @Test
    fun draftToSupplierInputParsesNumericsAndBlanksBecomeNull() {
        val input = SupplierFormDraft(
            name = "Alpha",
            leadTimeDaysRaw = "7",
            minOrderQtyRaw = "2.5",
        ).toSupplierInput()
        assertThat(input.leadTimeDays).isEqualTo(7)
        assertThat(input.minOrderQty).isEqualTo(Quantity(2_500L))

        val blank = SupplierFormDraft(name = "Alpha").toSupplierInput()
        assertThat(blank.leadTimeDays).isNull()
        assertThat(blank.minOrderQty).isNull()
    }

    @Test
    fun draftFromItemRendersStoredNumericsAsRawText() {
        val draft = supplierDraftFromItem(alpha())
        assertThat(draft.name).isEqualTo("alpha Traders")
        assertThat(draft.contactName).isEqualTo("Rahul")
        assertThat(draft.leadTimeDaysRaw).isEqualTo("7")
        assertThat(draft.minOrderQtyRaw).isEqualTo("5")
        assertThat(draft.isActive).isTrue()
        assertThat(draft.state).isEqualTo("West Bengal")
        assertThat(draft.stateCode).isEqualTo("19")
    }

    // ---------- form save via fake ----------

    @Test
    fun createSupplierClosesFormAndEmitsEffect() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        val effects = collectEffects(viewModel)
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.NewSupplierClicked)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.form).isNotNull()
        assertThat(viewModel.uiState.value.form!!.partyId).isNull()

        viewModel.onEvent(
            SuppliersEvent.SupplierDraftChanged(
                SupplierFormDraft(name = "Gamma Traders", leadTimeDaysRaw = "3"),
            ),
        )
        viewModel.onEvent(SuppliersEvent.SupplierSaveClicked)
        advanceUntilIdle()

        assertThat(fake.createCalls).isEqualTo(1)
        assertThat(viewModel.uiState.value.form).isNull()
        assertThat(viewModel.uiState.value.allSuppliers.map { it.name })
            .contains("Gamma Traders")
        assertThat(effects).contains("Supplier created")
    }

    @Test
    fun createInactiveSupplierIsInsertedInactiveAtomically() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.NewSupplierClicked)
        viewModel.onEvent(
            SuppliersEvent.SupplierDraftChanged(
                SupplierFormDraft(name = "Delta Dormant", isActive = false),
            ),
        )
        viewModel.onEvent(SuppliersEvent.SupplierSaveClicked)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.form).isNull()
        // One atomic insert carries isActive; no follow-up flip write.
        assertThat(fake.setActiveCalls).isEmpty()
        val created = viewModel.uiState.value.allSuppliers.first { it.partyId == "sup-new-1" }
        assertThat(created.isActive).isFalse()
    }

    @Test
    fun createSupplierActiveSwitchFailureLeavesNoPartialSupplier() = runTest(dispatcher) {
        val fake = readyFake()
        fake.createWithActiveFailure = PartyResult.Failure(
            PartyFailure.NOT_FOUND, "Could not save supplier. Please try again.",
        )
        val viewModel = fake.newViewModel()
        val effects = collectEffects(viewModel)
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.NewSupplierClicked)
        viewModel.onEvent(
            SuppliersEvent.SupplierDraftChanged(
                SupplierFormDraft(name = "Never Persisted", isActive = false),
            ),
        )
        viewModel.onEvent(SuppliersEvent.SupplierSaveClicked)
        advanceUntilIdle()

        // No partial row, no success, sheet stays open with the error.
        assertThat(fake.flow("company-1").value.map { it.name })
            .doesNotContain("Never Persisted")
        assertThat(effects).doesNotContain("Supplier created")
        assertThat(viewModel.uiState.value.form).isNotNull()
        assertThat(viewModel.uiState.value.form!!.generalError)
            .isEqualTo("Could not save supplier. Please try again.")
    }

    @Test
    fun editSupplierSavesAndFlipsActiveWhenSwitchChanges() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        val effects = collectEffects(viewModel)
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.EditSupplierClicked("sup-alpha"))
        advanceUntilIdle()
        val draft = viewModel.uiState.value.form!!.draft
        assertThat(draft.name).isEqualTo("alpha Traders")

        viewModel.onEvent(
            SuppliersEvent.SupplierDraftChanged(
                draft.copy(contactName = "Rahul Sen", isActive = false),
            ),
        )
        viewModel.onEvent(SuppliersEvent.SupplierSaveClicked)
        advanceUntilIdle()

        assertThat(fake.updateCalls).isEqualTo(1)
        assertThat(fake.setActiveCalls).containsExactly("sup-alpha" to false)
        assertThat(viewModel.uiState.value.form).isNull()
        val stored = viewModel.uiState.value.allSuppliers.first { it.partyId == "sup-alpha" }
        assertThat(stored.contactPerson).isEqualTo("Rahul Sen")
        assertThat(stored.isActive).isFalse()
        assertThat(effects).contains("Supplier updated")
    }

    @Test
    fun saveValidationFailureKeepsSheetOpenWithoutRepositoryCall() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.NewSupplierClicked)
        viewModel.onEvent(SuppliersEvent.SupplierSaveClicked)
        advanceUntilIdle()

        assertThat(fake.createCalls).isEqualTo(0)
        val form = viewModel.uiState.value.form
        assertThat(form).isNotNull()
        assertThat(form!!.fieldErrors).containsEntry("name", "Name is required")
        assertThat(form.busy).isFalse()
    }

    @Test
    fun saveDuplicateNameRendersFieldErrorInsideSheet() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.NewSupplierClicked)
        viewModel.onEvent(
            SuppliersEvent.SupplierDraftChanged(SupplierFormDraft(name = "BRAVO supplies")),
        )
        viewModel.onEvent(SuppliersEvent.SupplierSaveClicked)
        advanceUntilIdle()

        val form = viewModel.uiState.value.form
        assertThat(form).isNotNull()
        assertThat(form!!.fieldErrors).containsEntry("name", "Supplier already exists")
        assertThat(form.busy).isFalse()
    }

    @Test
    fun saveStorageExceptionRendersInsideSheetNotCrash() = runTest(dispatcher) {
        val fake = readyFake()
        fake.createException = RuntimeException("disk full")
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.NewSupplierClicked)
        viewModel.onEvent(
            SuppliersEvent.SupplierDraftChanged(SupplierFormDraft(name = "Gamma Traders")),
        )
        viewModel.onEvent(SuppliersEvent.SupplierSaveClicked)
        advanceUntilIdle()

        val form = viewModel.uiState.value.form
        assertThat(form).isNotNull()
        assertThat(form!!.generalError).isEqualTo("Could not save supplier. Please try again.")
        assertThat(form.busy).isFalse()
    }

    // ---------- detail + linked items ----------

    @Test
    fun detailLoadsSupplierAndAnyStatusLinkedItemsIncludingArchived() = runTest(dispatcher) {
        val fake = readyFake()
        fake.linkedBySupplier["sup-alpha"] = listOf(
            stockItem(id = "item-1", supplierId = "sup-alpha", name = "Widget A"),
            stockItem(id = "item-2", supplierId = "sup-alpha", name = "Widget B", status = "archived"),
        )
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailSupplierId).isEqualTo("sup-alpha")
        assertThat(state.detailSupplier?.name).isEqualTo("alpha Traders")
        // supplierById recounts fresh (2), the stale list row said 99.
        assertThat(state.detailSupplier?.itemCount).isEqualTo(2)
        assertThat(state.detailLinkedItems.map { it.id })
            .containsExactly("item-1", "item-2").inOrder()
        assertThat(state.detailLoading).isFalse()
        assertThat(state.detailError).isNull()
    }

    @Test
    fun detailStorageExceptionSurfacesAsDetailError() = runTest(dispatcher) {
        val fake = readyFake()
        fake.detailException = RuntimeException("disk full")
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.detailSupplier).isNull()
        assertThat(viewModel.uiState.value.detailError)
            .isEqualTo("Could not load supplier details. Please try again.")
        assertThat(viewModel.uiState.value.detailLoading).isFalse()
    }

    // ---------- supplier rider: order history + performance (M16 Task 10) ----------

    @Test
    fun detailLoadPopulatesOrderHistoryLatestTenAndPerformance() = runTest(dispatcher) {
        val fake = readyFake()
        val day = 86_400_000L
        val base = java.time.Instant.parse("2026-01-01T12:00:00Z").toEpochMilli()
        // 12 POs fed oldest-first; PO/1..PO/3 received with leads 2/4/3 days
        // (avg 3.0), fulfillment 4/5 lines = 80%, on-time 1/2 = 50% (PO/1
        // expected Jan 10 on time, PO/2 expected Jan 3 late, PO/3 no basis).
        val orders = (1..12).map { i ->
            val created = base + i * day
            when (i) {
                1 -> riderPo(
                    i, PurchaseOrderStatus.RECEIVED, created,
                    receivedAtMillis = created + 2 * day,
                    expectedDeliveryDateIso = "2026-01-10",
                    lines = listOf(
                        riderLine("a", "po-1", 2_000, 2_000),
                        riderLine("b", "po-1", 1_000, 1_000),
                    ),
                )
                2 -> riderPo(
                    i, PurchaseOrderStatus.RECEIVED, created,
                    receivedAtMillis = created + 4 * day,
                    expectedDeliveryDateIso = "2026-01-03",
                    lines = listOf(
                        riderLine("c", "po-2", 2_000, 2_000),
                        riderLine("d", "po-2", 3_000, 1_000),
                    ),
                )
                3 -> riderPo(
                    i, PurchaseOrderStatus.RECEIVED, created,
                    receivedAtMillis = created + 3 * day,
                    lines = listOf(riderLine("e", "po-3", 1_000, 1_000)),
                )
                else -> riderPo(
                    i, createdAtMillis = created,
                    lines = listOf(riderLine("x$i", "po-$i", 1_000, 0)),
                )
            }
        }
        fake.purchaseOrdersBySupplier["sup-alpha"] = orders
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailOrderHistoryTotalCount).isEqualTo(12)
        // Latest 10 by created desc: PO/12 down to PO/3.
        assertThat(state.detailOrderHistory.map { it.id }).containsExactly(
            "po-12", "po-11", "po-10", "po-9", "po-8",
            "po-7", "po-6", "po-5", "po-4", "po-3",
        ).inOrder()
        val newest = state.detailOrderHistory.first()
        assertThat(newest.poNumber).isEqualTo("PO/12")
        assertThat(newest.status).isEqualTo(PurchaseOrderStatus.SUBMITTED)
        assertThat(newest.itemCount).isEqualTo(1)
        assertThat(newest.totalCostPaise).isEqualTo(12_000L)
        // PO/3 (third row from the received tail) carries its 1 active line.
        assertThat(state.detailOrderHistory.last().itemCount).isEqualTo(1)

        val performance = state.detailPerformance
        assertThat(performance).isNotNull()
        assertThat(performance!!.receivedOrderCount).isEqualTo(3)
        assertThat(performance.avgLeadTimeDays).isWithin(1e-9).of(3.0)
        assertThat(performance.fulfillmentAccuracyPercent).isWithin(1e-9).of(80.0)
        assertThat(performance.onTimeRatePercent).isWithin(1e-9).of(50.0)
    }

    @Test
    fun detailWithTwoReceivedPurchaseOrdersLeavesMetricsNullButPresent() = runTest(dispatcher) {
        val fake = readyFake()
        val day = 86_400_000L
        val base = java.time.Instant.parse("2026-01-01T12:00:00Z").toEpochMilli()
        fake.purchaseOrdersBySupplier["sup-alpha"] = listOf(
            riderPo(
                1, PurchaseOrderStatus.RECEIVED, base,
                receivedAtMillis = base + 2 * day,
                lines = listOf(riderLine("a", "po-1", 1_000, 1_000)),
            ),
            riderPo(
                2, PurchaseOrderStatus.RECEIVED, base + day,
                receivedAtMillis = base + 3 * day,
                lines = listOf(riderLine("b", "po-2", 1_000, 1_000)),
            ),
        )
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailOrderHistoryTotalCount).isEqualTo(2)
        assertThat(state.detailOrderHistory.map { it.id })
            .containsExactly("po-2", "po-1").inOrder()
        // Below the 3-received minimum the section still renders (hidden
        // only at zero POs) with null metrics -> not-enough-data copy.
        val performance = state.detailPerformance
        assertThat(performance).isNotNull()
        assertThat(performance!!.receivedOrderCount).isEqualTo(2)
        assertThat(performance.avgLeadTimeDays).isNull()
        assertThat(performance.fulfillmentAccuracyPercent).isNull()
        assertThat(performance.onTimeRatePercent).isNull()
    }

    @Test
    fun detailWithZeroPurchaseOrdersLeavesRiderHidden() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-bravo"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailOrderHistory).isEmpty()
        assertThat(state.detailOrderHistoryTotalCount).isEqualTo(0)
        assertThat(state.detailPerformance).isNull()
    }

    @Test
    fun supplierPerformanceFormattingPinsRoundingAndNullDash() {
        // Avg lead time: 0dp half-up (web toFixed(0)).
        assertThat(formatSupplierAvgLeadTime(2.5)).isEqualTo("3 days")
        assertThat(formatSupplierAvgLeadTime(2.4)).isEqualTo("2 days")
        assertThat(formatSupplierAvgLeadTime(13.0 / 3.0)).isEqualTo("4 days")
        // Percents: 1dp Locale.US, em-dash when no basis (web parity).
        assertThat(formatSupplierPercent(80.0)).isEqualTo("80.0%")
        assertThat(formatSupplierPercent(200.0 / 3.0)).isEqualTo("66.7%")
        assertThat(formatSupplierPercent(50.0)).isEqualTo("50.0%")
        assertThat(formatSupplierPercent(null)).isEqualTo("\u2014")
    }

    // ---------- deep-link open request (M10 Task 10, spec B6) ----------

    @Test
    fun openRequestWithKnownIdOpensDetail() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onOpenRequest(SuppliersOpenRequest("sup-alpha"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.detailSupplierId).isEqualTo("sup-alpha")
        assertThat(state.detailSupplier?.name).isEqualTo("alpha Traders")
        assertThat(state.detailLoading).isFalse()
        assertThat(state.detailError).isNull()
    }

    @Test
    fun openRequestWithUnknownIdIsNoOp() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        val effects = collectEffects(viewModel)
        advanceUntilIdle()

        viewModel.onOpenRequest(SuppliersOpenRequest("sup-missing"))
        advanceUntilIdle()

        // Web pin (app.suppliers.tsx effect): an unknown id opens
        // nothing - no detail, no error, no snackbar.
        val state = viewModel.uiState.value
        assertThat(state.detailSupplierId).isNull()
        assertThat(state.detailSupplier).isNull()
        assertThat(state.detailError).isNull()
        assertThat(effects).isEmpty()
    }

    @Test
    fun openRequestWithOtherCompanyIdIsNoOp() = runTest(dispatcher) {
        val fake = readyFake()
        fake.seed("company-2", listOf(supplier(id = "sup-other", name = "Other Co")))
        val viewModel = fake.newViewModel(companyId = "company-1")
        advanceUntilIdle()

        viewModel.onOpenRequest(SuppliersOpenRequest("sup-other"))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.detailSupplierId).isNull()
        assertThat(viewModel.uiState.value.detailSupplier).isNull()
    }

    @Test
    fun repeatedOpenRequestIsAppliedOnce() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()
        val request = SuppliersOpenRequest("sup-alpha")

        viewModel.onOpenRequest(request)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.detailSupplierId).isEqualTo("sup-alpha")

        // The user dismisses the detail, then the same request is
        // re-delivered (host recomposition / rotation): no-op.
        viewModel.onEvent(SuppliersEvent.DetailClosed)
        advanceUntilIdle()
        viewModel.onOpenRequest(request)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.detailSupplierId).isNull()
        assertThat(viewModel.uiState.value.detailSupplier).isNull()
    }

    @Test
    fun nullAndBlankOpenRequestsAreNoOps() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onOpenRequest(null)
        viewModel.onOpenRequest(SuppliersOpenRequest(""))
        viewModel.onOpenRequest(SuppliersOpenRequest("  "))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.detailSupplierId).isNull()
        assertThat(viewModel.uiState.value.detailSupplier).isNull()
    }

    // ---------- deactivate / activate ----------

    @Test
    fun deactivateConfirmFlipsActiveAndRefreshesDetail() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        val effects = collectEffects(viewModel)
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.DeactivateClicked("sup-alpha"))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.confirm?.action)
            .isEqualTo(SupplierConfirmAction.DEACTIVATE)

        viewModel.onEvent(SuppliersEvent.ConfirmClicked)
        advanceUntilIdle()

        assertThat(fake.setActiveCalls).containsExactly("sup-alpha" to false)
        assertThat(viewModel.uiState.value.confirm).isNull()
        assertThat(viewModel.uiState.value.detailSupplier?.isActive).isFalse()
        assertThat(effects).contains("Supplier deactivated")
    }

    @Test
    fun activateConfirmFlipsActiveBackOn() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-bravo"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.ActivateClicked("sup-bravo"))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.confirm?.action)
            .isEqualTo(SupplierConfirmAction.ACTIVATE)

        viewModel.onEvent(SuppliersEvent.ConfirmClicked)
        advanceUntilIdle()

        assertThat(fake.setActiveCalls).containsExactly("sup-bravo" to true)
        assertThat(viewModel.uiState.value.detailSupplier?.isActive).isTrue()
    }

    @Test
    fun confirmDismissClearsWithoutRepositoryCall() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.DeactivateClicked("sup-alpha"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.ConfirmDismissed)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.confirm).isNull()
        assertThat(fake.setActiveCalls).isEmpty()
        assertThat(viewModel.uiState.value.detailSupplier?.isActive).isTrue()
    }

    // ---------- delete ----------

    @Test
    fun deleteConfirmMessagePinsWebCopySingularPluralAndZero() {
        assertThat(supplierDeleteConfirmMessage(0))
            .isEqualTo("This action cannot be undone. The supplier will be permanently removed.")
        assertThat(supplierDeleteConfirmMessage(1))
            .isEqualTo(
                "This action cannot be undone. 1 item linked to this supplier " +
                    "will no longer reference it.",
            )
        assertThat(supplierDeleteConfirmMessage(3))
            .isEqualTo(
                "This action cannot be undone. 3 items linked to this supplier " +
                    "will no longer reference it.",
            )
    }

    @Test
    fun deleteConfirmCountComesFromFreshLinkedItemsReadNotListRow() = runTest(dispatcher) {
        val fake = readyFake()
        fake.linkedBySupplier["sup-alpha"] = listOf(
            stockItem(id = "item-1", supplierId = "sup-alpha"),
        )
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()
        // Items change after the detail (and list row, stale at 99)
        // were read; the confirm must recount, never reuse the row.
        fake.linkedBySupplier["sup-alpha"] = listOf(
            stockItem(id = "item-1", supplierId = "sup-alpha"),
            stockItem(id = "item-2", supplierId = "sup-alpha"),
            stockItem(id = "item-3", supplierId = "sup-alpha", status = "archived"),
        )

        viewModel.onEvent(SuppliersEvent.DeleteClicked("sup-alpha"))
        advanceUntilIdle()

        val confirm = viewModel.uiState.value.confirm
        assertThat(confirm?.action).isEqualTo(SupplierConfirmAction.DELETE)
        assertThat(confirm?.linkedItemCount).isEqualTo(3)
    }

    @Test
    fun deleteIsAdminOnlyAtViewModelToo() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel(role = Role.INVENTOR)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.canManageSuppliers).isTrue()
        assertThat(viewModel.uiState.value.canDeleteSupplier).isFalse()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.DeleteClicked("sup-alpha"))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.confirm).isNull()
        assertThat(fake.deleteCalls).isEqualTo(0)

        // Deactivate stays available to inventor (SUPPLIERS held).
        viewModel.onEvent(SuppliersEvent.DeactivateClicked("sup-alpha"))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.confirm?.action)
            .isEqualTo(SupplierConfirmAction.DEACTIVATE)
    }

    @Test
    fun deleteSuccessClosesDetailAndEmitsEffect() = runTest(dispatcher) {
        val fake = readyFake()
        val viewModel = fake.newViewModel()
        val effects = collectEffects(viewModel)
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.DeleteClicked("sup-alpha"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.ConfirmClicked)
        advanceUntilIdle()

        assertThat(fake.deleteCalls).isEqualTo(1)
        assertThat(viewModel.uiState.value.confirm).isNull()
        assertThat(viewModel.uiState.value.detailSupplierId).isNull()
        assertThat(viewModel.uiState.value.detailSupplier).isNull()
        assertThat(viewModel.uiState.value.allSuppliers.map { it.partyId })
            .doesNotContain("sup-alpha")
        assertThat(effects).contains("Supplier deleted")
    }

    @Test
    fun deactivateInsteadActuallyDeactivates() = runTest(dispatcher) {
        val fake = readyFake()
        fake.deleteFailure = PartyResult.Failure(
            PartyFailure.HAS_HISTORY,
            "This supplier has purchase history and cannot be deleted. Deactivate it instead.",
        )
        val viewModel = fake.newViewModel()
        val effects = collectEffects(viewModel)
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.DeleteClicked("sup-alpha"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.ConfirmClicked)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.confirm?.historyBlocked).isTrue()

        viewModel.onEvent(SuppliersEvent.DeactivateInsteadClicked)
        advanceUntilIdle()

        assertThat(fake.setActiveCalls).containsExactly("sup-alpha" to false)
        assertThat(viewModel.uiState.value.confirm).isNull()
        assertThat(effects).contains("Supplier deactivated")
    }

    @Test
    fun deactivateInsteadFailureKeepsDialogAndReportsError() = runTest(dispatcher) {
        val fake = readyFake()
        fake.deleteFailure = PartyResult.Failure(
            PartyFailure.HAS_HISTORY,
            "This supplier has purchase history and cannot be deleted. Deactivate it instead.",
        )
        fake.setActiveFailure = PartyResult.Failure(
            PartyFailure.NOT_FOUND, "Could not deactivate supplier.",
        )
        val viewModel = fake.newViewModel()
        val effects = collectEffects(viewModel)
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.DeleteClicked("sup-alpha"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.ConfirmClicked)
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.DeactivateInsteadClicked)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.confirm).isNotNull()
        assertThat(viewModel.uiState.value.confirm?.busy).isFalse()
        assertThat(viewModel.uiState.value.confirm?.errorMessage)
            .isEqualTo("Could not deactivate supplier.")
        assertThat(effects).doesNotContain("Supplier deactivated")
    }

    @Test
    fun deleteHasHistoryKeepsConfirmOpenWithDeactivateInsteadPath() = runTest(dispatcher) {
        val fake = readyFake()
        fake.deleteFailure = PartyResult.Failure(
            PartyFailure.HAS_HISTORY,
            "This supplier has purchase history and cannot be deleted. Deactivate it instead.",
        )
        val viewModel = fake.newViewModel()
        advanceUntilIdle()

        viewModel.onEvent(SuppliersEvent.SupplierClicked("sup-alpha"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.DeleteClicked("sup-alpha"))
        advanceUntilIdle()
        viewModel.onEvent(SuppliersEvent.ConfirmClicked)
        advanceUntilIdle()

        val confirm = viewModel.uiState.value.confirm
        assertThat(confirm?.action).isEqualTo(SupplierConfirmAction.DELETE)
        assertThat(confirm?.historyBlocked).isTrue()
        assertThat(confirm?.errorMessage).isEqualTo(
            "This supplier has purchase history and cannot be deleted. Deactivate it instead.",
        )
        assertThat(confirm?.busy).isFalse()

        viewModel.onEvent(SuppliersEvent.DeactivateInsteadClicked)
        advanceUntilIdle()
        // The button now performs the deactivate directly (web
        // SupplierDeleteDialog.handleDeactivate) and dismisses on success.
        assertThat(viewModel.uiState.value.confirm).isNull()
        assertThat(fake.setActiveCalls).containsExactly("sup-alpha" to false)
    }
}
