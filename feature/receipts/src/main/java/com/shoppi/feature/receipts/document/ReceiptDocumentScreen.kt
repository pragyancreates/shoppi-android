@file:OptIn(ExperimentalLayoutApi::class)

package com.shoppi.feature.receipts.document

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.core.content.FileProvider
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
import com.shoppi.feature.receipts.list.ReceiptMediumBreakpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

private const val DOCUMENT_PRINT_UNAVAILABLE = "Printing is not available on this device."
private const val DOCUMENT_PRINT_FAILURE = "Could not print the receipt. Please try again."
private const val DOCUMENT_SHARE_NO_APP = "No app available to share the receipt."
private const val DOCUMENT_SHARE_FAILURE = "Could not share the receipt. Please try again."
private const val DOCUMENT_SAVE_FAILURE = "Could not save the receipt. Please try again."
private const val DOCUMENT_SAVE_AWAIT_TIMEOUT_MS = 10_000L

/**
 * Receipt document preview screen (M13 Task 9, spec sections
 * 9/11; adapted from M12 InvoiceDocumentScreen): top bar with
 * Back + `Receipt - {receiptNo}` title and Print / Share / Save
 * actions, and the vertically scrolling planned A5 sheets
 * (tablet: centered max-width column). Loading / not-found /
 * load-error states use the detail-screen DS precedents with
 * receiptDocument* test tags.
 *
 * Actions default to the real production paths (PrintManager,
 * cache-file share via FileProvider, SAF CreateDocument); a
 * caller-supplied callback replaces its action (device tests
 * capture them). Failures never crash and never silently no-op:
 * they render the in-screen `receiptDocumentActionError`
 * message card and return to idle. While a share/save PDF is
 * generating, all actions are disabled.
 */
