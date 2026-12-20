package com.shoppi.app.ledgers

import com.shoppi.app.documents.PageGeometryShadow
import com.shoppi.app.documents.assertPdfGeometry
import com.shoppi.feature.ledgers.document.StatementPdfRenderer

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
import com.shoppi.data.ledger.StatementAllocationSource
import com.shoppi.data.ledger.StatementData
import com.shoppi.data.ledger.StatementInvoiceSource
import com.shoppi.data.ledger.StatementReceiptSource
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.ledgers.document.StatementCompanyHeader
import com.shoppi.feature.ledgers.document.StatementDocument
import com.shoppi.feature.ledgers.document.StatementDocumentSheet
import com.shoppi.feature.ledgers.document.buildStatement
import com.shoppi.feature.ledgers.document.planStatementPages
import com.shoppi.model.receipt.DebtKind
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Statement document Roborazzi baselines (M14 Task 10, spec
 * section 11/Dv10): the public Compose A4 preview sheet rendered
 * from documents built through the shipped pure pipeline —
 * synthetic [StatementData] fixtures through the Task 6 builder
 * ([buildStatement]) and the Task 7 layout plan
 * ([planStatementPages]) into [StatementDocumentSheet] (no
 * database, no owner-shop data) — mirroring
 * [com.shoppi.app.receipts.ReceiptDocumentScreenshotTest] (M13
 * Task 10) exactly: same `:app` Robolectric harness (NATIVE
 * graphics, `captureRoboImage`), same settling, same hosting.
 * Feature modules have no Robolectric, so the baselines live in
 * `:app`.
 *
 * Fixtures: minimal = opening-only statement (1 page, no invoices
 * table, no payments); rich = opening + 60 invoices (one carrying
 * a 64-char invoice number that must wrap, never truncate) + 6
 * informational payments, paginating to 3 pages (the plan's
 * rounding allowance + stacked-footer reserve): the payments
 * section starts on page 2 and continues on page 3 under a
 * repeated header, with the whole totals block on the final
 * page, each at
 * phone (w390dp-h844dp) and tablet (w1280dp-h800dp) widths. The
 * sheet is paper-white in both themes, so a single light theme is
 * pinned (M12/M13 precedent).
 *
 * Width caps frame the whole document in the captured window,
 * never a clipped page. A4 is 595.28x841.89pt (height/width
 * 1.4142): minimal follows M13 (phone: the preview screen's 720dp
 * sheet cap, window-limited; tablet: capped at 540dp so the
 * 841.89pt page at 540dp wide ~763.6dp tall fits the 800dp window
 * with the host's 32dp padding). The rich three-page document caps
 * narrower (phone 180dp, tablet 168dp) so all three stacked A4
 * pages plus the sheet's 16dp page spacing fit the window height
 * (3 x pageHeight + 2 x 16dp + 32dp host padding <= window
 * height; the plan-size assert in capture() pins the 3-page
 * pagination these caps were derived for, so a future pagination
 * change fails there instead of silently clipping a page);
 * its type is therefore smaller than the minimal captures by
 * design, trading glyph size for a complete, unclipped document.
 *
 * Record with `-Proborazzi.test.record=true` (quoted in
 * PowerShell), verify with `:app:verifyRoborazziDebug`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp", shadows = [PageGeometryShadow::class])
class StatementDocumentScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun minimalPhone() {
        capture(
            document = minimalDocument(),
            expectedPages = 1,
            sheetMaxWidth = 720.dp,
            file = "statement-document-minimal-phone.png",
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun minimalTablet() {
        capture(
            document = minimalDocument(),
            expectedPages = 1,
            sheetMaxWidth = 540.dp,
            file = "statement-document-minimal-tablet.png",
        )
    }

    @Test
    fun richPhone() {
        capture(
            document = richDocument(),
            expectedPages = 3,
            sheetMaxWidth = 180.dp,
            file = "statement-document-rich-phone.png",
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun richTablet() {
        capture(
            document = richDocument(),
            expectedPages = 3,
            sheetMaxWidth = 168.dp,
            file = "statement-document-rich-tablet.png",
        )
    }

    private fun capture(
        document: StatementDocument,
        expectedPages: Int,
        sheetMaxWidth: Dp,
        file: String,
    ) {
        val plan = planStatementPages(document)
        // The baselines frame the whole document; an unexpected
        // page count would push pages outside the captured window.
        assertThat(plan).hasSize(expectedPages)
        assertPdfGeometry(expectedPages, 595, 842) { context, output, indices ->
            StatementPdfRenderer.writePdfTo(context, document, plan, output, indices)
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
                        StatementDocumentSheet(document = document, plan = plan)
                    }
                }
            }
        }
        settle()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("statementDocumentPage-1").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("statementDocumentPage-1").assertIsDisplayed()
        // Later pages have canonical semantics bounds. Check that they are
        // composed and use the capture below to verify their visual framing.
        plan.forEach { page ->
            compose.onNodeWithTag("statementDocumentPage-${page.pageNumber}")
                .assertExists()
        }
        // The totals block renders exactly once (final page).
        assertThat(
            compose.onAllNodesWithTag("statementDocumentTotal").fetchSemanticsNodes(),
        ).hasSize(1)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/" + file)
    }

    private fun settle() {
        // ReceiptDocumentScreenshotTest precedent: flush
        // main-dispatcher work and enter animations before
        // asserting/capturing.
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    // Fixture shapes mirror StatementDocumentBuilderTest (Task 6)
    // and StatementLayoutPlanTest (Task 7): synthetic company and
    // customer blocks, fictional throughout.

    private fun companyHeader() = StatementCompanyHeader(
        name = "Test Store",
        addressLines = listOf("1 Main St", "Second Line", "Third Line"),
        gstin = "19ABCDE1234F1Z5",
        phone = "03340000000",
        email = "store@example.com",
    )

    private fun statementData(
        openingDuePaise: Long = 0L,
        openingDateIso: String? = null,
        openingNote: String? = null,
        totalDebtPaise: Long = 0L,
        invoices: List<StatementInvoiceSource> = emptyList(),
        receipts: List<StatementReceiptSource> = emptyList(),
    ) = StatementData(
        partyId = "cust-1",
        name = "Asha Traders",
        phone = "9800000001",
        email = "asha@example.com",
        address = "12 MG Road\nNear Park",
        city = "Guwahati",
        state = "Assam",
        stateCode = "18",
        gstin = "18ABCDE1234F1Z5",
        openingDuePaise = openingDuePaise,
        openingDateIso = openingDateIso,
        openingNote = openingNote,
        totalDebtPaise = totalDebtPaise,
        invoices = invoices,
        receipts = receipts,
    )

    private fun invoiceSource(
        id: String,
        invoiceNo: String,
        dateIso: String,
        grandTotalPaise: Long,
        paidPaise: Long,
    ) = StatementInvoiceSource(
        id = id,
        invoiceNo = invoiceNo,
        dateIso = dateIso,
        grandTotalPaise = grandTotalPaise,
        paidPaise = paidPaise,
    )

    private fun receiptSource(
        id: String,
        receiptNo: String,
        dateIso: String,
        paymentMode: String,
        allocations: List<StatementAllocationSource>,
    ) = StatementReceiptSource(
        id = id,
        receiptNo = receiptNo,
        dateIso = dateIso,
        paymentMode = paymentMode,
        allocations = allocations,
    )

    private fun openingAlloc(amountPaise: Long) =
        StatementAllocationSource(DebtKind.OPENING, null, null, amountPaise)

    private fun invoiceAlloc(invoiceId: String?, invoiceNo: String?, amountPaise: Long) =
        StatementAllocationSource(DebtKind.INVOICE, invoiceId, invoiceNo, amountPaise)

    /**
     * Minimal single-page fixture: opening-only statement (Rs
     * 1,250.00 due, no invoices, no payments) — the builder-test
     * `openingOnly` shape minus its informational payment, so the
     * invoices table and the payments section are both absent and
     * only the opening strip + totals/words render.
     */
    private fun minimalDocument(): StatementDocument {
        val document = buildStatement(
            data = statementData(
                openingDuePaise = 125_000L,
                openingDateIso = "2026-01-01",
                openingNote = "Brought forward",
                totalDebtPaise = 125_000L,
            ),
            company = companyHeader(),
            asOfIso = AS_OF_ISO,
        )
        assertThat(document.opening).isNotNull()
        assertThat(document.invoices).isEmpty()
        assertThat(document.payments).isEmpty()
        assertThat(document.adjustmentPaise).isEqualTo(0L)
        return document
    }

    /**
     * Rich three-page fixture: opening Rs 600.00 + 60 open invoices
     * (59 at Rs 900.00 due; one at Rs 1,000.00 due carrying the
     * 64-char [LONG_INVOICE_NO], which the plan budgets as a
     * 3-line wrap-counted row) + 6 informational receipts (the
     * first applied to the opening balance and the long-number
     * invoice, so its applied-to cell wraps too). Itemized dues
     * sum to the authoritative total (5,470,000 paise), so the
     * adjustment row stays hidden; under the current plan
     * (per-block rounding allowance + 40.7pt stacked-footer
     * reserve) this volume paginates to 3 pages — payments start
     * on page 2 and continue on page 3 under a repeated header,
     * with the whole totals block on the final page; the
     * expectedPages assert in capture() pins that count.
     */
    private fun richDocument(): StatementDocument {
        val normalInvoices = (1..59).map { i ->
            invoiceSource(
                id = "inv-$i",
                invoiceNo = "INV/2026/${i.toString().padStart(3, '0')}",
                dateIso = "2026-12-01",
                grandTotalPaise = 100_000L,
                paidPaise = 10_000L,
            )
        }
        val longInvoice = invoiceSource(
            id = "inv-long",
            invoiceNo = LONG_INVOICE_NO,
            dateIso = "2026-12-01",
            grandTotalPaise = 150_000L,
            paidPaise = 50_000L,
        )
        val receipts = listOf(
            receiptSource(
                id = "rcpt-1",
                receiptNo = "RCPT/2026/001",
                dateIso = "2026-12-05",
                paymentMode = "UPI",
                allocations = listOf(
                    openingAlloc(10_000L),
                    invoiceAlloc("inv-long", LONG_INVOICE_NO, 5_000L),
                    invoiceAlloc("inv-1", "INV/2026/001", 2_500L),
                ),
            ),
            receiptSource(
                id = "rcpt-2",
                receiptNo = "RCPT/2026/002",
                dateIso = "2026-12-06",
                paymentMode = "Cash",
                allocations = listOf(invoiceAlloc("inv-2", "INV/2026/002", 5_000L)),
            ),
            receiptSource(
                id = "rcpt-3",
                receiptNo = "RCPT/2026/003",
                dateIso = "2026-12-07",
                paymentMode = "Bank Transfer",
                allocations = listOf(invoiceAlloc("inv-3", "INV/2026/003", 5_000L)),
            ),
            receiptSource(
                id = "rcpt-4",
                receiptNo = "RCPT/2026/004",
                dateIso = "2026-12-08",
                paymentMode = "UPI",
                allocations = listOf(invoiceAlloc("inv-4", "INV/2026/004", 5_000L)),
            ),
            receiptSource(
                id = "rcpt-5",
                receiptNo = "RCPT/2026/005",
                dateIso = "2026-12-09",
                paymentMode = "Cash",
                allocations = listOf(invoiceAlloc("inv-5", "INV/2026/005", 5_000L)),
            ),
            receiptSource(
                id = "rcpt-6",
                receiptNo = "RCPT/2026/006",
                dateIso = "2026-12-10",
                paymentMode = "UPI",
                allocations = listOf(invoiceAlloc("inv-6", "INV/2026/006", 5_000L)),
            ),
        )
        val document = buildStatement(
            data = statementData(
                openingDuePaise = 60_000L,
                openingDateIso = "2026-04-01",
                openingNote = "Opening from notebook",
                // 60_000 opening + 100_000 long due + 59 x 90_000.
                totalDebtPaise = 5_470_000L,
                invoices = normalInvoices + longInvoice,
                receipts = receipts,
            ),
            company = companyHeader(),
            asOfIso = AS_OF_ISO,
        )
        assertThat(LONG_INVOICE_NO).hasLength(64)
        assertThat(document.opening).isNotNull()
        assertThat(document.invoices).hasSize(60)
        assertThat(document.invoices.map { it.invoiceNo }).contains(LONG_INVOICE_NO)
        assertThat(document.payments).hasSize(6)
        assertThat(document.adjustmentPaise).isEqualTo(0L)
        return document
    }

    private companion object {
        const val AS_OF_ISO = "2026-12-13"

        /** Single-token 64-char invoice number (9 + 52 + 3): at the
         * 150pt invoice-no column cap (31 chars) it hard-chunks to
         * 3 lines in both the plan budget and the sheet layout. */
        val LONG_INVOICE_NO: String = "INV/2026/" + "0".repeat(52) + "001"
    }
}
