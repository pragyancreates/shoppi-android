package com.shoppi.feature.daybook.document

import android.content.Context
import android.os.CancellationSignal
import android.print.PrintAttributes
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.shoppi.data.documents.CachedPrintAdapter
import java.io.OutputStream

/**
 * Android Print Framework adapter for a daybook's A4 PDF (M15 Task
 * 10; cloned from the M14 StatementPrintAdapter / M13
 * ReceiptPrintAdapter skeleton): job name `Daybook -
 * {document.periodLabel}`, ISO A4 media with no framework margins
 * (the renderer's own 36pt margins own the page inset).
 * [onLayout]/[onWrite] are thin framework delegations over
 * [buildDocumentInfo]/[writePdfTo] so page count, PDF output and
 * the page-range `distinct` resolution stay verifiable directly
 * (the framework callback constructors are package-private to
 * android.print).
 */
class DaybookPrintAdapter(
    context: Context,
    private val document: DaybookDocument,
    private val plan: DaybookPlan,
) : CachedPrintAdapter(context) {

    init {
        require(plan.pages.isNotEmpty()) { "At least one daybook page is required." }
    }

    /** Document info reported at layout: page count == planned pages. */
    override fun buildDocumentInfo(): PrintDocumentInfo =
        PrintDocumentInfo.Builder(printJobName(document))
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(plan.pages.size)
            .build()

    /**
     * Writes the requested [pageIndices] via
     * [DaybookPdfRenderer.writePdfTo]. Does not close [output];
     * the caller owns the stream.
     */
    override fun writePdfTo(
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal?,
    ) {
        DaybookPdfRenderer.writePdfTo(
            context = appContext,
            document = document,
            plan = plan,
            output = output,
            pageIndices = pageIndices,
            cancellationSignal = cancellationSignal,
        )
    }

    companion object {
        /** Job name shown by the print spooler (`Daybook - {periodLabel}`). */
        fun printJobName(document: DaybookDocument): String =
            "Daybook - ${document.periodLabel}"

        /** ISO A4 with no framework margins; the PDF renderer owns page insets. */
        fun daybookPrintAttributes(): PrintAttributes =
            PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .build()

        /**
         * Queues a print job for [document]/[plan] via the system
         * PrintManager: job name `Daybook - {periodLabel}` (T10-a)
         * with ISO A4 + no-margin attributes — locale-default media
         * or margins must never scale or double-inset the fixed A4
         * geometry the renderer owns (M13/M14 precedent; fix round
         * 1 superseded the brief's literal `null` attributes).
         *
         * @throws IllegalStateException when the device has no
         * print manager — callers must surface this, never a
         * silent no-op (M12/M13 precedent; the sheet renders the
         * message card).
         */
        fun printDaybook(context: Context, document: DaybookDocument, plan: DaybookPlan) {
            val printManager = context.getSystemService(PrintManager::class.java)
                ?: throw IllegalStateException("No print manager is available on this device.")
            printManager.print(
                printJobName(document),
                DaybookPrintAdapter(context, document, plan),
                daybookPrintAttributes(),
            )
        }
    }
}
