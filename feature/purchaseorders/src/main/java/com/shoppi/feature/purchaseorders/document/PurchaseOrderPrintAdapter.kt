package com.shoppi.feature.purchaseorders.document

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import java.io.FileOutputStream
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
) : PrintDocumentAdapter() {

    // Renderer needs a Context for Geist fonts; keep the
    // application context so a transient Activity context passed
    // by a caller is never retained by the print job.
    private val appContext: Context = context.applicationContext

    init {
        require(plan.pages.isNotEmpty()) { "At least one purchase order page is required." }
    }

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes?,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        if (cancellationSignal?.isCanceled == true) {
            callback.onLayoutCancelled()
            return
        }
        callback.onLayoutFinished(buildDocumentInfo(), newAttributes != oldAttributes)
    }

    override fun onWrite(
        pages: Array<PageRange>,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback,
    ) {
        try {
            cancellationSignal?.throwIfCanceled()
            val indices = resolvePageIndices(pages)
            // The framework owns destination's fd: wrap it only to
            // write and flush; never close the stream (that would
            // close the fd the print spooler still expects to read
            // and close itself).
            val output = FileOutputStream(destination.fileDescriptor)
            writePdfTo(output, indices, cancellationSignal)
            callback.onWriteFinished(pages)
        } catch (e: OperationCanceledException) {
            callback.onWriteCancelled()
        } catch (e: Exception) {
            callback.onWriteFailed(e.message)
        }
    }

    /** Document info reported at layout: page count == planned pages. */
    fun buildDocumentInfo(): PrintDocumentInfo =
        PrintDocumentInfo.Builder(printJobName(document))
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(plan.pages.size)
            .build()

    /**
     * Writes the requested [pageIndices] via
     * [PurchaseOrderPdfRenderer.writePdfTo]. Does not close
     * [output]; the caller owns the stream.
     */
    fun writePdfTo(
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal? = null,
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

    /**
     * Resolves spooler [pages] to renderer indexes: ALL_PAGES or
     * empty means the whole plan; ranges clamp to the plan and
     * `distinct` drops duplicates from overlapping ranges so no
     * PDF page is emitted twice (M12-M15 precedent). A range set
     * clamping to nothing falls back to the whole plan.
     */
    internal fun resolvePageIndices(pages: Array<PageRange>): List<Int> {
        val allPages = plan.pages.indices.toList()
        if (pages.isEmpty() || pages.any { it == PageRange.ALL_PAGES }) {
            return allPages
        }
        val resolved = pages.flatMap { range ->
            (maxOf(range.start, 0)..minOf(range.end, plan.pages.lastIndex)).toList()
        }.distinct()
        return resolved.ifEmpty { allPages }
    }

    override fun onFinish() {
        // Nothing to release: each write builds and closes its document.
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
