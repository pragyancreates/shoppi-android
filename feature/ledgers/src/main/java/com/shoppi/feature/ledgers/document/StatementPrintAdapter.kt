package com.shoppi.feature.ledgers.document

import android.content.Context
import android.os.CancellationSignal
import android.print.PrintAttributes
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.shoppi.data.documents.CachedPrintAdapter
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
) : CachedPrintAdapter(context) {

    init {
        require(plan.isNotEmpty()) { "At least one statement page is required." }
    }

    /** Document info reported at layout: page count == planned pages. */
    override fun buildDocumentInfo(): PrintDocumentInfo =
        PrintDocumentInfo.Builder(printJobName(document))
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(plan.size)
            .build()

    /**
     * Writes the requested [pageIndices] via
     * [StatementPdfRenderer.writePdfTo]. Does not close [output];
     * the caller owns the stream.
     */
    override fun writePdfTo(
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal?,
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
