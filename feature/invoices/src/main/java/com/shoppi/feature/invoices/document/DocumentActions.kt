package com.shoppi.feature.invoices.document

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.shoppi.model.document.safeFilePart
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Testable invoice-document action helpers (M12 Task 9, spec
 * section 11): the SAF/share PDF file name, the share cache file
 * under `cacheDir/invoices`, and the share intent. The screen
 * owns the launchers and the PrintManager / FileProvider calls;
 * these pure pieces are pinned by DocumentActionsTest.
 */

/** Suggested PDF name: `Invoice_{safeFilePart(invoiceNo, "Invoice")}.pdf`. */
internal fun invoicePdfFileName(invoiceNo: String): String =
    "Invoice_" + safeFilePart(invoiceNo, "Invoice") + ".pdf"

/** Share cache file: `cacheDir/invoices/{invoicePdfFileName}` (created, overwritten by the caller). */
internal fun invoiceCacheFile(context: Context, document: InvoiceDocument): File {
    val dir = File(context.cacheDir, "invoices").apply { mkdirs() }
    return File(dir, invoicePdfFileName(document.invoiceNo))
}

/**
 * Awaits the first [InvoiceDocumentUiState] whose document is the
 * invoice [invoiceNo] with a non-null plan (Task 9 fix round 1).
 * Covers the SAF result racing a post-process-death reload: the
 * pending invoice number survives in saveable state but the
 * document/plan are null until the ViewModel reload finishes, so
 * the save write waits here instead of failing a valid choice.
 * Returns null when no matching emission arrives within
 * [timeoutMillis]; caller cancellation propagates as
 * CancellationException (withTimeoutOrNull only swallows its own
 * timeout), never as a null/failure result.
 */
internal suspend fun awaitDocument(
    state: StateFlow<InvoiceDocumentUiState>,
    invoiceNo: String,
    timeoutMillis: Long,
): Pair<InvoiceDocument, InvoiceLayoutPlan>? = withTimeoutOrNull(timeoutMillis) {
    val loaded = state.first { it.document?.invoiceNo == invoiceNo && it.plan != null }
    val document = loaded.document
    val plan = loaded.plan
    if (document != null && plan != null) document to plan else null
}

/** ACTION_SEND intent for the share cache PDF (read grant for the chooser target). */
internal fun invoiceShareIntent(contentUri: Uri): Intent =
    Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, contentUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
