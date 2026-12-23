package com.shoppi.feature.ledgers.document

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.ledger.LedgerRepository
import com.shoppi.data.ledger.StatementData
import com.shoppi.data.settings.CompanySettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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
import java.time.LocalDate

private const val LOAD_ERROR_MESSAGE = "Could not load this statement. Please try again."

/**
 * Non-blocking stale-refresh warning (web `CustomerStatementDialog.tsx:150-159`):
 * a failed background refresh keeps the last loaded data and shows this text
 * with a Retry affordance instead of a blocking error screen.
 */
const val REFRESH_WARNING_MESSAGE =
    "Could not refresh this statement. Showing the last loaded data."

/**
 * Web-verbatim missing-customer surface (`customer-documents.ts:19`,
 * spec Dv8): a null statement load renders exactly this text with
 * no retry affordance. The screen renders this constant.
 */
const val STATEMENT_CUSTOMER_NOT_FOUND_MESSAGE: String = "Customer not found"

/**
 * Statement document preview state (M14 Task 7, spec section 8):
 * the shared [StatementDocument] plus its [planStatementPages]
 * plan built from the statement load and the live company header,
 * or the not-found / load-error states.
 */
data class StatementDocumentUiState(
    val loading: Boolean = true,
    val document: StatementDocument? = null,
    val plan: List<StatementPagePlan>? = null,
    val notFound: Boolean = false,
    /** Blocking error — only when no document has ever been loaded. */
    val loadError: String? = null,
    /** Non-blocking warning — last loaded document retained on refresh failure. */
    val refreshWarning: String? = null,
)

/**
 * Statement document preview ViewModel (M14 Task 7, adapted from
 * M13 ReceiptDocumentViewModel / M12 InvoiceDocumentViewModel).
 *
 * The public constructor takes the ledger repository (statement
 * load), the company-settings repository (live letterhead read),
 * the session company and an injectable today provider (spec B8:
 * `asOf` is today, captured at load, web `todayIso()` parity). The
 * internal primary constructor takes load seams, mirroring the
 * Task 4/5 ledger VMs: tests drive fakes, production delegates to
 * [LedgerRepository.statementData] and
 * [CompanySettingsRepository.observeCompany] first emission.
 * Print/Share/Save are screen callbacks (Task 8), so this
 * ViewModel only owns the document load. A missing company row is
 * a load error (the customer exists but the letterhead cannot be
 * built); a null statement load is the "Customer not found"
 * not-found state.
 */
class StatementDocumentViewModel internal constructor(
    private val companyId: String,
    private val todayProvider: () -> LocalDate,
    private val loadStatementData: suspend (companyId: String, partyId: String) -> StatementData?,
    private val loadCompany: suspend (companyId: String) -> StatementCompanyHeader?,
    private val planningDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    constructor(
        ledgerRepository: LedgerRepository,
        companySettingsRepository: CompanySettingsRepository,
        companyId: String,
        todayProvider: () -> LocalDate = { LocalDate.now() },
    ) : this(
        companyId = companyId,
        todayProvider = todayProvider,
        loadStatementData = ledgerRepository::statementData,
        loadCompany = { id ->
            companySettingsRepository.observeCompany(id).first()?.let { company ->
                StatementCompanyHeader(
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

    private val _uiState = MutableStateFlow(StatementDocumentUiState())
    val uiState: StateFlow<StatementDocumentUiState> = _uiState.asStateFlow()

    private var partyId: String? = null

    /**
     * One-shot load with [retry]: the host calls [load] only when the partyId
     * arg changes (LedgersNavHost `LaunchedEffect(partyId)`), never on
     * recomposition. A new load cancels the in-flight one and bumps a
     * generation so a stale completion can never overwrite the newer
     * party's snapshot (LedgerDetailViewModel precedent).
     */
    private var loadJob: Job? = null
    private var loadGeneration = 0

    /** Load (or reload) the statement snapshot for [partyId]. */
    fun load(partyId: String) {
        this.partyId = partyId
        val generation = ++loadGeneration
        loadJob?.cancel()
        // A refresh clears the previous warning but keeps the last loaded
        // document/plan on screen until the new snapshot arrives (web
        // cached-data behaviour).
        _uiState.update { it.copy(loading = true, loadError = null, refreshWarning = null) }
        loadJob = viewModelScope.launch {
            try {
                val data = withContext(planningDispatcher) { loadStatementData(companyId, partyId) }
                if (generation != loadGeneration) return@launch
                if (data == null) {
                    _uiState.update {
                        it.copy(
                            loading = false,
                            document = null,
                            plan = null,
                            notFound = true,
                            loadError = null,
                            refreshWarning = null,
                        )
                    }
                    return@launch
                }
                // Company read + builder + plan stay inside the
                // try: a formatting or pagination failure must
                // surface as loadError, never escape (M12/M13
                // pattern). The builder packs the company address
                // rows; customer lines arrive deduped and uncapped
                // from the data load and wrap in the plan/sheet.
                val company = loadCompany(companyId)
                if (generation != loadGeneration) return@launch
                val header = company
                    ?: throw IllegalStateException("Company not found for statement document.")
                val (document, plan) = withContext(planningDispatcher) {
                    val document = buildStatement(
                        data = data,
                        company = header,
                        asOfIso = todayProvider().toString(),
                    )
                    ensureActive()
                    document to planStatementPages(document)
                }
                if (generation != loadGeneration) return@launch
                _uiState.update {
                    it.copy(
                        loading = false,
                        document = document,
                        plan = plan,
                        notFound = false,
                        loadError = null,
                        refreshWarning = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Same generation guard as the success paths
                // (LedgerDetailViewModel.kt:178): a stale load that throws
                // after a newer party succeeded is dropped silently.
                if (generation != loadGeneration) return@launch
                _uiState.update { current ->
                    if (current.document == null) {
                        // No prior data: blocking error (web
                        // `blockingErrorFromQuery = !documents && queryError`).
                        current.copy(
                            loading = false,
                            document = null,
                            plan = null,
                            notFound = false,
                            loadError = LOAD_ERROR_MESSAGE,
                            refreshWarning = null,
                        )
                    } else {
                        // A failed background refresh must not hide cached
                        // printable data (web `staleWarning`): keep the
                        // document/plan and surface a non-blocking warning
                        // whose Retry calls load() with the latest partyId.
                        current.copy(
                            loading = false,
                            notFound = false,
                            loadError = null,
                            refreshWarning = REFRESH_WARNING_MESSAGE,
                        )
                    }
                }
            }
        }
    }

    /** Retry the last load after a failure (error-state affordance). */
    fun retry() {
        partyId?.let { load(it) }
    }
}
