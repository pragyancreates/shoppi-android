package com.shoppi.feature.parties.suppliers

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.party.PartyFailure
import com.shoppi.data.party.PartyResult
import com.shoppi.data.party.SupplierInput
import com.shoppi.data.party.SupplierListItem
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.formatPurchaseOrderDateMillis
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * Suppliers directory/detail/form screen tests (M10 Task 7). The
 * fake store backs the observe/write seams (CustomersScreenTest
 * precedent); rendering runs through the real SuppliersViewModel
 * beside the real route snackbar host. Repository pins (reactive
 * counts, linked-items universe) live in :core:data.
 */
@RunWith(AndroidJUnit4::class)
class SuppliersScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeSuppliers {
        val flow = MutableStateFlow<List<SupplierListItem>>(emptyList())
        val linkedBySupplier = mutableMapOf<String, List<StockItemEntity>>()
        val purchaseOrdersBySupplier = mutableMapOf<String, List<PurchaseOrder>>()
        var createSeq = 0

        fun newViewModel(role: Role = Role.ADMIN): SuppliersViewModel = SuppliersViewModel(
            companyId = "company-1",
            role = role,
            observeSuppliers = { flow },
            supplierById = { _, partyId ->
                val item = flow.value.firstOrNull { it.partyId == partyId }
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
            createSupplier = { _, _, input ->
                val list = flow.value
                val key = input.name.trim().lowercase(Locale.ROOT)
                if (list.any { it.name.trim().lowercase(Locale.ROOT) == key }) {
                    PartyResult.Failure(PartyFailure.DUPLICATE_NAME, "Supplier already exists")
                } else {
                    val partyId = "sup-created-${++createSeq}"
                    flow.value = list + itemFromInput(partyId, input, base = null)
                    PartyResult.Success(partyId)
                }
            },
            createSupplierWithActive = { _, _, input, active ->
                val list = flow.value
                val key = input.name.trim().lowercase(Locale.ROOT)
                if (list.any { it.name.trim().lowercase(Locale.ROOT) == key }) {
                    PartyResult.Failure(PartyFailure.DUPLICATE_NAME, "Supplier already exists")
                } else {
                    val partyId = "sup-created-${++createSeq}"
                    flow.value = list + itemFromInput(partyId, input, base = null)
                        .copy(isActive = active)
                    PartyResult.Success(partyId)
                }
            },
            updateSupplier = { _, _, partyId, input ->
                val list = flow.value
                val index = list.indexOfFirst { it.partyId == partyId }
                if (index < 0) {
                    PartyResult.Failure(PartyFailure.NOT_FOUND, "Supplier not found.")
                } else {
                    val updated = list.toMutableList()
                    updated[index] = itemFromInput(partyId, input, base = list[index])
                    flow.value = updated
                    PartyResult.Success(partyId)
                }
            },
            setSupplierActive = { _, _, partyId, active ->
                val list = flow.value
                val index = list.indexOfFirst { it.partyId == partyId }
                if (index < 0) {
                    PartyResult.Failure(PartyFailure.NOT_FOUND, "Supplier not found.")
                } else {
                    val updated = list.toMutableList()
                    updated[index] = updated[index].copy(isActive = active)
                    flow.value = updated
                    PartyResult.Success(partyId)
                }
            },
            deleteSupplier = { _, _, partyId ->
                flow.value = flow.value.filter { it.partyId != partyId }
                PartyResult.Success(partyId)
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
        totalCostPaise: Long = index * 1_000L,
        lines: List<PurchaseOrderLine> = emptyList(),
    ): PurchaseOrder = PurchaseOrder(
        id = "po-$index",
        poNumber = "PO/$index",
        supplierId = "sup-alpha",
        supplierName = "alpha Traders",
        status = status,
        expectedDeliveryDateIso = expectedDeliveryDateIso,
        notes = null,
        totalCostPaise = totalCostPaise,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = receivedAtMillis ?: createdAtMillis,
        receivedAtMillis = receivedAtMillis,
        cancelledAtMillis = null,
        items = lines,
        receipts = emptyList(),
    )

    private val alpha = supplier(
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
    )

    private fun setContent(
        fake: FakeSuppliers,
        role: Role = Role.ADMIN,
        onViewAllInCatalog: () -> Unit = {},
    ) {
        val viewModel = fake.newViewModel(role)
        composeRule.setContent {
            ShoppiTheme {
                SuppliersRoute(viewModel = viewModel, onViewAllInCatalog = onViewAllInCatalog)
            }
        }
    }

    private fun fakeWith(vararg suppliers: SupplierListItem): FakeSuppliers {
        val fake = FakeSuppliers()
        fake.flow.value = suppliers.toList()
        return fake
    }

    @Test
    fun directorySearchPagingAndFilterRender() {
        val fake = FakeSuppliers()
        fake.flow.value = (1..25).map { i ->
            supplier(id = "sup-%02d".format(i), name = "Supplier %02d".format(i))
        } + supplier(id = "sup-dormant", name = "Supplier Dormant", isActive = false)
        setContent(fake)

        // Web table: name-asc, 20/page, "Showing X-Y of Z suppliers".
        composeRule.onNodeWithTag("supplierRow-sup-01").assertIsDisplayed()
        composeRule.onNodeWithTag("supplierRow-sup-25").assertDoesNotExist()
        composeRule.onNodeWithTag("suppliersShowingText", useUnmergedTree = true)
            .assertTextEquals("Showing 1\u201320 of 26 suppliers")
        composeRule.onNodeWithTag("supplierCountLine", useUnmergedTree = true)
            .assertTextContains("26 suppliers")

        composeRule.onNodeWithTag("nextPageButton").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("supplierRow-sup-25").assertIsDisplayed()
        composeRule.onNodeWithTag("suppliersShowingText", useUnmergedTree = true)
            .assertTextEquals("Showing 21\u201326 of 26 suppliers")

        // Search narrows by name substring and resets to page one.
        composeRule.onNodeWithTag("supplierSearchField").performTextInput("Dormant")
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText("Showing 1\u20131 of 1 suppliers", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("supplierRow-sup-dormant").assertIsDisplayed()
        composeRule.onNodeWithTag("supplierRow-sup-25").assertDoesNotExist()
        composeRule.onNodeWithTag("suppliersShowingText", useUnmergedTree = true)
            .assertTextEquals("Showing 1\u20131 of 1 suppliers")

        // Status filter composes with the search query.
        composeRule.onNodeWithTag("supplierFilterActive").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("No suppliers match your search").assertIsDisplayed()
    }

    @Test
    fun detailGridLinkedItemsIncludingArchivedAndViewAll() {
        val fake = fakeWith(alpha.copy(itemCount = 11))
        fake.linkedBySupplier["sup-alpha"] = listOf(
            stockItem(
                id = "item-archived", supplierId = "sup-alpha", name = "Archived Widget",
                sku = "SKU-ARCH", status = "archived", currentStockMilli = -1_000L,
            ),
            stockItem(
                id = "item-low", supplierId = "sup-alpha", name = "Low Widget",
                sku = "SKU-LOW", currentStockMilli = 1_000L,
            ),
        ) + (1..9).map { i ->
            stockItem(id = "item-$i", supplierId = "sup-alpha", name = "Widget $i")
        }
        var viewAllClicked = false
        setContent(fake, onViewAllInCatalog = { viewAllClicked = true })

        composeRule.onNodeWithTag("supplierRow-sup-alpha").performClick()
        composeRule.waitForIdle()

        // Web detail grid (SupplierDetailSections.tsx): em-dash
        // empties and the "Name (code)" state line.
        composeRule.onNodeWithTag("supplierDetailName").assertTextEquals("alpha Traders")
        composeRule.onNodeWithTag("supplierDetailContact", useUnmergedTree = true)
            .assertTextEquals("Rahul")
        composeRule.onNodeWithTag("supplierDetailEmail", useUnmergedTree = true)
            .assertTextEquals("alpha@example.com")
        composeRule.onNodeWithTag("supplierDetailPhone", useUnmergedTree = true)
            .assertTextEquals("9000011111")
        composeRule.onNodeWithTag("supplierDetailStatus", useUnmergedTree = true)
            .assertTextEquals("Active")
        composeRule.onNodeWithTag("supplierDetailAddress", useUnmergedTree = true)
            .assertTextEquals("1 Park Street, Kolkata")
        composeRule.onNodeWithTag("supplierDetailState", useUnmergedTree = true)
            .assertTextEquals("West Bengal (19)")
        composeRule.onNodeWithTag("supplierDetailGstin", useUnmergedTree = true)
            .assertTextEquals("19AAAAA0000A1Z5")
        composeRule.onNodeWithTag("supplierDetailPaymentTerms", useUnmergedTree = true)
            .assertTextEquals("30 days")
        composeRule.onNodeWithTag("supplierDetailLeadTime", useUnmergedTree = true)
            .assertTextEquals("7d")
        composeRule.onNodeWithTag("supplierDetailMinOrderQty", useUnmergedTree = true)
            .assertTextEquals("5")
        composeRule.onNodeWithTag("supplierDetailNotes", useUnmergedTree = true)
            .assertTextEquals("preferred")

        // Linked items: total count, first 10 rows, archived item
        // listed (any-status universe) with the supplier badge
        // variant (negative collapses to Out of Stock).
        composeRule.onNodeWithText("Linked Items (11)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("linkedItem-item-archived").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Archived Widget").assertIsDisplayed()
        composeRule.onNodeWithText("SKU-ARCH").assertIsDisplayed()
        composeRule.onNodeWithTag("linkedItemBadge-item-archived").assertIsDisplayed()
        // Negative collapses to Out (1) plus the eight shown
        // zero-stock widgets; the low widget renders Low Stock.
        composeRule.onAllNodesWithText("Out of Stock").assertCountEquals(9)
        composeRule.onNodeWithTag("linkedItem-item-low").performScrollTo()
        composeRule.onNodeWithText("Low Stock").assertIsDisplayed()
        composeRule.onAllNodesWithTag("linkedItemRow").assertCountEquals(10)

        composeRule.onNodeWithTag("viewAllInCatalogButton").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrueMessage(viewAllClicked)
    }

    private fun assertTrueMessage(value: Boolean) {
        if (!value) throw AssertionError("View all in catalog callback was not invoked")
    }

    @Test
    fun formSheetCreateFlowRendersValidationThenRow() {
        val fake = fakeWith(alpha)
        setContent(fake)

        composeRule.onNodeWithTag("newSupplierButton").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("supplierFormSheet").assertIsDisplayed()
        composeRule.onNodeWithTag("supplierNameField").assertIsDisplayed()

        composeRule.onNodeWithTag("supplierSaveButton").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Name is required").assertIsDisplayed()
        composeRule.onNodeWithTag("supplierFormSheet").assertIsDisplayed()

        composeRule.onNodeWithTag("supplierNameField").performTextInput("Gamma Traders")
        composeRule.onNodeWithTag("supplierSaveButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("supplierFormSheet").assertDoesNotExist()
        composeRule.onNodeWithText("Gamma Traders").assertIsDisplayed()
        composeRule.onNodeWithTag("supplierRow-sup-created-1").assertIsDisplayed()
    }

    @Test
    fun deleteDialogShowsLinkedCountAndDeletes() {
        val fake = fakeWith(alpha)
        fake.linkedBySupplier["sup-alpha"] = listOf(
            stockItem(id = "item-1", supplierId = "sup-alpha"),
            stockItem(id = "item-2", supplierId = "sup-alpha", status = "archived"),
        )
        setContent(fake)

        composeRule.onNodeWithTag("supplierRow-sup-alpha").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("deleteSupplierButton").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Web SupplierDeleteDialog copy with the fresh count (2).
        composeRule.onNodeWithText("Delete alpha Traders?").assertIsDisplayed()
        composeRule.onNodeWithText(
            "This action cannot be undone. 2 items linked to this supplier " +
                "will no longer reference it.",
        ).assertIsDisplayed()

        // Two "Delete" buttons exist (detail action + dialog
        // confirm); the dialog confirm is the last one composed.
        composeRule.onAllNodesWithText("Delete").onLast().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("supplierRow-sup-alpha").assertDoesNotExist()
    }

    // ---------- supplier rider: order history + performance (M16 Task 10) ----------

    @Test
    fun detailShowsOrderHistoryRowsCountFooterAndPerformanceMetrics() {
        val fake = fakeWith(alpha)
        val day = 86_400_000L
        val base = java.time.Instant.parse("2026-01-01T12:00:00Z").toEpochMilli()
        // Same hand-computed fixture as the VM pin: 12 POs, PO/1..PO/3
        // received (leads 2/4/3 -> "3 days", fulfillment 4/5 -> "80.0%",
        // on-time 1/2 -> "50.0%"). PO/12 is newest with a pinned total,
        // expected date, and one active line.
        val newestCreated = base + 12 * day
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
                12 -> riderPo(
                    i, createdAtMillis = created,
                    expectedDeliveryDateIso = "2026-02-01",
                    totalCostPaise = 123_456L,
                    lines = listOf(riderLine("x12", "po-12", 1_000, 0)),
                )
                else -> riderPo(
                    i, createdAtMillis = created,
                    lines = listOf(riderLine("x$i", "po-$i", 1_000, 0)),
                )
            }
        }
        fake.purchaseOrdersBySupplier["sup-alpha"] = orders
        setContent(fake)

        composeRule.onNodeWithTag("supplierRow-sup-alpha").performClick()
        composeRule.waitForIdle()

        // Order History (web SupplierOrderHistory parity): header count,
        // latest row first, rows not tappable, footer past 10.
        composeRule.onNodeWithText("Order History (12)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("supplierOrderHistoryRow-po-12")
            .performScrollTo().assertIsDisplayed()
        // Rows are not tappable (web parity): no click action semantics.
        val rowNode = composeRule.onNodeWithTag("supplierOrderHistoryRow-po-12")
            .fetchSemanticsNode()
        assertThat(rowNode.config.map { it.key }).doesNotContain(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("supplierOrderHistoryPoNumber-po-12", useUnmergedTree = true)
            .assertTextEquals("PO/12")
        // Badge merges descendants: assert in the merged tree, where the
        // merged node carries the badge text.
        composeRule.onNodeWithTag("supplierOrderHistoryStatus-po-12")
            .assertTextEquals("Submitted")
        composeRule.onNodeWithTag("supplierOrderHistoryItems-po-12", useUnmergedTree = true)
            .assertTextEquals("1 items")
        composeRule.onNodeWithTag("supplierOrderHistoryTotal-po-12", useUnmergedTree = true)
            .assertTextEquals("\u20B91,234.56")
        composeRule.onNodeWithTag("supplierOrderHistoryExpected-po-12", useUnmergedTree = true)
            .assertTextEquals("Expected Feb 1, 2026")
        composeRule.onNodeWithTag("supplierOrderHistoryCreated-po-12", useUnmergedTree = true)
            .assertTextEquals("Created " + formatPurchaseOrderDateMillis(newestCreated))
        // Only the latest 10 render: the two oldest PO numbers are absent.
        composeRule.onNodeWithText("PO/2").assertDoesNotExist()
        composeRule.onNodeWithText("PO/1").assertDoesNotExist()
        composeRule.onNodeWithText("Showing 10 of 12 orders").performScrollTo().assertIsDisplayed()

        // Performance (web SupplierPerformance parity): four metric cards.
        composeRule.onNodeWithText("Performance").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Avg Lead Time").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("supplierPerformanceAvgLeadTime", useUnmergedTree = true)
            .performScrollTo().assertTextEquals("3 days")
        composeRule.onNodeWithText("Fulfillment Accuracy").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("supplierPerformanceFulfillment", useUnmergedTree = true)
            .performScrollTo().assertTextEquals("80.0%")
        composeRule.onNodeWithText("Received Orders").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("supplierPerformanceReceived", useUnmergedTree = true)
            .performScrollTo().assertTextEquals("3")
        composeRule.onNodeWithText("On-Time Delivery").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("supplierPerformanceOnTime", useUnmergedTree = true)
            .performScrollTo().assertTextEquals("50.0%")
    }

    @Test
    fun detailWithTwoReceivedPurchaseOrdersShowsNotEnoughData() {
        val fake = fakeWith(alpha)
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
                expectedDeliveryDateIso = "2026-01-20",
                lines = listOf(riderLine("b", "po-2", 1_000, 0)),
            ),
        )
        setContent(fake)

        composeRule.onNodeWithTag("supplierRow-sup-alpha").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Order History (2)").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("Showing 10 of", substring = true).assertCountEquals(0)
        composeRule.onNodeWithText("Performance").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Not enough data to calculate performance.")
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Avg Lead Time").assertDoesNotExist()
    }

    @Test
    fun detailWithoutPurchaseOrdersShowsNeitherRiderSection() {
        val fake = fakeWith(alpha)
        setContent(fake)

        composeRule.onNodeWithTag("supplierRow-sup-alpha").performClick()
        composeRule.waitForIdle()

        // Linked Items still renders its empty state; the rider sections
        // are wholly absent (web returns null at zero POs - no cards).
        composeRule.onNodeWithText("Linked Items (0)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("supplierLinkedItemsEmpty").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("Order History", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Performance").assertCountEquals(0)
    }
}
