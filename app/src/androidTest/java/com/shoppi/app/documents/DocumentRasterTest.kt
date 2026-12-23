package com.shoppi.app.documents

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.shoppi.designsystem.components.DocumentPreviewTestTag
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.daybook.document.*
import com.shoppi.feature.invoices.document.*
import com.shoppi.feature.ledgers.document.*
import com.shoppi.feature.purchaseorders.document.*
import com.shoppi.feature.receipts.document.*
import java.io.File
import java.io.OutputStream
import java.util.TimeZone
import org.junit.Test
import org.junit.Rule
import kotlin.math.roundToInt

class DocumentRasterTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var sheet by mutableStateOf<(@Composable () -> Unit)?>(null)
    private val legacy get() = InstrumentationRegistry.getArguments().getString("legacy") == "true"
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dir = File(context.filesDir, "qa04")

    @Test fun captureDocuments() {
        val zone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
            check(dir.deleteRecursively() && dir.mkdirs())
            compose.setContent {
                ShoppiTheme(darkTheme = false) {
                    val content = sheet
                    key(content) {
                        if (legacy) Column(Modifier.verticalScroll(rememberScrollState())) { content?.invoke() }
                        else content?.invoke()
                    }
                }
            }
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
            val print = InvoicePrintAdapter(context, doc, plan)
            preview("invoice-$i", "documentPage", print.buildDocumentInfo().pageCount,
                { InvoiceDocumentSheet(doc, plan) }, { out, pages -> print.writePdfTo(out, pages) })
            capture("invoice-$i", plan.pages.size) { out, pages ->
                InvoicePdfRenderer.writePdfTo(context, doc, plan, out, pages)
            }
        }
        with(ReceiptFixtures()) {
            listOf(minimalDocument(), richDocument().copy(customerName = "Asha Traders and Industrial Supplies Private Limited"))
                .forEachIndexed { i, doc ->
                    val plan = ReceiptLayoutPlan.calculate(doc)
                    val print = ReceiptPrintAdapter(context, doc, plan)
                    preview("receipt-$i", "receiptDocumentPage", print.buildDocumentInfo().pageCount,
                        { ReceiptDocumentSheet(doc, plan) }, { out, pages -> print.writePdfTo(out, pages) })
                    capture("receipt-$i", i + 1, 420, 595) { out, pages ->
                        ReceiptPdfRenderer.writePdfTo(context, doc, plan, out, pages)
                    }
                }
        }
        with(StatementFixtures()) {
            listOf(minimalDocument(), richDocument()).forEachIndexed { i, doc ->
                val plan = planStatementPages(doc)
                val print = StatementPrintAdapter(context, doc, plan)
                preview("statement-$i", "statementDocumentPage", print.buildDocumentInfo().pageCount,
                    { StatementDocumentSheet(doc, plan) }, { out, pages -> print.writePdfTo(out, pages) })
                capture("statement-$i", 1 + 2 * i) { out, pages ->
                    StatementPdfRenderer.writePdfTo(context, doc, plan, out, pages)
                }
            }
        }
        with(DaybookFixtures()) {
            listOf(minimalDocument(), richDocument()).forEachIndexed { i, doc ->
                val plan = DaybookLayoutPlan.plan(doc)
                val print = DaybookPrintAdapter(context, doc, plan)
                preview("daybook-$i", "daybookDocumentPage", print.buildDocumentInfo().pageCount,
                    { DaybookDocumentSheet(doc, plan) }, { out, pages -> print.writePdfTo(out, pages) })
                capture("daybook-$i", i + 1) { out, pages ->
                    DaybookPdfRenderer.writePdfTo(context, doc, plan, out, pages)
                }
            }
        }
        with(PurchaseOrderFixtures()) {
            listOf(minimalDocument(), richDocument()).forEachIndexed { i, doc ->
                val plan = PurchaseOrderLayoutPlan.compute(doc)
                val print = PurchaseOrderPrintAdapter(context, doc, plan)
                preview("purchase-$i", "purchaseOrderDocumentPage", print.buildDocumentInfo().pageCount,
                    { PurchaseOrderDocumentSheet(doc, plan) }, { out, pages -> print.writePdfTo(out, pages) })
                capture("purchase-$i", i + 1) { out, pages ->
                    PurchaseOrderPdfRenderer.writePdfTo(context, doc, plan, out, pages)
                }
            }
        }
    }

    private fun preview(
        name: String, tag: String, count: Int, content: @Composable () -> Unit,
        print: (OutputStream, List<Int>) -> Unit,
    ) {
        compose.runOnIdle { sheet = content }
        repeat(count) { index ->
            val page = hasTestTag("$tag-${index + 1}")
            if (!legacy) {
                compose.onNodeWithTag(DocumentPreviewTestTag).performScrollToIndex(index)
                compose.onNode(page).assertIsDisplayed()
            }
            val paper = compose.onNode(page).fetchSemanticsNode()
            val nodes = compose.onAllNodes(hasAnyAncestor(page) and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
                .fetchSemanticsNodes()
            check(nodes.isNotEmpty()) { "$name $index" }
            File(dir, "$name-${index + 1}.txt").printWriter().use { log ->
                log.println(paper.size)
                for (node in nodes) {
                    val p = node.positionInRoot - paper.positionInRoot
                    log.println("${p.x.roundToInt()} ${p.y.roundToInt()} ${node.size} ${node.config.getOrNull(SemanticsProperties.Text)}")
                }
            }
        }
        if (name.startsWith("receipt")) capture("print-$name", count, 420, 595, print)
        else capture("print-$name", count, write = print)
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