@Composable
fun ReceiptDocumentScreen(
    viewModel: ReceiptDocumentViewModel,
    onBack: () -> Unit,
    onPrint: ((ReceiptDocument, ReceiptPlan) -> Unit)? = null,
    onShare: ((ReceiptDocument, ReceiptPlan) -> Unit)? = null,
    onSave: ((ReceiptDocument, ReceiptPlan) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val document = state.document
    val plan = state.plan
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var actionError by remember { mutableStateOf<String?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    // Receipt number of the in-flight SAF save (saveable so
    // recreation between picker launch and result cannot lose
    // which document the chosen URI belongs to; M12 precedent).
    var pendingSaveReceiptNo by rememberSaveable { mutableStateOf<String?>(null) }
    val currentDocument by rememberUpdatedState(document)
    // D10: host-owned so reset chrome stays outside the scrolling document.
    val zoomState = rememberShoppiDocumentZoomState()
    val currentPlan by rememberUpdatedState(plan)

    val writeSavedPdf: suspend (ReceiptDocument, ReceiptPlan, Uri) -> Unit =
        { doc, pl, uri ->
            withContext(Dispatchers.IO) {
                val stream = context.contentResolver.openOutputStream(uri)
                    ?: throw IOException("No output stream for save URI")
                stream.use { output ->
                    ReceiptPdfRenderer.writePdfTo(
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
        val pendingNo = pendingSaveReceiptNo
        pendingSaveReceiptNo = null
        // Null URI is the user cancelling the picker: silent.
        if (uri == null) return@rememberLauncherForActivityResult
        when {
            doc != null && pl != null && pendingNo == doc.receiptNo -> {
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
            (doc == null || pl == null) && pendingNo != null -> {
                // Process death while the picker was open (M12 fix
                // round 1): the pending number survived but the
                // ViewModel is still reloading, so document/plan
                // are null. Await the matching reload (bounded)
                // instead of failing a valid user choice; the
                // failure card shows only if it never arrives.
                scope.launch {
                    actionBusy = true
                    actionError = null
                    try {
                        val awaited = awaitReceiptDocument(
                            viewModel.uiState,
                            pendingNo,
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

    val effectiveOnPrint: (ReceiptDocument, ReceiptPlan) -> Unit = onPrint ?: { doc, pl ->
        actionError = null
        try {
            ReceiptPrintAdapter.printReceipt(context, doc, pl)
        } catch (e: IllegalStateException) {
            // Missing PrintManager (adapter contract).
            actionError = DOCUMENT_PRINT_UNAVAILABLE
        } catch (e: Exception) {
            actionError = DOCUMENT_PRINT_FAILURE
        }
    }
    val effectiveOnShare: (ReceiptDocument, ReceiptPlan) -> Unit = onShare ?: { doc, pl ->
        actionError = null
        scope.launch {
            actionBusy = true
            try {
                val file = withContext(Dispatchers.IO) {
                    val cacheFile = receiptCacheFile(context, doc)
                    cacheFile.outputStream().use { output ->
                        ReceiptPdfRenderer.writePdfTo(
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
                    Intent.createChooser(receiptShareIntent(contentUri), "Share receipt"),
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
    val effectiveOnSave: (ReceiptDocument, ReceiptPlan) -> Unit = onSave ?: { doc, _ ->
        actionError = null
        pendingSaveReceiptNo = doc.receiptNo
        try {
            saveLauncher.launch(receiptPdfFileName(doc.receiptNo))
        } catch (e: Exception) {
            pendingSaveReceiptNo = null
            actionError = DOCUMENT_SAVE_FAILURE
        }
    }

    val actionsEnabled = document != null && plan != null && !actionBusy
    val title = if (document != null) {
        "Receipt - ${document.receiptNo}"
    } else {
        "Receipt"
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screenPadding = if (maxWidth >= ReceiptMediumBreakpoint) {
            ShoppiSpacing.screenHorizontalTablet
        } else {
            ShoppiSpacing.screenHorizontalPhone
        }
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = screenPadding, vertical = ShoppiSpacing.small),
            ) {
                ShoppiTextButton(
                    text = "Back",
                    onClick = onBack,
                    modifier = Modifier.testTag("receiptDocumentBackButton"),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = screenPadding),
            ) {
                ShoppiButton(
                    text = "Print",
                    onClick = {
                        if (document != null && plan != null) {
                            effectiveOnPrint(document, plan)
                        }
                    },
                    enabled = actionsEnabled,
                    leadingIcon = ShoppiIcons.Print,
                    modifier = Modifier.testTag("receiptDocumentPrintButton"),
                )
                ShoppiOutlinedButton(
                    text = "Share",
                    onClick = {
                        if (document != null && plan != null) {
                            effectiveOnShare(document, plan)
                        }
                    },
                    enabled = actionsEnabled,
                    leadingIcon = ShoppiIcons.Share,
                    modifier = Modifier.testTag("receiptDocumentShareButton"),
                )
                ShoppiOutlinedButton(
                    text = "Save",
                    onClick = {
                        if (document != null && plan != null) {
                            effectiveOnSave(document, plan)
                        }
                    },
                    enabled = actionsEnabled,
                    leadingIcon = ShoppiIcons.Download,
                    modifier = Modifier.testTag("receiptDocumentSaveButton"),
                )
            }

            if (actionError != null) {
                ShoppiCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = screenPadding)
                        .padding(top = ShoppiSpacing.medium)
                        .shoppiPoliteLiveRegion()
                        .testTag("receiptDocumentActionError"),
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
                state.loading && document == null -> {
                    ShoppiLoadingState(
                        message = "Loading receipt...",
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("receiptDocumentLoading"),
                    )
                }
                state.loadError != null -> {
                    ShoppiErrorState(
                        title = "Failed to load receipt",
                        message = state.loadError.orEmpty(),
                        onRetry = { viewModel.retry() },
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("receiptDocumentLoadError"),
                    )
                }
                state.notFound || document == null || plan == null -> {
                    ShoppiEmptyState(
                        title = "Receipt not found",
                        message = "This receipt may have been deleted.",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(screenPadding)
                            .testTag("receiptDocumentNotFound"),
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
                                ReceiptDocumentSheet(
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
