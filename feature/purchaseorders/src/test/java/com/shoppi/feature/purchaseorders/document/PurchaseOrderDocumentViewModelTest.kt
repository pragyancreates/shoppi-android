package com.shoppi.feature.purchaseorders.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/**
 * PurchaseOrderDocumentViewModel tests (M16 Task 12; M15
 * DaybookDocumentViewModelTest precedent adapted): `open(poId)`
 * runs the detail fetch + company first-collect + builder + plan
 * inside the guarded try (fetch failure / missing detail /
 * missing company -> loadError, never a crash, never a stale
 * document; CancellationException propagates), the generated
 * display string comes from the injected [Clock] at the local
 * zone (`MMM d, yyyy h:mm a`), and the generation guard stops a
 * superseded slow load from publishing over the latest open.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PurchaseOrderDocumentViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private lateinit var originalZone: TimeZone

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        originalZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
        TimeZone.setDefault(originalZone)
    }

    private val fixedMillis: Long = LocalDateTime.of(2026, 12, 14, 13, 30)
        .atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()

    private fun fixedClock(): Clock = object : Clock {
        override fun nowMillis(): Long = fixedMillis
    }

    private fun company(): CompanyEntity = CompanyEntity(
        id = "company-1",
        name = "Test Store",
        gstin = "18ABCDE1234F1Z5",
        phone = "9800000001",
        email = null,
        addressLine1 = "1 Main St",
        addressLine2 = null,
        city = "Kolkata",
        state = "West Bengal",
        stateCode = "19",
        pincode = "700001",
        invoicePrefix = "INV",
        bankName = null,
        bankAccountHolder = null,
        bankAccountNumber = null,
        bankBranch = null,
        bankIfsc = null,
        shopType = null,
        onboardingCompletedAt = 1L,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun order(
        id: String = "po-1",
        poNumber: String = "PO/7",
    ): PurchaseOrder = PurchaseOrder(
        id = id,
        poNumber = poNumber,
        supplierId = "supplier-1",
        supplierName = "Asha Suppliers",
        status = PurchaseOrderStatus.SUBMITTED,
        expectedDeliveryDateIso = "2026-12-20",
        notes = "Handle with care",
        totalCostPaise = 2_503L,
        createdAtMillis = LocalDateTime.of(2026, 12, 14, 12, 0)
            .atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli(),
        updatedAtMillis = 1L,
        receivedAtMillis = null,
        cancelledAtMillis = null,
        items = listOf(
            PurchaseOrderLine(
                id = "line-1",
                purchaseOrderId = id,
                itemId = "item-1",
                itemName = "Widget",
                sku = "SKU-1",
                modelNo = null,
                quantityOrderedMilli = 2_500L,
                quantityReceivedMilli = 0L,
                unitCostPaise = 1_001L,
                lineTotalPaise = 2_503L,
            ),
        ),
        receipts = emptyList(),
    )

    private fun viewModel(
        loadDetail: suspend (String, String) -> PurchaseOrder?,
        loadCompany: suspend (String) -> CompanyEntity? = { company() },
    ) = PurchaseOrderDocumentViewModel(
        planningDispatcher = dispatcher,
        companyId = "company-1",
        loadDetail = loadDetail,
        loadCompany = loadCompany,
        clock = fixedClock(),
    )

    @Test fun initialStateIsIdleWithNoDocument() {
        val vm = viewModel(loadDetail = { _, _ -> order() })
        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
        assertThat(state.loadError).isNull()
    }

    @Test fun openSuccessBuildsDocumentAndPlanWithClockGeneratedString() {
        var detailCompanyArg: String? = null
        var detailPoArg: String? = null
        var companyArg: String? = null
        val vm = viewModel(
            loadDetail = { companyId, poId ->
                detailCompanyArg = companyId
                detailPoArg = poId
                order()
            },
            loadCompany = { id ->
                companyArg = id
                company()
            },
        )
        vm.open("po-1")
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNull()
        assertThat(detailCompanyArg).isEqualTo("company-1")
        assertThat(detailPoArg).isEqualTo("po-1")
        assertThat(companyArg).isEqualTo("company-1")

        val document = state.document
        assertThat(document).isNotNull()
        assertThat(document!!.poNumber).isEqualTo("PO/7")
        assertThat(document.companyName).isEqualTo("Test Store")
        assertThat(document.lines).hasSize(1)
        assertThat(document.lines[0].itemName).isEqualTo("Widget")
        assertThat(document.totalDisplay).isEqualTo("₹25.03")
        // Generated string from the injected clock at the local
        // (Asia/Kolkata) zone, web pattern `MMM d, yyyy h:mm a`.
        assertThat(document.generatedDisplay).isEqualTo("Dec 14, 2026 1:30 PM")

        val plan = state.plan
        assertThat(plan).isNotNull()
        assertThat(plan!!.pages).hasSize(1)
        assertThat(plan.pages[0].lineIndexes).containsExactly(0).inOrder()
        assertThat(plan.firstHeaderHeightPt).isWithin(0.01).of(112.0)
        assertThat(plan.totalsHeightPt).isWithin(0.01f).of(26f)
    }

    @Test fun guardedFetchFailureSurfacesLoadErrorAndRetryRerunsFetch() {
        var failFetch = true
        var fetchCalls = 0
        val vm = viewModel(
            loadDetail = { _, _ ->
                fetchCalls++
                if (failFetch) throw IllegalStateException("db gone")
                order()
            },
        )
        vm.open("po-1")
        dispatcher.scheduler.advanceUntilIdle()

        var state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
        assertThat(fetchCalls).isEqualTo(1)

        failFetch = false
        vm.retry()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(fetchCalls).isEqualTo(2)
        state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNull()
        assertThat(state.document?.poNumber).isEqualTo("PO/7")
        assertThat(state.plan).isNotNull()
    }

    @Test fun missingDetailClearsStaleDocumentAndSurfacesLoadError() {
        // Never stale: a second open whose fetch finds nothing
        // publishes the error state with no document left over
        // from the first open.
        val vm = viewModel(
            loadDetail = { _, poId -> if (poId == "po-1") order() else null },
        )
        vm.open("po-1")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(vm.uiState.value.document?.poNumber).isEqualTo("PO/7")

        vm.open("po-missing")
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
    }

    @Test fun missingCompanySurfacesLoadError() {
        val vm = viewModel(
            loadDetail = { _, _ -> order() },
            loadCompany = { null },
        )
        vm.open("po-1")
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNotNull()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
    }

    @Test fun cancellationPropagatesAndLeavesLoadingState() {
        val vm = viewModel(
            loadDetail = { _, _ -> throw CancellationException("cancelled") },
        )
        vm.open("po-1")
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        // CancellationException rethrown (daybook pattern): the
        // load coroutine dies without writing error state.
        assertThat(state.loading).isTrue()
        assertThat(state.loadError).isNull()
        assertThat(state.document).isNull()
        assertThat(state.plan).isNull()
    }

    @Test fun generationGuard_secondOpenWinsAndSupersededNeverPublishes() {
        // First loader is non-cooperative: it swallows
        // cancellation and still returns a stale order after its
        // delay. The generation guard — not job cancellation
        // alone — must stop it publishing over the second open.
        var calls = 0
        val vm = viewModel(
            loadDetail = { _, _ ->
                calls++
                if (calls == 1) {
                    try {
                        delay(1_000L)
                    } catch (e: CancellationException) {
                        // Non-cooperative fake: swallow and return stale data.
                    }
                    order(id = "po-stale", poNumber = "PO/1")
                } else {
                    order(id = "po-fresh", poNumber = "PO/9")
                }
            },
        )
        vm.open("po-stale")
        // Let the first load actually start (and suspend in its
        // delay) before the second open supersedes it.
        dispatcher.scheduler.runCurrent()
        vm.open("po-fresh")
        dispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertThat(state.loading).isFalse()
        assertThat(state.loadError).isNull()
        assertThat(state.document?.poNumber).isEqualTo("PO/9")
        assertThat(calls).isEqualTo(2)
    }
}
