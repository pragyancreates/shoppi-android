package com.shoppi.feature.purchaseorders.document

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.shoppi.model.document.safeFilePart
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.io.File

/**
 * Testable PO-document action helpers (M16 Task 12; adapted
 * from M15 DaybookDocumentActions / M13 ReceiptDocumentActions):
 * the SAF/share PDF file name, the share cache file under
 * `cacheDir/purchase-orders` (the `purchase-orders/`
 * cache-path registered in :app file_paths.xml), the share
 * intent, and the save await. The preview sheet owns the
 * launchers and the PrintManager / FileProvider calls; filename
 * + await + notes normalization are pinned by
 * PurchaseOrderDocumentActionsTest (JVM), cache path / intent /
 * FileProvider by PurchaseOrderShareActionsTest (device).
 */

/**
 * Suggested PDF name: `purchase-order-{poNumber sanitized}.pdf`
 * via the shared `:core:model` [safeFilePart] (NFKC, separator
 * runs -> `_`, trimmed, 60-code-point cap) with fallback
 * `PurchaseOrder` — the receipt/invoice precedent
 * (`Receipt_{safeFilePart(receiptNo, "Receipt")}`,
 * `Invoice_{safeFilePart(invoiceNo, "Invoice")}`): `PO/7` ->
 * `purchase-order-PO_7.pdf`, blank -> 
 * `purchase-order-PurchaseOrder.pdf`. (Daybook's bounds name
 * needs no sanitization — machine-generated ISO dates; a PO
 * number is the receipt-no analog, so the receipt shape wins.)
 */
internal fun purchaseOrderPdfFileName(poNumber: String): String =
    "purchase-order-" + safeFilePart(poNumber, "PurchaseOrder") + ".pdf"

/** Share cache file: `cacheDir/purchase-orders/{fileName}` (created, overwritten by the caller). */
internal fun purchaseOrderCacheFile(context: Context, fileName: String): File {
    val dir = File(context.cacheDir, "purchase-orders").apply { mkdirs() }
    return File(dir, fileName)
}

/**
 * Shared notes draw normalization for BOTH the Compose sheet
 * and the PdfDocument renderer (Task 11 re-review carry-over):
 * the plan's `wrappedLineCount` splits on `Regex("\\s+")`, so
 * blank lines / paragraph breaks collapse in the count — but a
 * verbatim draw (Compose `Text` / `StaticLayout`) would honor
 * the breaks and overrun the budgeted `notesHeightPt`. Every
 * whitespace run (newlines included) therefore collapses to a
 * single space here before drawing, trimmed, with blank notes
 * -> `null` (block absent, exactly as the plan bills 0). The
 * drawn text then wraps at precisely the lines the plan
 * counted. Mirrors web HTML rendering, where `<p>{notes}</p>`
 * collapses whitespace the same way (`POPrintView.tsx:147`).
 */
internal fun normalizedPurchaseOrderNotes(notes: String?): String? =
    notes?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() }

/**
 * Awaits the first [PurchaseOrderDocumentUiState] with a
 * non-null document + plan (daybook await pattern; the
 * document carries its poNumber but the PO sheet is opened for
 * exactly one order, and the VM clears the previous snapshot
 * at load start so this can never resolve to a stale order).
 * Covers the SAF result racing a post-process-death reload:
 * the pending file name survives in saveable state but the
 * document/plan are null until the reload finishes, so the
 * save write waits here instead of failing a valid choice.
 *
 * Timeout behaviour follows the daybook controller ruling:
 * this uses [withTimeout], so a timeout THROWS
 * [kotlinx.coroutines.TimeoutCancellationException] (callers
 * catch it specifically and render the save-failure card)
 * instead of returning null. Caller cancellation still
 * propagates as a plain CancellationException — never
 * swallowed, never mistaken for a timeout.
 */
internal suspend fun awaitPurchaseOrderDocument(
    state: StateFlow<PurchaseOrderDocumentUiState>,
    timeoutMillis: Long,
): Pair<PurchaseOrderDocument, PurchaseOrderPlan> = withTimeout(timeoutMillis) {
    val loaded = state.first { it.document != null && it.plan != null }
    // Predicate guarantees both non-null; checkNotNull keeps that
    // contract explicit instead of a force-unwrap.
    checkNotNull(loaded.document) to checkNotNull(loaded.plan)
}

/** ACTION_SEND intent for the share cache PDF (read grant for the chooser target). */
internal fun purchaseOrderShareIntent(contentUri: Uri): Intent =
    Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, contentUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
