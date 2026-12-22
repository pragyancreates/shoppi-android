package com.shoppi.app.documents

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.shoppi.feature.daybook.document.*
import com.shoppi.feature.invoices.document.*
import com.shoppi.feature.ledgers.document.*
import com.shoppi.feature.purchaseorders.document.*
import com.shoppi.feature.receipts.document.*
import java.io.File
import java.io.OutputStream
import java.util.TimeZone
import org.junit.Test

class DocumentRasterTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dir = File(context.filesDir, "qa04")

    @Test fun captureDocuments() {
        val zone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
            check(dir.deleteRecursively() && dir.mkdirs())
            captureFixtures()
        } finally {
            TimeZone.setDefault(zone)
        }
    }

    private fun captureFixtures() {
        val base = InvoiceFixtures().intraDetail()
        val long = base.copy(
            buyer = base.buyer.copy(address = "Market Road, Industrial Estate, ".repeat(4) + "Kolkata"),
            lines = List(30) { i ->
                base.lines[i % 3].copy(
                    id = "line-$i", position = i + 1,
                    description = "Installation and extended warranty\n" + "Service package ".repeat(4),
                )
            },
            invoice = base.invoice.copy(grandTotalPaise = 9_439_950L, balanceDuePaise = 9_039_950L),
            taxableSubtotalPaise = 8_000_000L, cgstTotalPaise = 720_000L, sgstTotalPaise = 720_000L,
        )
        listOf(base, long).forEachIndexed { i, detail ->
            val doc = buildInvoiceDocument(detail)
            val plan = planInvoicePages(doc)
            check(if (i == 0) plan.pages.size == 1 else plan.pages.size > 1)
            capture("invoice-$i", plan.pages.size) { out, pages ->
                InvoicePdfRenderer.writePdfTo(context, doc, plan, out, pages)
            }
        }
        with(ReceiptFixtures()) {
            listOf(minimalDocument(), richDocument().copy(customerName = "Asha Traders and Industrial Supplies Private Limited"))
                .forEachIndexed { i, doc ->
                    val plan = ReceiptLayoutPlan.calculate(doc)
                    capture("receipt-$i", i + 1, 420, 595) { out, pages ->
                        ReceiptPdfRenderer.writePdfTo(context, doc, plan, out, pages)
                    }
                }
        }
        with(StatementFixtures()) {
            listOf(minimalDocument(), richDocument()).forEachIndexed { i, doc ->
                val plan = planStatementPages(doc)
                capture("statement-$i", 1 + 2 * i) { out, pages ->
                    StatementPdfRenderer.writePdfTo(context, doc, plan, out, pages)
                }
            }
        }
        with(DaybookFixtures()) {
            listOf(minimalDocument(), richDocument()).forEachIndexed { i, doc ->
                val plan = DaybookLayoutPlan.plan(doc)
                capture("daybook-$i", i + 1) { out, pages ->
                    DaybookPdfRenderer.writePdfTo(context, doc, plan, out, pages)
                }
            }
        }
        with(PurchaseOrderFixtures()) {
            listOf(minimalDocument(), richDocument()).forEachIndexed { i, doc ->
                val plan = PurchaseOrderLayoutPlan.compute(doc)
                capture("purchase-$i", i + 1) { out, pages ->
                    PurchaseOrderPdfRenderer.writePdfTo(context, doc, plan, out, pages)
                }
            }
        }
    }

    private fun capture(
        name: String, count: Int, width: Int = 595, height: Int = 842,
        write: (OutputStream, List<Int>) -> Unit,
    ) {
        val pdf = File(dir, "$name.pdf")
        val pages = (0 until count).toList()
        pdf.outputStream().use { write(it, pages) }
        PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
            check(renderer.pageCount == count) { name }
            pages.forEach { index ->
                renderer.openPage(index).use { page ->
                    check(page.width == width && page.height == height) { name }
                    val bitmap = Bitmap.createBitmap(width * 2, height * 2, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        File(dir, "$name-${index + 1}.png").outputStream().use {
                            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        }
    }
}
