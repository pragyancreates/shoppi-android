@file:OptIn(ExperimentalLayoutApi::class)

package com.shoppi.feature.ledgers.document

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.shoppi.designsystem.components.shoppiPoliteLiveRegion
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiDocumentResetButton
import com.shoppi.designsystem.components.rememberShoppiDocumentZoomState
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.theme.ShoppiSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

private const val DOCUMENT_PRINT_UNAVAILABLE = "Printing is not available on this device."
private const val DOCUMENT_PRINT_FAILURE = "Could not print the statement. Please try again."
private const val DOCUMENT_SHARE_NO_APP = "No app available to share the statement."
private const val DOCUMENT_SHARE_FAILURE = "Could not share the statement. Please try again."
private const val DOCUMENT_SAVE_FAILURE = "Could not save the statement. Please try again."
private const val DOCUMENT_SAVE_AWAIT_TIMEOUT_MS = 10_000L

/**
 * Statement document preview screen (M14 Tasks 7-8, spec section
 * 8; adapted from M13 ReceiptDocumentScreen / M12
 * InvoiceDocumentScreen): top bar with Back + `Statement of
 * Account` title and the customer-name subtitle (web dialog
 * parity), Print / Share / Save actions, and the vertically
 * scrolling planned A4 sheets (centered max-width column).
 * Loading / not-found / load-error states use the DS precedents
 * with statementDocument* test tags; the not-found state renders
 * the web-verbatim "Customer not found" with no retry affordance.
 * A failed refresh with cached data keeps the document and shows a
 * non-blocking warning + Retry (web `staleWarning`), not the error
 * screen (`statementDocumentRefreshWarning` / `...RefreshRetry` tags).
 *
 * Print/Share/Save are nullable no-arg seams (public signature
 * frozen at Task 7): a supplied callback replaces its action
 * entirely (device tests capture them), and a null callback runs
 * the real default inside this screen — PrintManager via
 * [StatementPrintAdapter.printStatement], cache-file share via
 * FileProvider + [statementShareIntent] chooser
 * ("Share statement"), and SAF CreateDocument save. The buttons
 * render enabled once a document + plan are loaded (and no
 * share/save generation is in flight). Failures never crash and
 * never silently no-op: they render the in-screen
 * `statementDocumentActionError` message card and return to idle.
 *
 * Load-invocation ownership mirrors ReceiptDocumentScreen exactly:
 * this screen never calls `viewModel.load(...)` — the navigation
 * host owns invoking the load with the party id (the receipt VM
 * self-loads in `init`; the statement VM takes the party id at
 * `load()` time, so its caller owns that call too).
 */
