package com.shoppi.app.daybook

import com.shoppi.app.documents.PageGeometryShadow
import com.shoppi.app.documents.assertPdfGeometry
import com.shoppi.feature.daybook.document.DaybookPdfRenderer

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
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.daybook.document.DaybookDocument
import com.shoppi.feature.daybook.document.DaybookDocumentBuilder
import com.shoppi.feature.daybook.document.DaybookDocumentSheet
import com.shoppi.feature.daybook.document.DaybookLayoutPlan
import com.shoppi.model.Money
import com.shoppi.model.daybook.DaybookEntry
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Daybook document Roborazzi baselines (M15 Task 11): the public
 * Compose A4 preview sheet rendered from documents built through
 * the shipped pure pipeline — synthetic [DaybookEntry] fixtures
 * through the Task 9 builder ([DaybookDocumentBuilder.build]) and
 * the Task 9 layout plan ([DaybookLayoutPlan.plan]) into
 * [DaybookDocumentSheet] (no database, no owner-shop data) —
 * mirroring `StatementDocumentScreenshotTest` (M14 Task 10)
 * exactly: same `:app` Robolectric harness (NATIVE graphics,
 * `captureRoboImage`), same settling, same hosting. Feature
 * modules have no Robolectric, so the baselines live in `:app`.
 *
 * Fixtures: minimal = 1 Sales row + totals (1 page); rich = 44
 * mixed Sales/Receipt/Purchase rows, paginating to 2 pages per
 * the plan (pinned by the expectedPages assert in [capture]):
 * the second row carries the Rs 1-crore money cell
 * (`₹1,00,00,000.00`, 1_000_000_000 paise — a 15-char token the
 * plan budgets as a 2-line wrap in the fixed 70pt money column,
 * never clipped), a long party name and a long particulars text
 * exercise wrap on page 1, and a second pair exercises it again
 * on the continuation page; the indivisible totals block renders
 * on the final page only. Each fixture is captured at phone
 * (w390dp-h844dp) and tablet (w1280dp-h800dp). The sheet is
 * paper-white in both themes, so a single light theme is pinned
 * (M12-M14 precedent).
 *
 * Width caps frame the whole document in the captured window,
 * never a clipped page. A4 is 595.28x841.89pt (height/width
 * 1.4142): minimal follows M13/M14 (phone: window-limited by the
 * host's 32dp padding; tablet: capped at 540dp so the 841.89pt
 * page at 540dp wide ~763.6dp tall fits the 800dp window with the
 * host padding). The rich two-page document caps narrower
 * (phone 270dp, tablet 260dp) so both stacked A4 pages plus the
 * sheet's 16dp page spacing fit the window height (2 x pageHeight
 * + 16dp + 32dp host padding <= window height: phone
 * 2x381.8+48 = 811.7 <= 844; tablet 2x367.7+48 = 783.4 <= 800);
 * its type is therefore smaller than the minimal captures by
 * design, trading glyph size for a complete, unclipped document.
 * The expectedPages assert in [capture] pins the 2-page
 * pagination these caps were derived for, so a future pagination
 * change fails there instead of silently clipping a page.
 *
 * Record with `-Proborazzi.test.record=true` (quoted in
 * PowerShell), verify with `:app:verifyRoborazziDebug` or
 * `-Proborazzi.test.verify=true`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp", shadows = [PageGeometryShadow::class])
class DaybookDocumentScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun minimalPhone() {
        capture(
            document = minimalDocument(),
            expectedPages = 1,
            sheetMaxWidth = 720.dp,
            file = "daybook-document-minimal-phone.png",
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun minimalTablet() {
        capture(
            document = minimalDocument(),
            expectedPages = 1,
            sheetMaxWidth = 540.dp,
            file = "daybook-document-minimal-tablet.png",
        )
    }

    @Test
    fun richPhone() {
        capture(
            document = richDocument(),
            expectedPages = 2,
            sheetMaxWidth = 270.dp,
            file = "daybook-document-rich-phone.png",
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun richTablet() {
        capture(
            document = richDocument(),
            expectedPages = 2,
            sheetMaxWidth = 260.dp,
            file = "daybook-document-rich-tablet.png",
        )
    }

    private fun capture(
        document: DaybookDocument,
        expectedPages: Int,
        sheetMaxWidth: Dp,
        file: String,
    ) {
        val plan = DaybookLayoutPlan.plan(document)
        // The baselines frame the whole document; an unexpected
        // page count would push pages outside the captured window.
        assertThat(plan.pages).hasSize(expectedPages)
        assertPdfGeometry(expectedPages, 595, 842) { context, output, indices ->
            DaybookPdfRenderer.writePdfTo(context, document, plan, output, indices)
        }
        // Every entry lands exactly once, in order; the totals
        // block shows on the final page only.
        assertThat(plan.pages.flatMap { it.entryIndexes })
            .containsExactlyElementsIn(document.entries.indices.toList())
            .inOrder()
        assertThat(plan.pages.last().showsTotals).isTrue()
        assertThat(plan.pages.dropLast(1).all { !it.showsTotals }).isTrue()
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
                        DaybookDocumentSheet(document = document, plan = plan)
                    }
                }
            }
        }
        settle()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("daybookDocumentPage-1").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("daybookDocumentPage-1").assertIsDisplayed()
        // Later pages have canonical semantics bounds. Check that they are
        // composed and use the capture below to verify their visual framing.
        plan.pages.forEach { page ->
            compose.onNodeWithTag("daybookDocumentPage-${page.pageNumber}")
                .assertExists()
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/" + file)
    }

