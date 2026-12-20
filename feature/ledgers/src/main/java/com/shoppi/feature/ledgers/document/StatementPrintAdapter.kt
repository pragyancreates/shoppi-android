package com.shoppi.feature.ledgers.document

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
 * Android Print Framework adapter for a statement's A4 PDF
 * (M14 Task 8, spec section 8/Dv10; clone of the M13
 * ReceiptPrintAdapter skeleton): job name `Statement -
 * {customer.name}`, ISO A4 media with no framework margins (the
 * renderer's own 36pt margins own the page inset).
 * [onLayout]/[onWrite] are thin framework delegations over
 * [buildDocumentInfo]/[writePdfTo] so the device tests can verify
 * page count, PDF output and the page-range `distinct`
 * resolution directly (the framework callback constructors are
 * package-private to android.print).
 */
class StatementPrintAdapter(
    context: Context,
    private val document: StatementDocument,
    private val plan: List<StatementPagePlan>,
) : PrintDocumentAdapter() {

    // Renderer needs a Context for Geist fonts; keep the
    // application context so a transient Activity context passed
    // by a caller is never retained by the print job.
    private val appContext: Context = context.applicationContext

    init {
        require(plan.isNotEmpty()) { "At least one statement page is required." }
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
            .setPageCount(plan.size)
            .build()

    /**
     * Writes the requested [pageIndices] via
     * [StatementPdfRenderer.writePdfTo]. Does not close [output];
     * the caller owns the stream.
     */
    fun writePdfTo(
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal? = null,
    ) {
        StatementPdfRenderer.writePdfTo(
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
     * PDF page is emitted twice (M12/M13 precedent — kept
     * distinct()-without-sorted() deliberately, pre-flight ruling;
     * M6 carry). A range set clamping to nothing falls back to
     * the whole plan.
     */
    internal fun resolvePageIndices(pages: Array<PageRange>): List<Int> {
        val allPages = plan.indices.toList()
        if (pages.isEmpty() || pages.any { it == PageRange.ALL_PAGES }) {
            return allPages
        }
        val resolved = pages.flatMap { range ->
            (maxOf(range.start, 0)..minOf(range.end, plan.lastIndex)).toList()
        }.distinct()
        return resolved.ifEmpty { allPages }
    }

    override fun onFinish() {
        // Nothing to release: each write builds and closes its document.
    }

    companion object {
        /** Job name shown by the print spooler (web parity, spec Dv10). */
        fun printJobName(document: StatementDocument): String =
            "Statement - ${document.customer.name}"

        /** ISO A4 with no framework margins; the PDF renderer owns page insets. */
        fun statementPrintAttributes(): PrintAttributes =
            PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .build()

        /**
         * Queues a print job for [document]/[plan] via the system
         * PrintManager.
         *
         * @throws IllegalStateException when the device has no
         * print manager — callers must surface this, never a
         * silent no-op (M12/M13 precedent; the screen renders the
         * message card).
         */
        fun printStatement(
            context: Context,
            document: StatementDocument,
            plan: List<StatementPagePlan>,
        ) {
            val printManager = context.getSystemService(PrintManager::class.java)
                ?: throw IllegalStateException("No print manager is available on this device.")
            printManager.print(
                printJobName(document),
                StatementPrintAdapter(context, document, plan),
                statementPrintAttributes(),
            )
        }
    }
}
