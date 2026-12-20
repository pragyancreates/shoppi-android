package com.shoppi.feature.invoices.detail

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.invoice.DeleteInvoiceResult
import com.shoppi.data.invoice.InvoiceBuyerInput
import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.InvoiceErrorCode
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.invoice.RenumberInvoiceResult
import com.shoppi.data.invoice.StoredInvoiceLine
import com.shoppi.model.Money
import com.shoppi.model.auth.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * InvoiceDetailViewModel tests (M11 Task 8, spec section 12.3):
 * snapshot load, stored-head rate summary via lineTaxFromSnapshot,
 * delete gating by role (repository re-checks anyway) and the
 * deleted / delete-error outcomes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InvoiceDetailViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private inner class FakeDetail {
        var detail: InvoiceDetail? = fixtureDetail()
        var deleteResult: DeleteInvoiceResult = DeleteInvoiceResult.Success("INV-2026-001")
        var deleteCalls = 0
        var loadCalls = 0
        var locallyOnly: Boolean = false
        var renumberResult: RenumberInvoiceResult = RenumberInvoiceResult.Success("INV/2026/009")
        val renumberCalls = mutableListOf<Triple<Role, String, String>>()

        fun newViewModel(role: Role = Role.ADMIN): InvoiceDetailViewModel =
            InvoiceDetailViewModel(
                companyId = "company-1",
                role = role,
                invoiceId = "inv-1",
                loadDetail = { _, _ ->
                    loadCalls++
                    detail
                },
                deleteInvoice = { _, _, _ ->
                    deleteCalls++
                    deleteResult
                },
                isLocallyOnlyInvoice = { _, _ -> locallyOnly },
                renumberInvoice = { _, roleArg, id, no ->
                    renumberCalls += Triple(roleArg, id, no)
                    renumberResult
                },
            ).also { dispatcher.scheduler.advanceUntilIdle() }
    }

    private fun storedLine(
        id: String = "line-stored-1",
        cgst: Long = 9000L,
        sgst: Long = 9000L,
        igst: Long = 0L,
    ) = StoredInvoiceLine(
        id = id,
        position = 1,
        itemId = "item-1",
        description = "Samsung Fridge",
        modelNo = "RT28",
        hsnSac = "8418",
        quantityMilli = 2000L,
        unit = "Nos",
        rateInclusivePaise = 59000L,
        gstRatePercent = 18,
        discountBps = 0,
        taxableAmountPaise = 100000L,
        cgstAmountPaise = cgst,
        sgstAmountPaise = sgst,
        igstAmountPaise = igst,
        lineTotalPaise = 118000L,
        serials = listOf("SER1", "SER2"),
        isStockTracked = true,
        serviceNote = null,
    )

    private fun fixtureDetail(line: StoredInvoiceLine = storedLine()) = InvoiceDetail(
        invoice = InvoiceListRow(
            id = "inv-1",
            invoiceNo = "INV-2026-001",
            invoiceDateIso = "2026-12-10",
            buyerName = "Asha Traders",
            grandTotalPaise = 118000L,
            amountPaidPaise = 59000L,
            balanceDuePaise = 59000L,
            paymentStatus = PaymentStatus.PARTIAL,
        ),
        buyer = InvoiceBuyerInput(
            name = "Asha Traders",
            phone = "9800000001",
            address = "12 MG Road",
            gstin = "",
            stateName = "West Bengal",
            stateCode = "19",
            placeOfSupplyName = "West Bengal",
            placeOfSupplyCode = "19",
        ),
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 100000L,
        cgstTotalPaise = 9000L,
        sgstTotalPaise = 9000L,
        igstTotalPaise = 0L,
        roundOffPaise = 0L,
        partyId = "cust-1",
        sellerName = "Test Store",
        sellerGstin = "19ABCDE1234F1Z5",
        sellerAddressLines = listOf("1 Main St", "Kolkata"),
        sellerStateName = "West Bengal",
        lines = listOf(line),
    )

    @Test fun loadSuccessExposesSnapshotAndDeleteRightForAdmin() {
        val fake = FakeDetail()
        val vm = fake.newViewModel(Role.ADMIN)
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.notFound).isFalse()
        assertThat(state.detail?.invoice?.invoiceNo).isEqualTo("INV-2026-001")
        assertThat(state.detail?.buyer?.name).isEqualTo("Asha Traders")
        assertThat(state.canDelete).isTrue()
        assertThat(state.deleted).isFalse()
    }

    @Test fun inventorHasNoDeleteRight() {
        val fake = FakeDetail()
        val vm = fake.newViewModel(Role.INVENTOR)
        assertThat(vm.uiState.value.canDelete).isFalse()
        vm.requestDelete()
        assertThat(vm.uiState.value.showDeleteConfirm).isFalse()
    }

    @Test fun syncedInvoiceHidesEditNumberAction() {
        val fake = FakeDetail().also { it.locallyOnly = false }
        val vm = fake.newViewModel()
        assertThat(vm.uiState.value.canEditNumber).isFalse()
        vm.requestEditNumber()
        assertThat(vm.uiState.value.editNumberOpen).isFalse()
        vm.confirmEditNumber()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.renumberCalls).isEmpty()
    }

    @Test fun locallyOnlyInvoicePrefillsDialogAndRenumbersThroughSeam() {
        val fake = FakeDetail().also {
            it.locallyOnly = true
            it.renumberResult = RenumberInvoiceResult.Success("INV/2026/009")
        }
        val vm = fake.newViewModel()
        assertThat(vm.uiState.value.canEditNumber).isTrue()

        vm.requestEditNumber()
        assertThat(vm.uiState.value.editNumberOpen).isTrue()
        assertThat(vm.uiState.value.editNumberText).isEqualTo("INV-2026-001")
        vm.onEditNumberChange("INV/2026/009")
        vm.confirmEditNumber()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fake.renumberCalls).containsExactly(Triple(Role.ADMIN, "inv-1", "INV/2026/009"))
        val state = vm.uiState.value
        assertThat(state.editNumberOpen).isFalse()
        assertThat(state.editNumberSaving).isFalse()
        assertThat(state.editNumberError).isNull()
        assertThat(state.detail?.invoice?.invoiceNo).isEqualTo("INV/2026/009")
        assertThat(state.editNumberNotice).contains("INV/2026/009")
    }

    @Test fun renumberErrorKeepsDialogOpenAndSurfacesMessage() {
        val fake = FakeDetail().also {
            it.locallyOnly = true
            it.renumberResult = RenumberInvoiceResult.Error(
                com.shoppi.data.invoice.InvoiceErrorCode.DUPLICATE_INVOICE_NO,
                "Invoice number INV/2026/009 is already in use. Choose a different number.",
            )
        }
        val vm = fake.newViewModel()
        vm.requestEditNumber()
        vm.onEditNumberChange("INV/2026/009")
        vm.confirmEditNumber()
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.editNumberOpen).isTrue()
        assertThat(state.editNumberSaving).isFalse()
        assertThat(state.editNumberError).contains("already in use")
        assertThat(state.detail?.invoice?.invoiceNo).isEqualTo("INV-2026-001")
        vm.dismissEditNumber()
        assertThat(vm.uiState.value.editNumberOpen).isFalse()
    }

    @Test fun loadMissingInvoiceIsNotFound() {
        val fake = FakeDetail()
        fake.detail = null
        val vm = fake.newViewModel()
        assertThat(vm.uiState.value.loading).isFalse()
        assertThat(vm.uiState.value.notFound).isTrue()
        assertThat(vm.uiState.value.detail).isNull()
    }

    @Test fun rateSummaryUsesStoredHeads() {
        val fake = FakeDetail()
        val vm = fake.newViewModel()
        val summary = vm.uiState.value.rateSummary
        assertThat(summary).hasSize(1)
        assertThat(summary[0].rate).isEqualTo(18)
        assertThat(summary[0].taxable).isEqualTo(Money(100000L))
        assertThat(summary[0].cgst).isEqualTo(Money(9000L))
        assertThat(summary[0].sgst).isEqualTo(Money(9000L))
        assertThat(summary[0].igst).isEqualTo(Money.ZERO)
    }

    @Test fun rateSummaryFallsBackToSnapshotRateWhenStoredHeadsAreZero() {
        // Zero stored line heads: lineTaxFromSnapshot applies the
        // 18% slab to the stored taxable amount (intra-state split).
        val fake = FakeDetail()
        fake.detail = fixtureDetail(storedLine(cgst = 0L, sgst = 0L, igst = 0L))
        val vm = fake.newViewModel()
        val summary = vm.uiState.value.rateSummary
        assertThat(summary).hasSize(1)
        assertThat(summary[0].cgst).isEqualTo(Money(9000L))
        assertThat(summary[0].sgst).isEqualTo(Money(9000L))
    }

    @Test fun storedRateSummaryGroupsNonSlabByRawPercentAndInterStateOnlyChangesFallbackHeads() {
        // Legacy non-slab rate (13%): zero stored heads, so the
        // fallback in lineTaxFromSnapshot computes the heads from
        // the taxable amount; interState only picks the head.
        val line = storedLine(cgst = 0L, sgst = 0L, igst = 0L)
            .copy(gstRatePercent = 13)
        val detail = fixtureDetail(line)

        val interState = storedRateSummary(detail, interState = true)
        val intraState = storedRateSummary(detail, interState = false)

        assertThat(interState).hasSize(1)
        assertThat(interState[0].rate).isEqualTo(13)
        assertThat(interState[0].taxable).isEqualTo(Money(100000L))
        assertThat(interState[0].cgst).isEqualTo(Money.ZERO)
        assertThat(interState[0].sgst).isEqualTo(Money.ZERO)
        assertThat(interState[0].igst).isEqualTo(Money(13000L))

        assertThat(intraState).hasSize(1)
        assertThat(intraState[0].rate).isEqualTo(13)
        assertThat(intraState[0].taxable).isEqualTo(Money(100000L))
        assertThat(intraState[0].cgst).isEqualTo(Money(6500L))
        assertThat(intraState[0].sgst).isEqualTo(Money(6500L))
        assertThat(intraState[0].igst).isEqualTo(Money.ZERO)
    }

    @Test fun confirmDeleteSuccessMarksDeleted() {
        val fake = FakeDetail()
        val vm = fake.newViewModel()
        vm.requestDelete()
        assertThat(vm.uiState.value.showDeleteConfirm).isTrue()
        vm.confirmDelete()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.deleteCalls).isEqualTo(1)
        assertThat(vm.uiState.value.deleted).isTrue()
        assertThat(vm.uiState.value.showDeleteConfirm).isFalse()
        assertThat(vm.uiState.value.deleteError).isNull()
    }

    @Test fun confirmDeleteFailureSurfacesInSheetErrorAndStays() {
        val fake = FakeDetail()
        fake.deleteResult = DeleteInvoiceResult.Error(
            InvoiceErrorCode.HAS_HISTORY, "Receipts are applied to this invoice.",
        )
        val vm = fake.newViewModel()
        vm.requestDelete()
        vm.confirmDelete()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.deleted).isFalse()
        assertThat(vm.uiState.value.deleteError).isEqualTo("Receipts are applied to this invoice.")
        assertThat(vm.uiState.value.deleting).isFalse()
    }

    @Test fun deleteReChecksPermissionThroughRepositoryResult() {
        // Even if a caller forced confirmDelete for a non-admin, the
        // repository seam is the authority: its PERMISSION_DENIED
        // result surfaces in-sheet instead of deleting.
        val fake = FakeDetail()
        fake.deleteResult = DeleteInvoiceResult.Error(
            InvoiceErrorCode.PERMISSION_DENIED, "Only an admin can delete an invoice.",
        )
        val vm = fake.newViewModel(Role.INVENTOR)
        vm.confirmDelete()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(fake.deleteCalls).isEqualTo(1)
        assertThat(vm.uiState.value.deleted).isFalse()
        assertThat(vm.uiState.value.deleteError).isEqualTo("Only an admin can delete an invoice.")
    }

    @Test fun loadExceptionSurfacesLoadErrorAndRetryRecovers() {
        var failLoad = true
        val vm = InvoiceDetailViewModel(
            companyId = "company-1",
            role = Role.ADMIN,
            invoiceId = "inv-1",
            loadDetail = { _, _ ->
                if (failLoad) throw IllegalStateException("db gone") else fixtureDetail()
            },
            deleteInvoice = { _, _, _ -> DeleteInvoiceResult.Success("INV-2026-001") },
        )
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.loadError).isNotNull()
        assertThat(vm.uiState.value.detail).isNull()
        failLoad = false
        vm.retry()
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.loadError).isNull()
        assertThat(vm.uiState.value.detail?.invoice?.invoiceNo).isEqualTo("INV-2026-001")
    }
}