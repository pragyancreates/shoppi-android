package com.shoppi.feature.invoices.document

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
) : PrintDocumentAdapter() {

    // Renderer needs a Context for Geist fonts; keep the
    // application context so a transient Activity context passed
    // by a caller is never retained by the print job.
    private val appContext: Context = context.applicationContext

    init {
        require(plan.pages.isNotEmpty()) { "At least one invoice page is required." }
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
            // The framework owns destination's fd: wrap it only to write
            // and flush; never close the stream (that would close the fd
            // the print spooler still expects to read and close itself).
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
     * [InvoicePdfRenderer.writePdfTo]. Does not close [output];
     * the caller owns the stream.
     */
    fun writePdfTo(
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal? = null,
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

    private fun resolvePageIndices(pages: Array<PageRange>): List<Int> {
        val allPages = plan.pages.indices.toList()
        if (pages.isEmpty() || pages.any { it == PageRange.ALL_PAGES }) {
            return allPages
        }
        // distinct(): spooler ranges are normally disjoint, but an
        // overlapping range set must not emit duplicate PDF pages.
        val resolved = pages.flatMap { range ->
            (maxOf(range.start, 0)..minOf(range.end, plan.pages.lastIndex)).toList()
        }.distinct()
        // The renderer requires a non-empty index list; a range set
        // that clamps to nothing falls back to the whole plan.
        return resolved.ifEmpty { allPages }
    }

    override fun onFinish() {
        // Nothing to release: each write builds and closes its document.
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
