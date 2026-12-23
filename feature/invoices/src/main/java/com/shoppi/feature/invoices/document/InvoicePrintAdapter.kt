package com.shoppi.feature.invoices.document

import android.content.Context
import android.os.CancellationSignal
import android.print.PrintAttributes
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.shoppi.data.documents.CachedPrintAdapter
import java.io.OutputStream

/**
 * Android Print Framework adapter for a saved invoice's A4 PDF
 * (M12 Task 8, spec sections 10-11): job name
 * `Tax Invoice - {invoiceNo}` (web ViewInvoiceModal parity),
 * ISO A4 media with no framework margins (the renderer's own 36pt
 * margins own the page inset). Mirrors the M8 LabelPrintAdapter
 * skeleton: [onLayout]/[onWrite] are thin framework delegations
 * over [buildDocumentInfo]/[writePdfTo] so the device tests can
 * verify page count and PDF output directly (the framework
 * callback constructors are package-private to android.print, so
 * tests cannot subclass them outside that package).
 */
class InvoicePrintAdapter(
    context: Context,
    private val document: InvoiceDocument,
    private val plan: InvoiceLayoutPlan,
) : CachedPrintAdapter(context) {

    init {
        require(plan.pages.isNotEmpty()) { "At least one invoice page is required." }
    }

    /** Document info reported at layout: page count == planned pages. */
    override fun buildDocumentInfo(): PrintDocumentInfo =
        PrintDocumentInfo.Builder(printJobName(document))
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(plan.pages.size)
            .build()

    /**
     * Writes the requested [pageIndices] via
     * [InvoicePdfRenderer.writePdfTo]. Does not close [output];
     * the caller owns the stream.
     */
    override fun writePdfTo(
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal?,
    ) {
        InvoicePdfRenderer.writePdfTo(
            context = appContext,
            document = document,
            plan = plan,
            output = output,
            pageIndices = pageIndices,
            cancellationSignal = cancellationSignal,
        )
    }

    companion object {
        /** Job name shown by the print spooler (web ViewInvoiceModal parity). */
        fun printJobName(document: InvoiceDocument): String =
            "Tax Invoice - ${document.invoiceNo}"

        /** ISO A4 with no framework margins; the PDF renderer owns page insets. */
        fun invoicePrintAttributes(): PrintAttributes =
            PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .build()

        /**
         * Queues a print job for [document]/[plan] via the system
         * PrintManager.
         *
         * @throws IllegalStateException when the device has no print
         * manager — callers must surface this, never a silent no-op
         * (label precedent; Task 9 renders the message card).
         */
        fun printInvoice(context: Context, document: InvoiceDocument, plan: InvoiceLayoutPlan) {
            val printManager = context.getSystemService(PrintManager::class.java)
                ?: throw IllegalStateException("No print manager is available on this device.")
            printManager.print(
                printJobName(document),
                InvoicePrintAdapter(context, document, plan),
                invoicePrintAttributes(),
            )
        }
    }
}
