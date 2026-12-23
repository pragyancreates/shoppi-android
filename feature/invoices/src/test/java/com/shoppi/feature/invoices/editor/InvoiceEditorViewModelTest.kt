package com.shoppi.feature.invoices.editor

import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.invoice.InvoiceErrorCode
import com.shoppi.data.invoice.InvoiceResult
import com.shoppi.data.invoice.InvoiceSaveInput
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.data.party.CustomerDirectoryRow
import com.shoppi.model.auth.Role
import com.shoppi.model.search.CustomerMatchKind
import com.shoppi.model.search.SearchableCustomer
import com.shoppi.model.search.rankCustomers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class InvoiceEditorViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private class FakeSummary(val s: CustomerDebtSummary) : SearchableCustomer {
        override val id: String = s.partyId
        override val name: String = s.name
        override val phone: String? = s.phone
        override val address: String? = s.address
        override val gstin: String? = s.gstin
    }

    private inner class FakeEditor {
        val customers = mutableListOf<CustomerDebtSummary>()
        val catalog = mutableListOf<CatalogItemSummary>()
        val savedInputs = mutableListOf<InvoiceSaveInput>()
        val upserts = mutableListOf<Pair<String, String>>()
        var deleteDraftCalls = 0
        val rotateCalls = mutableListOf<Pair<String, String>>()
        var draftColumnKey: String? = null
        var draftPayloadJson: String? = null
        var saveResults = ArrayDeque<InvoiceResult>()
        var saveBlocker: CompletableDeferred<Unit>? = null
        var saveThrows: Boolean = false
        var upsertBlocker: CompletableDeferred<Unit>? = null
        private var upsertGateUsed: Boolean = false
        var upsertFails: Boolean = false
        var nextSave: InvoiceResult = success()
        var keySeq = 0

        fun success(
            tracked: Int = 0,
            negative: String? = null,
            dups: List<String> = emptyList(),
            no: String = "INV-TEST-1",
        ) = InvoiceResult.Success(
            invoiceId = "inv-1", invoiceNo = no, paymentStatus = PaymentStatus.PAID,
            balanceDuePaise = 0, trackedLineCount = tracked, negativeDetail = negative,
            duplicateSerials = dups, partyCreated = false, duplicate = false,
        )

        fun newViewModel(
            resumeDraftJson: String? = null,
            sellerCode: String = "19",
            sellerName: String = "West Bengal",
        ): InvoiceEditorViewModel = InvoiceEditorViewModel(
            companyId = "company-1",
            role = Role.ADMIN,
            saveInvoice = { _, _, input ->
                savedInputs += input
                saveBlocker?.await()
                if (saveThrows) throw IllegalStateException("save failed")
                if (saveResults.isNotEmpty()) saveResults.removeFirst() else nextSave
            },
            upsertDraft = { _, key, json ->
                // Gate the FIRST write after the blocker is installed, so a
                // flush holds draftMutex while save() queues behind it.
                val gate = upsertBlocker
                if (gate != null && !upsertGateUsed) {
                    upsertGateUsed = true
                    gate.await()
                }
                if (upsertFails) throw IllegalStateException("draft write failed")
                upserts += (key to json)
                // Repository seed-only semantics: first key wins the column.
                if (draftColumnKey == null) draftColumnKey = key
                draftPayloadJson = json
                "draft-1"
            },
            rotateDraft = { _, key, json ->
                rotateCalls += (key to json)
                draftColumnKey = key
                draftPayloadJson = json
                "draft-1"
            },
            deleteDraft = { deleteDraftCalls++ },
            catalogItems = { _, _ -> catalog.toList() },
            indexDispatcher = dispatcher,
            searchCustomers = { _, query ->
                rankCustomers(query, customers.map { FakeSummary(it) }, 20).map { m ->
                    CustomerDirectoryRow(m.customer.s, m.kind == CustomerMatchKind.SIMILAR)
                }
            },
            sellerStateCode = sellerCode,
            sellerState = sellerName,
            sellerGstin = "",
            todayProvider = { LocalDate.of(2026, 12, 12) },
            idempotencyKeyProvider = { "key-${++keySeq}" },
            resumeDraftJson = resumeDraftJson,
        ).also { dispatcher.scheduler.advanceUntilIdle() }

        fun summary(
            id: String = "cust-1", name: String = "Asha Traders",
            phone: String? = "9800000001", address: String? = "12 MG Road",
            gstin: String? = null, state: String? = "West Bengal", stateCode: String? = "19",
        ) = CustomerDebtSummary(
            partyId = id, name = name, phone = phone, email = null, address = address,
            city = null, state = state, stateCode = stateCode, gstin = gstin,
            openingBalancePaise = 0, openingPaidPaise = 0, openingDuePaise = 0,
            invoiceDebtPaise = 0, totalDebtPaise = 0, openingBalanceDate = null,
            openingBalanceNote = null, isActive = true,
        )

        fun item(
            id: String = "item-1", name: String = "Samsung Fridge", model: String? = "RT28",
            sku: String? = "SKU1", barcode: String? = "BC1", selling: Long = 118000,
            cost: Long = 90000, hsn: String? = "8418", gst: Int = 18, unit: String = "Nos",
            tracked: Boolean = true,
        ) = CatalogItemSummary(
            id = id, name = name, modelNo = model, sku = sku, barcode = barcode,
            sellingPricePaise = selling, costPricePaise = cost, hsnSac = hsn,
            gstRatePercent = gst, unit = unit, isStockTracked = tracked,
        )

        fun validViewModel(): InvoiceEditorViewModel {
            val vm = newViewModel()
            vm.onBuyerNameChange("Walk Buyer")
            vm.onBuyerFieldChange(stateCode = "19", stateName = "West Bengal")
            val key = vm.uiState.value.lines.first().key
            vm.onLineFieldChange(key, description = "Manual Widget", quantityText = "1", rateText = "100")
            dispatcher.scheduler.advanceUntilIdle()
            return vm
        }
    }

    @Test fun comboboxSelectFillsFieldsAndPlaceOfSupply() {
        val fake = FakeEditor()
        fake.customers += fake.summary(phone = "9800000001")
        val vm = fake.newViewModel()
        vm.onCustomerSelected(fake.customers[0])
        val s = vm.uiState.value
        assertThat(s.selectedPartyId).isEqualTo("cust-1")
        assertThat(s.buyerName).isEqualTo("Asha Traders")
        assertThat(s.buyerPhone).isEqualTo("9800000001")
        assertThat(s.buyerAddress).isEqualTo("12 MG Road")
        assertThat(s.buyerStateCode).isEqualTo("19")
        assertThat(s.placeOfSupplyCode).isEqualTo("19")
        assertThat(s.placeOfSupplyTouched).isFalse()
    }

    @Test fun typingDifferentNameClearsSelectionButSameNameKeepsIt() {
        val fake = FakeEditor()
        fake.customers += fake.summary()
        val vm = fake.newViewModel()
        vm.onCustomerSelected(fake.customers[0])
        vm.onBuyerNameChange("Asha Traders")
        assertThat(vm.uiState.value.selectedPartyId).isEqualTo("cust-1")
        vm.onBuyerNameChange("Asha Trader")
        assertThat(vm.uiState.value.selectedPartyId).isNull()
        assertThat(vm.uiState.value.buyerPhone).isEqualTo("9800000001")
    }

    @Test fun similarOnlyMatchSurfacesBannerState() {
        val fake = FakeEditor()
        fake.customers += fake.summary(name = "Jiban Saha")
        val vm = fake.newViewModel()
        vm.onBuyerNameChange("Jibon Saha")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.similarCustomer?.name).isEqualTo("Jiban Saha")
        assertThat(vm.uiState.value.customerSuggestions.first().similar).isTrue()
        vm.onBuyerNameChange("Jiban Saha")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.similarCustomer).isNull()
    }

    @Test fun dropdownPickOverwritesRateAndFillsRawGst() {
        val fake = FakeEditor()
        fake.catalog += fake.item(gst = 15, tracked = false, unit = "Piece", hsn = null)
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, rateText = "500")
        vm.onDropdownPick(key, fake.catalog[0])
        val line = vm.uiState.value.lines.first()
        assertThat(line.itemId).isEqualTo("item-1")
        assertThat(line.description).isEqualTo("Samsung Fridge")
        assertThat(line.modelNo).isEqualTo("RT28")
        assertThat(line.hsnSac).isEqualTo("8528")
        assertThat(line.rateText).isEqualTo("1180")
        assertThat(line.gstRatePercent).isEqualTo(15)
        assertThat(line.gstRateIsSlab).isFalse()
        assertThat(line.unit).isEqualTo("Piece")
        assertThat(line.isStockTracked).isFalse()
    }

    @Test fun dropdownPickFallsBackSellingThenCostThenZero() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onDropdownPick(key, fake.item(selling = 0, cost = 50000))
        assertThat(vm.uiState.value.lines.first().rateText).isEqualTo("500")
        vm.onLineFieldChange(key, rateText = "999")
        vm.onDropdownPick(key, fake.item(selling = 0, cost = 0))
        assertThat(vm.uiState.value.lines.first().rateText).isEqualTo("0")
    }

    @Test fun rapidTypingKeepsTotalsAndModelFillClearsOldSuggestions() {
        val fake = FakeEditor()
        repeat(20) { fake.catalog += fake.item(id = "$it", name = "Fan $it", model = "M$it") }
        val vm = fake.validViewModel()
        val initial = vm.uiState.value
        val key = initial.lines.first().key
        for (text in listOf("F", "Fa", "fAn")) vm.onLineDescriptionChange(key, text)
        val edited = vm.uiState.value
        assertThat(edited.lines.first().description).isEqualTo("fAn")
        assertThat(edited.dropdownSuggestions[key]).isEqualTo(fake.catalog.take(15))
        assertThat(edited.totals).isSameInstanceAs(initial.totals)
        vm.onLineModelChange(key, "m19")
        assertThat(vm.uiState.value.lines.first().itemId).isEqualTo("19")
        assertThat(vm.uiState.value.dropdownSuggestions[key].orEmpty()).isEmpty()
    }

    @Test fun skuFillAndPriceEditsInvalidateOnlyAffectedInvoiceValues() {
        val fake = FakeEditor()
        fake.catalog += fake.item(selling = 11800)
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onCodeSubmitted(key, " sku1 ")
        assertThat(vm.uiState.value.lines.first().itemId).isEqualTo("item-1")
        vm.onLineFieldChange(key, quantityText = "2", discountPercentText = "50")
        val totals = vm.uiState.value.totals
        assertThat(totals.taxablePaise).isEqualTo(10000L)
        assertThat(totals.cgstPaise).isEqualTo(900L)
        assertThat(totals.sgstPaise).isEqualTo(900L)
        assertThat(totals.grandTotalPaise).isEqualTo(11800L)
        vm.onAddLine()
        val second = vm.uiState.value.lines.last()
        vm.onLineDescriptionChange(key, "Other")
        assertThat(vm.uiState.value.lines.last()).isSameInstanceAs(second)
    }

    @Test fun autolinkByNamePreservesTypedRate() {
        val fake = FakeEditor()
        fake.catalog += fake.item()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, rateText = "500")
        vm.onLineDescriptionChange(key, "Samsung Fridge")
        val line = vm.uiState.value.lines.first()
        assertThat(line.itemId).isEqualTo("item-1")
        assertThat(line.rateText).isEqualTo("500")
        assertThat(line.hsnSac).isEqualTo("8418")
        assertThat(line.isStockTracked).isTrue()
    }

    @Test fun autolinkByNameFallsBackWhenRateNotPositive() {
        val fake = FakeEditor()
        fake.catalog += fake.item(selling = 0, cost = 70000)
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineDescriptionChange(key, "samsung fridge")
        assertThat(vm.uiState.value.lines.first().rateText).isEqualTo("700")
    }

    @Test fun autolinkByModelFillsCanonicalDescription() {
        val fake = FakeEditor()
        fake.catalog += fake.item()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, rateText = "500")
        vm.onLineModelChange(key, "rt28")
        val line = vm.uiState.value.lines.first()
        assertThat(line.itemId).isEqualTo("item-1")
        assertThat(line.description).isEqualTo("Samsung Fridge")
        assertThat(line.rateText).isEqualTo("500")
    }

    @Test fun archivedItemNeverAutolinks() {
        val fake = FakeEditor()
        fake.catalog += fake.item().copy(isArchived = true)
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineDescriptionChange(key, "Samsung Fridge")
        assertThat(vm.uiState.value.lines.first().itemId).isNull()
    }

    @Test fun ambiguousNameOpensPickerAndPickPreservesRate() {
        val fake = FakeEditor()
        fake.catalog += fake.item(id = "item-3", name = "Dup Item", model = "M3", selling = 10000)
        fake.catalog += fake.item(id = "item-4", name = "Dup Item", model = "M4", selling = 20000)
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, rateText = "500")
        vm.onLineDescriptionChange(key, "Dup Item")
        val s = vm.uiState.value
        assertThat(s.ambiguityCandidates[key]).hasSize(2)
        assertThat(s.lines.first().itemId).isNull()
        vm.onAmbiguityPick(key, fake.catalog[1])
        val line = vm.uiState.value.lines.first()
        assertThat(line.itemId).isEqualTo("item-4")
        assertThat(line.rateText).isEqualTo("500")
        assertThat(vm.uiState.value.ambiguityCandidates[key]).isNull()
    }

    @Test fun codeOnLineOverwritesWithStoredPrice() {
        val fake = FakeEditor()
        fake.catalog += fake.item()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, rateText = "500")
        vm.onCodeSubmitted(key, " bc1 ")
        assertThat(vm.uiState.value.lines).hasSize(1)
        assertThat(vm.uiState.value.lines.first().rateText).isEqualTo("1180")
        assertThat(vm.uiState.value.lines.first().itemId).isEqualTo("item-1")
    }

    @Test fun codeWithoutLineAppendsStoredPriceLine() {
        val fake = FakeEditor()
        fake.catalog += fake.item()
        val vm = fake.newViewModel()
        vm.onCodeSubmitted(null, "SKU1")
        assertThat(vm.uiState.value.lines).hasSize(2)
        val appended = vm.uiState.value.lines.last()
        assertThat(appended.itemId).isEqualTo("item-1")
        assertThat(appended.rateText).isEqualTo("1180")
        assertThat(appended.quantityText).isEqualTo("1")
    }

    @Test fun codeMultipleOpensPickerAndNoneAppendsNothing() {
        val fake = FakeEditor()
        fake.catalog += fake.item(id = "item-3", barcode = "DUP", selling = 10000)
        fake.catalog += fake.item(id = "item-4", barcode = "DUP", selling = 20000)
        val vm = fake.newViewModel()
        vm.onCodeSubmitted(null, "DUP")
        assertThat(vm.uiState.value.lines).hasSize(2)
        val key = vm.uiState.value.lines.last().key
        assertThat(vm.uiState.value.ambiguityCandidates[key]).hasSize(2)
        vm.onCodeSubmitted(null, "NOPE")
        assertThat(vm.uiState.value.lines).hasSize(2)
        assertThat(vm.uiState.value.codeMessage).contains("NOPE")
    }

    @Test fun serviceBlurCommitsServiceLine() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, quantityText = "5")
        vm.onSerialsChange(key, listOf("S1", "S2"))
        vm.onLineDescriptionChange(key, "Service - Installation")
        vm.onLineBlur(key)
        val line = vm.uiState.value.lines.first()
        assertThat(line.isService).isTrue()
        assertThat(line.description).isEqualTo("Service")
        assertThat(line.serviceNote).isEqualTo("Installation")
        assertThat(line.isStockTracked).isFalse()
        assertThat(line.serials).isEmpty()
        assertThat(line.hsnSac).isEqualTo("9987")
        assertThat(line.itemId).isNull()
        assertThat(line.modelNo).isEmpty()
    }

    @Test fun serviceBlurPreservesCustomHsn() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, hsnSac = "8479")
        vm.onLineDescriptionChange(key, "Service Repair")
        vm.onLineBlur(key)
        assertThat(vm.uiState.value.lines.first().hsnSac).isEqualTo("8479")
        assertThat(vm.uiState.value.lines.first().isService).isTrue()
    }

    @Test fun serialsNormalizeDedupeAndCapAtQuantity() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, quantityText = "2")
        vm.onSerialsChange(key, listOf(" A-1 ", "a-1", "B-2", "C-3", "  "))
        assertThat(vm.uiState.value.lines.first().serials).containsExactly("A-1", "B-2").inOrder()
    }

    @Test fun quantityFloorsAtSerialCount() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, quantityText = "3")
        vm.onSerialsChange(key, listOf("S1", "S2"))
        vm.onLineFieldChange(key, quantityText = "1")
        assertThat(vm.uiState.value.lines.first().quantityText).isEqualTo("2")
    }

    @Test fun placeOfSupplyFollowsBuyerUntilTouched() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        vm.onBuyerFieldChange(stateCode = "07", stateName = "Delhi")
        assertThat(vm.uiState.value.placeOfSupplyCode).isEqualTo("07")
        vm.onPlaceOfSupplyChange(placeOfSupplyCode = "27", placeOfSupplyName = "Maharashtra")
        vm.onBuyerFieldChange(stateCode = "29", stateName = "Karnataka")
        assertThat(vm.uiState.value.placeOfSupplyCode).isEqualTo("27")
        assertThat(vm.uiState.value.placeOfSupplyTouched).isTrue()
    }

    @Test fun nonSlabGstBlocksSaveWithoutRepositoryCall() {
        val fake = FakeEditor()
        val vm = fake.validViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, gstRatePercent = 15)
        vm.save()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.savedInputs).isEmpty()
        val outcome = vm.uiState.value.outcome
        assertThat(outcome).isInstanceOf(InvoiceSaveOutcome.Failed::class.java)
        assertThat((outcome as InvoiceSaveOutcome.Failed).fieldErrors.values.joinToString())
            .contains("allowed slab")
    }

    @Test fun oversizedProductBlocksPreviewAndSave() {
        val fake = FakeEditor()
        val vm = fake.validViewModel()
        val drafts = fake.upserts.size
        vm.onLineFieldChange(vm.uiState.value.lines.first().key, quantityText = "10000000", rateText = "10000000000")
        assertThat(vm.uiState.value.totals.computable).isFalse()
        vm.save()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat((vm.uiState.value.outcome as InvoiceSaveOutcome.Failed).fieldErrors).isNotEmpty()
        assertThat(fake.savedInputs).isEmpty()
        assertThat(fake.upserts).hasSize(drafts)
    }

    @Test fun invalidQuantityDiscountAndBuyerBlockSave() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, description = "Widget", quantityText = "0", rateText = "100", discountPercentText = "101")
        vm.save()
        val outcome = vm.uiState.value.outcome as InvoiceSaveOutcome.Failed
        assertThat(outcome.fieldErrors.values.joinToString("|")).contains("Enter the buyer")
        assertThat(outcome.fieldErrors.values.joinToString("|")).contains("whole number of at least 1")
        assertThat(outcome.fieldErrors.values.joinToString("|")).contains("discount must be between 0 and 100")
        assertThat(fake.savedInputs).isEmpty()
    }

    @Test fun malformedGstinWarnsButDoesNotBlock() {
        val fake = FakeEditor()
        val vm = fake.validViewModel()
        vm.onBuyerFieldChange(gstin = "123")
        assertThat(vm.uiState.value.gstinWarning).isNotNull()
        vm.save()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.savedInputs).hasSize(1)
        assertThat(vm.uiState.value.outcome).isInstanceOf(InvoiceSaveOutcome.Saved::class.java)
    }

    @Test fun malformedGstinAsSoleStateSourceBlocksWithTaxStateError() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        vm.onBuyerNameChange("Walk Buyer")
        // No buyer state and no place of supply: an unresolved GSTIN is the
        // only would-be buyer-state source (web buyerGstinBlocksSave).
        vm.onBuyerFieldChange(gstin = "123")
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, description = "Manual Widget", quantityText = "1", rateText = "100")
        dispatcher.scheduler.advanceUntilIdle()
        vm.save()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.savedInputs).isEmpty()
        val outcome = vm.uiState.value.outcome as InvoiceSaveOutcome.Failed
        assertThat(outcome.fieldErrors["taxState"])
            .contains("Correct the GSTIN, enter the buyer state, or clear the GSTIN before saving.")
        assertThat(vm.uiState.value.gstinWarning).isNull()
    }

    @Test fun payLaterClampsAmountAndPreviewsStatus() {
        val fake = FakeEditor()
        val vm = fake.validViewModel()
        assertThat(vm.uiState.value.totals.grandTotalPaise).isEqualTo(10000)
        assertThat(vm.uiState.value.totals.paymentStatus).isEqualTo(PaymentStatus.PAID)
        assertThat(vm.uiState.value.totals.amountPaidPaise).isEqualTo(10000)
        vm.onPayLaterChange(true)
        vm.onAmountPaidNowChange("40")
        var t = vm.uiState.value.totals
        assertThat(t.amountPaidPaise).isEqualTo(4000)
        assertThat(t.balanceDuePaise).isEqualTo(6000)
        assertThat(t.paymentStatus).isEqualTo(PaymentStatus.PARTIAL)
        vm.onAmountPaidNowChange("9999")
        t = vm.uiState.value.totals
        assertThat(t.amountPaidPaise).isEqualTo(10000)
        assertThat(t.paymentStatus).isEqualTo(PaymentStatus.PAID)
        vm.onAmountPaidNowChange("0")
        assertThat(vm.uiState.value.totals.paymentStatus).isEqualTo(PaymentStatus.UNPAID)
    }

    @Test fun interStatePreviewSplitsIgst() {
        val fake = FakeEditor()
        val vm = fake.validViewModel()
        vm.onBuyerFieldChange(stateCode = "07", stateName = "Delhi")
        val t = vm.uiState.value.totals
        assertThat(t.interState).isTrue()
        assertThat(t.igstPaise).isGreaterThan(0)
        assertThat(t.cgstPaise).isEqualTo(0)
    }

    @Test fun backDuringStartedAutosaveFinishesExactlyOneWrite() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        val gate = CompletableDeferred<Unit>()
        fake.upsertBlocker = gate
        vm.onBuyerNameChange("Leaving buyer")
        dispatcher.scheduler.advanceTimeBy(500)
        dispatcher.scheduler.runCurrent()
        vm.commitAndLeave()
        vm.viewModelScope.cancel()
        gate.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.upserts.single().second).contains("Leaving buyer")
    }

    @Test fun autosaveDebouncesWithStableKey() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        vm.onBuyerNameChange("Asha")
        vm.onBuyerNameChange("Asha T")
        vm.onBuyerNameChange("Asha Traders")
        dispatcher.scheduler.advanceTimeBy(499)
        dispatcher.scheduler.runCurrent()
        assertThat(fake.upserts).isEmpty()
        dispatcher.scheduler.advanceTimeBy(1)
        dispatcher.scheduler.runCurrent()
        assertThat(fake.upserts).hasSize(1)
        assertThat(fake.upserts[0].first).isEqualTo(vm.uiState.value.idempotencyKey)
        assertThat(fake.upserts[0].second).contains("Asha Traders")
        vm.onBuyerNameChange("Asha Traders!")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.upserts).hasSize(2)
        assertThat(fake.upserts[1].first).isEqualTo(fake.upserts[0].first)
    }

    @Test fun resumeRestoresStateAndKey() {
        val fake = FakeEditor()
        val vm = fake.validViewModel()
        vm.onHeaderChange(invoiceNoText = "MAN-9", paymentTerms = "Cash")
        vm.onLineFieldChange(vm.uiState.value.lines.first().key, discountPercentText = "7.5")
        dispatcher.scheduler.advanceUntilIdle()
        val json = fake.upserts.last().second
        val key = fake.upserts.last().first
        val resumed = fake.newViewModel(resumeDraftJson = json)
        val s = resumed.uiState.value
        assertThat(s.idempotencyKey).isEqualTo(key)
        assertThat(s.invoiceNoText).isEqualTo("MAN-9")
        assertThat(s.paymentTerms).isEqualTo("Cash")
        assertThat(s.buyerName).isEqualTo("Walk Buyer")
        assertThat(s.lines.first().description).isEqualTo("Manual Widget")
        assertThat(s.lines.first().discountPercentText).isEqualTo("7.5")
    }

    @Test fun saveBuildsRepositoryInput() {
        val fake = FakeEditor()
        fake.customers += fake.summary()
        val vm = fake.newViewModel()
        vm.onCustomerSelected(fake.customers[0])
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(
            key, description = "Manual Widget", quantityText = "2", rateText = "100.50",
            discountPercentText = "7.5", hsnSac = "8528", unit = "Nos",
        )
        vm.onSerialsChange(key, listOf(" S1 "))
        vm.onHeaderChange(invoiceNoText = "  ")
        vm.save()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.savedInputs).hasSize(1)
        val input = fake.savedInputs[0]
        assertThat(input.invoiceDateIso).isEqualTo("2026-12-12")
        assertThat(input.manualInvoiceNo).isNull()
        assertThat(input.selectedPartyId).isEqualTo("cust-1")
        assertThat(input.idempotencyKey).isEqualTo(vm.uiState.value.idempotencyKey)
        val line = input.lines.first()
        assertThat(line.quantity).isEqualTo(2)
        assertThat(line.rateInclusivePaise).isEqualTo(10050)
        assertThat(line.discountBps).isEqualTo(750)
        assertThat(line.serials).containsExactly("S1")
        assertThat(input.amountPaidPaise).isEqualTo(vm.uiState.value.totals.grandTotalPaise)
    }

    @Test fun saveSuccessMessageVariants() {
        val fake = FakeEditor()
        fake.nextSave = fake.success(tracked = 0)
        var vm = fake.validViewModel()
        vm.save(); dispatcher.scheduler.advanceUntilIdle()
        assertThat((vm.uiState.value.outcome as InvoiceSaveOutcome.Saved).message)
            .isEqualTo("Invoice INV-TEST-1 saved.")

        fake.nextSave = fake.success(tracked = 1)
        vm = fake.validViewModel()
        vm.save(); dispatcher.scheduler.advanceUntilIdle()
        assertThat((vm.uiState.value.outcome as InvoiceSaveOutcome.Saved).message)
            .isEqualTo("Invoice INV-TEST-1 saved and stock updated for 1 tracked line.")

        fake.nextSave = fake.success(tracked = 1, negative = "Samsung Fridge: -2.5")
        vm = fake.validViewModel()
        vm.save(); dispatcher.scheduler.advanceUntilIdle()
        assertThat((vm.uiState.value.outcome as InvoiceSaveOutcome.Saved).message)
            .isEqualTo("Invoice INV-TEST-1 saved (stock updated for 1 tracked line). Negative stock: Samsung Fridge: -2.5")

        fake.nextSave = fake.success(tracked = 0, dups = listOf("ABC"))
        vm = fake.validViewModel()
        vm.save(); dispatcher.scheduler.advanceUntilIdle()
        assertThat((vm.uiState.value.outcome as InvoiceSaveOutcome.Saved).message)
            .isEqualTo("Invoice INV-TEST-1 saved. Serial number already recorded: ABC")
    }

    @Test fun conflictThenSaveAsNewRotatesKeyAndRetries() {
        val fake = FakeEditor()
        fake.saveResults += InvoiceResult.Error(InvoiceErrorCode.CONFLICT, "conflict msg")
        fake.saveResults += fake.success()
        val vm = fake.validViewModel()
        vm.save(); dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.outcome).isEqualTo(InvoiceSaveOutcome.Conflict("conflict msg"))
        val firstKey = fake.savedInputs[0].idempotencyKey
        vm.saveAsNew()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.savedInputs).hasSize(2)
        assertThat(fake.savedInputs[1].idempotencyKey).isNotEqualTo(firstKey)
        assertThat(vm.uiState.value.outcome).isInstanceOf(InvoiceSaveOutcome.Saved::class.java)
        assertThat(fake.rotateCalls).hasSize(1)
        assertThat(fake.rotateCalls[0].first).isEqualTo(fake.savedInputs[1].idempotencyKey)
        assertThat(fake.rotateCalls[0].second).contains(fake.savedInputs[1].idempotencyKey)
        assertThat(fake.draftColumnKey).isEqualTo(fake.savedInputs[1].idempotencyKey)
    }

    @Test fun manualDuplicateMapsToFailedNotConflictAndSaveAsNewAbsent() {
        val fake = FakeEditor()
        val message = "Invoice number INV-DUP-001 is already in use. Refresh the invoice number and try again."
        fake.saveResults += InvoiceResult.Error(InvoiceErrorCode.DUPLICATE_INVOICE_NO, message)
        val vm = fake.validViewModel()
        vm.save(); dispatcher.scheduler.advanceUntilIdle()
        val outcome = vm.uiState.value.outcome
        assertThat(outcome).isInstanceOf(InvoiceSaveOutcome.Failed::class.java)
        assertThat(outcome).isNotInstanceOf(InvoiceSaveOutcome.Conflict::class.java)
        val failed = outcome as InvoiceSaveOutcome.Failed
        assertThat(failed.message).isEqualTo(message)
        assertThat(failed.fieldErrors["invoiceNo"]).isEqualTo(message)
        assertThat(vm.uiState.value.fieldErrors["invoiceNo"]).isEqualTo(message)
        // No Save-as-new affordance: saveAsNew only acts on Conflict.
        vm.saveAsNew()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.savedInputs).hasSize(1)
        assertThat(fake.rotateCalls).isEmpty()
        assertThat(vm.uiState.value.outcome).isEqualTo(failed)
    }

    @Test fun resumeAfterRotateKeepsColumnPayloadAndVmKeysEqual() {
        val fake = FakeEditor()
        fake.saveResults += InvoiceResult.Error(InvoiceErrorCode.CONFLICT, "conflict msg")
        fake.saveResults += fake.success()
        val vm = fake.validViewModel()
        vm.save()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.outcome).isInstanceOf(InvoiceSaveOutcome.Conflict::class.java)
        fake.saveBlocker = CompletableDeferred()
        vm.saveAsNew()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.rotateCalls).hasSize(1)
        val rotated = fake.rotateCalls[0].first
        assertThat(fake.draftColumnKey).isEqualTo(rotated)
        assertThat(fake.draftPayloadJson).contains(rotated)
        assertThat(vm.uiState.value.idempotencyKey).isEqualTo(rotated)
        assertThat(vm.uiState.value.outcome).isEqualTo(InvoiceSaveOutcome.Saving)
        // Process-death-style resume from the stored payload alone.
        val resumed = fake.newViewModel(resumeDraftJson = fake.draftPayloadJson)
        assertThat(resumed.uiState.value.idempotencyKey).isEqualTo(rotated)
        assertThat(resumed.uiState.value.idempotencyKey).isEqualTo(fake.draftColumnKey)
        fake.saveBlocker!!.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test fun doubleSaveWhileSavingCallsRepositoryOnce() {
        val fake = FakeEditor()
        fake.saveBlocker = CompletableDeferred()
        val vm = fake.validViewModel()
        vm.save()
        vm.save()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.savedInputs).hasSize(1)
        assertThat(vm.uiState.value.outcome).isEqualTo(InvoiceSaveOutcome.Saving)
        fake.saveBlocker!!.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.outcome).isInstanceOf(InvoiceSaveOutcome.Saved::class.java)
    }

    @Test fun discardDraftDeletesAndResets() {
        val fake = FakeEditor()
        val vm = fake.validViewModel()
        val oldKey = vm.uiState.value.idempotencyKey
        vm.discardDraftAndReset()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.deleteDraftCalls).isEqualTo(1)
        val s = vm.uiState.value
        assertThat(s.buyerName).isEmpty()
        assertThat(s.lines).hasSize(1)
        assertThat(s.lines.first().description).isEmpty()
        assertThat(s.outcome).isEqualTo(InvoiceSaveOutcome.Idle)
        assertThat(s.idempotencyKey).isNotEqualTo(oldKey)
    }

    @Test fun addAndRemoveLines() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        val first = vm.uiState.value.lines.first().key
        vm.onAddLine()
        assertThat(vm.uiState.value.lines).hasSize(2)
        val second = vm.uiState.value.lines.last().key
        vm.onRemoveLine(second)
        assertThat(vm.uiState.value.lines).hasSize(1)
        assertThat(vm.uiState.value.lines.first().key).isEqualTo(first)
        assertThat(first).isNotEqualTo(second)
    }
    @Test fun sellerContextUpdateKeepsLinesKeyAndRecomputesTax() {
        val fake = FakeEditor()
        val vm = fake.validViewModel()
        dispatcher.scheduler.advanceUntilIdle()
        val before = vm.uiState.value
        val upsertsBefore = fake.upserts.size
        assertThat(before.totals.interState).isFalse()

        vm.updateSellerContext("27", "Maharashtra", "")

        val after = vm.uiState.value
        assertThat(after.idempotencyKey).isEqualTo(before.idempotencyKey)
        assertThat(after.lines).isEqualTo(before.lines)
        assertThat(after.buyerName).isEqualTo(before.buyerName)
        assertThat(after.totals.interState).isTrue()
        assertThat(after.totals.igstPaise).isGreaterThan(0)
        dispatcher.scheduler.advanceUntilIdle()
        // Seller hot-update alone must not autosave a new draft.
        assertThat(fake.upserts.size).isEqualTo(upsertsBefore)
    }

    @Test fun blankSellerUpdateDoesNotBlockOrResetEdits() {
        val fake = FakeEditor()
        val vm = fake.validViewModel()
        val key = vm.uiState.value.idempotencyKey

        vm.updateSellerContext("", "", "")

        val s = vm.uiState.value
        assertThat(s.idempotencyKey).isEqualTo(key)
        assertThat(s.lines.first().description).isEqualTo("Manual Widget")
        assertThat(s.lines.first().rateText).isEqualTo("100")
        assertThat(s.fieldErrors["taxState"]).isNotNull()
    }

    @Test fun catalogSearchPickAppendsFilledLine() {
        val fake = FakeEditor()
        fake.catalog += fake.item()
        val vm = fake.newViewModel()

        vm.onCatalogSearchChange("Samsung")

        val s1 = vm.uiState.value
        assertThat(s1.catalogSearchQuery).isEqualTo("Samsung")
        assertThat(s1.catalogSearchSuggestions.map { it.id }).containsExactly("item-1")

        vm.onCatalogSearchPick(fake.catalog[0])

        val s2 = vm.uiState.value
        assertThat(s2.lines).hasSize(2)
        val appended = s2.lines[1]
        assertThat(appended.itemId).isEqualTo("item-1")
        assertThat(appended.description).isEqualTo("Samsung Fridge")
        assertThat(appended.modelNo).isEqualTo("RT28")
        assertThat(appended.rateText).isEqualTo("1180")
        assertThat(appended.hsnSac).isEqualTo("8418")
        assertThat(appended.gstRatePercent).isEqualTo(18)
        assertThat(s2.catalogSearchSuggestions).isEmpty()
        assertThat(s2.catalogSearchQuery).isEmpty()
    }

    @Test fun modelChangeUniqueReturnsFilledAndPreservesRate() {
        val fake = FakeEditor()
        fake.catalog += fake.item()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, rateText = "500")
        val outcome = vm.onLineModelChange(key, "rt28")
        assertThat(outcome).isEqualTo(ModelApplyOutcome.Filled("Samsung Fridge"))
        val line = vm.uiState.value.lines.first()
        assertThat(line.itemId).isEqualTo("item-1")
        assertThat(line.description).isEqualTo("Samsung Fridge")
        assertThat(line.rateText).isEqualTo("500")
    }

    @Test fun modelChangeUnknownReturnsNoMatchAndUnlinks() {
        val fake = FakeEditor()
        fake.catalog += fake.item()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onDropdownPick(key, fake.catalog[0])
        assertThat(vm.uiState.value.lines.first().itemId).isEqualTo("item-1")
        val outcome = vm.onLineModelChange(key, "NOPE-9")
        assertThat(outcome).isEqualTo(ModelApplyOutcome.NoMatch)
        val line = vm.uiState.value.lines.first()
        assertThat(line.modelNo).isEqualTo("NOPE-9")
        assertThat(line.itemId).isNull()
    }

    @Test fun modelChangeMultipleReturnsMultipleAndSetsCandidates() {
        val fake = FakeEditor()
        fake.catalog += fake.item(id = "item-1", name = "Fridge Alpha")
        fake.catalog += fake.item(id = "item-2", name = "Fridge Beta")
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        val outcome = vm.onLineModelChange(key, "RT28")
        assertThat(outcome).isEqualTo(ModelApplyOutcome.Multiple)
        val s = vm.uiState.value
        assertThat(s.ambiguityCandidates[key]).hasSize(2)
        assertThat(s.lines.first().modelNo).isEqualTo("RT28")
        assertThat(s.lines.first().itemId).isNull()
    }

    @Test fun modelChangeBlankReturnsNoMatch() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        val outcome = vm.onLineModelChange(key, "")
        assertThat(outcome).isEqualTo(ModelApplyOutcome.NoMatch)
        assertThat(vm.uiState.value.lines.first().modelNo).isEmpty()
    }

    @Test fun modelChangeOnServiceLineReturnsNoMatchAndSetsVerbatim() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineDescriptionChange(key, "Service - Installation")
        vm.onLineBlur(key)
        assertThat(vm.uiState.value.lines.first().isService).isTrue()
        val outcome = vm.onLineModelChange(key, "RT28")
        assertThat(outcome).isEqualTo(ModelApplyOutcome.NoMatch)
        val line = vm.uiState.value.lines.first()
        assertThat(line.modelNo).isEqualTo("RT28")
        assertThat(line.itemId).isNull()
    }

    // ---------- C6: GST state edits, draft flush, and save lifecycle ----------

    @Test fun freeTextBuyerStateBlankClearsStaleStateCode() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        vm.onBuyerFieldChange(stateCode = "19", stateName = "West Bengal")
        assertThat(vm.uiState.value.buyerStateCode).isEqualTo("19")

        // Partial free text does not resolve: name is stored verbatim, code cleared.
        vm.onBuyerFieldChange(stateName = "West")
        val partial = vm.uiState.value
        assertThat(partial.buyerStateName).isEqualTo("West")
        assertThat(partial.buyerStateCode).isEmpty()
        assertThat(partial.fieldErrors["taxState"]).isNotNull()

        // Blank free text clears both halves.
        vm.onBuyerFieldChange(stateName = "")
        val blank = vm.uiState.value
        assertThat(blank.buyerStateName).isEmpty()
        assertThat(blank.buyerStateCode).isEmpty()
    }

    @Test fun freeTextPlaceOfSupplyPartialEditClearsStaleCode() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        vm.onPlaceOfSupplyChange(placeOfSupplyCode = "27", placeOfSupplyName = "Maharashtra")
        assertThat(vm.uiState.value.placeOfSupplyCode).isEqualTo("27")

        vm.onPlaceOfSupplyChange(placeOfSupplyName = "Maharash")
        val s = vm.uiState.value
        assertThat(s.placeOfSupplyName).isEqualTo("Maharash")
        assertThat(s.placeOfSupplyCode).isEmpty()
        // Tax summary stays consistent: the stale 27 code is no longer a valid POS.
        assertThat(s.fieldErrors["taxState"]).contains("place-of-supply")
        // Preview falls back to the seller state (intra) while save stays blocked.
        assertThat(s.totals.interState).isFalse()
    }

    @Test fun backWithinDebounceFlushesDraftEdits() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        vm.onBuyerNameChange("Back Before Debounce")
        // Back happens inside the 500ms debounce window: nothing written yet.
        assertThat(fake.upserts).isEmpty()
        vm.commitAndLeave()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.upserts).hasSize(1)
        assertThat(fake.upserts[0].second).contains("Back Before Debounce")
    }

    @Test fun discardingBeforeResumeCompletesCannotResurrectDraft() {
        val vm = FakeEditor().newViewModel()
        val payload = InvoiceDraftSerializer.serialize(vm.uiState.value.copy(buyerName = "Old buyer"))
        val pending = CompletableDeferred<String>()
        vm.resumeOnce { pending.await() }
        dispatcher.scheduler.runCurrent()
        vm.discardDraftAndReset()
        pending.complete(payload)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.buyerName).isEmpty()
    }

    @Test fun draftRestoreDoesNotResetCatalogLoaded() {
        val fake = FakeEditor()
        fake.catalog += fake.item()
        val vm = fake.newViewModel()
        assertThat(vm.uiState.value.catalogLoaded).isTrue()
        val draftJson = InvoiceDraftSerializer.serialize(
            vm.uiState.value.copy(buyerName = "Restored Buyer"),
        )
        vm.restoreDraft(draftJson)
        assertThat(vm.uiState.value.catalogLoaded).isTrue()
        assertThat(vm.uiState.value.buyerName).isEqualTo("Restored Buyer")
    }

    @Test fun editDuringRestoreIsNotClobbered() {
        val fake = FakeEditor()
        val source = fake.newViewModel()
        source.onBuyerNameChange("Draft Buyer")
        source.onHeaderChange(invoiceNoText = "DRAFT-1")
        dispatcher.scheduler.advanceUntilIdle()
        val draftJson = fake.upserts.last().second

        val vm = fake.newViewModel()
        vm.onBuyerNameChange("Typed Buyer")
        vm.onHeaderChange(invoiceNoText = "TYPED-1")
        // The async draft emission arrives after the user already edited.
        vm.restoreDraft(draftJson)
        val s = vm.uiState.value
        assertThat(s.buyerName).isEqualTo("Typed Buyer")
        assertThat(s.invoiceNoText).isEqualTo("TYPED-1")
    }

    @Test fun editingAfterSavedUsesFreshIdempotencyKey() {
        val fake = FakeEditor()
        val vm = fake.validViewModel()
        vm.save(); dispatcher.scheduler.advanceUntilIdle()
        val saved = vm.uiState.value
        assertThat(saved.outcome).isInstanceOf(InvoiceSaveOutcome.Saved::class.java)
        assertThat(saved.draftId).isNull()
        val savedKey = saved.idempotencyKey

        vm.onHeaderChange(invoiceNoText = "NEXT-1")
        val edited = vm.uiState.value
        assertThat(edited.outcome).isEqualTo(InvoiceSaveOutcome.Idle)
        assertThat(edited.idempotencyKey).isNotEqualTo(savedKey)
        assertThat(edited.draftId).isNull()
        vm.save(); dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.savedInputs).hasSize(2)
        assertThat(fake.savedInputs[1].idempotencyKey).isNotEqualTo(savedKey)
    }

    @Test fun serviceLineBlurCommitsBeforeSave() {
        val fake = FakeEditor()
        val vm = fake.validViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, description = "Service - Installation")
        // No explicit blur: save() commits the pending service-line blur first.
        vm.save(); dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.savedInputs).hasSize(1)
        val line = fake.savedInputs[0].lines.first()
        assertThat(line.isService).isTrue()
        assertThat(line.description).isEqualTo("Service")
        assertThat(line.serviceNote).isEqualTo("Installation")
    }

    // ---------- C6 fix round: flush must not resurrect a spent draft ----------

    @Test fun flushAfterSavedWithServiceLineDoesNotResurrectDraft() {
        val fake = FakeEditor()
        val vm = fake.validViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, description = "Service - Installation")
        vm.save(); dispatcher.scheduler.advanceUntilIdle()
        val savedOutcome = vm.uiState.value.outcome
        assertThat(savedOutcome).isInstanceOf(InvoiceSaveOutcome.Saved::class.java)
        val savedKey = vm.uiState.value.idempotencyKey
        val upsertCountAfterSave = fake.upserts.size

        // NavHost dispose/back after a settled save: no blur re-commit, no
        // key rotation, no fresh draft that would reopen as a duplicate.
        vm.commitAndLeave()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.upserts).hasSize(upsertCountAfterSave)
        assertThat(vm.uiState.value.idempotencyKey).isEqualTo(savedKey)
        assertThat(vm.uiState.value.outcome).isEqualTo(savedOutcome)
    }

    @Test fun flushDuringSavingDoesNotResurrectSpentKeyDraft() {
        val fake = FakeEditor()
        fake.saveBlocker = CompletableDeferred()
        val vm = fake.validViewModel()
        vm.save(); dispatcher.scheduler.advanceUntilIdle()
        // Save is blocked inside the repository while holding the draft gate.
        assertThat(vm.uiState.value.outcome).isEqualTo(InvoiceSaveOutcome.Saving)
        val spentKey = vm.uiState.value.idempotencyKey
        val upsertCountAtSave = fake.upserts.size

        // An edit + flush while Saving must not write the spent key once the
        // save transaction deletes the draft row.
        vm.onBuyerNameChange("Typed While Saving")
        vm.flushPendingEdits()
        fake.saveBlocker!!.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.outcome).isInstanceOf(InvoiceSaveOutcome.Saved::class.java)
        assertThat(vm.uiState.value.idempotencyKey).isEqualTo(spentKey)
        assertThat(fake.upserts).hasSize(upsertCountAtSave)
    }

    @Test fun doubleFlushIsIdempotent() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, description = "Service - Installation")
        vm.flushPendingEdits()
        vm.flushPendingEdits()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.upserts).hasSize(1)
    }

    @Test fun flushFailureIsSwallowed() {
        val fake = FakeEditor()
        fake.upsertFails = true
        val vm = fake.newViewModel()
        vm.onBuyerNameChange("Draft Write Fails")
        // A Room failure on the dispose path must not escape viewModelScope.
        vm.flushPendingEdits()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.buyerName).isEqualTo("Draft Write Fails")
    }

    // ---------- branch-review fix wave: pre-save draft flush ----------

    /**
     * Repro A: an edit inside the 500ms debounce window followed by a failed
     * save must still leave the draft row at the latest edits. The pre-save
     * flush runs under draftMutex before saveInvoice; otherwise a Back/death
     * after the failure would reopen a stale draft. Covers duplicate,
     * conflict and thrown-storage failures.
     */
    @Test fun failedSaveKeepsLatestEditsInDraftAndBackPersistsThem() {
        val failures = listOf(
            InvoiceResult.Error(InvoiceErrorCode.DUPLICATE_INVOICE_NO, "dup msg"),
            InvoiceResult.Error(InvoiceErrorCode.CONFLICT, "conflict msg"),
        )
        failures.forEach { failure ->
            val fake = FakeEditor()
            fake.saveResults += failure
            val vm = fake.validViewModel()
            val key = vm.uiState.value.lines.first().key
            vm.onLineFieldChange(key, description = "Latest Before Save")
            val staleUpserts = fake.upserts.size

            vm.save(); dispatcher.scheduler.advanceUntilIdle()
            assertThat(fake.upserts).hasSize(staleUpserts + 1)
            assertThat(fake.upserts.last().first).isEqualTo(vm.uiState.value.idempotencyKey)
            assertThat(fake.upserts.last().second).contains("Latest Before Save")
            assertThat(fake.draftPayloadJson).contains("Latest Before Save")

            // NavHost Back after the failed save: no further draft write is
            // needed — the row already holds the latest edits.
            vm.commitAndLeave()
            dispatcher.scheduler.advanceUntilIdle()
            assertThat(fake.upserts).hasSize(staleUpserts + 1)
            val resumed = fake.newViewModel(resumeDraftJson = fake.draftPayloadJson)
            assertThat(resumed.uiState.value.lines.first().description)
                .isEqualTo("Latest Before Save")
        }
    }

    @Test fun throwingSaveKeepsLatestEditsInDraft() {
        val fake = FakeEditor()
        fake.saveThrows = true
        val vm = fake.validViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, description = "Latest Before Throw")
        val staleUpserts = fake.upserts.size

        vm.save(); dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.outcome).isInstanceOf(InvoiceSaveOutcome.Failed::class.java)
        assertThat(fake.upserts).hasSize(staleUpserts + 1)
        assertThat(fake.draftPayloadJson).contains("Latest Before Throw")
    }

    /**
     * Repro B: Back while the save is still in flight clears the ViewModel.
     * flushPendingEdits() is a strict no-op while Saving, so the ONLY draft
     * write that can preserve the last edit is the pre-save flush inside
     * save() — it must happen before saveInvoice is entered.
     */
    @Test fun backDuringSavingRestoresLatestEditsFromPreSaveDraft() {
        val fake = FakeEditor()
        fake.saveBlocker = CompletableDeferred()
        val vm = fake.validViewModel()
        val key = vm.uiState.value.lines.first().key
        vm.onLineFieldChange(key, description = "Last Edit Before Back")
        val staleUpserts = fake.upserts.size

        vm.save(); dispatcher.scheduler.advanceUntilIdle()
        // Save is blocked inside the repository: the pre-save flush has
        // already written the draft before saveInvoice was called.
        assertThat(vm.uiState.value.outcome).isEqualTo(InvoiceSaveOutcome.Saving)
        assertThat(fake.savedInputs).hasSize(1)
        assertThat(fake.upserts).hasSize(staleUpserts + 1)
        assertThat(fake.upserts.last().second).contains("Last Edit Before Back")

        // Back/dismiss then ViewModel clear while Saving: no resurrection,
        // no extra draft write, save cancelled before commit.
        vm.commitAndLeave()
        vm.viewModelScope.cancel()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.upserts).hasSize(staleUpserts + 1)

        val resumed = fake.newViewModel(resumeDraftJson = fake.upserts.last().second)
        assertThat(resumed.uiState.value.lines.first().description)
            .isEqualTo("Last Edit Before Back")
    }

    /** M1: legacy drafts can carry a stale code whose name half was edited. */
    @Test fun restoreDraftSanitizesStaleStateCodesFromNames() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        val legacy = vm.uiState.value.copy(
            buyerStateName = "Delhi",
            buyerStateCode = "19", // stale: Delhi is 07
            placeOfSupplyName = "Maharashtra",
            placeOfSupplyCode = "19", // stale: Maharashtra is 27
        )
        vm.restoreDraft(InvoiceDraftSerializer.serialize(legacy))
        assertThat(vm.uiState.value.buyerStateCode).isEqualTo("07")
        assertThat(vm.uiState.value.placeOfSupplyCode).isEqualTo("27")

        // Partial/unresolved names clear the code, matching C6 free-text edits.
        val partial = vm.uiState.value.copy(
            buyerStateName = "Delh",
            buyerStateCode = "07",
            placeOfSupplyName = "Maharash",
            placeOfSupplyCode = "27",
        )
        vm.restoreDraft(InvoiceDraftSerializer.serialize(partial))
        assertThat(vm.uiState.value.buyerStateCode).isEmpty()
        assertThat(vm.uiState.value.placeOfSupplyCode).isEmpty()
    }

    // ---------- branch-review round 2 ----------

    /**
     * R2: the old production Save tap ran flushPendingEdits() before save().
     * With draftMutex contended, that flush consumes autosavePending and its
     * chord is then skipped by save()'s generation/Saving bump. Without a
     * token restore, save()'s own locked flush is a no-op and the stale
     * autosave snapshot wins — a failed save loses the latest edit again.
     */
    @Test fun contendedFlushThenSaveStillWritesLatestDraftExactlyOnce() {
        val fake = FakeEditor()
        fake.saveResults += InvoiceResult.Error(InvoiceErrorCode.CONFLICT, "conflict msg")
        val vm = fake.validViewModel() // first autosave already wrote one row
        val baseUpserts = fake.upserts.size
        // Gate only the debounced write below, not the setup autosave.
        fake.upsertBlocker = CompletableDeferred()
        val key = vm.uiState.value.lines.first().key

        // A: let its debounce fire; the gated upsert holds draftMutex.
        vm.onLineFieldChange(key, description = "First Snapshot")
        dispatcher.scheduler.advanceTimeBy(500)
        dispatcher.scheduler.runCurrent()
        assertThat(fake.upserts).hasSize(baseUpserts)

        // B is the latest edit, made after the blocked autosave captured A.
        vm.onLineFieldChange(key, description = "Latest Before Contended Save")
        // Old save-button sequence: flush consumes the token, chord queues
        // behind the gate; save() bumps generation and queues behind it too.
        vm.flushPendingEdits()
        vm.save()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.savedInputs).isEmpty() // still contended

        fake.upsertBlocker!!.complete(Unit)
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.savedInputs).hasSize(1)
        // Stale autosave A, then save's locked flush of the latest snapshot B.
        assertThat(fake.upserts).hasSize(baseUpserts + 2)
        assertThat(fake.upserts[baseUpserts].second).contains("First Snapshot")
        assertThat(fake.upserts.last().second).contains("Latest Before Contended Save")
        assertThat(fake.draftPayloadJson).contains("Latest Before Contended Save")
        assertThat(vm.uiState.value.outcome).isEqualTo(InvoiceSaveOutcome.Conflict("conflict msg"))

        // NavHost Back after the failure adds no third write.
        vm.commitAndLeave()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.upserts).hasSize(baseUpserts + 2)
    }

    /** M1 residual: C6 blank free-text clears the code half too. */
    @Test fun restoreDraftBlankNameClearsStaleCode() {
        val fake = FakeEditor()
        val vm = fake.newViewModel()
        val legacy = vm.uiState.value.copy(
            buyerStateName = "",
            buyerStateCode = "19",
            placeOfSupplyName = "",
            placeOfSupplyCode = "27",
        )
        vm.restoreDraft(InvoiceDraftSerializer.serialize(legacy))
        assertThat(vm.uiState.value.buyerStateCode).isEmpty()
        assertThat(vm.uiState.value.placeOfSupplyCode).isEmpty()
    }

}
