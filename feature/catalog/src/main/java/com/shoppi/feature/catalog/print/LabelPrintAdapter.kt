package com.shoppi.feature.catalog.print

import android.content.Context
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.catalog.Code128B
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * One barcode label to print. [barcodeValue] is the item's barcode
 * (null/blank when it has none); [encodedValue] applies the web bulk
 * fallback `barcode || sku` (PrintBarcodeLabel.tsx:67).
 */
data class LabelItem(
    val name: String,
    val sku: String,
    val barcodeValue: String?,
) {
    /** Value encoded in the bars and shown under them: barcode, else SKU. */
    val encodedValue: String
        get() = barcodeValue?.takeIf { it.isNotBlank() } ?: sku
}

/**
 * Android Print Framework adapter for 2.5x1in barcode labels, one
 * label per page (web BarcodeDisplay.tsx:110 / PrintBarcodeLabel.tsx:81
 * `@page { size: 2.5in 1in }`). [onLayout]/[onWrite] are thin
 * framework delegations over [buildDocumentInfo]/[writePdfTo] so the
 * device tests can verify page count and PDF output directly (the
 * framework callback constructors are package-private to
 * `android.print`, so tests cannot subclass them outside that package).
 */
class LabelPrintAdapter(private val items: List<LabelItem>) : PrintDocumentAdapter() {

    init {
        require(items.isNotEmpty()) { "At least one label is required to print." }
        require(items.all { Code128B.isPrintableBarcode(it.encodedValue) }) {
            "Barcode label values must contain only printable ASCII characters."
        }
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

    /** Document info reported at layout: page count == label count. */
    fun buildDocumentInfo(): PrintDocumentInfo =
        PrintDocumentInfo.Builder(PRINT_JOB_NAME)
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(items.size)
            .build()

    /**
     * Writes a PDF with one 180x72pt label page per requested index.
     * Does not close [output]; the caller owns the stream.
     */
    fun writePdfTo(output: OutputStream, pageIndices: List<Int>, cancellationSignal: CancellationSignal? = null) {
        require(pageIndices.all { it in items.indices }) { "Requested label page out of range." }
        val document = PdfDocument()
        try {
            for (index in pageIndices) {
                cancellationSignal?.throwIfCanceled()
                val pageInfo = PdfDocument.PageInfo.Builder(
                    LABEL_WIDTH_POINTS,
                    LABEL_HEIGHT_POINTS,
                    index,
                ).create()
                val page = document.startPage(pageInfo)
                try {
                    BarcodeLabelCanvas.drawLabel(
                        canvas = page.canvas,
                        item = items[index],
                        bounds = RectF(0f, 0f, LABEL_WIDTH_POINTS.toFloat(), LABEL_HEIGHT_POINTS.toFloat()),
                    )
                } finally {
                    document.finishPage(page)
                }
            }
            document.writeTo(output)
            output.flush()
        } finally {
            document.close()
        }
    }

    private fun resolvePageIndices(pages: Array<PageRange>): List<Int> {
        if (pages.isEmpty() || pages.any { it == PageRange.ALL_PAGES }) {
            return items.indices.toList()
        }
        return pages.flatMap { range ->
            (maxOf(range.start, 0)..minOf(range.end, items.lastIndex)).toList()
        }
    }

    override fun onFinish() {
        // Nothing to release: each write builds and closes its document.
    }

    companion object {
        const val PRINT_JOB_NAME = "Shoppi barcode labels"

        /** Page width in PDF points (2.5in at 72pt/in). */
        const val LABEL_WIDTH_POINTS = 180

        /** Page height in PDF points (1in at 72pt/in). */
        const val LABEL_HEIGHT_POINTS = 72

        /**
         * Fixed 2.5x1in media size. Android expresses MediaSize in
         * mils (1/1000in), so 2.5x1in is 2500x1000 mils (the plan's
         * "180x72" is the same size in points, used for PDF pages).
         */
        val LABEL_MEDIA_SIZE: PrintAttributes.MediaSize =
            PrintAttributes.MediaSize("LABEL", "2.5x1in", 2500, 1000)

        fun labelPrintAttributes(): PrintAttributes =
            PrintAttributes.Builder().setMediaSize(LABEL_MEDIA_SIZE).build()

        /**
         * Queues a print job for [items] via the system PrintManager.
         * Empty lists are a no-op (bulk bar only offers printing with a
         * selection); unprintable values fail fast in the adapter's
         * init instead of being silently skipped.
         *
         * @throws IllegalStateException when the device has no print
         * manager — callers must surface this, never a silent no-op
         * (fix round 1 Minor 3).
         */
        fun printLabels(context: Context, items: List<LabelItem>) {
            if (items.isEmpty()) return
            val printManager = context.getSystemService(PrintManager::class.java)
                ?: throw IllegalStateException("No print manager is available on this device.")
            printManager.print(PRINT_JOB_NAME, LabelPrintAdapter(items), labelPrintAttributes())
        }
    }
}

/** Prints labels for [items]; each item encodes barcode ?: sku (web bulk rule). */
fun printBarcodeLabels(context: Context, items: List<StockItemEntity>) {
    LabelPrintAdapter.printLabels(
        context,
        items.map { LabelItem(name = it.name, sku = it.sku, barcodeValue = it.barcode) },
    )
}
