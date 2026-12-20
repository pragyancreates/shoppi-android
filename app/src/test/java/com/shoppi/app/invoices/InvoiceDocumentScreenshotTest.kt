package com.shoppi.app.invoices

import com.shoppi.app.documents.PageGeometryShadow
import com.shoppi.app.documents.assertPdfGeometry
import com.shoppi.feature.invoices.document.InvoicePdfRenderer

import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.shoppi.data.invoice.InvoiceBuyerInput
import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.invoice.StoredInvoiceLine
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.invoices.document.InvoiceDocumentSheet
import com.shoppi.feature.invoices.document.buildInvoiceDocument
import com.shoppi.feature.invoices.document.planInvoicePages
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Invoice document Roborazzi baselines (M12 Task 10): the public
 * Compose preview sheet rendered from synthetic [InvoiceDetail]
 * fixtures through the real builder + layout-plan pipeline (no
 * database, no owner-shop data). An intra-state fixture (seller
 * bank details, buyer GSTIN/POS, serials, a service line, a
 * discount and a round-off row) and an inter-state (IGST) fixture
 * derived from it, each at phone (w390dp-h844dp) and tablet
 * (w1280dp-h800dp) widths. The sheet is paper-white in both
 * themes, so a single light theme is pinned.
 *
 * Hosting puts the sheet on the app background with 16dp
 * padding (phone: the preview screen's 720dp sheet cap; tablet:
 * capped at 540dp instead): a full-width A4 sheet at tablet
 * width would be ~1810dp tall and clip in the 800dp window, while
 * 540dp (~764dp tall) frames the whole single page.
 * [CatalogScreenshotTest] pattern (runner, NATIVE graphics,
 * settle, captureRoboImage).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp", shadows = [PageGeometryShadow::class])
class InvoiceDocumentScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun intraPhone() {
        capture(intraDetail(), expectedInterState = false, sheetMaxWidth = 720.dp, file = "invoice-document-intra-phone.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun intraTablet() {
        capture(intraDetail(), expectedInterState = false, sheetMaxWidth = 540.dp, file = "invoice-document-intra-tablet.png")
    }

    @Test
    fun interPhone() {
        capture(interDetail(), expectedInterState = true, sheetMaxWidth = 720.dp, file = "invoice-document-inter-phone.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun interTablet() {
        capture(interDetail(), expectedInterState = true, sheetMaxWidth = 540.dp, file = "invoice-document-inter-tablet.png")
    }

    private fun capture(detail: InvoiceDetail, expectedInterState: Boolean, sheetMaxWidth: Dp, file: String) {
        val document = buildInvoiceDocument(detail)
        val plan = planInvoicePages(document)
        assertThat(document.interState).isEqualTo(expectedInterState)
        // The baselines frame one whole A4 page; a second page would
        // push the summary sheet outside the captured window.
        assertThat(plan.pages).hasSize(1)
        assertPdfGeometry(1, 595, 842) { context, output, indices ->
            InvoicePdfRenderer.writePdfTo(context, document, plan, output, indices)
        }
        compose.setContent {
            ShoppiTheme(darkTheme = false) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(16.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(modifier = Modifier.widthIn(max = sheetMaxWidth).fillMaxWidth()) {
                        InvoiceDocumentSheet(document = document, plan = plan)
                    }
                }
            }
        }
        settle()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("documentPage-1").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("documentPage-1").assertIsDisplayed()
        compose.onNodeWithTag("documentGrandTotal").assertExists()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/" + file)
    }

