package com.shoppi.feature.invoices.document

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.InvoiceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val LOAD_ERROR_MESSAGE = "Could not load this invoice. Please try again."

/**
 * Invoice document preview state (M12 Task 6, spec section 9):
 * the shared [InvoiceDocument] plus its [InvoiceLayoutPlan] built
 * from the stored snapshot, or the not-found / load-error states.
 * The plan is built here (via [planInvoicePages]) so the preview
 * and the PDF renderer paginate identically.
 */
data class InvoiceDocumentUiState(
    val loading: Boolean = true,
    val document: InvoiceDocument? = null,
    val plan: InvoiceLayoutPlan? = null,
    val notFound: Boolean = false,
    val loadError: String? = null,
)

/**
 * Invoice document preview ViewModel (M12 Task 6).
 *
 * The public constructor takes the repository plus the session
 * company and the invoice id; the internal primary constructor
 * takes the load seam, mirroring InvoiceDetailViewModel:49-65.
 * Print/Share/Save actions are screen callbacks (Tasks 8-9), so
 * this ViewModel only owns the document load.
 */
class InvoiceDocumentViewModel internal constructor(
    private val companyId: String,
    private val invoiceId: String,
    private val loadDetail: suspend (companyId: String, invoiceId: String) -> InvoiceDetail?,
    private val planningDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    constructor(
        invoiceRepository: InvoiceRepository,
        companyId: String,
        invoiceId: String,
    ) : this(
        companyId = companyId,
        invoiceId = invoiceId,
        loadDetail = invoiceRepository::invoiceById,
    )

    private val _uiState = MutableStateFlow(InvoiceDocumentUiState())
    val uiState: StateFlow<InvoiceDocumentUiState> = _uiState.asStateFlow()

    private var loadJob: kotlinx.coroutines.Job? = null

    init {
        load()
    }

    /** (Re)load the snapshot read and rebuild document + plan. */
    fun load() {
        loadJob?.cancel()
        _uiState.update { it.copy(loading = true, loadError = null) }
        loadJob = viewModelScope.launch {
            try {
                val detail = loadDetail(companyId, invoiceId)
                ensureActive()
                if (detail == null) {
                    _uiState.update {
                        it.copy(
                            loading = false,
                            document = null,
                            plan = null,
                            notFound = true,
                            loadError = null,
                        )
                    }
                    return@launch
                }
                // Builder + plan stay inside the try: a formatting or
                // pagination failure must surface as loadError, never
                // escape the coroutine (loading forever / crash).
                val (document, plan) = withContext(planningDispatcher) {
                    val document = buildInvoiceDocument(detail)
                    ensureActive()
                    document to planInvoicePages(document)
                }
                _uiState.update {
                    it.copy(
                        loading = false,
                        document = document,
                        plan = plan,
                        notFound = false,
                        loadError = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                _uiState.update {
                    it.copy(
                        loading = false,
                        document = null,
                        plan = null,
                        notFound = false,
                        loadError = LOAD_ERROR_MESSAGE,
                    )
                }
            }
        }
    }

    /** Retry after a load failure (error-state affordance). */
    fun retry() = load()
}
