package com.shoppi.app.purchaseorders

import com.shoppi.app.documents.PageGeometryShadow
import com.shoppi.app.documents.assertPdfGeometry
import com.shoppi.feature.purchaseorders.document.PurchaseOrderPdfRenderer

import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.purchaseorders.document.PurchaseOrderDocument
import com.shoppi.feature.purchaseorders.document.PurchaseOrderDocumentSheet
import com.shoppi.feature.purchaseorders.document.PurchaseOrderLayoutPlan
import com.shoppi.feature.purchaseorders.document.purchaseOrderDocument
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderStatus
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/**
 * PO document Roborazzi baselines (M16 Task 12 — the ONLY
 * recording task for these baselines): the public Compose A4
 * preview sheet rendered from documents built through the
 * shipped pure pipeline — synthetic [PurchaseOrder] fixtures
 * through the Task 11 builder ([purchaseOrderDocument]) and
 * layout plan ([PurchaseOrderLayoutPlan.compute]) into
 * [PurchaseOrderDocumentSheet] (no database, no owner-shop
 * data) — mirroring `DaybookDocumentScreenshotTest` (M15
 * Task 11) exactly: same `:app` Robolectric harness (NATIVE
 * graphics, `captureRoboImage`), same settling, same hosting.
 * Feature modules have no Robolectric, so the baselines live
 * in `:app`.
 *
 * Fixtures: minimal = 1 line + short notes (1 page); rich = 40
 * lines paginating to 2 pages per the plan (pinned by the
 * expectedPages assert in [capture]): index 1 carries the
 * Rs 1-crore line total (`₹1,00,00,000.00`, 15 chars — the plan
 * budgets it as a 2-line wrap in the fixed 70pt Line Total
 * column, never clipped) while the stored header total
 * (`₹1,00,04,602.00`) exercises the single-line full-width
 * totals contract on the final page; index 5 (page 1) and
 * index 37 (page 2) carry a long item name wrapping to 3
 * lines at the 43-char item cap; index 9 carries a long SKU
 * token wrapping to 2 lines at the 26-char cap. The rich
 * notes contain a blank-line paragraph break: both renderers
 * draw the whitespace-normalized text (Task 11 re-review
 * carry-over), so the captured block is the counted block.
 * Each fixture is captured at phone (w390dp-h844dp) and
 * tablet (w1280dp-h800dp). The sheet is paper-white in both
 * themes, so a single light theme is pinned (M12-M15
 * precedent).
 *
 * Width caps frame the whole document in the captured window,
 * never a clipped page (daybook arithmetic): minimal phone is
 * window-limited by the host's 32dp padding; tablet caps at
 * 540dp so the 841.89pt page at 540dp wide (~763.6dp tall)
 * fits the 800dp window with host padding. The rich two-page
 * document caps narrower (phone 270dp, tablet 260dp) so both
 * stacked A4 pages plus the sheet's 16dp page spacing fit the
 * window height. The expectedPages assert in [capture] pins
 * the 2-page pagination these caps were derived for.
 *
 * Record with `-Proborazzi.test.record=true` (quoted in
 * PowerShell), verify with `:app:verifyRoborazziDebug` or
 * `-Proborazzi.test.verify=true`. Record ONLY in this task.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp", shadows = [PageGeometryShadow::class])
class PurchaseOrderDocumentScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var originalZone: TimeZone

    @Before fun setUp() {
        // Deterministic Created rendering (epoch millis -> local
        // zone) across machines (builder-test precedent).
        originalZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
    }

    @After fun tearDown() {
        TimeZone.setDefault(originalZone)
    }

    @Test
    fun minimalPhone() {
        capture(
            document = minimalDocument(),
            expectedPages = 1,
            sheetMaxWidth = 720.dp,
            file = "purchase-order-document-minimal-phone.png",
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun minimalTablet() {
        capture(
            document = minimalDocument(),
            expectedPages = 1,
            sheetMaxWidth = 540.dp,
            file = "purchase-order-document-minimal-tablet.png",
        )
    }

    @Test
    fun richPhone() {
        capture(
            document = richDocument(),
            expectedPages = 2,
            sheetMaxWidth = 270.dp,
            file = "purchase-order-document-rich-phone.png",
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun richTablet() {
        capture(
            document = richDocument(),
            expectedPages = 2,
            sheetMaxWidth = 260.dp,
            file = "purchase-order-document-rich-tablet.png",
        )
    }

    private fun capture(
        document: PurchaseOrderDocument,
        expectedPages: Int,
        sheetMaxWidth: Dp,
        file: String,
    ) {
        val plan = PurchaseOrderLayoutPlan.compute(document)
        // The baselines frame the whole document; an unexpected
        // page count would push pages outside the captured window.
        assertThat(plan.pages).hasSize(expectedPages)
        assertPdfGeometry(expectedPages, 595, 842) { context, output, indices ->
            PurchaseOrderPdfRenderer.writePdfTo(context, document, plan, output, indices)
        }
        // Every line lands exactly once, in order; the totals
        // block shows on the final page only.
        assertThat(plan.pages.flatMap { it.lineIndexes })
            .containsExactlyElementsIn(document.lines.indices.toList())
            .inOrder()
        assertThat(plan.pages.last().showsTotal).isTrue()
        assertThat(plan.pages.dropLast(1).all { !it.showsTotal }).isTrue()
        compose.setContent {
            ShoppiTheme(darkTheme = false) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(16.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(modifier = Modifier.widthIn(max = sheetMaxWidth)) {
                        PurchaseOrderDocumentSheet(document = document, plan = plan)
                    }
                }
            }
        }
        settle()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("purchaseOrderDocumentPage-1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("purchaseOrderDocumentPage-1").assertIsDisplayed()
        // Later pages have canonical semantics bounds. Check that they are
        // composed and use the capture below to verify their visual framing.
        plan.pages.forEach { page ->
            compose.onNodeWithTag("purchaseOrderDocumentPage-${page.pageNumber}")
                .assertExists()
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/" + file)
    }

    private fun settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    // Fixture shapes mirror PurchaseOrderDocumentBuilderTest
    // (Task 11): synthetic company block, fictional supplier
    // throughout. The builder's generatedDisplay is an explicit
    // fixed string so the captured footer is deterministic.

    private fun company(): CompanyEntity = CompanyEntity(
        id = "company-1",
        name = "Test Store",
        gstin = "18ABCDE1234F1Z5",
        phone = "03340000000",
        email = null,
        addressLine1 = "1 Main St",
        addressLine2 = "Second Line",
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

    private fun poLine(
        id: String,
        itemName: String = "Widget",
        sku: String? = "SKU-1",
        modelNo: String? = null,
        quantityOrderedMilli: Long = 2_000L,
        unitCostPaise: Long = 5_900L,
        lineTotalPaise: Long = 11_800L,
    ): PurchaseOrderLine = PurchaseOrderLine(
        id = id,
        purchaseOrderId = "po-1",
        itemId = "item-1",
        itemName = itemName,
        sku = sku,
        modelNo = modelNo,
        quantityOrderedMilli = quantityOrderedMilli,
        quantityReceivedMilli = 0L,
        unitCostPaise = unitCostPaise,
        lineTotalPaise = lineTotalPaise,
    )

    private fun buildDocument(
        lines: List<PurchaseOrderLine>,
        notes: String?,
        totalCostPaise: Long,
    ): PurchaseOrderDocument {
        val order = PurchaseOrder(
            id = "po-1",
            poNumber = "PO/7",
            supplierId = "supplier-1",
            supplierName = "Asha Suppliers",
            status = PurchaseOrderStatus.SUBMITTED,
            expectedDeliveryDateIso = "2026-12-20",
            notes = notes,
            totalCostPaise = totalCostPaise,
            createdAtMillis = LocalDateTime.of(2026, 12, 14, 12, 0)
                .atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli(),
            updatedAtMillis = 1L,
            receivedAtMillis = null,
            cancelledAtMillis = null,
            items = lines,
            receipts = emptyList(),
        )
        return purchaseOrderDocument(
            detail = order,
            company = company(),
            generatedDisplay = "Dec 14, 2026 1:30 PM",
        )
    }

    /** Minimal single-page fixture: one Widget line + short notes. */
    private fun minimalDocument(): PurchaseOrderDocument {
        val document = buildDocument(
            lines = listOf(poLine(id = "line-1")),
            notes = "Handle with care.",
            totalCostPaise = 11_800L,
        )
        assertThat(document.lines).hasSize(1)
        assertThat(document.totalDisplay).isEqualTo("₹118.00")
        return document
    }

    /**
     * Rich two-page fixture: 40 lines, mostly short single-line
     * cells at Rs 118.00, with wrap/print exercises placed
     * deterministically (see class KDoc): crore line total at
     * index 1, 3-line long item names at indexes 5 and 37
     * (page 1 / page 2), 2-line long SKU token at index 9, and
     * blank-line notes billed whole on the final page after the
     * single-line full-width totals row.
     */
    private fun richDocument(): PurchaseOrderDocument {
        val lines = (0 until RICH_LINE_COUNT).map { index ->
            when (index) {
                CRORE_INDEX -> poLine(
                    id = "line-${index + 1}",
                    itemName = "Premium Widget",
                    sku = "SKU-PREM",
                    quantityOrderedMilli = 100_000L,
                    unitCostPaise = 10_000_000L,
                    lineTotalPaise = ONE_CRORE_PAISE,
                )
                LONG_ITEM_INDEX, LATE_LONG_ITEM_INDEX -> poLine(
                    id = "line-${index + 1}",
                    itemName = LONG_ITEM_NAME,
                )
                LONG_SKU_INDEX -> poLine(
                    id = "line-${index + 1}",
                    sku = LONG_SKU,
                )
                else -> poLine(id = "line-${index + 1}")
            }
        }
        val totalCostPaise = ONE_CRORE_PAISE + 39L * 11_800L
        val document = buildDocument(
            lines = lines,
            notes = RICH_NOTES,
            totalCostPaise = totalCostPaise,
        )
        assertThat(document.lines).hasSize(RICH_LINE_COUNT)
        assertThat(document.lines[CRORE_INDEX].lineTotalDisplay)
            .isEqualTo("₹1,00,00,000.00")
        assertThat(document.lines[LONG_ITEM_INDEX].itemName).isEqualTo(LONG_ITEM_NAME)
        assertThat(document.lines[LATE_LONG_ITEM_INDEX].itemName)
            .isEqualTo(LONG_ITEM_NAME)
        assertThat(document.lines[LONG_SKU_INDEX].skuOrModel).isEqualTo(LONG_SKU)
        // Stored header total verbatim (single-line full width).
        assertThat(document.totalDisplay).isEqualTo("₹1,00,04,602.00")
        return document
    }

    private companion object {
        const val RICH_LINE_COUNT: Int = 40

        /** Rs 1,00,00,000.00 in paise (plan goldens, Task 11 tests). */
        const val ONE_CRORE_PAISE: Long = 1_000_000_000L

        const val CRORE_INDEX: Int = 1
        const val LONG_ITEM_INDEX: Int = 5
        const val LONG_SKU_INDEX: Int = 9
        const val LATE_LONG_ITEM_INDEX: Int = 37

        /** Wraps to 3 lines at the 43-char item cap. */
        const val LONG_ITEM_NAME: String =
            "Mahatma Gandhi Road Wholesale Textiles And General Store " +
                "Private Limited Company"

        /** 34-char single token: hard-chunks to 2 lines at cap 26. */
        val LONG_SKU: String = "SKU-" + "X".repeat(30)

        /** Blank-line break: drawn normalized (2 body lines), as counted. */
        const val RICH_NOTES: String =
            "Delivered to the godown behind the main market road.\n\n" +
                "Call the supplier before dispatch and confirm the " +
                "vehicle number at the gate."
    }
}
