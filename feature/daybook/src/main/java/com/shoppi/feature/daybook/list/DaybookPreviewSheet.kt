@file:OptIn(ExperimentalLayoutApi::class)

package com.shoppi.feature.daybook.list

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiDocumentResetButton
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.rememberShoppiDocumentZoomState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.feature.daybook.document.DaybookDocument
import com.shoppi.feature.daybook.document.DaybookDocumentSheet
import com.shoppi.feature.daybook.document.DaybookDocumentViewModel
import com.shoppi.feature.daybook.document.DaybookPdfRenderer
import com.shoppi.feature.daybook.document.DaybookPlan
import com.shoppi.feature.daybook.document.DaybookPrintAdapter
import com.shoppi.feature.daybook.document.awaitDaybookDocument
import com.shoppi.feature.daybook.document.daybookCacheFile
import com.shoppi.feature.daybook.document.daybookShareIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

private const val DOCUMENT_PRINT_UNAVAILABLE = "Printing is not available on this device."
private const val DOCUMENT_PRINT_FAILURE = "Could not print the daybook. Please try again."
private const val DOCUMENT_SHARE_NO_APP = "No app available to share the daybook."
private const val DOCUMENT_SHARE_FAILURE = "Could not share the daybook. Please try again."
private const val DOCUMENT_SAVE_FAILURE = "Could not save the daybook. Please try again."
private const val DOCUMENT_SAVE_AWAIT_TIMEOUT_MS = 10_000L

/**
 * Daybook PDF preview sheet (M15 Task 10; adapted from M13
 * ReceiptDocumentScreen / M14 StatementDocumentScreen): hosts the
 * planned A4 [DaybookDocumentSheet] pages over the
 * [DaybookDocumentViewModel] snapshot with Print / Share / Save
 * actions (test tags `daybookPreview*Button`, mirroring the M13
 * `receiptDocument*Button` naming).
 *
 * Print/Share/Save are nullable no-arg seams (M14
 * StatementDocumentScreen shape): a supplied callback replaces its
 * action entirely (device tests capture them), and a null callback
 * runs the real default inside this sheet — PrintManager via
 * [DaybookPrintAdapter.printDaybook] (job `Daybook -
 * {periodLabel}`, ISO A4 / no-margins print attributes),
 * cache-file share via FileProvider + [daybookShareIntent]
 * chooser ("Share daybook"),
 * and SAF `CreateDocument("application/pdf")` save under
 * [pdfFileName]. The save result awaits the reload before writing
 * (post-process-death race; [awaitDaybookDocument] throws on
 * timeout, shown as the in-sheet error card — never a crash).
 * Buttons render enabled once document + plan are loaded and no
 * share/save generation is in flight; failures render the
 * `daybookPreviewActionError` card and return to idle.
 *
 * The pending save file name lives in saveable state (M13
 * pattern) so recreation between picker launch and result cannot
 * lose which name the chosen URI belongs to.
 */
