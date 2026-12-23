package com.shoppi.feature.purchaseorders.document

import android.content.Context
import android.os.CancellationSignal
import android.print.PrintAttributes
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.shoppi.data.documents.CachedPrintAdapter
import java.io.OutputStream

/**
 * Android Print Framework adapter for a purchase order's A4
 * PDF (M16 Task 12; cloned from the M15 DaybookPrintAdapter /
 * M14 StatementPrintAdapter skeleton): job name
 * `Purchase order {poNumber}`, ISO A4 media with no framework
 * margins (the renderer's own 36pt margins own the page
 * inset — never null attributes, M15 T10 correction).
 * [onLayout]/[onWrite] are thin framework delegations over
 * [buildDocumentInfo]/[writePdfTo] so page count, PDF output
 * and the page-range `distinct` resolution stay verifiable
 * directly (the framework callback constructors are
 * package-private to android.print).
 */
class PurchaseOrderPrintAdapter(
    context: Context,
    private val document: PurchaseOrderDocument,
    private val plan: PurchaseOrderPlan,
) : CachedPrintAdapter(context) {

    init {
        require(plan.pages.isNotEmpty()) { "At least one purchase order page is required." }
    }

    /** Document info reported at layout: page count == planned pages. */
    override fun buildDocumentInfo(): PrintDocumentInfo =
        PrintDocumentInfo.Builder(printJobName(document))
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(plan.pages.size)
            .build()

    /**
     * Writes the requested [pageIndices] via
     * [PurchaseOrderPdfRenderer.writePdfTo]. Does not close
     * [output]; the caller owns the stream.
     */
    override fun writePdfTo(
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal?,
    ) {
        PurchaseOrderPdfRenderer.writePdfTo(
            context = appContext,
            document = document,
            plan = plan,
            output = output,
            pageIndices = pageIndices,
            cancellationSignal = cancellationSignal,
        )
    }

    companion object {
        /** Job name shown by the print spooler (`Purchase order {poNumber}`). */
        fun printJobName(document: PurchaseOrderDocument): String =
            "Purchase order ${document.poNumber}"

        /** ISO A4 with no framework margins; the PDF renderer owns page insets. */
        fun purchaseOrderPrintAttributes(): PrintAttributes =
            PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .build()

        /**
         * Queues a print job for [document]/[plan] via the system
         * PrintManager: job name `Purchase order {poNumber}` with
         * ISO A4 + no-margin attributes — locale-default media
         * or margins must never scale or double-inset the fixed
         * A4 geometry the renderer owns (M13-M15 precedent;
         * never null attributes).
         *
         * @throws IllegalStateException when the device has no
         * print manager — callers must surface this, never a
         * silent no-op (M12-M15 precedent; the sheet renders the
         * message card).
         */
        fun printPurchaseOrder(
            context: Context,
            document: PurchaseOrderDocument,
            plan: PurchaseOrderPlan,
        ) {
            val printManager = context.getSystemService(PrintManager::class.java)
                ?: throw IllegalStateException("No print manager is available on this device.")
            printManager.print(
                printJobName(document),
                PurchaseOrderPrintAdapter(context, document, plan),
                purchaseOrderPrintAttributes(),
            )
        }
    }
}