    private fun settle() {
        // CatalogScreenshotTest precedent: flush main-dispatcher
        // work and enter animations before asserting/capturing.
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    /**
     * Intra-state fixture (West Bengal seller and buyer): three
     * 18%-GST lines -- a refrigerator with model/serials/HSN, a
     * discounted washing machine (10%) and an installation service
     * line -- with bank details, round-off -0.50, grand total
     * taxable 800,000 + CGST/SGST 72,000 each - 50 round-off
     * = 943,950 paise. Amounts are sized so every mono rate /
     * amount label stays on one line in these baselines at Geist
     * Mono's measured 0.600em advance (rate labels <= 8 chars,
     * grand label <= 10 chars including the rupee prefix). Wider
     * labels wrap inside their row in both renderers
     * (post-Task-7) instead of overflowing or clipping, so the
     * modest amounts here keep single-line baseline cells; they
     * are not a width limit.
     * Shape mirrors InvoiceDocumentBuilderTest.
     */
    private fun intraDetail() = InvoiceDetail(
        invoice = InvoiceListRow(
            id = "inv-101",
            invoiceNo = "INV-2026-101",
            invoiceDateIso = "2026-12-10",
            buyerName = "Asha Traders",
            grandTotalPaise = 943_950L,
            amountPaidPaise = 400_000L,
            balanceDuePaise = 543_950L,
            paymentStatus = PaymentStatus.PARTIAL,
        ),
        buyer = InvoiceBuyerInput(
            name = "Asha Traders",
            phone = "9800011122",
            address = "12 MG Road, Kolkata",
            gstin = "19AAECA5678F1Z9",
            stateName = "West Bengal",
            stateCode = "19",
            placeOfSupplyName = "West Bengal",
            placeOfSupplyCode = "19",
        ),
        paymentTerms = "Cash / UPI",
        taxableSubtotalPaise = 800_000L,
        cgstTotalPaise = 72_000L,
        sgstTotalPaise = 72_000L,
        igstTotalPaise = 0L,
        roundOffPaise = -50L,
        partyId = "cust-1",
        sellerName = "Sharma Electronics",
        sellerGstin = "19AAKCS1234F1Z5",
        sellerAddressLines = listOf("42 Park Street", "Near New Market", "Kolkata", "West Bengal", "700016"),
        sellerStateName = "West Bengal",
        sellerCity = "Kolkata",
        sellerStateCode = "19",
        sellerPincode = "700016",
        sellerPhone = "03322223333",
        sellerEmail = "user9@example.com",
        sellerBankName = "HDFC Bank",
        sellerBankAccountHolder = "Ramesh Sharma",
        sellerBankAccountNumber = "50100234567890",
        sellerBankBranch = "Park Street",
        sellerBankIfsc = "HDFC0000002",
        lines = listOf(
            storedLine(
                id = "stored-1",
                position = 1,
                description = "Samsung Double Door Refrigerator",
                modelNo = "RT28T5021S8",
                hsnSac = "8418",
                quantityMilli = 1_000L,
                rateInclusivePaise = 649_000L,
                taxableAmountPaise = 550_000L,
                cgst = 49_500L,
                sgst = 49_500L,
                lineTotalPaise = 649_000L,
                serials = listOf("SER1001", "SER1002"),
            ),
            storedLine(
                id = "stored-2",
                position = 2,
                description = "LG Front Load Washing Machine",
                modelNo = "FHM1408ANW",
                hsnSac = "8450",
                quantityMilli = 2_000L,
                discountBps = 1_000,
                rateInclusivePaise = 118_000L,
                taxableAmountPaise = 200_000L,
                cgst = 18_000L,
                sgst = 18_000L,
                lineTotalPaise = 236_000L,
                serials = listOf("LG2026A001"),
            ),
            storedLine(
                id = "stored-3",
                position = 3,
                description = "Installation and Demo Service",
                modelNo = null,
                hsnSac = "9983",
                quantityMilli = 1_000L,
                rateInclusivePaise = 59_000L,
                taxableAmountPaise = 50_000L,
                cgst = 4_500L,
                sgst = 4_500L,
                lineTotalPaise = 59_000L,
                serials = emptyList(),
                isStockTracked = false,
                serviceNote = "Installation included",
            ),
        ),
    )

    /**
     * Inter-state (IGST) variant of [intraDetail]: same lines and
     * totals with CGST/SGST folded into IGST per line, and a
     * Maharashtra buyer (state and place of supply 27) against the
     * West Bengal seller.
     */
    private fun interDetail(): InvoiceDetail {
        val intra = intraDetail()
        return intra.copy(
            invoice = intra.invoice.copy(
                id = "inv-102",
                invoiceNo = "INV-2026-102",
                invoiceDateIso = "2026-12-11",
                buyerName = "Deccan Home Appliances",
            ),
            buyer = intra.buyer.copy(
                name = "Deccan Home Appliances",
                phone = "9820011122",
                address = "45 FC Road, Pune",
                gstin = "27AAKCA5678F1Z9",
                stateName = "Maharashtra",
                stateCode = "27",
                placeOfSupplyName = "Maharashtra",
                placeOfSupplyCode = "27",
            ),
            cgstTotalPaise = 0L,
            sgstTotalPaise = 0L,
            igstTotalPaise = 144_000L,
            lines = intra.lines.map { line ->
                line.copy(
                    cgstAmountPaise = 0L,
                    sgstAmountPaise = 0L,
                    igstAmountPaise = line.cgstAmountPaise + line.sgstAmountPaise,
                )
            },
        )
    }

    private fun storedLine(
        id: String,
        position: Int,
        description: String,
        modelNo: String?,
        hsnSac: String?,
        quantityMilli: Long,
        rateInclusivePaise: Long,
        discountBps: Int = 0,
        taxableAmountPaise: Long,
        cgst: Long,
        sgst: Long,
        lineTotalPaise: Long,
        serials: List<String>,
        isStockTracked: Boolean = true,
        serviceNote: String? = null,
    ) = StoredInvoiceLine(
        id = id,
        position = position,
        itemId = "item-$position",
        description = description,
        modelNo = modelNo,
        hsnSac = hsnSac,
        quantityMilli = quantityMilli,
        unit = "Nos",
        rateInclusivePaise = rateInclusivePaise,
        gstRatePercent = 18,
        discountBps = discountBps,
        taxableAmountPaise = taxableAmountPaise,
        cgstAmountPaise = cgst,
        sgstAmountPaise = sgst,
        igstAmountPaise = 0L,
        lineTotalPaise = lineTotalPaise,
        serials = serials,
        isStockTracked = isStockTracked,
        serviceNote = serviceNote,
    )
}
