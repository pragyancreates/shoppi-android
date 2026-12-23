package com.shoppi.feature.receipts.document

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.receipt.ReceiptDetail
import com.shoppi.data.receipt.ReceiptRepository
import com.shoppi.data.settings.CompanySettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val LOAD_ERROR_MESSAGE = "Could not load this receipt. Please try again."

/**
 * Company letterhead read for the receipt document (spec section
 * 9): the current company settings row mapped to the builder's
 * inputs. Address lines follow the invoice seller-lines shape
 * (InvoiceRepository detail read): line1/line2/city/state/
 * pincode, trimmed, blanks dropped; the builder packs them.
 */
internal data class ReceiptCompanyInfo(
    val name: String,
    val addressLines: List<String>,
    val gstin: String?,
    val phone: String?,
    val email: String?,
)

/**
 * Receipt document preview state (M13 Task 9, spec section 9):
 * the shared [ReceiptDocument] plus its [ReceiptPlan] built from
 * the stored receipt snapshot and the company settings read, or
 * the not-found / load-error states.
 */
data class ReceiptDocumentUiState(
    val loading: Boolean = true,
    val document: ReceiptDocument? = null,
    val plan: ReceiptPlan? = null,
    val notFound: Boolean = false,
    val loadError: String? = null,
)

/**
 * Receipt document preview ViewModel (M13 Task 9, adapted from
 * M12 InvoiceDocumentViewModel).
 *
 * The public constructor takes the receipt repository, the
 * company-settings repository (letterhead read), the session
 * company and the receipt id; the internal primary constructor
 * takes load seams, mirroring ReceiptDetailViewModel: tests
 * drive fakes, production delegates to
 * [ReceiptRepository.receiptById] and
 * [CompanySettingsRepository.observeCompany] first emission.
 * Print/Share/Save are screen callbacks, so this ViewModel only
 * owns the document load. A missing company row is a load error
 * (the receipt exists but its letterhead cannot be built).
 */
class ReceiptDocumentViewModel internal constructor(
    private val companyId: String,
    private val receiptId: String,
    private val loadDetail: suspend (companyId: String, receiptId: String) -> ReceiptDetail?,
    private val loadCompany: suspend (companyId: String) -> ReceiptCompanyInfo?,
    private val planningDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    constructor(
        receiptRepository: ReceiptRepository,
        companySettingsRepository: CompanySettingsRepository,
        companyId: String,
        receiptId: String,
    ) : this(
        companyId = companyId,
        receiptId = receiptId,
        loadDetail = receiptRepository::receiptById,
        loadCompany = { id ->
            companySettingsRepository.observeCompany(id).first()?.let { company ->
                ReceiptCompanyInfo(
                    name = company.name,
                    addressLines = listOfNotNull(
                        company.addressLine1, company.addressLine2,
                        company.city, company.state, company.pincode,
                    ).map { it.trim() }.filter { it.isNotEmpty() },
                    gstin = company.gstin,
                    phone = company.phone,
                    email = company.email,
                )
            }
        },
    )

    private val _uiState = MutableStateFlow(ReceiptDocumentUiState())
    val uiState: StateFlow<ReceiptDocumentUiState> = _uiState.asStateFlow()

    private var loadJob: kotlinx.coroutines.Job? = null

    init {
        load()
    }

    /** (Re)load the snapshot reads and rebuild document + plan. */
    fun load() {
        loadJob?.cancel()
        _uiState.update { it.copy(loading = true, loadError = null) }
        loadJob = viewModelScope.launch {
            try {
                val detail = loadDetail(companyId, receiptId)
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
                // Company read + builder + plan stay inside the
                // try: a formatting or pagination failure must
                // surface as loadError, never escape (M12 pattern).
                val company = loadCompany(companyId)
                    ?: throw IllegalStateException("Company not found for receipt document.")
                val (document, plan) = withContext(planningDispatcher) {
                    val document = ReceiptDocumentBuilder.build(
                        detail = detail,
                        companyName = company.name,
                        companyAddressLines = company.addressLines,
                        companyGstin = company.gstin,
                        companyPhone = company.phone,
                        companyEmail = company.email,
                    )
                    ensureActive()
                    document to ReceiptLayoutPlan.calculate(document)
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
