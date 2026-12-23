package com.shoppi.feature.receipts.document

import android.content.Context
import android.os.CancellationSignal
import android.print.PrintAttributes
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.shoppi.data.documents.CachedPrintAdapter
import java.io.OutputStream

/**
 * Android Print Framework adapter for a saved receipt's A5 PDF
 * (M13 Task 9, spec sections 9/11; adapted from M12
 * InvoicePrintAdapter): job name `Receipt - {receiptNo}`, ISO A5
 * media with no framework margins (the renderer's own 30pt
 * margins own the page inset). [onLayout]/[onWrite] are thin
 * framework delegations over [buildDocumentInfo]/[writePdfTo]
 * so the device tests can verify page count, PDF output and
 * the page-range `distinct` resolution directly (the framework
 * callback constructors are package-private to android.print).
 */
class ReceiptPrintAdapter(
    context: Context,
    private val document: ReceiptDocument,
    private val plan: ReceiptPlan,
) : CachedPrintAdapter(context) {

    init {
        require(plan.pages.isNotEmpty()) { "At least one receipt page is required." }
    }

    /** Document info reported at layout: page count == planned pages. */
    override fun buildDocumentInfo(): PrintDocumentInfo =
        PrintDocumentInfo.Builder(printJobName(document))
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(plan.pages.size)
            .build()

    /**
     * Writes the requested [pageIndices] via
     * [ReceiptPdfRenderer.writePdfTo]. Does not close [output];
     * the caller owns the stream.
     */
    override fun writePdfTo(
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal?,
    ) {
        ReceiptPdfRenderer.writePdfTo(
            context = appContext,
            document = document,
            plan = plan,
            output = output,
            pageIndices = pageIndices,
            cancellationSignal = cancellationSignal,
        )
    }

    companion object {
        /** Job name shown by the print spooler (spec section 9). */
        fun printJobName(document: ReceiptDocument): String =
            "Receipt - ${document.receiptNo}"

        /** ISO A5 with no framework margins; the PDF renderer owns page insets. */
        fun receiptPrintAttributes(): PrintAttributes =
            PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A5)
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .build()

        /**
         * Queues a print job for [document]/[plan] via the system
         * PrintManager.
         *
         * @throws IllegalStateException when the device has no
         * print manager — callers must surface this, never a
         * silent no-op (M12 precedent; the screen renders the
         * message card).
         */
        fun printReceipt(context: Context, document: ReceiptDocument, plan: ReceiptPlan) {
            val printManager = context.getSystemService(PrintManager::class.java)
                ?: throw IllegalStateException("No print manager is available on this device.")
            printManager.print(
                printJobName(document),
                ReceiptPrintAdapter(context, document, plan),
                receiptPrintAttributes(),
            )
        }
    }
}
