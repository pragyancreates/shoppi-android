package com.shoppi.app.receipts

import com.shoppi.app.documents.PageGeometryShadow
import com.shoppi.app.documents.assertPdfGeometry
import com.shoppi.feature.receipts.document.ReceiptPdfRenderer

import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.truth.Truth.assertThat
import com.shoppi.designsystem.components.DocumentPreviewPaperTestTag
import com.shoppi.designsystem.components.DocumentPreviewResetTag
import com.shoppi.designsystem.components.ShoppiDocumentResetButton
import com.shoppi.designsystem.components.ShoppiDocumentZoomState
import com.shoppi.designsystem.components.rememberShoppiDocumentZoomState
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.receipts.document.ReceiptAllocationRow
import com.shoppi.feature.receipts.document.ReceiptDocument
import com.shoppi.feature.receipts.document.ReceiptDocumentSheet
import com.shoppi.feature.receipts.document.ReceiptLayoutPlan
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Receipt document Roborazzi baselines (M13 Task 10, spec section
 * 9): the public Compose A5 preview sheet rendered from synthetic
 * [ReceiptDocument] fixtures through the real layout-plan pipeline
 * (no database, no owner-shop data), mirroring
 * [com.shoppi.app.invoices.InvoiceDocumentScreenshotTest] (M12
 * Task 10) — same `:app` Robolectric harness (NATIVE graphics,
 * `captureRoboImage`), same settling, same hosting. Feature
 * modules have no Robolectric, so the baselines live in `:app`.
 *
 * Fixtures reuse the Task 9 device-test shapes
 * (`ReceiptDocumentSheetTest`): a minimal single-page document
 * (Opening balance + one invoice allocation) and the rich
 * 34-allocation document (20 rows on page 1, 14 + signature on
 * page 2), each at phone (w390dp-h844dp) and tablet
 * (w1280dp-h800dp) widths. The sheet is paper-white in both
 * themes, so a single light theme is pinned (M12 precedent).
 *
 * Width caps frame the whole document in the captured window,
 * never a clipped page: minimal follows M12 (phone: the preview
 * screen's 720dp sheet cap, window-limited; tablet: capped at
 * 540dp so the 419.53x595.28pt A5 page ~766dp tall fits the
 * 800dp window). The rich two-page document caps narrower
 * (phone 276dp, tablet 260dp) so both stacked A5 pages plus the
 * sheet's 16dp page spacing fit the window height
 * (2 x pageHeight + 16dp + 32dp host padding <= window height);
 * its type is therefore smaller than the minimal captures by
 * design, trading glyph size for a complete, unclipped document.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp", shadows = [PageGeometryShadow::class])
class ReceiptDocumentScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun minimalPhone() {
        capture(
            document = minimalDocument(),
            expectedPages = 1,
            sheetMaxWidth = 720.dp,
            file = "receipt-document-minimal-phone.png",
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun minimalTablet() {
        capture(
            document = minimalDocument(),
            expectedPages = 1,
            sheetMaxWidth = 540.dp,
            file = "receipt-document-minimal-tablet.png",
        )
    }

    @Test
    fun richPhone() {
        capture(
            document = richDocument(),
            expectedPages = 2,
            sheetMaxWidth = 276.dp,
            file = "receipt-document-rich-phone.png",
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun richTablet() {
        capture(
            document = richDocument(),
            expectedPages = 2,
            sheetMaxWidth = 260.dp,
            file = "receipt-document-rich-tablet.png",
        )
    }

    @Test
    fun largeZoomRemainsResettableAfterResizeWithMultiplePages() {
        val document = richDocument()
        val plan = ReceiptLayoutPlan.calculate(document)
        val paneWidth = mutableStateOf(328.dp)
        lateinit var zoomState: ShoppiDocumentZoomState
        compose.setContent {
            ShoppiTheme(darkTheme = true) {
                zoomState = rememberShoppiDocumentZoomState()
                Column(Modifier.widthIn(max = paneWidth.value).fillMaxWidth()) {
                    ShoppiDocumentResetButton(zoomState)
                    Box(Modifier.verticalScroll(rememberScrollState())) {
                        ReceiptDocumentSheet(
                            document = document,
                            plan = plan,
                            zoomState = zoomState,
                            showResetChrome = false,
                        )
                    }
                }
            }
        }

        compose.onNodeWithTag(DocumentPreviewResetTag).assertDoesNotExist()
        compose.runOnIdle { zoomState.applyZoom(0.01f) }
        compose.runOnIdle { assertThat(zoomState.zoom).isEqualTo(1f) }
        compose.runOnIdle {
            zoomState.applyZoom(20f)
            paneWidth.value = 260.dp
        }
        compose.onAllNodesWithTag(DocumentPreviewResetTag).fetchSemanticsNodes().let {
            assertThat(it).hasSize(1)
        }
        compose.runOnIdle { assertThat(zoomState.zoom).isEqualTo(4f) }
        compose.onNodeWithTag(DocumentPreviewResetTag).assertIsDisplayed().performClick()
        compose.runOnIdle { assertThat(zoomState.zoom).isEqualTo(1f) }
        compose.onNodeWithTag(DocumentPreviewResetTag).assertDoesNotExist()
        compose.onNodeWithTag(DocumentPreviewPaperTestTag).assertExists()
        compose.onNodeWithTag("receiptDocumentPage-2").assertExists()
    }

    private fun capture(
        document: ReceiptDocument,
        expectedPages: Int,
        sheetMaxWidth: Dp,
        file: String,
    ) {
        val plan = ReceiptLayoutPlan.calculate(document)
        // The baselines frame the whole document; an unexpected
        // page count would push pages outside the captured window.
        assertThat(plan.pages).hasSize(expectedPages)
        assertPdfGeometry(expectedPages, 420, 595) { context, output, indices ->
            ReceiptPdfRenderer.writePdfTo(context, document, plan, output, indices)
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
                        ReceiptDocumentSheet(document = document, plan = plan)
                    }
                }
            }
        }
        settle()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("receiptDocumentPage-1").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("receiptDocumentPage-1").assertIsDisplayed()
        if (expectedPages == 2) {
            // Later pages have canonical semantics bounds. The capture checks framing.
            compose.onNodeWithTag("receiptDocumentPage-2").assertExists()
        }
        compose.onNodeWithTag("receiptDocumentAmount").assertExists()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/" + file)
    }

    private fun settle() {
        // InvoiceDocumentScreenshotTest precedent: flush
        // main-dispatcher work and enter animations before
        // asserting/capturing.
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    /** Task 9 `baselineDocument` shape, parameterized only by the
     * allocation rows and their matching amount in words. */
    private fun document(
        allocations: List<ReceiptAllocationRow>,
        amountInWords: String,
    ) = ReceiptDocument(
        companyName = "Test Store",
        companyAddressRows = listOf("1 Main St"),
        companyGstin = "18ABCDE1234F1Z5",
        companyPhone = null,
        companyEmail = null,
        customerName = "Asha Traders",
        customerPhone = "9800000001",
        receiptNo = "RCPT/20261213/001",
        dateLabel = "13-Dec-26",
        amountPaise = allocations.sumOf { it.amountPaise },
        amountInWords = amountInWords,
        paymentMode = "Cash",
        note = null,
        allocations = allocations,
        appliedTotalPaise = allocations.sumOf { it.amountPaise },
    )

    /**
     * Minimal single-page fixture: the Task 9 two-row shape
     * (Opening balance + one invoice, Rs500 each = Rs1,000). The
     * device fixture's hardcoded three-hundred-forty words belong
     * to the 34-row fixture below, so this baseline carries the
     * words matching its own amount.
     */
    private fun minimalDocument() = document(
        allocations = listOf(
            ReceiptAllocationRow("Opening balance", 50_000L),
            ReceiptAllocationRow("INV/2026/001", 50_000L),
        ),
        amountInWords = "INR One Thousand Only",
    )

    /**
     * Rich fixture: the Task 9 34-allocation multi-page shape
     * (34 x Rs10 = Rs340; 20 rows page 1, 14 + signature page 2).
     */
    private fun richDocument() = document(
        allocations = (1..34).map {
            ReceiptAllocationRow("INV/2026/${it.toString().padStart(3, '0')}", 1_000L)
        },
        amountInWords = "INR Three Hundred Forty Only",
    )
}