    private fun settle() {
        // StatementDocumentScreenshotTest precedent: flush
        // main-dispatcher work and enter animations before
        // asserting/capturing.
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    // Fixture shapes mirror DaybookDocumentBuilderTest (Task 9):
    // synthetic company block, fictional parties throughout. The
    // builder's `today` is an explicit fixed date so the captured
    // generated-date label is deterministic.

    private fun buildDocument(entries: List<DaybookEntry>): DaybookDocument =
        DaybookDocumentBuilder.build(
            companyName = "Test Store",
            companyAddressLines = listOf("1 Main St", "Second Line", "Third Line"),
            companyGstin = "18ABCDE1234F1Z5",
            companyPhone = "03340000000",
            entries = entries,
            fromIso = "2026-12-01",
            toIso = "2026-12-14",
            today = LocalDate.of(2026, 12, 14),
        )

    private fun entry(
        id: String,
        dateIso: String = "2026-12-01",
        voucherType: String = "Sales",
        voucherNumber: String = "INV/2026/001",
        partyName: String = "Asha Traders",
        particulars: String = "Tax invoice for goods",
        totalAmountPaise: Long = 118_000L,
    ): DaybookEntry = DaybookEntry(
        id = id,
        companyId = "company-1",
        dateIso = dateIso,
        voucherType = voucherType,
        voucherNumber = voucherNumber,
        partyName = partyName,
        particulars = particulars,
        totalAmountPaise = totalAmountPaise,
        storedPaymentMode = null,
        source = "app",
        tallyGuid = null,
        invoiceId = null,
        receiptId = null,
    )

    /** Minimal single-page fixture: one Sales row (Rs 1,180.00 debit). */
    private fun minimalDocument(): DaybookDocument {
        val document = buildDocument(entries = listOf(entry(id = "v-1")))
        assertThat(document.entries).hasSize(1)
        assertThat(document.entries[0].voucherType).isEqualTo("Sales")
        assertThat(document.entries[0].debitPaise).isEqualTo(118_000L)
        assertThat(document.entries[0].creditPaise).isNull()
        assertThat(document.totals.voucherCount).isEqualTo(1)
        return document
    }

    /**
     * Rich two-page fixture: 44 rows cycling Sales/Receipt/
     * Purchase (Sales = debit side; Receipt/Purchase = credit),
     * mostly short single-line cells at Rs 420.00 + Rs 11.50 per
     * row index, with wrap/print exercises placed deterministically:
     *
     * - index 1 (second row, forced Sales): the Rs 1-crore cell
     *   (1_000_000_000 paise, `₹1,00,00,000.00`, 15 chars) the plan
     *   budgets as 2 lines in the 70pt money column;
     * - index 5: [LONG_PARTY] (57 chars, 3 lines at the 20-char
     *   party cap);
     * - index 9: [LONG_PARTICULARS] (5 lines at the 24-char
     *   particulars cap);
     * - index 37: [LATE_LONG_PARTICULARS] (5 lines) and index 41:
     *   [LATE_LONG_PARTY] (2 lines), repeating the wrap exercise
     *   on the continuation page.
     *
     * With the plan's 1-line row height of 18.45pt (2/3/5-line
     * rows at 28.85/39.25/60.05pt) against the first page's
     * 633.89pt rows capacity (148pt top to 781.89pt bottom), the
     * volume paginates to 2 pages with the totals whole on the
     * final page; the expectedPages assert in capture() pins
     * that count.
     */
    private fun richDocument(): DaybookDocument {
        val parties = listOf(
            "Asha Traders",
            "Rohan Stores",
            "Priya General Store",
            "Kunal Electronics",
            "Meera Textiles",
            "Arjun Hardware",
            "Divya Traders",
            "Sana Provision Store",
        )
        val entries = (0 until RICH_ENTRY_COUNT).map { index ->
            val type = when {
                index == CRORE_INDEX -> "Sales"
                index % 3 == 0 -> "Sales"
                index % 3 == 1 -> "Receipt"
                else -> "Purchase"
            }
            val voucherNumber = when (type) {
                "Sales" -> "INV/2026/${(index + 1).toString().padStart(3, '0')}"
                "Receipt" -> "RCPT/2026/${(index + 1).toString().padStart(3, '0')}"
                else -> "PUR/2026/${(index + 1).toString().padStart(3, '0')}"
            }
            entry(
                id = "v-${index + 1}",
                dateIso = "2026-12-${((index % 14) + 1).toString().padStart(2, '0')}",
                voucherType = type,
                voucherNumber = voucherNumber,
                partyName = when (index) {
                    LONG_PARTY_INDEX -> LONG_PARTY
                    LATE_LONG_PARTY_INDEX -> LATE_LONG_PARTY
                    else -> parties[index % parties.size]
                },
                particulars = when (index) {
                    LONG_PARTICULARS_INDEX -> LONG_PARTICULARS
                    LATE_LONG_PARTICULARS_INDEX -> LATE_LONG_PARTICULARS
                    else -> when (type) {
                        "Sales" -> "Tax invoice for goods"
                        "Receipt" -> if (index % 2 == 0) {
                            "Payment received via UPI"
                        } else {
                            "Payment received in cash"
                        }
                        else -> "Purchase of stock items"
                    }
                },
                totalAmountPaise = if (index == CRORE_INDEX) {
                    ONE_CRORE_PAISE
                } else {
                    42_000L + index * 1_150L
                },
            )
        }
        val document = buildDocument(entries = entries)
        assertThat(Money(ONE_CRORE_PAISE).formatInr()).isEqualTo("₹1,00,00,000.00")
        assertThat(document.entries).hasSize(RICH_ENTRY_COUNT)
        assertThat(document.entries.any { it.voucherType == "Sales" }).isTrue()
        assertThat(document.entries.any { it.voucherType == "Receipt" }).isTrue()
        assertThat(document.entries.any { it.voucherType == "Purchase" }).isTrue()
        assertThat(document.entries[CRORE_INDEX].voucherType).isEqualTo("Sales")
        assertThat(document.entries[CRORE_INDEX].debitPaise).isEqualTo(ONE_CRORE_PAISE)
        assertThat(document.entries[LONG_PARTY_INDEX].partyName).isEqualTo(LONG_PARTY)
        assertThat(document.entries[LATE_LONG_PARTY_INDEX].partyName).isEqualTo(LATE_LONG_PARTY)
        assertThat(document.entries[LONG_PARTICULARS_INDEX].particulars)
            .isEqualTo(LONG_PARTICULARS)
        assertThat(document.entries[LATE_LONG_PARTICULARS_INDEX].particulars)
            .isEqualTo(LATE_LONG_PARTICULARS)
        assertThat(document.totals.voucherCount).isEqualTo(RICH_ENTRY_COUNT)
        return document
    }

    private companion object {
        const val RICH_ENTRY_COUNT: Int = 44

        /** Rs 1,00,00,000.00 in paise (plan goldens, DaybookLayoutPlanTest). */
        const val ONE_CRORE_PAISE: Long = 1_000_000_000L

        const val CRORE_INDEX: Int = 1
        const val LONG_PARTY_INDEX: Int = 5
        const val LONG_PARTICULARS_INDEX: Int = 9
        const val LATE_LONG_PARTICULARS_INDEX: Int = 37
        const val LATE_LONG_PARTY_INDEX: Int = 41

        /** 57 chars: wraps to 3 lines at the 20-char party cap. */
        const val LONG_PARTY: String =
            "Mahatma Gandhi Road Wholesale Textiles And General Store"

        /** 2 lines at the 20-char party cap. */
        const val LATE_LONG_PARTY: String = "Asha Traders And Sons Private Limited"

        /** 5 lines at the 24-char particulars cap. */
        const val LONG_PARTICULARS: String =
            "Tax Invoice INV/2026/024 issued to the party for goods " +
                "supplied during the month against purchase order"

        /** 5 lines at the 24-char particulars cap. */
        const val LATE_LONG_PARTICULARS: String =
            "Payment received for the invoice issued against supply " +
                "of goods during December month via bank transfer"
    }
}
