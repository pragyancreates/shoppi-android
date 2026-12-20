package com.shoppi.feature.ledgers.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.shoppi.data.ledger.LedgerDetail
import com.shoppi.data.ledger.LedgerHistoryRow
import com.shoppi.data.ledger.LedgerOpenInvoice
import com.shoppi.data.ledger.LedgerRepository
import com.shoppi.data.party.CustomerDebtSummary
import com.shoppi.data.user.RolePermissions
import com.shoppi.feature.ledgers.list.LEDGER_PAGE_SIZE
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val LOAD_ERROR_MESSAGE = "Could not load this ledger. Please try again."

/**
 * Ledger detail state (M14 spec section 6; web parity
 * `CustomerLedgerDetail.tsx` + `src/lib/ledger-filters.ts`
 * `buildLedgerHistoryRows` (166-219)): the outstanding snapshot
 * comes from the delegated [CustomerDebtSummary] so the numbers
 * match the Customers and Receipts surfaces, and the merged
 * Sale/Receipt history pages separately through [history].
 *
 * The action flags are role-derived once at init (the
 * CustomersViewModel `RolePermissions.allows` pattern):
 * [Loaded.canReceivePayment] from BILLING (both roles today) and
 * [Loaded.canEditOpeningDebt] from EDIT_OPENING_DEBT (admin
 * only). The repository re-checks permissions on its own writes;
 * these flags only gate affordances.
 */
sealed interface LedgerDetailUiState {

    /** Nothing loaded yet, or a load is in flight. */
    data object Loading : LedgerDetailUiState

    /** The party is missing/tombstoned/not a customer (spec Dv8 detail side). */
    data object NotFound : LedgerDetailUiState

    /** A storage failure; retryable via [LedgerDetailViewModel.retry]. */
    data class Error(val message: String) : LedgerDetailUiState

    /** The loaded snapshot for one party. */
    data class Loaded(
        val partyId: String,
        val summary: CustomerDebtSummary,
        val openInvoices: List<LedgerOpenInvoice>,
        val canReceivePayment: Boolean,
        val canEditOpeningDebt: Boolean,
    ) : LedgerDetailUiState
}

/**
 * Ledger detail ViewModel (M14 Task 5, spec section 6).
 *
 * The public constructor takes the session company/role resolved
 * by the app graph ([LedgerRepository.ledgerDetail] /
 * [LedgerRepository.historyPagingSource]); the internal primary
 * constructor takes detail/history provider seams, mirroring
 * LedgerListViewModel (Task 4): LedgerRepository is a concrete
 * final class, so tests cannot subclass it — production delegates
 * the seams to the repository and builds the history Pager here
 * (25/page, [LEDGER_PAGE_SIZE], receipts precedent).
 *
 * [load] is one-shot with [retry]: a second load cancels the
 * first (CustomersViewModel detail-job precedent), stale
 * completions never land, and a successful load rebuilds the
 * history pager for that party by publishing a fresh history key
 * (the generation makes even a same-party reload rebuild).
 *
 * History rows carry no running balance (spec Dv14, web parity);
 * the import banner rule (Dv7) is a screen concern over the
 * loaded paging snapshot.
 */
class LedgerDetailViewModel internal constructor(
    private val companyId: String,
    private val role: Role,
    private val loadDetail: suspend (companyId: String, partyId: String) -> LedgerDetail?,
    private val historyFlow: (
        companyId: String,
        partyId: String,
    ) -> Flow<PagingData<LedgerHistoryRow>>,
) : ViewModel() {

    constructor(
        ledgerRepository: LedgerRepository,
        companyId: String,
        role: Role,
    ) : this(
        companyId = companyId,
        role = role,
        loadDetail = ledgerRepository::ledgerDetail,
        historyFlow = { cid, partyId ->
            Pager(
                PagingConfig(
                    pageSize = LEDGER_PAGE_SIZE,
                    initialLoadSize = LEDGER_PAGE_SIZE,
                ),
            ) {
                ledgerRepository.historyPagingSource(cid, partyId)
            }.flow
        },
    )

    private val canReceivePayment: Boolean =
        RolePermissions.allows(role, Permission.BILLING)
    private val canEditOpeningDebt: Boolean =
        RolePermissions.allows(role, Permission.EDIT_OPENING_DEBT)

    private val _uiState = MutableStateFlow<LedgerDetailUiState>(LedgerDetailUiState.Loading)

    /** One-shot detail state; see [LedgerDetailUiState]. */
    val uiState: StateFlow<LedgerDetailUiState> = _uiState.asStateFlow()

    private data class HistoryKey(
        val companyId: String,
        val partyId: String,
        val generation: Int = 0,
    )

    private val historyKey = MutableStateFlow<HistoryKey?>(null)

    /**
     * Merged Sale/Receipt history for the loaded party, shared as
     * a StateFlow so the screen collects one upstream Pager per
     * loaded party (flatMapLatest on the loaded-party key,
     * cachedIn the ViewModel scope — list precedent). Empty until
     * the first successful load.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val history: StateFlow<PagingData<LedgerHistoryRow>> = historyKey
        .filterNotNull()
        .flatMapLatest { key ->
            historyFlow(key.companyId, key.partyId)
                .cachedIn(viewModelScope)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, PagingData.empty())

    private var detailJob: Job? = null
    private var currentPartyId: String? = null

    /** Bumped per load so stale completions and same-party reloads are distinguished. */
    private var loadGeneration = 0

    /**
     * Load the detail snapshot for [partyId]; a null repository
     * result is the not-found state and a storage failure is the
     * retryable error state (nothing launched here may crash the
     * screen — the CustomersViewModel detail-load precedent).
     */
    fun load(partyId: String) {
        currentPartyId = partyId
        val generation = ++loadGeneration
        _uiState.value = LedgerDetailUiState.Loading
        detailJob?.cancel()
        detailJob = viewModelScope.launch {
            val detail = try {
                loadDetail(companyId, partyId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != loadGeneration) return@launch
                _uiState.value = LedgerDetailUiState.Error(LOAD_ERROR_MESSAGE)
                return@launch
            }
            if (generation != loadGeneration) return@launch
            if (detail == null) {
                _uiState.value = LedgerDetailUiState.NotFound
                return@launch
            }
            _uiState.value = LedgerDetailUiState.Loaded(
                partyId = partyId,
                summary = detail.summary,
                openInvoices = detail.openInvoices,
                canReceivePayment = canReceivePayment,
                canEditOpeningDebt = canEditOpeningDebt,
            )
            historyKey.value = HistoryKey(
                companyId = companyId,
                partyId = partyId,
                generation = generation,
            )
        }
    }

    /** Retry the last requested party (error-state affordance); no-op before any load. */
    fun retry() {
        val partyId = currentPartyId ?: return
        load(partyId)
    }
}