@Composable
fun DaybookPreviewSheet(
    viewModel: DaybookDocumentViewModel,
    pdfFileName: String,
    onDismiss: () -> Unit,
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
    var actionError by remember { mutableStateOf<String?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    // File name of the in-flight SAF save (saveable so recreation
    // between picker launch and result cannot lose it; M13
    // precedent). The document carries no bounds identity (R8), so
    // the await below matches on any freshly loaded document/plan.
    var pendingSaveFileName by rememberSaveable { mutableStateOf<String?>(null) }
    val currentDocument by rememberUpdatedState(document)
    val currentPlan by rememberUpdatedState(plan)
    val currentFileName by rememberUpdatedState(pdfFileName)
    // D10: host-owned so reset chrome stays outside the scrolling document.
    val zoomState = rememberShoppiDocumentZoomState()

    val writeSavedPdf: suspend (DaybookDocument, DaybookPlan, Uri) -> Unit =
        { doc, pl, uri ->
            withContext(Dispatchers.IO) {
                val stream = context.contentResolver.openOutputStream(uri)
                    ?: throw IOException("No output stream for save URI")
                stream.use { output ->
                    DaybookPdfRenderer.writePdfTo(
                        context = context,
                        document = doc,
                        plan = pl,
                        output = output,
                        pageIndices = pl.pages.indices.toList(),
                    )
                }
            }
        }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf"),
    ) { uri ->
        val doc = currentDocument
        val pl = currentPlan
        val pendingName = pendingSaveFileName
        pendingSaveFileName = null
        // Null URI is the user cancelling the picker: silent.
        if (uri == null) return@rememberLauncherForActivityResult
        when {
            doc != null && pl != null -> {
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
            pendingName != null -> {
                // Process death while the picker was open (M12 fix
                // round 1): the pending name survived but the
                // ViewModel is still reloading, so document/plan
                // are null. Await the reload (bounded) instead of
                // failing a valid user choice; the failure card
                // shows only if it never arrives (await timeout
                // throws TimeoutCancellationException, caught
                // specifically before CancellationException).
                scope.launch {
                    actionBusy = true
                    actionError = null
                    try {
                        val awaited = awaitDaybookDocument(
                            viewModel.uiState,
                            DOCUMENT_SAVE_AWAIT_TIMEOUT_MS,
                        )
                        writeSavedPdf(awaited.first, awaited.second, uri)
                        actionError = null
                    } catch (e: TimeoutCancellationException) {
                        actionError = DOCUMENT_SAVE_FAILURE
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

    // Default actions (receipt/statement screen effectiveOnX shape):
    // each takes the document/plan captured by the button handler;
    // a caller-supplied seam replaces the default wholesale.
    val defaultOnPrint: (DaybookDocument, DaybookPlan) -> Unit = { doc, pl ->
        actionError = null
        try {
            DaybookPrintAdapter.printDaybook(context, doc, pl)
        } catch (e: IllegalStateException) {
            // Missing PrintManager (adapter contract).
            actionError = DOCUMENT_PRINT_UNAVAILABLE
        } catch (e: Exception) {
            actionError = DOCUMENT_PRINT_FAILURE
        }
    }
    val defaultOnShare: (DaybookDocument, DaybookPlan) -> Unit = { doc, pl ->
        actionError = null
        scope.launch {
            actionBusy = true
            try {
                val file = withContext(Dispatchers.IO) {
                    val cacheFile = daybookCacheFile(context, currentFileName)
                    cacheFile.outputStream().use { output ->
                        DaybookPdfRenderer.writePdfTo(
                            context = context,
                            document = doc,
                            plan = pl,
                            output = output,
                            pageIndices = pl.pages.indices.toList(),
                        )
                    }
                    cacheFile
                }
                val contentUri = FileProvider.getUriForFile(
                    context,
                    context.packageName + ".fileprovider",
                    file,
                )
                context.startActivity(
                    Intent.createChooser(daybookShareIntent(contentUri), "Share daybook"),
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
    val defaultOnSave: (DaybookDocument, DaybookPlan) -> Unit = { _, _ ->
        actionError = null
        pendingSaveFileName = currentFileName
        try {
            saveLauncher.launch(currentFileName)
        } catch (e: Exception) {
            pendingSaveFileName = null
            actionError = DOCUMENT_SAVE_FAILURE
        }
    }

    val actionsEnabled = document != null && plan != null && !actionBusy

    ShoppiAdaptiveSheet(onDismiss = onDismiss, modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Daybook",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    document?.let { doc ->
                        Text(
                            text = doc.periodLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                ShoppiTextButton(
                    text = "Close",
                    onClick = onDismiss,
                    modifier = Modifier.testTag("daybookPreviewCloseButton"),
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier.padding(top = ShoppiSpacing.small),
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
                    modifier = Modifier.testTag("daybookPreviewPrintButton"),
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
                    modifier = Modifier.testTag("daybookPreviewShareButton"),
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
                    modifier = Modifier.testTag("daybookPreviewSaveButton"),
                )
            }

            if (actionError != null) {
                ShoppiCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = ShoppiSpacing.medium)
                        .shoppiPoliteLiveRegion()
                        .testTag("daybookPreviewActionError"),
                ) {
                    Text(
                        text = actionError.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(ShoppiSpacing.medium),
                    )
                }
            }

            when {
                state.loadError != null -> {
                    ShoppiErrorState(
                        title = "Failed to load daybook",
                        message = state.loadError.orEmpty(),
                        onRetry = { viewModel.retry() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = ShoppiSpacing.medium)
                            .testTag("daybookPreviewLoadError"),
                    )
                }
                document == null || plan == null -> {
                    ShoppiLoadingState(
                        message = "Loading daybook...",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = ShoppiSpacing.medium)
                            .testTag("daybookPreviewLoading"),
                    )
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 600.dp),
                    ) {
                        ShoppiDocumentResetButton(
                            zoomState = zoomState,
                            modifier = Modifier.align(Alignment.End),
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(top = ShoppiSpacing.medium),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .widthIn(max = 720.dp)
                                    .fillMaxWidth(),
                            ) {
                                DaybookDocumentSheet(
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
}
