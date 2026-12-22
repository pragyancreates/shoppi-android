package com.shoppi.feature.invoices.editor

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.data.invoice.InvoiceErrorCode
import com.shoppi.data.invoice.InvoiceResult
import com.shoppi.data.invoice.InvoiceSaveInput
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.data.party.CustomerDirectoryRow
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.model.Money
import com.shoppi.model.auth.Role
import com.shoppi.model.search.CustomerMatchKind
import com.shoppi.model.search.SearchableCustomer
import com.shoppi.model.search.rankCustomers
import com.shoppi.scanner.BarcodeDetector
import com.shoppi.scanner.CameraAccessProvider
import com.shoppi.scanner.CameraAccessState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * Invoice editor screen tests (M11 Task 8, spec section 12.2).
 * Rendering runs through the real InvoiceEditorViewModel over
 * fake seams (VM-test precedent); outcomes render in-sheet and
 * the editor never pops on failure.
 */
@RunWith(AndroidJUnit4::class)
class InvoiceEditorScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private class FakeBarcodeDetector : BarcodeDetector {
        val flow = MutableSharedFlow<List<String>>(
            replay = 0,
            extraBufferCapacity = 8,
        )
        override val detections: Flow<List<String>> = flow

        override suspend fun detectBitmap(bitmap: Bitmap): List<String> = listOf("PHOTO-1")

