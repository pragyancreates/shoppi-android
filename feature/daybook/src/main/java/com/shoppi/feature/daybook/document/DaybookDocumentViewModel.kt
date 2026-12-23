package com.shoppi.feature.daybook.document

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.shoppi.data.settings.CompanySettingsRepository
import com.shoppi.model.daybook.DaybookEntry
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

private const val LOAD_ERROR_MESSAGE = "Could not load the daybook. Please try again."

/**
 * Company letterhead read for the daybook document (M15 Task 10):
 * the current company settings row mapped to the builder's inputs,
 * mirroring the M13 ReceiptCompanyInfo / M14 StatementCompanyHeader
 * mapping (address lines line1/line2/city/state/pincode, trimmed,
 * blanks dropped; the builder packs them).
 */
internal data class DaybookCompanyInfo(
    val name: String,
    val addressLines: List<String>,
    val gstin: String?,
    val phone: String?,
)

/**
 * Daybook document preview state (M15 Task 10; M13
 * ReceiptDocumentUiState precedent): the shared [DaybookDocument]
 * plus its [DaybookPlan], or the load-error state. Idle by default
 * (`loading = false`, no document): unlike receipts/statements the
 * load is explicit (`load(entries, fromIso, toIso)` at sheet open),
 * so the host's process-death recovery can tell "never loaded"
 * from "load in flight".
 */
data class DaybookDocumentUiState(
    val loading: Boolean = false,
    val document: DaybookDocument? = null,
    val plan: DaybookPlan? = null,
    val loadError: String? = null,
)

/**
 * Daybook document preview ViewModel (M15 Task 10, adapted from
 * M13 ReceiptDocumentViewModel / M14 StatementDocumentViewModel).
 *
 * The public constructor takes the company-settings repository
 * (letterhead read), the session company and the today seam; the
 * internal primary constructor takes load seams, mirroring the
 * receipt/statement VMs: tests drive fakes, production delegates
 * to [CompanySettingsRepository.observeCompany] first emission.
 * Print/Share/Save are sheet callbacks, so this ViewModel only
 * owns the document load.
 *
 * [load] snapshots the entries + bounds handed in at sheet open;
 * [loadFromEntries] (fix round 1) instead runs the caller's entry
 * fetch inside the same guarded try, so a fetch failure publishes
 * [loadError] (the sheet still opens with Retry, which re-runs the
 * fetch) instead of escaping the host. Both entry points are
 * generation-guarded: a new load supersedes the previous one
 * (previous job cancelled AND a generation counter checked before
 * publishing), so a late-finishing superseded load/fetch — even one
 * whose loader ignores cancellation — never overwrites the latest
 * snapshot. The previous document/plan are cleared at load start
 * so the save await (ruling R8) can never grab a stale-range
 * document. A missing company row or any fetch/company/builder/
 * plan failure is a [loadError] state, never a crash;
 * [CancellationException] always propagates.
 */
class DaybookDocumentViewModel internal constructor(
    private val companyId: String,
    private val loadCompany: suspend (companyId: String) -> DaybookCompanyInfo?,
    private val todayProvider: () -> LocalDate,
    private val planningDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    constructor(
        companySettingsRepository: CompanySettingsRepository,
        companyId: String,
        todayProvider: () -> LocalDate = LocalDate::now,
    ) : this(
        companyId = companyId,
        loadCompany = { id ->
            companySettingsRepository.observeCompany(id).first()?.let { company ->
                DaybookCompanyInfo(
                    name = company.name,
                    addressLines = listOfNotNull(
                        company.addressLine1, company.addressLine2,
                        company.city, company.state, company.pincode,
                    ).map { it.trim() }.filter { it.isNotEmpty() },
                    gstin = company.gstin,
                    phone = company.phone,
                )
            }
        },
        todayProvider = todayProvider,
    )

    private val _uiState = MutableStateFlow(DaybookDocumentUiState())
    val uiState: StateFlow<DaybookDocumentUiState> = _uiState.asStateFlow()

    private var generation: Int = 0
    private var loadJob: Job? = null
    private var lastRequest: LastLoad? = null

    private data class LastLoad(
        val fetchEntries: suspend () -> List<DaybookEntry>,
        val fromIso: String?,
        val toIso: String?,
    )

    /**
     * Load (or reload) the printable snapshot for [entries] over
     * the bounds [fromIso]..[toIso] (passed as-is: `null` =
     * unbounded, never `""`).
     */
    fun load(entries: List<DaybookEntry>, fromIso: String?, toIso: String?) {
        loadFromEntries(fetchEntries = { entries }, fromIso = fromIso, toIso = toIso)
    }

    /**
     * Load (or reload) by fetching the entries inside the guarded
     * try via [fetchEntries] (fix round 1): the host captures the
     * list query synchronously at tap time and passes bounds from
     * that same capture, while the fetch itself — and any failure
     * it throws — is contained here so the sheet always opens and
     * can render [loadError] with a Retry that re-runs the fetch.
     * Generation-guarded exactly like [load]: a superseded fetch
     * completing late never publishes its stale document.
     */
    fun loadFromEntries(
        fetchEntries: suspend () -> List<DaybookEntry>,
        fromIso: String?,
        toIso: String?,
    ) {
        lastRequest = LastLoad(fetchEntries, fromIso, toIso)
        val myGeneration = ++generation
        loadJob?.cancel()
        // Clear any previous snapshot up front (R8: the save await
        // must wait for THIS load's document, never a stale range).
        _uiState.update {
            it.copy(loading = true, document = null, plan = null, loadError = null)
        }
        loadJob = viewModelScope.launch {
            try {
                // Entry fetch + company read + builder + plan all
                // stay inside the try: any failure must surface as
                // loadError, never escape (M12/M13 pattern).
                val entries = fetchEntries()
                val company = loadCompany(companyId)
                    ?: throw IllegalStateException("Company not found for daybook document.")
                val (document, plan) = withContext(planningDispatcher) {
                    val document = DaybookDocumentBuilder.build(
                        companyName = company.name,
                        companyAddressLines = company.addressLines,
                        companyGstin = company.gstin,
                        companyPhone = company.phone,
                        entries = entries,
                        fromIso = fromIso,
                        toIso = toIso,
                        today = todayProvider(),
                    )
                    ensureActive()
                    document to DaybookLayoutPlan.plan(document)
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
     * Retry the last [load]/[loadFromEntries] after a failure
     * (error-state affordance): re-runs the whole request,
     * including the entry fetch for fetch-based loads.
     */
    fun retry() {
        lastRequest?.let { loadFromEntries(it.fetchEntries, it.fromIso, it.toIso) }
    }
}