@Composable
fun StatementDocumentScreen(
    viewModel: StatementDocumentViewModel,
    onBack: () -> Unit,
    onPrint: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onSave: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val document = state.document
    val plan = state.plan
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // D10: host-owned so reset chrome stays outside the scrolling document.
    val zoomState = rememberShoppiDocumentZoomState()
    var actionError by remember { mutableStateOf<String?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    // Identity key of the in-flight SAF save (saveable so
    // recreation between picker launch and result cannot lose
    // which document the chosen URI belongs to; M12/M13
    // precedent). StatementDocument carries no partyId, so the
    // pending value is statementIdentityKey(document) captured at
    // tap time — see StatementDocumentActions.
    var pendingSavePartyId by rememberSaveable { mutableStateOf<String?>(null) }
    val currentDocument by rememberUpdatedState(document)
    val currentPlan by rememberUpdatedState(plan)

    val writeSavedPdf: suspend (StatementDocument, List<StatementPagePlan>, Uri) -> Unit =
        { doc, pl, uri ->
            withContext(Dispatchers.IO) {
                val stream = context.contentResolver.openOutputStream(uri)
                    ?: throw IOException("No output stream for save URI")
                stream.use { output ->
                    StatementPdfRenderer.writePdfTo(
                        context = context,
                        document = doc,
                        plan = pl,
                        output = output,
                        pageIndices = pl.indices.toList(),
                    )
                }
            }
        }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri ->
        val doc = currentDocument
        val pl = currentPlan
        val pendingId = pendingSavePartyId
        pendingSavePartyId = null
        // Null URI is the user cancelling the picker: silent.
        if (uri == null) return@rememberLauncherForActivityResult
        when {
            doc != null && pl != null && pendingId == statementIdentityKey(doc) -> {
                scope.launch {
                    actionBusy = true
                    try {
                        writeSavedPdf(doc, pl, uri)
                        actionError = null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        actionError = DOCUMENT_SAVE_FAILURE
                    } finally {
                        actionBusy = false
                    }
                }
            }
            (doc == null || pl == null) && pendingId != null -> {
                // Process death while the picker was open (M12 fix
                // round 1): the pending identity survived but the
                // ViewModel is still reloading, so document/plan
                // are null. Await the matching reload (bounded)
                // instead of failing a valid user choice; the
                // failure card shows only after the wait expires
                // or the write itself fails.
                scope.launch {
                    actionBusy = true
                    actionError = null
                    try {
                        val awaited = awaitStatementDocument(
                            viewModel.uiState,
                            pendingId,
                            DOCUMENT_SAVE_AWAIT_TIMEOUT_MS,
                        )
                        if (awaited == null) {
                            actionError = DOCUMENT_SAVE_FAILURE
                        } else {
                            writeSavedPdf(awaited.first, awaited.second, uri)
                            actionError = null
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        actionError = DOCUMENT_SAVE_FAILURE
                    } finally {
                        actionBusy = false
                    }
                }
            }
            else -> actionError = DOCUMENT_SAVE_FAILURE
        }
    }

    // Default actions (receipt-screen effectiveOnX shape): each
    // takes the document/plan captured by the button handler; a
    // caller-supplied seam replaces the default wholesale.
    val defaultOnPrint: (StatementDocument, List<StatementPagePlan>) -> Unit = { doc, pl ->
        actionError = null
        try {
            StatementPrintAdapter.printStatement(context, doc, pl)
        } catch (e: IllegalStateException) {
            // Missing PrintManager (adapter contract).
            actionError = DOCUMENT_PRINT_UNAVAILABLE
        } catch (e: Exception) {
            actionError = DOCUMENT_PRINT_FAILURE
        }
    }
    val defaultOnShare: (StatementDocument, List<StatementPagePlan>) -> Unit = { doc, pl ->
        actionError = null
        scope.launch {
            actionBusy = true
            try {
                val file = withContext(Dispatchers.IO) {
                    val cacheFile = statementCacheFile(context, statementPdfFileName(doc))
                    cacheFile.outputStream().use { output ->
                        StatementPdfRenderer.writePdfTo(
                            context = context,
                            document = doc,
                            plan = pl,
                            output = output,
                            pageIndices = pl.indices.toList(),
                        )
                    }
                    cacheFile
                }
                context.startActivity(
                    Intent.createChooser(
                        statementShareIntent(context, file), "Share statement",
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: ActivityNotFoundException) {
                actionError = DOCUMENT_SHARE_NO_APP
            } catch (e: Exception) {
                actionError = DOCUMENT_SHARE_FAILURE
            } finally {
                actionBusy = false
            }
        }
    }
    val defaultOnSave: (StatementDocument, List<StatementPagePlan>) -> Unit = { doc, _ ->
        actionError = null
        pendingSavePartyId = statementIdentityKey(doc)
        try {
            saveLauncher.launch(statementPdfFileName(doc))
        } catch (e: Exception) {
            pendingSavePartyId = null
            actionError = DOCUMENT_SAVE_FAILURE
        }
    }

    val actionsEnabled = document != null && plan != null && !actionBusy

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = ShoppiSpacing.screenHorizontalPhone,
                    vertical = ShoppiSpacing.small,
                ),
        ) {
            ShoppiTextButton(
                text = "Back",
                onClick = onBack,
                modifier = Modifier.testTag("statementDocumentBackButton"),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Statement of Account",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                document?.let { doc ->
                    Text(
                        text = doc.customer.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ShoppiSpacing.screenHorizontalPhone),
        ) {
            ShoppiButton(
                text = "Print",
                onClick = {
                    val doc = document
                    val pl = plan
                    if (doc != null && pl != null) {
                        val seam = onPrint
                        if (seam != null) seam() else defaultOnPrint(doc, pl)
                    }
                },
                enabled = actionsEnabled,
                leadingIcon = ShoppiIcons.Print,
                modifier = Modifier.testTag("statementDocumentPrintButton"),
            )
            ShoppiOutlinedButton(
                text = "Share",
                onClick = {
                    val doc = document
                    val pl = plan
                    if (doc != null && pl != null) {
                        val seam = onShare
                        if (seam != null) seam() else defaultOnShare(doc, pl)
                    }
                },
                enabled = actionsEnabled,
                leadingIcon = ShoppiIcons.Share,
                modifier = Modifier.testTag("statementDocumentShareButton"),
            )
            ShoppiOutlinedButton(
                text = "Save",
                onClick = {
                    val doc = document
                    val pl = plan
                    if (doc != null && pl != null) {
                        val seam = onSave
                        if (seam != null) seam() else defaultOnSave(doc, pl)
                    }
                },
                enabled = actionsEnabled,
                leadingIcon = ShoppiIcons.Download,
                modifier = Modifier.testTag("statementDocumentSaveButton"),
            )
        }

        if (actionError != null) {
            ShoppiCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ShoppiSpacing.screenHorizontalPhone)
                    .padding(top = ShoppiSpacing.medium)
                    .shoppiPoliteLiveRegion()
                        .testTag("statementDocumentActionError"),
            ) {
                Text(
                    text = actionError.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(ShoppiSpacing.medium),
                )
            }
        }

        // Task C12 fix round 1 (web CustomerStatementDialog.tsx:150-159):
        // a failed background refresh keeps the cached document on screen
        // and shows a NON-blocking warning with Retry instead of replacing
        // the printable data with the load-error screen.
        if (state.refreshWarning != null && document != null) {
            ShoppiCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ShoppiSpacing.screenHorizontalPhone)
                    .padding(top = ShoppiSpacing.medium)
                    .shoppiPoliteLiveRegion()
                    .testTag("statementDocumentRefreshWarning"),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(ShoppiSpacing.medium),
                ) {
                    Text(
                        text = state.refreshWarning.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    ShoppiTextButton(
                        text = "Retry",
                        onClick = { viewModel.retry() },
                        modifier = Modifier.testTag("statementDocumentRefreshRetry"),
                    )
                }
            }
        }

        when {
            state.loading && document == null -> {
                ShoppiLoadingState(
                    message = "Loading statement...",
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("statementDocumentLoading"),
                )
            }
            state.loadError != null && document == null -> {
                ShoppiErrorState(
                    title = "Failed to load statement",
                    message = state.loadError.orEmpty(),
                    onRetry = { viewModel.retry() },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("statementDocumentError"),
                )
            }
            state.notFound || document == null || plan == null -> {
                ShoppiEmptyState(
                    title = STATEMENT_CUSTOMER_NOT_FOUND_MESSAGE,
                    message = "This customer may have been deleted.",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(ShoppiSpacing.screenHorizontalPhone)
                        .testTag("statementDocumentNotFound"),
                )
            }
            else -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    ShoppiDocumentResetButton(
                        zoomState = zoomState,
                        modifier = Modifier
                            .align(Alignment.End)
                            .padding(horizontal = ShoppiSpacing.medium),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(ShoppiSpacing.medium),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .widthIn(max = 720.dp)
                                .fillMaxWidth(),
                        ) {
                            StatementDocumentSheet(
                                document = document,
                                plan = plan,
                                zoomState = zoomState,
                                showResetChrome = false,
                            )
                        }
                    }
                }
            }
        }
    }
}
