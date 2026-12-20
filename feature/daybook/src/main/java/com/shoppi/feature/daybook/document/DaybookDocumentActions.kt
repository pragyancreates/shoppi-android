package com.shoppi.feature.daybook.document

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.io.File

/**
 * Testable daybook-document action helpers (M15 Task 10; adapted
 * from M13 ReceiptDocumentActions / M14 StatementDocumentActions):
 * the SAF/share PDF file name, the share cache file under
 * `cacheDir/daybook` (the `daybook/` cache-path registered in :app
 * file_paths.xml), the share intent, and the save await. The sheet
 * owns the launchers and the PrintManager / FileProvider calls;
 * filename + await are pinned by DaybookDocumentActionsTest (JVM),
 * cache path / intent / FileProvider by DaybookShareActionsTest
 * (device).
 */

/**
 * Suggested PDF name: `Daybook_{from|All}_{to|All}.pdf` — the
 * in-module `DaybookCsv.fileName` shape (raw ISO bounds preserved,
 * `null` = unbounded rendered `All`; bounds are machine-generated
 * ISO dates from presets/pickers, never free text, so no
 * `safeFilePart` pass is applied to them).
 */
internal fun daybookPdfFileName(fromIso: String?, toIso: String?): String =
    "Daybook_${fromIso ?: "All"}_${toIso ?: "All"}.pdf"

/** Share cache file: `cacheDir/daybook/{fileName}` (created, overwritten by the caller). */
internal fun daybookCacheFile(context: Context, fileName: String): File {
    val dir = File(context.cacheDir, "daybook").apply { mkdirs() }
    return File(dir, fileName)
}

/**
 * Awaits the first [DaybookDocumentUiState] with a non-null
 * document + plan (M13 await pattern; the document carries no
 * from/to identity — ruling R8 — so there is no key to match, and
 * the VM clears the previous snapshot at load start so this can
 * never resolve to a stale range). Covers the SAF result racing a
 * post-process-death reload: the pending file name survives in
 * saveable state but the document/plan are null until the reload
 * finishes, so the save write waits here instead of failing a
 * valid choice.
 *
 * Timeout behaviour deviates from M13 deliberately, per controller
 * ruling: this uses [withTimeout], so a timeout THROWS
 * [kotlinx.coroutines.TimeoutCancellationException] (callers catch
 * it specifically and render the save-failure card) instead of
 * returning null. Caller cancellation still propagates as a plain
 * CancellationException — never swallowed, never mistaken for a
 * timeout.
 */
internal suspend fun awaitDaybookDocument(
    state: StateFlow<DaybookDocumentUiState>,
    timeoutMillis: Long,
): Pair<DaybookDocument, DaybookPlan> = withTimeout(timeoutMillis) {
    val loaded = state.first { it.document != null && it.plan != null }
    // Predicate guarantees both non-null; checkNotNull keeps that
    // contract explicit instead of a force-unwrap.
    checkNotNull(loaded.document) to checkNotNull(loaded.plan)
}

/** ACTION_SEND intent for the share cache PDF (read grant for the chooser target). */
internal fun daybookShareIntent(contentUri: Uri): Intent =
    Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, contentUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
