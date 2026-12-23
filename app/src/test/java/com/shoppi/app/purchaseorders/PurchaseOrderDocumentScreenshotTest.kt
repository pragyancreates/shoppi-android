package com.shoppi.app.purchaseorders

import com.shoppi.app.documents.PurchaseOrderFixtures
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
import androidx.compose.ui.test.performScrollToIndex
import com.shoppi.designsystem.components.DocumentPreviewTestTag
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
            document = PurchaseOrderFixtures().minimalDocument(),
            expectedPages = 1,
            sheetMaxWidth = 720.dp,
            file = "purchase-order-document-minimal-phone.png",
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun minimalTablet() {
        capture(
            document = PurchaseOrderFixtures().minimalDocument(),
            expectedPages = 1,
            sheetMaxWidth = 540.dp,
            file = "purchase-order-document-minimal-tablet.png",
        )
    }

    @Test
    fun richPhone() {
        capture(
            document = PurchaseOrderFixtures().richDocument(),
            expectedPages = 2,
            sheetMaxWidth = 270.dp,
            file = "purchase-order-document-rich-phone.png",
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun richTablet() {
        capture(
            document = PurchaseOrderFixtures().richDocument(),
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
            compose.onNodeWithTag(DocumentPreviewTestTag).performScrollToIndex(page.pageNumber - 1)
            compose.onNodeWithTag("purchaseOrderDocumentPage-${page.pageNumber}")
                .assertExists()
        }
        compose.waitForIdle()
        compose.onNodeWithTag(DocumentPreviewTestTag).performScrollToIndex(0)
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
}
