package com.shoppi.app.ledgers

import com.shoppi.app.documents.StatementFixtures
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
import androidx.compose.ui.test.performScrollToIndex
import com.shoppi.designsystem.components.DocumentPreviewTestTag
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
            document = StatementFixtures().minimalDocument(),
            expectedPages = 1,
            sheetMaxWidth = 720.dp,
            file = "statement-document-minimal-phone.png",
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun minimalTablet() {
        capture(
            document = StatementFixtures().minimalDocument(),
            expectedPages = 1,
            sheetMaxWidth = 540.dp,
            file = "statement-document-minimal-tablet.png",
        )
    }

    @Test
    fun richPhone() {
        capture(
            document = StatementFixtures().richDocument(),
            expectedPages = 3,
            sheetMaxWidth = 180.dp,
            file = "statement-document-rich-phone.png",
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun richTablet() {
        capture(
            document = StatementFixtures().richDocument(),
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
            compose.onNodeWithTag(DocumentPreviewTestTag).performScrollToIndex(page.pageNumber - 1)
            compose.onNodeWithTag("statementDocumentPage-${page.pageNumber}")
                .assertExists()
        }
        // The totals block renders exactly once (final page).
        assertThat(
            compose.onAllNodesWithTag("statementDocumentTotal").fetchSemanticsNodes(),
        ).hasSize(1)
        compose.waitForIdle()
        compose.onNodeWithTag(DocumentPreviewTestTag).performScrollToIndex(0)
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
}
