@file:OptIn(ExperimentalLayoutApi::class)

package com.shoppi.feature.invoices.document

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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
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
import com.shoppi.feature.invoices.list.InvoiceMediumBreakpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

private const val DOCUMENT_PRINT_UNAVAILABLE = "Printing is not available on this device."
private const val DOCUMENT_PRINT_FAILURE = "Could not print the invoice. Please try again."
private const val DOCUMENT_SHARE_NO_APP = "No app available to share the invoice."
private const val DOCUMENT_SHARE_FAILURE = "Could not share the invoice. Please try again."
private const val DOCUMENT_SAVE_FAILURE = "Could not save the invoice. Please try again."
private const val DOCUMENT_SAVE_AWAIT_TIMEOUT_MS = 10_000L

/**
 * Invoice document preview screen (M12 Tasks 6/9, spec sections
 * 9/11): top bar with Back + `Tax Invoice - {invoiceNo}` title and
 * Print / Share / Save actions, and the vertically scrolling
 * planned sheets (tablet: centered max-width column). Loading /
 * not-found / load-error states use the detail-screen DS
 * precedents with document* test tags.
 *
 * Actions default to the real production paths (PrintManager,
 * cache-file share via FileProvider, SAF CreateDocument); a
 * caller-supplied callback replaces its action (Catalog
 * onPrintLabel seam precedent - device tests capture them).
 * Failures never crash and never silently no-op: they render the
 * in-screen `documentActionError` message card and return to
 * idle. While a share/save PDF is generating, all actions are
 * disabled.
 */
@Composable
fun InvoiceDocumentScreen(
    viewModel: InvoiceDocumentViewModel,
    onBack: () -> Unit,
    onPrint: ((InvoiceDocument, InvoiceLayoutPlan) -> Unit)? = null,
    onShare: ((InvoiceDocument, InvoiceLayoutPlan) -> Unit)? = null,
    onSave: ((InvoiceDocument, InvoiceLayoutPlan) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val document = state.document
    val plan = state.plan
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var actionError by remember { mutableStateOf<String?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    // Invoice number of the in-flight SAF save (saveable so
    // recreation between picker launch and result cannot lose
    // which document the chosen URI belongs to; Catalog CSV
    // pending-text precedent).
    var pendingSaveInvoiceNo by rememberSaveable { mutableStateOf<String?>(null) }
    val currentDocument by rememberUpdatedState(document)
    val currentPlan by rememberUpdatedState(plan)
    // D10: host-owned so the reset button can live in fixed chrome outside
    // the verticalScroll (visible on every page of a multi-page document).
    val zoomState = rememberShoppiDocumentZoomState()

    val writeSavedPdf: suspend (InvoiceDocument, InvoiceLayoutPlan, Uri) -> Unit =
        { doc, pl, uri ->
            withContext(Dispatchers.IO) {
                val stream = context.contentResolver.openOutputStream(uri)
                    ?: throw IOException("No output stream for save URI")
                stream.use { output ->
                    InvoicePdfRenderer.writePdfTo(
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
        val pendingNo = pendingSaveInvoiceNo
        pendingSaveInvoiceNo = null
        // Null URI is the user cancelling the picker: silent.
        if (uri == null) return@rememberLauncherForActivityResult
        when {
            doc != null && pl != null && pendingNo == doc.invoiceNo -> {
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
                // Process death while the picker was open (fix
                // round 1): the pending number survived but the
                // ViewModel is still reloading, so document/plan
                // are null. Await the matching reload (bounded)
                // instead of failing a valid user choice; the
                // failure card shows only if it never arrives.
                scope.launch {
                    actionBusy = true
                    actionError = null
                    try {
                        val awaited = awaitDocument(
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

    val effectiveOnPrint: (InvoiceDocument, InvoiceLayoutPlan) -> Unit = onPrint ?: { doc, pl ->
        actionError = null
        try {
            InvoicePrintAdapter.printInvoice(context, doc, pl)
        } catch (e: IllegalStateException) {
            // Missing PrintManager (adapter contract, Task 8).
            actionError = DOCUMENT_PRINT_UNAVAILABLE
        } catch (e: Exception) {
            actionError = DOCUMENT_PRINT_FAILURE
        }
    }
    val effectiveOnShare: (InvoiceDocument, InvoiceLayoutPlan) -> Unit = onShare ?: { doc, pl ->
        actionError = null
        scope.launch {
            actionBusy = true
            try {
                val file = withContext(Dispatchers.IO) {
                    val cacheFile = invoiceCacheFile(context, doc)
                    cacheFile.outputStream().use { output ->
                        InvoicePdfRenderer.writePdfTo(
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
                    Intent.createChooser(invoiceShareIntent(contentUri), "Share invoice"),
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
    val effectiveOnSave: (InvoiceDocument, InvoiceLayoutPlan) -> Unit = onSave ?: { doc, _ ->
        actionError = null
        pendingSaveInvoiceNo = doc.invoiceNo
        try {
            saveLauncher.launch(invoicePdfFileName(doc.invoiceNo))
        } catch (e: Exception) {
            pendingSaveInvoiceNo = null
            actionError = DOCUMENT_SAVE_FAILURE
        }
    }

    val actionsEnabled = document != null && plan != null && !actionBusy
    val title = if (document != null) {
        "Tax Invoice - ${document.invoiceNo}"
    } else {
        "Tax Invoice"
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screenPadding = if (maxWidth >= InvoiceMediumBreakpoint) {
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
                    modifier = Modifier.testTag("documentBackButton"),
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
                    modifier = Modifier.testTag("documentPrintButton"),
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
                    modifier = Modifier.testTag("documentShareButton"),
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
                    modifier = Modifier.testTag("documentSaveButton"),
                )
            }

            if (actionError != null) {
                ShoppiCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = screenPadding)
                        .padding(top = ShoppiSpacing.medium)
                        .shoppiPoliteLiveRegion()
                        .testTag("documentActionError"),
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
                        message = "Loading invoice...",
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("documentLoading"),
                    )
                }
                state.loadError != null -> {
                    ShoppiErrorState(
                        title = "Failed to load invoice",
                        message = state.loadError.orEmpty(),
                        onRetry = { viewModel.retry() },
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("documentLoadError"),
                    )
                }
                state.notFound || document == null || plan == null -> {
                    ShoppiEmptyState(
                        title = "Invoice not found",
                        message = "This invoice may have been deleted.",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(screenPadding)
                            .testTag("documentNotFound"),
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
                                InvoiceDocumentSheet(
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
