package com.shoppi.feature.ledgers.document

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.shoppi.model.document.safeFilePart
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Testable statement-document action helpers (M14 Task 8, spec
 * section 8/Dv10; adapted from M13 ReceiptDocumentActions): the
 * SAF/share PDF file name, the share cache file under
 * `cacheDir/statements`, and the share intent. The screen owns the
 * launchers and the PrintManager / FileProvider calls; these pure
 * pieces are pinned by StatementDocumentActionsTest (device).
 *
 * [StatementDocument] carries no partyId (Task 6 model — the web
 * filename keys its fallback on the party id, which Android's
 * document model does not carry), so the empty-name fallback keys
 * on document identity fields instead: `Customer_{id8}` where id8
 * is the first 8 alphanumeric chars of the customer GSTIN, else of
 * the phone, else just `Customer`. This is a deliberate, reported
 * deviation from the web shape forced by the shipped model — the
 * happy path (non-blank name) is web-verbatim.
 */

/**
 * Stable discriminator for the SAF pending-save reload await.
 * [StatementDocument] has no partyId, so the identity keys on the
 * customer GSTIN, else phone, else name, else a constant. The
 * screen captures this at Save-tap time (saveable state) and the
 * post-process-death await matches the reloaded document against
 * it (M12/M13 awaitDocument adapted). Excludes `asOfIso` so a
 * reload across midnight still matches.
 */
internal fun statementIdentityKey(document: StatementDocument): String =
    document.customer.gstin?.takeIf { it.isNotBlank() }
        ?: document.customer.phone?.takeIf { it.isNotBlank() }
        ?: document.customer.name.takeIf { it.isNotBlank() }
        ?: "Customer"

/** Fallback name part when the customer name cleans to empty (see class doc). */
private fun statementFallbackPart(document: StatementDocument): String {
    val seed = document.customer.gstin?.takeIf { it.isNotBlank() }
        ?: document.customer.phone?.takeIf { it.isNotBlank() }
        ?: return "Customer"
    val id8 = seed.filter { it.isLetterOrDigit() }.take(8)
    return if (id8.isEmpty()) "Customer" else "Customer_$id8"
}

/**
 * Suggested PDF name, web-verbatim shape
 * (`CustomerStatementDialog.tsx:126-129`):
 * `Statement_{safeFilePart(name, fallback)}_{asOfIso}.pdf`.
 */
internal fun statementPdfFileName(document: StatementDocument): String =
    "Statement_" +
        safeFilePart(document.customer.name, statementFallbackPart(document)) +
        "_" + document.asOfIso + ".pdf"

/** Share cache file: `cacheDir/statements/{fileName}` (created, overwritten by the caller). */
internal fun statementCacheFile(context: Context, fileName: String): File {
    val dir = File(context.cacheDir, "statements").apply { mkdirs() }
    return File(dir, fileName)
}

/**
 * Awaits the first [StatementDocumentUiState] whose document
 * matches [partyId] with a non-null plan (M12 awaitDocument
 * adapted). Covers the SAF result racing a post-process-death
 * reload: the pending identity survives in saveable state but the
 * document/plan are null until the ViewModel reload finishes, so
 * the save write waits here instead of failing a valid choice.
 * [partyId] is the value captured by the screen at Save tap —
 * [statementIdentityKey] of the then-current document, since the
 * model carries no partyId. Returns null when no matching
 * emission arrives within [timeoutMillis]; caller cancellation
 * propagates as CancellationException (withTimeoutOrNull only
 * swallows its own timeout), never as a null/failure result.
 */
internal suspend fun awaitStatementDocument(
    state: StateFlow<StatementDocumentUiState>,
    partyId: String,
    timeoutMillis: Long,
): Pair<StatementDocument, List<StatementPagePlan>>? = withTimeoutOrNull(timeoutMillis) {
    val loaded = state.first { current ->
        val document = current.document
        document != null &&
            current.plan != null &&
            statementIdentityKey(document) == partyId
    }
    val document = loaded.document
    val plan = loaded.plan
    if (document != null && plan != null) document to plan else null
}

/** ACTION_SEND intent for the share cache PDF (read grant for the chooser target). */
internal fun statementShareIntent(contentUri: Uri): Intent =
    Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, contentUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

/**
 * ACTION_SEND intent for a share cache [file]: resolves the
 * FileProvider content URI (authority `{package}.fileprovider`;
 * the `statements/` cache-path in :app file_paths.xml is the
 * wiring task's entry) and delegates to
 * [statementShareIntent]. The screen wraps the result in
 * `Intent.createChooser(..., "Share statement")`.
 */
internal fun statementShareIntent(context: Context, file: File): Intent {
    val contentUri = FileProvider.getUriForFile(
        context,
        context.packageName + ".fileprovider",
        file,
    )
    return statementShareIntent(contentUri)
}
