package com.shoppi.feature.purchaseorders.document

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.clock.Clock
import com.shoppi.data.clock.WallClock
import com.shoppi.data.purchase.PurchaseOrderRepository
import com.shoppi.data.settings.CompanySettingsRepository
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.model.purchase.PurchaseOrder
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
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val LOAD_ERROR_MESSAGE = "Could not load the purchase order. Please try again."

/**
 * Generated footer timestamp (web `POPrintView.tsx:152` pattern
 * `MMM d, yyyy h:mm a` at the local zone; English month names
 * per the model purchase-date formatter precedent).
 */
private val generatedDisplayFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a", Locale.ENGLISH)

/**
 * PO document preview state (M16 Task 12; M15
 * DaybookDocumentUiState precedent): the shared
 * [PurchaseOrderDocument] plus its [PurchaseOrderPlan]
 * computed once at load, or the load-error state. Idle by
 * default (`loading = false`, no document): the load is
 * explicit ([open] at sheet open), so the host's
 * process-death recovery can tell "never loaded" from "load
 * in flight".
 */
data class PurchaseOrderDocumentUiState(
    val loading: Boolean = false,
    val document: PurchaseOrderDocument? = null,
    val plan: PurchaseOrderPlan? = null,
    val loadError: String? = null,
)

/**
 * PO document preview ViewModel (M16 Task 12, adapted from
 * M15 DaybookDocumentViewModel / M13 ReceiptDocumentViewModel).
 *
 * The public constructor takes the PO repository, the
 * company-settings repository (letterhead read), the session
 * company and the injected [Clock]; the internal primary
 * constructor takes load seams (repository/DAO-backed classes
 * are concrete finals, so JVM tests drive fakes): production
 * delegates to [PurchaseOrderRepository.orderDetail] and
 * [CompanySettingsRepository.observeCompany] first emission.
 * Print/Share/Save are sheet callbacks, so this ViewModel only
 * owns the document load.
 *
 * [open] captures the poId synchronously at tap time (M15 T10
 * ruling) and runs the detail fetch + company read + builder +
 * plan inside the same guarded try: any failure — fetch error,
 * missing/tombstoned/other-company order, missing company —
 * publishes [PurchaseOrderDocumentUiState.loadError] (the sheet
 * still opens with Retry, which re-runs the fetch) instead of
 * escaping the host. Generation-guarded: a new open supersedes
 * the previous one (previous job cancelled AND a generation
 * counter checked before publishing), so a late-finishing
 * superseded load — even one whose loader ignores
 * cancellation — never overwrites the latest snapshot. The
 * previous document/plan are cleared at open start so the
 * save await can never grab a stale order's document, and a
 * failed open never leaves a stale document behind. The
 * generated display string is produced here from
 * [Clock.nowMillis] at the local zone (`MMM d, yyyy h:mm a`);
 * [CancellationException] always propagates.
 */
class PurchaseOrderDocumentViewModel internal constructor(
    private val companyId: String,
    private val loadDetail: suspend (companyId: String, poId: String) -> PurchaseOrder?,
    private val loadCompany: suspend (companyId: String) -> CompanyEntity?,
    private val clock: Clock,
    private val planningDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    constructor(
        repository: PurchaseOrderRepository,
        companySettingsRepository: CompanySettingsRepository,
        companyId: String,
        clock: Clock = WallClock,
    ) : this(
        companyId = companyId,
        loadDetail = repository::orderDetail,
        loadCompany = { id -> companySettingsRepository.observeCompany(id).first() },
        clock = clock,
    )

    private val _uiState = MutableStateFlow(PurchaseOrderDocumentUiState())
    val uiState: StateFlow<PurchaseOrderDocumentUiState> = _uiState.asStateFlow()

    private var generation: Int = 0
    private var loadJob: Job? = null
    private var lastPoId: String? = null

    /**
     * Open (or reload) the printable snapshot for [poId]: the
     * id is captured synchronously now; the fetch itself runs
     * inside the guarded try in the launched load.
     */
    fun open(poId: String) {
        lastPoId = poId
        val myGeneration = ++generation
        loadJob?.cancel()
        // Clear any previous snapshot up front: the save await
        // must wait for THIS load's document, never a stale order.
        _uiState.update {
            it.copy(loading = true, document = null, plan = null, loadError = null)
        }
        loadJob = viewModelScope.launch {
            try {
                // Detail fetch + company read + builder + plan
                // all stay inside the try: any failure must
                // surface as loadError, never escape (M12-M15
                // pattern).
                val detail = loadDetail(companyId, poId)
                    ?: throw IllegalStateException("Purchase order not found for document.")
                val company = loadCompany(companyId)
                    ?: throw IllegalStateException("Company not found for purchase order document.")
                val generatedDisplay = generatedDisplayFormatter.format(
                    Instant.ofEpochMilli(clock.nowMillis())
                        .atZone(ZoneId.systemDefault()),
                )
                val (document, plan) = withContext(planningDispatcher) {
                    val document = purchaseOrderDocument(
                        detail = detail,
                        company = company,
                        generatedDisplay = generatedDisplay,
                    )
                    ensureActive()
                    document to PurchaseOrderLayoutPlan.compute(document)
                }
                if (myGeneration != generation) return@launch
                _uiState.update {
                    if (myGeneration != generation) {
                        it
                    } else {
                        it.copy(
                            loading = false,
                            document = document,
                            plan = plan,
                            loadError = null,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (myGeneration == generation) {
                    _uiState.update {
                        it.copy(
                            loading = false,
                            document = null,
                            plan = null,
                            loadError = LOAD_ERROR_MESSAGE,
                        )
                    }
                }
            }
        }
    }

    /**
     * Retry the last [open] after a failure (error-state
     * affordance): re-runs the whole fetch for the same poId.
     */
    fun retry() {
        lastPoId?.let { open(it) }
    }
}
