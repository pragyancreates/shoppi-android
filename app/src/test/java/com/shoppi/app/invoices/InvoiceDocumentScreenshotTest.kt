package com.shoppi.app.invoices

import com.shoppi.app.documents.InvoiceFixtures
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
        capture(InvoiceFixtures().intraDetail(), expectedInterState = false, sheetMaxWidth = 720.dp, file = "invoice-document-intra-phone.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun intraTablet() {
        capture(InvoiceFixtures().intraDetail(), expectedInterState = false, sheetMaxWidth = 540.dp, file = "invoice-document-intra-tablet.png")
    }

    @Test
    fun interPhone() {
        capture(InvoiceFixtures().interDetail(), expectedInterState = true, sheetMaxWidth = 720.dp, file = "invoice-document-inter-phone.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun interTablet() {
        capture(InvoiceFixtures().interDetail(), expectedInterState = true, sheetMaxWidth = 540.dp, file = "invoice-document-inter-tablet.png")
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
}
