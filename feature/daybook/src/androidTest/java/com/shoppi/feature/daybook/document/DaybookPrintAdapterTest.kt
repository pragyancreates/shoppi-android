package com.shoppi.feature.daybook.document

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.model.daybook.DaybookEntry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate

/**
 * DaybookPrintAdapter device tests (M15 Task 10 fix round 1;
 * mirror of M14 StatementPrintAdapterTest): job name `Daybook -
 * {periodLabel}`, ISO A4 with no framework margins (the renderer
 * owns the 36pt insets — locale-default media/margins must never
 * scale or double-inset the fixed A4 geometry), the testable core
 * ([DaybookPrintAdapter.buildDocumentInfo] /
 * [DaybookPrintAdapter.writePdfTo]) and the page-range `distinct`
 * resolution. Fixture: 35 short builder rows, planned to 2 pages
 * per the Task 9 pagination goldens (34 rows page 1, final row +
 * totals page 2).
 */
@RunWith(AndroidJUnit4::class)
class DaybookPrintAdapterTest {

    private fun twoPageDocumentAndPlan(): Pair<DaybookDocument, DaybookPlan> {
        val entries = List(35) { index ->
            DaybookEntry(
                id = "v-${index + 1}",
                companyId = "company-1",
                dateIso = "2026-12-14",
                voucherType = "Sales",
                voucherNumber = "INV/2026/${index + 1}",
                partyName = "Asha Traders",
                particulars = "Tax Invoice",
                totalAmountPaise = 118_000L,
                storedPaymentMode = null,
                source = "app",
                tallyGuid = null,
                invoiceId = null,
                receiptId = null,
            )
        }
        val document = DaybookDocumentBuilder.build(
            companyName = "Test Store",
            companyAddressLines = listOf("1 Main St"),
            companyGstin = "18ABCDE1234F1Z5",
            companyPhone = null,
            entries = entries,
            fromIso = "2026-12-01",
            toIso = "2026-12-14",
            today = LocalDate.of(2026, 12, 14),
        )
        val plan = DaybookLayoutPlan.plan(document)
        assertThat(plan.pages).hasSize(2)
        return document to plan
    }

    @Test
    fun buildDocumentInfoReportsDaybookPeriodNameContentTypeAndPlanPageCount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = twoPageDocumentAndPlan()
        val info = DaybookPrintAdapter(context, document, plan).buildDocumentInfo()
        assertThat(info.name).isEqualTo("Daybook - 2026-12-01 to 2026-12-14")
        assertThat(info.contentType).isEqualTo(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
        assertThat(info.pageCount).isEqualTo(plan.pages.size)
    }

    @Test
    fun printAttributesUseIsoA4WithNoMargins() {
        val attributes = DaybookPrintAdapter.daybookPrintAttributes()
        assertThat(attributes.mediaSize).isEqualTo(PrintAttributes.MediaSize.ISO_A4)
        assertThat(attributes.minMargins).isEqualTo(PrintAttributes.Margins.NO_MARGINS)
    }

    @Test
    fun writePdfToAllPagesProducesPdfHeaderAndPlanPageCount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = twoPageDocumentAndPlan()
        val adapter = DaybookPrintAdapter(context, document, plan)
        val file = File.createTempFile("shoppi-daybook-print", ".pdf", context.cacheDir)
        try {
            FileOutputStream(file).use { output ->
                adapter.writePdfTo(output, plan.pages.indices.toList())
            }
            assertThat(file.readBytes().take(4).toByteArray().decodeToString())
                .isEqualTo("%PDF")
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    assertThat(renderer.pageCount).isEqualTo(plan.pages.size)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun resolvePageIndicesDistinctsOverlappingRangesAndClamps() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (document, plan) = twoPageDocumentAndPlan()
        val adapter = DaybookPrintAdapter(context, document, plan)

        // Overlapping ranges over the 2-page plan: pages requested
        // by two ranges must appear exactly once.
        assertThat(
            adapter.resolvePageIndices(arrayOf(PageRange(0, 1), PageRange(1, 1))),
        ).containsExactly(0, 1).inOrder()
        // ALL_PAGES and empty both mean the whole plan.
        assertThat(adapter.resolvePageIndices(arrayOf(PageRange.ALL_PAGES)))
            .containsExactly(0, 1).inOrder()
        assertThat(adapter.resolvePageIndices(emptyArray()))
            .containsExactly(0, 1).inOrder()
        // Out-of-range ends clamp to the plan's last index (1).
        assertThat(adapter.resolvePageIndices(arrayOf(PageRange(1, 9))))
            .containsExactly(1).inOrder()
        // A range clamping to nothing falls back to the whole plan.
        assertThat(adapter.resolvePageIndices(arrayOf(PageRange(5, 9))))
            .containsExactly(0, 1).inOrder()
    }
}