        fun emit(code: String) {
            flow.tryEmit(listOf(code))
        }
    }

    private class FakeSummary(val s: CustomerDebtSummary) : SearchableCustomer {
        override val id: String = s.partyId
        override val name: String = s.name
        override val phone: String? = s.phone
        override val address: String? = s.address
        override val gstin: String? = s.gstin
    }

    private inner class Harness(
        catalogBlocker: CompletableDeferred<Unit>? = null,
        initialCatalog: List<CatalogItemSummary> = emptyList(),
        private val fakeDetector: FakeBarcodeDetector? = null,
    ) {
        val customers = mutableListOf<CustomerDebtSummary>()
        val catalog = initialCatalog.toMutableList()
        val savedInputs = mutableListOf<InvoiceSaveInput>()
        var saveResults = ArrayDeque<InvoiceResult>()
        var keySeq = 0
        val savedInvoiceIds = mutableListOf<String>()
        var backCalls = 0

        val viewModel: InvoiceEditorViewModel = InvoiceEditorViewModel(
            companyId = "company-1",
            role = Role.ADMIN,
            saveInvoice = { _, _, input ->
                savedInputs += input
                if (saveResults.isNotEmpty()) saveResults.removeFirst() else success()
            },
            upsertDraft = { _, _, _ -> "draft-1" },
            rotateDraft = { _, _, _ -> "draft-1" },
            deleteDraft = { },
            catalogItems = { _, _ ->
                catalogBlocker?.await()
                catalog.toList()
            },
            searchCustomers = { _, query ->
                rankCustomers(query, customers.map { FakeSummary(it) }, 20).map { m ->
                    CustomerDirectoryRow(m.customer.s, m.kind == CustomerMatchKind.SIMILAR)
                }
            },
            sellerStateCode = "19",
            sellerState = "West Bengal",
            sellerGstin = "",
            todayProvider = { LocalDate.of(2026, 12, 12) },
            idempotencyKeyProvider = { "key-${++keySeq}" },
        )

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
            cost: Long = 90000, hsn: String? = "8418", gst: Int = 18, tracked: Boolean = true,
        ) = CatalogItemSummary(
            id = id, name = name, modelNo = model, sku = sku, barcode = barcode,
            sellingPricePaise = selling, costPricePaise = cost, hsnSac = hsn,
            gstRatePercent = gst, unit = "Nos", isStockTracked = tracked,
        )

        /** Drives the VM to a saveable state through its public API. */
        fun fillValidInvoice() {
            viewModel.onBuyerNameChange("Walk Buyer")
            viewModel.onBuyerFieldChange(stateCode = "19", stateName = "West Bengal")
            val key = viewModel.uiState.value.lines.first().key
            viewModel.onLineFieldChange(
                key, description = "Manual Widget", quantityText = "1", rateText = "100",
            )
        }

        fun firstLineKey(): String = viewModel.uiState.value.lines.first().key

        fun setContent(widthDp: Int? = null, fontScale: Float = 1f) {
            composeRule.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(density.density, fontScale),
                ) {
                ShoppiTheme {
                    val screen = @Composable {
                        InvoiceEditorScreen(
                            viewModel = viewModel,
                            onSaved = { savedInvoiceIds += it },
                            onBack = { backCalls++ },
                            barcodeDetector = fakeDetector,
                            cameraAccessProvider = if (fakeDetector != null) {
                                CameraAccessProvider { CameraAccessState.GRANTED }
                            } else {
                                null
                            },
                        )
                    }
                    if (widthDp != null) {
                        Box(
                            Modifier
                                .requiredWidth(widthDp.dp)
                                .requiredHeight(900.dp),
                        ) { screen() }
                    } else {
                        screen()
                    }
                }
                }
            }
        }
    }

    @Test
    fun sectionsRenderHeaderCustomerLinesPaymentAndSave() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("editorTitle").assertIsDisplayed()
        composeRule.onNodeWithTag("invoiceNoField").assertIsDisplayed()
        composeRule.onNodeWithTag("buyerNameField").assertIsDisplayed()
        composeRule.onNodeWithTag("lineDescription-" + harness.firstLineKey())
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("addLineButton").assertExists()
        composeRule.onNodeWithTag("payLaterSwitch").assertExists()
        composeRule.onNodeWithTag("saveInvoiceButton").assertIsDisplayed()
        composeRule.onNodeWithTag("stickyTotalsBar").assertIsDisplayed()
    }

    @Test
    fun editorAtFontScale13KeepsKeyControlsVisible() {
        val harness = Harness()
        harness.setContent(fontScale = 1.3f)
        composeRule.waitForIdle()

        // M21 T3 layout assertion at 1.3x font scale (harness capability:
        // the editor has this device compose harness and no Roborazzi
        // baseline, so no new screenshot fixture is minted): key
        // controls compose and stay displayed with no fixed-height
        // clipping (the editor screen declares no .height() at all).
        composeRule.onNodeWithTag("editorTitle").assertIsDisplayed()
        composeRule.onNodeWithTag("invoiceNoField").assertIsDisplayed()
        composeRule.onNodeWithTag("buyerNameField").assertIsDisplayed()
        composeRule.onNodeWithTag("saveInvoiceButton").assertIsDisplayed()
        composeRule.onNodeWithTag("stickyTotalsBar").assertIsDisplayed()
    }

    @Test
    fun customerSuggestionTapFillsBuyerFields() {
        val harness = Harness()
        harness.customers += harness.summary()
        harness.setContent()

        composeRule.onNodeWithTag("buyerNameField").performTextReplacement("Asha")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("customerSuggestion-cust-1").performClick()
        composeRule.waitForIdle()

        assertEquals("cust-1", harness.viewModel.uiState.value.selectedPartyId)
        composeRule.onNodeWithTag("buyerPhoneField")
            .fetchSemanticsNode()
            .let { assertTrue(it != null) }
        assertEquals("9800000001", harness.viewModel.uiState.value.buyerPhone)
    }

    @Test
    fun similarCustomerShowsBanner() {
        val harness = Harness()
        harness.customers += harness.summary(id = "cust-9", name = "Jiban Saha")
        harness.setContent()

        composeRule.onNodeWithTag("buyerNameField").performTextReplacement("Jibon Saha")
        composeRule.waitForIdle()

        // M21 T4: with the editor root imePadding (post-fix) the
        // scroll viewport ends above the keyboard, and typing in
        // the buyer field shows the IME on device — the banner
        // below the field is then below the fold until scrolled
        // (pre-fix it was merely behind the keyboard, which
        // semantics visibility ignores). Scroll it into view,
        // mirroring the lineDescription pattern in this file.
        composeRule.onNodeWithTag("similarCustomerBanner").performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Similar customer found \u2014 select it to avoid a duplicate")
            .assertIsDisplayed()
    }

    @Test
    fun rapidDescriptionEditsShowOnlyLatestCatalogHit() {
        val harness = Harness(initialCatalog = List(1000) {
            CatalogItemSummary(id = "$it", name = "Fan $it", modelNo = "M$it")
        })
        harness.setContent()
        val vm = harness.viewModel
        composeRule.waitUntil(10_000) { vm.uiState.value.catalogLoaded }
        val key = harness.firstLineKey()
        val field = composeRule.onNodeWithTag("lineDescription-$key").performScrollTo()
        for (query in listOf("M", "M9", "M99", "M999")) {
            val start = System.nanoTime()
            field.performTextReplacement(query)
            composeRule.waitForIdle()
            val elapsed = System.nanoTime() - start
            assertEquals(query, vm.uiState.value.lines.first().description)
            android.util.Log.i("InvoiceTiming", "editToIdleNs=$elapsed length=${query.length}")
        }
        composeRule.onNodeWithTag("dropdownSuggestion-$key-999").assertExists()
        composeRule.onNodeWithTag("dropdownSuggestion-$key-990").assertDoesNotExist()
        composeRule.runOnIdle {
            for (query in listOf("M", "M9", "M99", "M999")) {
                val start = System.nanoTime()
                vm.onCatalogSearchChange(query)
                val elapsed = System.nanoTime() - start
                android.util.Log.i("InvoiceTiming", "panelLookupNs=$elapsed length=${query.length}")
            }
            assertEquals("999", vm.uiState.value.catalogSearchSuggestions.single().id)
            vm.onLineModelChange(key, "M998")
        }
        composeRule.onNodeWithTag("dropdownSuggestion-$key-999").assertDoesNotExist()
    }

    @Test
    fun lineSuggestionTapFillsDescriptionAndRate() {
        val harness = Harness(initialCatalog = listOf(CatalogItemSummary(
            id = "item-1", name = "Samsung Fridge", modelNo = "RT28", sku = "SKU1",
            barcode = "BC1", sellingPricePaise = 118000, costPricePaise = 90000,
            hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
        )))
        harness.setContent()
        composeRule.waitForIdle()
        val key = harness.firstLineKey()

        composeRule.waitUntil(timeoutMillis = 10_000) {
            harness.viewModel.uiState.value.catalogLoaded
        }
        composeRule.onNodeWithTag("lineDescription-$key").performScrollTo()
            .performTextReplacement("Samsung")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("dropdownSuggestion-$key-item-1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("dropdownSuggestion-$key-item-1").performScrollTo().performClick()
        composeRule.waitForIdle()

        val line = harness.viewModel.uiState.value.lines.first()
        assertEquals("Samsung Fridge", line.description)
        assertEquals("1180", line.rateText)
    }

    @Test
    fun ambiguitySheetPickFillsLine() {
        val harness = Harness(initialCatalog = listOf(
            CatalogItemSummary(id = "item-1", name = "Samsung Fridge", modelNo = "RT28", sku = "SKU1", barcode = "BC1", sellingPricePaise = 118000, costPricePaise = 90000, hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true),
            CatalogItemSummary(id = "item-2", name = "Samsung Fridge", modelNo = "RT28B", sku = "SKU2", barcode = "BC2", sellingPricePaise = 118000, costPricePaise = 90000, hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true),
        ))
        harness.setContent()
        composeRule.waitForIdle()
        val key = harness.firstLineKey()

        composeRule.onNodeWithTag("lineDescription-$key")
            .performTextReplacement("Samsung Fridge")
        composeRule.waitForIdle()

        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithTag("ambiguityOption-item-2").assertIsDisplayed()
            }.isSuccess
        }
        composeRule.onNodeWithTag("ambiguityOption-item-2").performClick()
        composeRule.waitForIdle()

        val line = harness.viewModel.uiState.value.lines.first()
        assertEquals("RT28B", line.modelNo)
        assertEquals("item-2", line.itemId)
    }

    @Test
    fun serviceFieldsSwapAfterDescriptionBlur() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()
        val key = harness.firstLineKey()

        composeRule.onNodeWithTag("lineDescription-$key")
            .performTextReplacement("Service - Installation")
        // Move focus to the buyer field: description blur commits.
        // M21 T4: scroll it into view first — with the IME up, the
        // imePadded viewport is shorter and the buyer field sits
        // above the fold after the description field was focused.
        composeRule.onNodeWithTag("buyerNameField").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("serviceNote-$key").assertExists()
        composeRule.onAllNodesWithTag("lineModel-$key").fetchSemanticsNodes().isEmpty()
            .let { assertTrue(it) }
        assertEquals("Installation", harness.viewModel.uiState.value.lines.first().serviceNote)
    }

    @Test
    fun serialsCapMessageWhenSerialCountReachesQuantity() {
        val harness = Harness()
        harness.setContent()
        composeRule.waitForIdle()
        val key = harness.firstLineKey()

        composeRule.onNodeWithTag("lineQty-$key").performTextReplacement("2")
        composeRule.onNodeWithTag("serialInput-$key").performTextReplacement("SER1")
        composeRule.onNodeWithTag("serialAddButton-$key").performClick()
        composeRule.onNodeWithTag("serialInput-$key").performTextReplacement("SER2")
        composeRule.onNodeWithTag("serialAddButton-$key").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("serialCapMessage-$key").assertExists()
        assertEquals(
            listOf("SER1", "SER2"),
            harness.viewModel.uiState.value.lines.first().serials,
        )
        // A third serial is capped at the quantity by the VM.
        composeRule.onNodeWithTag("serialInput-$key").performTextReplacement("SER3")
        composeRule.onNodeWithTag("serialAddButton-$key").performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf("SER1", "SER2"),
            harness.viewModel.uiState.value.lines.first().serials,
        )
    }

    @Test
    fun stickyTotalsUpdateOnQuantityChange() {
        val harness = Harness()
        harness.fillValidInvoice()
        harness.setContent()
        composeRule.waitForIdle()
        val key = harness.firstLineKey()

        composeRule.onNodeWithTag("grandTotalText")
            .assertTextEquals(Money(10000L).formatInr())
        composeRule.onNodeWithTag("lineQty-$key").performTextReplacement("2")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("grandTotalText")
            .assertTextEquals(Money(20000L).formatInr())
    }

    @Test
    fun saveFailureRendersInSheetWithoutPopping() {
        val harness = Harness()
        harness.saveResults += InvoiceResult.Error(
            InvoiceErrorCode.VALIDATION, "Month end is closed.",
        )
        harness.fillValidInvoice()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("saveInvoiceButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("failedOutcomeCard").assertIsDisplayed()
        composeRule.onNodeWithText("Month end is closed.").assertIsDisplayed()
        composeRule.onNodeWithTag("saveInvoiceButton").assertIsDisplayed()
        assertTrue(harness.savedInvoiceIds.isEmpty())
        assertEquals(0, harness.backCalls)
    }

    @Test
    fun conflictShowsSaveAsNewAndRetrySucceedsInSheet() {
        val harness = Harness()
        harness.saveResults += InvoiceResult.Error(
            InvoiceErrorCode.CONFLICT, "This invoice was already saved with different details.",
        )
        harness.fillValidInvoice()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("saveInvoiceButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conflictOutcomeCard").assertIsDisplayed()
        composeRule.onNodeWithTag("saveAsNewButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("savedOutcomeCard").assertIsDisplayed()
        assertEquals(2, harness.savedInputs.size)
    }

    @Test
    fun savedOutcomeShowsNegativeAndDuplicateDetailWithPathOnward() {
        val harness = Harness()
        harness.saveResults += harness.success(
            tracked = 1, negative = "Manual Widget went below zero by 1",
            dups = listOf("SER1"), no = "INV-TEST-9",
        )
        harness.fillValidInvoice()
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("saveInvoiceButton").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("savedOutcomeCard").assertIsDisplayed()
        composeRule.onNodeWithText("INV-TEST-9", substring = true).assertExists()
        composeRule.onNodeWithText("SER1", substring = true).assertExists()
        // Still in-sheet until the user chooses the path onward.
        assertTrue(harness.savedInvoiceIds.isEmpty())
        composeRule.onNodeWithTag("viewSavedInvoiceButton").performClick()
        assertEquals(listOf("inv-1"), harness.savedInvoiceIds)
    }

    @Test
    fun codeEntryDisabledUntilCatalogLoaded() {
        val blocker = CompletableDeferred<Unit>()
        val harness = Harness(
            catalogBlocker = blocker,
            initialCatalog = listOf(CatalogItemSummary(
                id = "item-1", name = "Samsung Fridge", modelNo = "RT28", sku = "SKU1",
                barcode = "BC1", sellingPricePaise = 118000, costPricePaise = 90000,
                hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
            )),
        )
        harness.setContent()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("catalogPanelButton").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("codeEntryField").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("codeEntryField").assertIsNotEnabled()

        blocker.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithTag("codeEntryField").assertIsEnabled()
            }.isSuccess
        }
    }
    @Test
    fun tabletWidthShowsRailAndCatalogPanelWithoutStickyBar() {
        val harness = Harness()
        harness.setContent(widthDp = 900)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("catalogPanel").assertExists()
        composeRule.onNodeWithTag("totalsPanel").assertExists()
        composeRule.onNodeWithTag("codeEntryField").assertExists()
        composeRule.onNodeWithTag("catalogSearchField").assertExists()
        assertTrue(
            composeRule.onAllNodesWithTag("stickyTotalsBar").fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithTag("catalogPanelButton").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun phoneWidthShowsStickyBarWithoutRail() {
        val harness = Harness()
        harness.setContent(widthDp = 360)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("stickyTotalsBar").assertExists()
        assertTrue(
            composeRule.onAllNodesWithTag("totalsPanel").fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            composeRule.onAllNodesWithTag("catalogPanel").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun catalogSearchInPhoneSheetAppendsFilledLine() {
        val harness = Harness(initialCatalog = listOf(CatalogItemSummary(
            id = "item-1", name = "Samsung Fridge", modelNo = "RT28", sku = "SKU1",
            barcode = "BC1", sellingPricePaise = 118000, costPricePaise = 90000,
            hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
        )))
        harness.setContent(widthDp = 360)
        composeRule.waitUntil(timeoutMillis = 10_000) {
            harness.viewModel.uiState.value.catalogLoaded
        }

        composeRule.onNodeWithTag("catalogPanelButton").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("catalogSearchField").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("catalogSearchField").performTextReplacement("Samsung")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("catalogSuggestion-item-1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("catalogSuggestion-item-1").performClick()
        composeRule.waitForIdle()

        val lines = harness.viewModel.uiState.value.lines
        assertEquals(2, lines.size)
        assertEquals("Samsung Fridge", lines[1].description)
        assertEquals("1180", lines[1].rateText)
        assertEquals("item-1", lines[1].itemId)
    }

    @Test
    fun catalogSearchInTabletRailAppendsFilledLine() {
        val harness = Harness(initialCatalog = listOf(CatalogItemSummary(
            id = "item-1", name = "Samsung Fridge", modelNo = "RT28", sku = "SKU1",
            barcode = "BC1", sellingPricePaise = 118000, costPricePaise = 90000,
            hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
        )))
        harness.setContent(widthDp = 900)
        composeRule.waitUntil(timeoutMillis = 10_000) {
            harness.viewModel.uiState.value.catalogLoaded
        }

        composeRule.onNodeWithTag("catalogSearchField").performTextReplacement("Samsung")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("catalogSuggestion-item-1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("catalogSuggestion-item-1").performClick()
        composeRule.waitForIdle()

        val lines = harness.viewModel.uiState.value.lines
        assertEquals(2, lines.size)
        assertEquals("Samsung Fridge", lines[1].description)
        assertEquals("1180", lines[1].rateText)
        assertEquals("item-1", lines[1].itemId)
    }

    // ---- M17 serial-scan session wiring (Task 5) ----

    @Test
    fun serialScanUseAsSerialAddsSerialPersistedInViewModel() {
        val fake = FakeBarcodeDetector()
        val harness = Harness(fakeDetector = fake)
        harness.setContent()
        composeRule.waitForIdle()
        val key = harness.firstLineKey()

        composeRule.onNodeWithTag("lineQty-$key").performScrollTo().performTextReplacement("2")
        composeRule.onNodeWithTag("serialScan-$key").performScrollTo().performClick()
        // Sheet opening animation/first composition can take more than one
        // frame on a cold device; wait for the placeholder node before the
        // displayed assertion (same wait pattern as the other scan tests).
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("scannerPreviewPlaceholder")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("scannerPreviewPlaceholder").assertIsDisplayed()

        composeRule.runOnIdle { fake.emit("SN-42") }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("scannerUseAsSerial").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("scannerDetectedValue").assertTextContains("SN-42")
        composeRule.onNodeWithTag("scannerUseAsSerial").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("SN-42"), harness.viewModel.uiState.value.lines.first().serials)

        composeRule.onNodeWithContentDescription("Close").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("scannerSheet").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("serialRemove-$key-0").assertExists()
        composeRule.onNodeWithText("SN-42").assertExists()
    }

    @Test
    fun modelScanUniqueFillsLineAndSheetStaysOpen() {
        val fake = FakeBarcodeDetector()
        val harness = Harness(
            initialCatalog = listOf(CatalogItemSummary(
                id = "item-1", name = "Samsung Fridge", modelNo = "RT28", sku = "SKU1",
                barcode = "BC1", sellingPricePaise = 118000, costPricePaise = 90000,
                hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
            )),
            fakeDetector = fake,
        )
        harness.setContent()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            harness.viewModel.uiState.value.catalogLoaded
        }
        val key = harness.firstLineKey()

        composeRule.onNodeWithTag("lineModelScan-$key").performScrollTo().performClick()
        composeRule.onNodeWithTag("scannerPreviewPlaceholder").assertIsDisplayed()

        composeRule.runOnIdle { fake.emit("RT28") }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("scannerUseAsModel").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("scannerUseAsModel").performClick()
        composeRule.waitForIdle()

        // Sheet stays open (B2) with the inline filled outcome.
        composeRule.onNodeWithTag("scannerSheet").assertExists()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithTag("scannerMessage")
                    .assertTextContains("Model applied. Filled item \"Samsung Fridge\".")
            }.isSuccess
        }

        composeRule.onNodeWithContentDescription("Close").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("scannerSheet").fetchSemanticsNodes().isEmpty()
        }

        val line = harness.viewModel.uiState.value.lines.first()
        assertEquals("item-1", line.itemId)
        assertEquals("Samsung Fridge", line.description)
        assertEquals("1180", line.rateText)
    }

    @Test
    fun modelScanMultipleDefersAmbiguityUntilScannerCloses() {
        val fake = FakeBarcodeDetector()
        val harness = Harness(
            initialCatalog = listOf(
                CatalogItemSummary(
                    id = "item-1", name = "Fridge Alpha", modelNo = "RT28", sku = "SKU1",
                    barcode = "BC1", sellingPricePaise = 118000, costPricePaise = 90000,
                    hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
                ),
                CatalogItemSummary(
                    id = "item-2", name = "Fridge Beta", modelNo = "RT28", sku = "SKU2",
                    barcode = "BC2", sellingPricePaise = 118000, costPricePaise = 90000,
                    hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
                ),
            ),
            fakeDetector = fake,
        )
        harness.setContent()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            harness.viewModel.uiState.value.catalogLoaded
        }
        val key = harness.firstLineKey()

        composeRule.onNodeWithTag("lineModelScan-$key").performScrollTo().performClick()
        composeRule.onNodeWithTag("scannerPreviewPlaceholder").assertIsDisplayed()

        composeRule.runOnIdle { fake.emit("RT28") }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("scannerUseAsModel").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("scannerUseAsModel").performClick()
        composeRule.waitForIdle()

        // Scanner still open; ambiguity picker deferred (B2).
        composeRule.onNodeWithTag("scannerSheet").assertExists()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithTag("scannerMessage")
                    .assertTextContains("Model set. Multiple matching items found.")
            }.isSuccess
        }
        assertTrue(
            composeRule.onAllNodesWithTag("ambiguityOption-item-1")
                .fetchSemanticsNodes().isEmpty(),
        )

        composeRule.onNodeWithContentDescription("Close").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithTag("ambiguityOption-item-2").assertIsDisplayed()
            }.isSuccess
        }
        composeRule.onNodeWithTag("ambiguityOption-item-2").performClick()
        composeRule.waitForIdle()

        val line = harness.viewModel.uiState.value.lines.first()
        assertEquals("item-2", line.itemId)
        assertEquals("Fridge Beta", line.description)
    }

    @Test
    fun serialScanBlankQuantityRefusesSerialButModelStillWorks() {
        val fake = FakeBarcodeDetector()
        val harness = Harness(fakeDetector = fake)
        harness.setContent()
        composeRule.waitForIdle()
        val key = harness.firstLineKey()

        composeRule.onNodeWithTag("lineQty-$key").performScrollTo().performTextReplacement("")
        composeRule.onNodeWithTag("serialScan-$key").performScrollTo().performClick()
        composeRule.onNodeWithTag("scannerPreviewPlaceholder").assertIsDisplayed()

        composeRule.runOnIdle { fake.emit("SN-9") }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("scannerUseAsSerial").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("scannerUseAsSerial").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("scannerMessage")
            .assertTextContains("Enter the quantity for this line before capturing serials.")
        assertEquals(emptyList<String>(), harness.viewModel.uiState.value.lines.first().serials)

        // Use as model remains callable from the same confirm card.
        composeRule.onNodeWithTag("scannerUseAsModel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("scannerMessage")
            .assertTextContains("Model set. No matching item found.")
        assertEquals(emptyList<String>(), harness.viewModel.uiState.value.lines.first().serials)
    }

    // ---- M17 code-entry scan (Task 6) ----

    @Test
    fun codeScanUniqueAppendsFilledLineAndClosesScanner() {
        val fake = FakeBarcodeDetector()
        val harness = Harness(
            initialCatalog = listOf(CatalogItemSummary(
                id = "item-1", name = "Samsung Fridge", modelNo = "RT28", sku = "SKU1",
                barcode = "BC1", sellingPricePaise = 118000, costPricePaise = 90000,
                hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
            )),
            fakeDetector = fake,
        )
        harness.setContent(widthDp = 900)
        composeRule.waitUntil(timeoutMillis = 10_000) {
            harness.viewModel.uiState.value.catalogLoaded
        }

        composeRule.onNodeWithTag("codeScanButton").performScrollTo()
            .assertIsEnabled().performClick()
        composeRule.onNodeWithTag("scannerPreviewPlaceholder").assertIsDisplayed()

        composeRule.runOnIdle { fake.emit("BC1") }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("scannerSheet").fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitForIdle()

        val lines = harness.viewModel.uiState.value.lines
        assertEquals(2, lines.size)
        assertEquals("Samsung Fridge", lines[1].description)
        assertEquals("1180", lines[1].rateText)
        assertEquals("item-1", lines[1].itemId)
    }

    @Test
    fun codeScanAmbiguousShowsAmbiguitySheetAfterScannerCloses() {
        val fake = FakeBarcodeDetector()
        val harness = Harness(
            initialCatalog = listOf(
                CatalogItemSummary(
                    id = "item-1", name = "Fridge Alpha", modelNo = "RT28", sku = "SKU1",
                    barcode = "BCX", sellingPricePaise = 118000, costPricePaise = 90000,
                    hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
                ),
                CatalogItemSummary(
                    id = "item-2", name = "Fridge Beta", modelNo = "RT28B", sku = "SKU2",
                    barcode = "BCX", sellingPricePaise = 118000, costPricePaise = 90000,
                    hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
                ),
            ),
            fakeDetector = fake,
        )
        harness.setContent(widthDp = 900)
        composeRule.waitUntil(timeoutMillis = 10_000) {
            harness.viewModel.uiState.value.catalogLoaded
        }

        composeRule.onNodeWithTag("codeScanButton").performScrollTo().performClick()
        composeRule.onNodeWithTag("scannerPreviewPlaceholder").assertIsDisplayed()

        composeRule.runOnIdle { fake.emit("BCX") }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("scannerSheet").fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithTag("ambiguityOption-item-2").assertIsDisplayed()
            }.isSuccess
        }
        composeRule.onNodeWithTag("ambiguityOption-item-2").performClick()
        composeRule.waitForIdle()

        val lines = harness.viewModel.uiState.value.lines
        assertEquals(2, lines.size)
        assertEquals("item-2", lines[1].itemId)
        assertEquals("Fridge Beta", lines[1].description)
    }

    @Test
    fun codeScanUnknownShowsCodeMessageAndAppendsNothing() {
        val fake = FakeBarcodeDetector()
        val harness = Harness(
            initialCatalog = listOf(CatalogItemSummary(
                id = "item-1", name = "Samsung Fridge", modelNo = "RT28", sku = "SKU1",
                barcode = "BC1", sellingPricePaise = 118000, costPricePaise = 90000,
                hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
            )),
            fakeDetector = fake,
        )
        harness.setContent(widthDp = 900)
        composeRule.waitUntil(timeoutMillis = 10_000) {
            harness.viewModel.uiState.value.catalogLoaded
        }

        composeRule.onNodeWithTag("codeScanButton").performScrollTo().performClick()
        composeRule.onNodeWithTag("scannerPreviewPlaceholder").assertIsDisplayed()

        composeRule.runOnIdle { fake.emit("NOPE-404") }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("scannerSheet").fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("No item found for code \"NOPE-404\".")
                .fetchSemanticsNodes().isNotEmpty()
        }

        assertEquals(1, harness.viewModel.uiState.value.lines.size)
    }

    @Test
    fun codeScanButtonDisabledWhileCatalogLoadingThenEnabledAfterLoad() {
        val blocker = CompletableDeferred<Unit>()
        val harness = Harness(
            catalogBlocker = blocker,
            initialCatalog = listOf(CatalogItemSummary(
                id = "item-1", name = "Samsung Fridge", modelNo = "RT28", sku = "SKU1",
                barcode = "BC1", sellingPricePaise = 118000, costPricePaise = 90000,
                hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
            )),
            fakeDetector = FakeBarcodeDetector(),
        )
        harness.setContent(widthDp = 900)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("codeScanButton").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Scan item code").assertExists()

        blocker.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithTag("codeScanButton").assertIsEnabled()
            }.isSuccess
        }
    }

    // ---- M21 T4 tablet/phone pins (21.4): IME insets + M17 carry ----

    @Test
    fun stickyTotalsBarLiftsAboveImeInset() {
        val harness = Harness()
        harness.setContent(widthDp = 360)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("stickyTotalsBar").assertIsDisplayed()
        val before = composeRule.onNodeWithTag("stickyTotalsBar")
            .fetchSemanticsNode().boundsInRoot.bottom

        val imePx = with(composeRule.density) { 300.dp.roundToPx() }
        composeRule.runOnIdle {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imePx))
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 0, 0, 0))
                .setVisible(WindowInsetsCompat.Type.ime(), true)
                .build()
            ViewCompat.dispatchApplyWindowInsets(
                composeRule.activity.window.decorView, insets,
            )
        }
        composeRule.waitForIdle()

        val after = composeRule.onNodeWithTag("stickyTotalsBar")
            .fetchSemanticsNode().boundsInRoot.bottom
        assertTrue(
            "sticky totals/save bar must lift by the IME height " +
                "(before=$before after=$after imePx=$imePx)",
            after <= before - imePx + 4f,
        )
    }

    @Test
    fun codeScanAmbiguousAtPhoneWidthDefersAmbiguityUntilScannerCloses() {
        // M17 carried item (phase-17.md:124): phone-width invoice
        // code-scan sheet stacking was unpinned (tablet + PO phone
        // stacking exercised). At 360dp the catalog panel lives in a
        // bottom sheet; the scanner sheet must close before the
        // ambiguity sheet appears (sheets never stack, spec B2).
        val fake = FakeBarcodeDetector()
        val harness = Harness(
            initialCatalog = listOf(
                CatalogItemSummary(
                    id = "item-1", name = "Fridge Alpha", modelNo = "RT28", sku = "SKU1",
                    barcode = "BCX", sellingPricePaise = 118000, costPricePaise = 90000,
                    hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
                ),
                CatalogItemSummary(
                    id = "item-2", name = "Fridge Beta", modelNo = "RT28B", sku = "SKU2",
                    barcode = "BCX", sellingPricePaise = 118000, costPricePaise = 90000,
                    hsnSac = "8418", gstRatePercent = 18, unit = "Nos", isStockTracked = true,
                ),
            ),
            fakeDetector = fake,
        )
        harness.setContent(widthDp = 360)
        composeRule.waitUntil(timeoutMillis = 10_000) {
            harness.viewModel.uiState.value.catalogLoaded
        }

        composeRule.onNodeWithTag("catalogPanelButton").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("catalogSearchField").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("codeScanButton").performClick()
        composeRule.onNodeWithTag("scannerPreviewPlaceholder").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithTag("ambiguityOption-item-2")
                .fetchSemanticsNodes().isEmpty(),
        )

        composeRule.runOnIdle { fake.emit("BCX") }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("scannerSheet").fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            runCatching {
                composeRule.onNodeWithTag("ambiguityOption-item-2").assertIsDisplayed()
            }.isSuccess
        }
        composeRule.onNodeWithTag("ambiguityOption-item-2").performClick()
        composeRule.waitForIdle()

        val lines = harness.viewModel.uiState.value.lines
        assertEquals(2, lines.size)
        assertEquals("item-2", lines[1].itemId)
        assertEquals("Fridge Beta", lines[1].description)
    }
}
