package com.shoppi.feature.receipts.document

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.shoppi.model.document.safeFilePart
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Testable receipt-document action helpers (M13 Task 9, spec
 * section 9; adapted from M12 DocumentActions): the SAF/share
 * PDF file name, the share cache file under
 * `cacheDir/receipts` (the `receipts/` cache-path registered in
 * :app file_paths.xml alongside M12's `invoices/`), and the
 * share intent. The screen owns the launchers and the
 * PrintManager / FileProvider calls; these pure pieces are
 * pinned by ReceiptDocumentActionsTest (JVM) and
 * ReceiptShareActionsTest (device).
 */

/** Suggested PDF name: `Receipt_{safeFilePart(receiptNo, "Receipt")}.pdf`. */
internal fun receiptPdfFileName(receiptNo: String): String =
    "Receipt_" + safeFilePart(receiptNo, "Receipt") + ".pdf"

/** Share cache file: `cacheDir/receipts/{receiptPdfFileName}` (created, overwritten by the caller). */
internal fun receiptCacheFile(context: Context, document: ReceiptDocument): File {
    val dir = File(context.cacheDir, "receipts").apply { mkdirs() }
    return File(dir, receiptPdfFileName(document.receiptNo))
}

/**
 * Awaits the first [ReceiptDocumentUiState] whose document is
 * the receipt [receiptNo] with a non-null plan (M12 awaitDocument
 * adapted). Covers the SAF result racing a post-process-death
 * reload: the pending receipt number survives in saveable state
 * but the document/plan are null until the ViewModel reload
 * finishes, so the save write waits here instead of failing a
 * valid choice. Returns null when no matching emission arrives
 * within [timeoutMillis]; caller cancellation propagates as
 * CancellationException (withTimeoutOrNull only swallows its own
 * timeout), never as a null/failure result.
 */
internal suspend fun awaitReceiptDocument(
    state: StateFlow<ReceiptDocumentUiState>,
    receiptNo: String,
    timeoutMillis: Long,
): Pair<ReceiptDocument, ReceiptPlan>? = withTimeoutOrNull(timeoutMillis) {
    val loaded = state.first { it.document?.receiptNo == receiptNo && it.plan != null }
    val document = loaded.document
    val plan = loaded.plan
    if (document != null && plan != null) document to plan else null
}

/** ACTION_SEND intent for the share cache PDF (read grant for the chooser target). */
internal fun receiptShareIntent(contentUri: Uri): Intent =
    Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, contentUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
