package com.shoppi.feature.catalog.form

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.auth.SessionState
import com.shoppi.data.catalog.CatalogFailure
import com.shoppi.data.catalog.CatalogResult
import com.shoppi.data.catalog.CompanyPresetRepository
import com.shoppi.data.catalog.CustomPresetInput
import com.shoppi.data.catalog.CustomPresetPatch
import com.shoppi.data.catalog.CustomPresetRepository
import com.shoppi.data.catalog.CustomPresetResult
import com.shoppi.data.catalog.ItemFailure
import com.shoppi.data.catalog.ItemInput
import com.shoppi.data.catalog.ItemPatch
import com.shoppi.data.catalog.ItemRepository
import com.shoppi.data.catalog.ItemResult
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.data.settings.CategoryRepository
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.settings.ReorderDefaultsRepository
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCheckboxRow
import com.shoppi.designsystem.components.ShoppiConfirmDialog
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.components.ShoppiSwitchRow
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.auth.Permission
import com.shoppi.model.party.SupplierLookupEntry
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.PresetDefinition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Item form entry mode: create (optionally preselected) or edit by id. */
sealed interface ItemFormMode {
    data class Create(
        val initialPresetKey: String? = null,
        val initialBarcode: String = "",
        val initialCurrentStockRaw: String? = null,
    ) : ItemFormMode

    data class Edit(val itemId: String) : ItemFormMode
}

enum class ItemFormStep { PICK, DETAILS }

/**
 * Hoisted item form state. [validationErrors] is the live web-mirrored
 * validation; [visibleItemFormErrors] gates display to touched fields
 * (or everything after a submit attempt) plus server field errors.
 * Save is disabled while invalid or busy (no separate loading slot).
 */
data class ItemFormUiState(
    val ready: Boolean = false,
    val restricted: Boolean = false,
    val step: ItemFormStep = ItemFormStep.PICK,
    val presetKey: String? = null,
    val draft: ItemFormDraftState = ItemFormDraftState(),
    val validationErrors: Map<String, String> = emptyMap(),
    val touchedFields: Set<String> = emptySet(),
    val serverErrors: Map<String, String> = emptyMap(),
    val submitAttempted: Boolean = false,
    val saving: Boolean = false,
    val enablingPreset: Boolean = false,
    val formError: String? = null,
    val categories: List<CategoryEntity> = emptyList(),
    val suppliers: List<SupplierLookupEntry> = emptyList(),
    val enabledKeys: Set<String> = emptySet(),
    val customs: List<CompanyCustomPresetEntity> = emptyList(),
    val systemPresets: List<PresetDefinition> = emptyList(),
    val advancedOpen: Boolean = false,
    val nameTouched: Boolean = false,
    val pickerQuery: String = "",
    val pendingEnableKey: String? = null,
    val pendingEnableIsCustom: Boolean = false,
    val pendingSwitchKey: String? = null,
    val editorOpen: Boolean = false,
    val savedItemId: String? = null,
    val savedCreated: Boolean = false,
    val canManagePresets: Boolean = false,
    val storedItem: StockItemEntity? = null,
) {
    val canSave: Boolean
        get() = ready && !restricted && step == ItemFormStep.DETAILS && !saving &&
            validationErrors.isEmpty() && serverErrors.isEmpty() && savedItemId == null
}

fun currentItemFormPreset(state: ItemFormUiState): PresetDefinition? =
    state.presetKey?.let { PresetResolver.presetFor(state.systemPresets, it, state.customs) }

fun visibleItemFormErrors(state: ItemFormUiState): Map<String, String> {
    val visible = state.validationErrors.filterKeys { key ->
        state.submitAttempted || key in state.touchedFields
    }
    return visible + state.serverErrors
}

/**
 * Item form ViewModel (Task 8). The seam constructor takes lambdas
 * (CatalogViewModel precedent); the repository constructor below
 * delegates to the real repositories and is what production wiring
 * (AppGraph.createItemFormViewModel) uses. The seam constructor is
 * public so the :app screenshot host can render [ItemFormRoute]
 * with fakes and no database (the SettingsScreen stateless-host
 * precedent, Task 12). Picker entry calls ensureSeeded explicitly
 * through the seam (the public delegate runs
 * CompanyPresetRepository.ensureSeeded before enabledKeys).
 */
class ItemFormViewModel(
    private val sessionManager: SessionManager,
    private val loadCompanyId: suspend () -> String?,
    private val loadRole: suspend (String) -> Role?,
    private val loadSystemPresets: () -> List<PresetDefinition>,
    private val ensureSeededEnabledKeys: suspend (String) -> Set<String>,
    private val observeEnabledKeys: (String) -> Flow<Set<String>>,
    private val observeCustoms: (String) -> Flow<List<CompanyCustomPresetEntity>>,
    private val observeCategories: (String) -> Flow<List<CategoryEntity>>,
    private val observeSuppliers: (String) -> Flow<List<SupplierLookupEntry>> =
        { flowOf(emptyList()) },
    private val getItem: suspend (String, String) -> StockItemEntity?,
    private val loadReorderPointRaw: suspend () -> String,
    private val createItem: suspend (String, Role, ItemInput) -> ItemResult,
    private val updateItem: suspend (String, Role, String, ItemPatch, Boolean) -> ItemResult,
    private val archiveItem: suspend (String, Role, String) -> ItemResult,
    private val enableSystemPreset: suspend (String, Role, String) -> CatalogResult,
    private val enableCustomPreset: suspend (String, Role, String) -> CatalogResult,
    private val createCustomPreset: suspend (String, Role, CustomPresetInput) -> CustomPresetResult,
    private val cloneFromSystem: suspend (String, Role, String, String?, String) -> CustomPresetResult,
    private val updateCustomPreset: suspend (String, Role, String, CustomPresetPatch) -> CustomPresetResult,
    private val archiveCustomPreset: suspend (String, Role, String) -> CustomPresetResult,
    private val restoreCustomPreset: suspend (String, Role, String) -> CustomPresetResult,
    private val nowMillis: () -> Long,
    private val mode: ItemFormMode,
) : ViewModel() {

    constructor(
        sessionManager: SessionManager,
        loadCompanyId: suspend () -> String?,
        loadRole: suspend (String) -> Role?,
        mode: ItemFormMode,
        companyPresetRepository: CompanyPresetRepository,
        itemRepository: ItemRepository,
        customPresetRepository: CustomPresetRepository,
        categoryRepository: CategoryRepository,
        reorderDefaultsRepository: ReorderDefaultsRepository,
        presetResolver: PresetResolver,
        partyRepository: PartyRepository,
        nowMillis: () -> Long = { System.currentTimeMillis() },
    ) : this(
        sessionManager = sessionManager,
        loadCompanyId = loadCompanyId,
        loadRole = loadRole,
        loadSystemPresets = { presetResolver.systemDefinitions },
        ensureSeededEnabledKeys = { companyId ->
            companyPresetRepository.ensureSeeded(companyId)
            companyPresetRepository.enabledKeys(companyId)
        },
        observeEnabledKeys = companyPresetRepository::observeEnabledKeys,
        observeCustoms = { companyId ->
            customPresetRepository.observeCustomPresets(companyId, includeArchived = true)
        },
        observeCategories = categoryRepository::observeCategories,
        observeSuppliers = { companyId ->
            partyRepository.observeSuppliers(companyId).map { it.toSupplierLookupEntries() }
        },
        getItem = itemRepository::getItem,
        loadReorderPointRaw = {
            reorderPointRawFromDouble(reorderDefaultsRepository.load().reorderPoint)
        },
        createItem = itemRepository::createItem,
        updateItem = itemRepository::updateItem,
        archiveItem = itemRepository::archiveItem,
        enableSystemPreset = companyPresetRepository::enableSystemPreset,
        enableCustomPreset = companyPresetRepository::enableCustom,
        createCustomPreset = customPresetRepository::createCustomPreset,
        cloneFromSystem = customPresetRepository::cloneFromSystem,
        updateCustomPreset = customPresetRepository::updateCustomPreset,
        archiveCustomPreset = customPresetRepository::archiveCustomPreset,
        restoreCustomPreset = customPresetRepository::restoreCustomPreset,
        nowMillis = nowMillis,
        mode = mode,
    )

    private val _uiState = MutableStateFlow(ItemFormUiState())
    val uiState: StateFlow<ItemFormUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val effects: SharedFlow<String> = _effects.asSharedFlow()

    val isEditMode: Boolean get() = mode is ItemFormMode.Edit

    private var loadedCompanyId: String? = null
    private var loadedRole: Role? = null
    private var reorderRawCache: String = "10"
    private var loadJob: Job? = null
    private var sessionJob: Job? = null
    private val observerJobs = mutableListOf<Job>()

    init {
        sessionJob = viewModelScope.launch {
            sessionManager.state.collect { session ->
                when (session) {
                    is SessionState.Locked -> onLocked()
                    is SessionState.Unlocked -> {
                        loadJob?.cancel()
                        loadJob = viewModelScope.launch { loadForUser(session.userId) }
                    }
                }
            }
        }
    }

    /** Cancel load/observers (lifecycle normally does this via onCleared). */
    fun close() {
        loadJob?.cancel()
        loadJob = null
        sessionJob?.cancel()
        sessionJob = null
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()
    }

    private fun onLocked() {
        loadJob?.cancel()
        loadJob = null
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()
        loadedCompanyId = null
        loadedRole = null
        _uiState.value = ItemFormUiState(restricted = true)
    }

    private fun isStillSessionUser(userId: String): Boolean {
        val current = sessionManager.state.value
        return current is SessionState.Unlocked && current.userId == userId
    }

    private suspend fun loadForUser(userId: String) {
        val role = try {
            loadRole(userId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (!isStillSessionUser(userId)) return
        val companyId = try {
            loadCompanyId()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (!isStillSessionUser(userId)) return
        if (role == null || companyId == null) {
            _uiState.value = ItemFormUiState(restricted = true)
            return
        }
        loadedCompanyId = companyId
        loadedRole = role
        // Picker entry seeds enablement explicitly (controller ruling).
        val enabled = try {
            ensureSeededEnabledKeys(companyId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptySet()
        }
        if (!isStillSessionUser(userId)) return
        val systemPresets = loadSystemPresets()
        val customsFirst = try {
            observeCustoms(companyId).first()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        reorderRawCache = try {
            loadReorderPointRaw()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "10"
        }
        if (!isStillSessionUser(userId)) return

        val canManage = RolePermissions.allows(role, Permission.MANAGE_PRESETS)
        val base = ItemFormUiState(
            ready = true,
            systemPresets = systemPresets,
            enabledKeys = enabled,
            customs = customsFirst,
            canManagePresets = canManage,
        )
        val initial = when (val currentMode = mode) {
            is ItemFormMode.Edit -> {
                val item = try {
                    getItem(companyId, currentMode.itemId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (item == null) {
                    base.copy(
                        step = ItemFormStep.DETAILS,
                        formError = "Item not found for this company.",
                    )
                } else {
                    base.copy(
                        step = ItemFormStep.DETAILS,
                        presetKey = item.presetKey,
                        draft = draftFromItem(item),
                        nameTouched = true,
                        storedItem = item,
                    )
                }
            }
            is ItemFormMode.Create -> {
                val preset = currentMode.initialPresetKey?.let { key ->
                    PresetResolver.presetFor(systemPresets, key, customsFirst)
                }
                // Task 12 deep-link contract: an unknown preselected
                // key (stale shoppi://stock-catalog?preset= link) opens
                // the blank picker, never details for an unresolved
                // preset and never a crash.
                val effectivePresetKey =
                    if (preset != null) currentMode.initialPresetKey else null
                base.copy(
                    step = if (effectivePresetKey != null) {
                        ItemFormStep.DETAILS
                    } else {
                        ItemFormStep.PICK
                    },
                    presetKey = effectivePresetKey,
                    draft = defaultDraftForPreset(
                        preset = preset,
                        sku = generateItemSku(nowMillis()),
                        barcode = currentMode.initialBarcode,
                        reorderPointRaw = reorderRawCache,
                        initialCurrentStockRaw = currentMode.initialCurrentStockRaw,
                    ),
                )
            }
        }
        _uiState.value = withValidation(initial)
        startObservers(companyId, userId)
    }

    private fun startObservers(companyId: String, userId: String) {
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()
        observerJobs += viewModelScope.launch {
            try {
                observeEnabledKeys(companyId).collect { keys ->
                    if (!isStillSessionUser(userId)) return@collect
                    _uiState.update { it.copy(enabledKeys = keys) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Flow died with the database (lock/teardown race): stop quietly.
            }
        }
        observerJobs += viewModelScope.launch {
            try {
                observeCustoms(companyId).collect { customs ->
                    if (!isStillSessionUser(userId)) return@collect
                    _uiState.update { withValidation(it.copy(customs = customs)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Flow died with the database (lock/teardown race): stop quietly.
            }
        }
        observerJobs += viewModelScope.launch {
            try {
                observeSuppliers(companyId).collect { suppliers ->
                    if (!isStillSessionUser(userId)) return@collect
                    _uiState.update { it.copy(suppliers = suppliers) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Flow died with the database (lock/teardown race): stop quietly.
            }
        }
        observerJobs += viewModelScope.launch {
            try {
                observeCategories(companyId).collect { categories ->
                    if (!isStillSessionUser(userId)) return@collect
                    _uiState.update { it.copy(categories = categories) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Flow died with the database (lock/teardown race): stop quietly.
            }
        }
    }

    private fun withValidation(state: ItemFormUiState): ItemFormUiState {
        val preset = currentItemFormPreset(state)
        return state.copy(
            validationErrors = validateItemFormDraft(
                preset = preset,
                draft = state.draft,
                validateStock = stockFieldsVisible(preset, state.draft),
            ),
        )
    }

    private fun applyDraftEdit(
        touchedKey: String?,
        transform: (ItemFormDraftState) -> ItemFormDraftState,
    ) {
        _uiState.update { state ->
            var draft = transform(state.draft)
            val nameTouched = state.nameTouched || touchedKey == "name"
            val shouldSuggest = !isEditMode && !nameTouched && mode is ItemFormMode.Create &&
                (touchedKey == "brand" || touchedKey?.startsWith("attributes.") == true)
            if (shouldSuggest) {
                val preset = currentItemFormPreset(state)
                if (preset != null) {
                    val suggested = suggestItemName(preset, draft.brand, draft.attributesRaw)
                    if (suggested.isNotBlank() && suggested != draft.name) {
                        draft = draft.copy(name = suggested)
                    }
                }
            }
            val next = state.copy(
                draft = draft,
                nameTouched = nameTouched,
                touchedFields = if (touchedKey != null) {
                    state.touchedFields + touchedKey
                } else {
                    state.touchedFields
                },
                serverErrors = if (touchedKey != null && touchedKey in state.serverErrors) {
                    state.serverErrors - touchedKey
                } else {
                    state.serverErrors
                },
            )
            withValidation(next)
        }
    }

    fun setName(value: String) = applyDraftEdit("name") { it.copy(name = value) }
    fun setBrand(value: String) = applyDraftEdit("brand") { it.copy(brand = value) }
    fun setModelNo(value: String) = applyDraftEdit("modelNo") { it.copy(modelNo = value) }
    fun setModelNoNotApplicable(value: Boolean) =
        applyDraftEdit("modelNoNotApplicable") { it.copy(modelNoNotApplicable = value) }

    fun setAttributeRaw(key: String, raw: String?) {
        applyDraftEdit("attributes.$key") { draft ->
            val next = draft.attributesRaw.toMutableMap()
            if (raw.isNullOrEmpty()) next.remove(key) else next[key] = raw
            draft.copy(attributesRaw = next)
        }
    }

    fun setHsnSac(value: String) = applyDraftEdit("hsnSac") { it.copy(hsnSac = value) }
    fun setGstRatePercent(value: Int) = applyDraftEdit("gstRatePercent") {
        it.copy(gstRatePercent = value)
    }
    fun setUnit(value: String) = applyDraftEdit("unit") { it.copy(unit = value) }
    fun setCurrentStockRaw(value: String) =
        applyDraftEdit("currentStock") { it.copy(currentStockRaw = value) }
    fun setReorderPointRaw(value: String) =
        applyDraftEdit("reorderPoint") { it.copy(reorderPointRaw = value) }
    fun setCostPriceRaw(value: String) = applyDraftEdit("costPrice") { it.copy(costPriceRaw = value) }
    fun setSellingPriceRaw(value: String) =
        applyDraftEdit("sellingPrice") { it.copy(sellingPriceRaw = value) }
    fun setSku(value: String) = applyDraftEdit("sku") { it.copy(sku = value) }
    fun setBarcode(value: String) = applyDraftEdit("barcode") { it.copy(barcode = value) }
    fun setCategoryId(value: String) = applyDraftEdit("categoryId") { it.copy(categoryId = value) }
    fun setSupplierId(value: String?) = applyDraftEdit("supplierId") { it.copy(supplierId = value) }
    fun setStockTracked(value: Boolean) =
        applyDraftEdit("isStockTracked") { it.copy(isStockTracked = value) }

    fun setAdvancedOpen(value: Boolean) {
        _uiState.update { it.copy(advancedOpen = value) }
    }

    fun toggleAdvanced() {
        _uiState.update { it.copy(advancedOpen = !it.advancedOpen) }
    }

    fun setPickerQuery(value: String) {
        _uiState.update { it.copy(pickerQuery = value) }
    }

    fun openPicker() {
        _uiState.update { it.copy(step = ItemFormStep.PICK) }
    }

    fun openCustomPresetEditor() {
        _uiState.update { it.copy(editorOpen = true) }
    }

    fun closeCustomPresetEditor() {
        _uiState.update { it.copy(editorOpen = false) }
    }

    fun onCustomPresetSaved(entity: CompanyCustomPresetEntity) {
        _uiState.update { state ->
            val customs = state.customs.filterNot { it.id == entity.id } + entity
            state.copy(
                editorOpen = false,
                enabledKeys = state.enabledKeys + entity.key,
                customs = customs,
            )
        }
        applySelection(PresetResolver.toDefinition(entity))
    }

    private fun resolvePreset(key: String): PresetDefinition? {
        val state = _uiState.value
        return PresetResolver.presetFor(state.systemPresets, key, state.customs)
    }

    fun onPresetPicked(result: PresetPickerResult) {
        if (!result.enabled) {
            _uiState.update {
                it.copy(
                    pendingEnableKey = result.preset.key,
                    pendingEnableIsCustom = result.isCustom,
                )
            }
            return
        }
        applySelection(result.preset)
    }

    fun dismissEnablePreset() {
        if (_uiState.value.enablingPreset) return
        _uiState.update { it.copy(pendingEnableKey = null) }
    }

    fun confirmEnablePreset() {
        val state = _uiState.value
        val key = state.pendingEnableKey ?: return
        if (state.enablingPreset) return
        val isCustom = state.pendingEnableIsCustom
        _uiState.update { it.copy(enablingPreset = true) }
        viewModelScope.launch {
            val companyId = loadedCompanyId
            val role = loadedRole
            if (companyId == null || role == null) {
                _uiState.update { it.copy(enablingPreset = false) }
                return@launch
            }
            val result = if (isCustom) {
                enableCustomPreset(companyId, role, key)
            } else {
                enableSystemPreset(companyId, role, key)
            }
            _uiState.update { it.copy(enablingPreset = false) }
            when (result) {
                is CatalogResult.Success -> {
                    val definition = resolvePreset(key)
                    _effects.tryEmit("${definition?.label ?: key} added to your store")
                    _uiState.update {
                        it.copy(
                            enabledKeys = it.enabledKeys + key,
                            pendingEnableKey = null,
                            formError = null,
                        )
                    }
                    definition?.let { applySelection(it) }
                }
                is CatalogResult.Failure -> {
                    _uiState.update { it.copy(formError = result.message) }
                }
            }
        }
    }

    fun dismissPresetSwitch() {
        _uiState.update { it.copy(pendingSwitchKey = null) }
    }

    fun confirmPresetSwitch() {
        val key = _uiState.value.pendingSwitchKey ?: return
        val target = resolvePreset(key) ?: run {
            dismissPresetSwitch()
            return
        }
        _uiState.update { it.copy(pendingSwitchKey = null) }
        applyPresetSwitch(target)
    }

    private fun applySelection(next: PresetDefinition) {
        val state = _uiState.value
        val current = currentItemFormPreset(state)
        if (isEditMode) {
            when {
                current == null -> applyPresetSwitch(next)
                next.key == current.key -> {
                    _uiState.update { it.copy(step = ItemFormStep.DETAILS) }
                }
                else -> {
                    _uiState.update { it.copy(pendingSwitchKey = next.key) }
                }
            }
            return
        }
        if (current != null && next.key == current.key) {
            _uiState.update { it.copy(step = ItemFormStep.DETAILS) }
            return
        }
        applyPresetCreate(next)
    }

    private fun emitDroppedMessage(dropped: List<String>) {
        if (dropped.isEmpty()) return
        val noun = if (dropped.size == 1) "field" else "fields"
        _effects.tryEmit("Removed ${dropped.size} $noun from the previous preset")
    }

    private fun applyPresetCreate(next: PresetDefinition) {
        val state = _uiState.value
        val current = state.draft
        val (_, dropped) = filterAttributesToPreset(current.attributesRaw, next)
        emitDroppedMessage(dropped)
        val base = defaultDraftForPreset(
            preset = next,
            sku = current.sku.ifBlank { generateItemSku(nowMillis()) },
            barcode = current.barcode,
            reorderPointRaw = reorderRawCache,
        )
        val name = if (state.nameTouched) {
            current.name
        } else {
            suggestItemName(next, current.brand, emptyMap()).ifBlank { current.name }
        }
        // Seed the preset HSN into a blank field, or replace the previous
        // preset's seeded suggestion when the owner never edited it; a
        // user-typed different value is never overwritten (web pack-autofill
        // semantics adapted to preset defaults, review round 1).
        val previousDefaultHsn = currentItemFormPreset(state)?.defaultHsn
        val seededHsn = when {
            current.hsnSac.isBlank() -> next.defaultHsn ?: ""
            previousDefaultHsn != null && current.hsnSac == previousDefaultHsn ->
                next.defaultHsn ?: ""
            else -> current.hsnSac
        }
        val merged = base.copy(
            brand = current.brand,
            name = name,
            modelNo = if (next.hasModelNo) current.modelNo else "",
            costPriceRaw = current.costPriceRaw,
            sellingPriceRaw = current.sellingPriceRaw,
            hsnSac = seededHsn,
            categoryId = "",
        )
        _uiState.update { before ->
            withValidation(
                before.copy(
                    presetKey = next.key,
                    draft = merged,
                    step = ItemFormStep.DETAILS,
                    touchedFields = emptySet(),
                    serverErrors = emptyMap(),
                    submitAttempted = false,
                    formError = null,
                ),
            )
        }
    }

    private fun applyPresetSwitch(next: PresetDefinition) {
        val state = _uiState.value
        val current = state.draft
        val (kept, dropped) = filterAttributesToPreset(current.attributesRaw, next)
        emitDroppedMessage(dropped)
        val modelNotApplicable = if (next.hasModelNo) {
            if (current.modelNo.isBlank()) false else current.modelNoNotApplicable
        } else {
            true
        }
        val tracked = next.defaultIsStockTracked
        val merged = current.copy(
            attributesRaw = kept,
            isStockTracked = tracked,
            currentStockRaw = if (tracked) current.currentStockRaw else "0",
            modelNoNotApplicable = modelNotApplicable,
            hsnSac = current.hsnSac.ifBlank { next.defaultHsn ?: "" },
        )
        _uiState.update { before ->
            withValidation(
                before.copy(
                    presetKey = next.key,
                    draft = merged,
                    step = ItemFormStep.DETAILS,
                    touchedFields = emptySet(),
                    serverErrors = emptyMap(),
                    submitAttempted = false,
                    formError = null,
                ),
            )
        }
    }

    fun save() {
        val state = _uiState.value
        if (state.saving || state.step != ItemFormStep.DETAILS) return
        val preset = currentItemFormPreset(state)
        val errors = validateItemFormDraft(
            preset = preset,
            draft = state.draft,
            validateStock = stockFieldsVisible(preset, state.draft),
        )
        if (errors.isNotEmpty()) {
            _uiState.update {
                it.copy(
                    validationErrors = errors,
                    submitAttempted = true,
                    advancedOpen = if (errors.containsKey("sku")) true else it.advancedOpen,
                )
            }
            return
        }
        _uiState.update { it.copy(saving = true, submitAttempted = true, formError = null) }
        viewModelScope.launch {
            val companyId = loadedCompanyId
            val role = loadedRole
            if (companyId == null || role == null) {
                _uiState.update {
                    it.copy(saving = false, formError = "Store not ready.")
                }
                return@launch
            }
            val current = _uiState.value
            val currentPreset = currentItemFormPreset(current)
            val result: ItemResult = when (val currentMode = mode) {
                is ItemFormMode.Edit -> {
                    val stored = current.storedItem
                    if (stored == null) {
                        ItemResult.Failure(
                            ItemFailure.NOT_FOUND,
                            "Item not found for this company.",
                        )
                    } else {
                        val keepPresetKey = stored.presetKey != null && currentPreset == null
                        val presetSwitch = current.presetKey != stored.presetKey
                        updateItem(
                            companyId, role, currentMode.itemId,
                            toItemPatch(
                                preset = currentPreset,
                                draft = current.draft,
                                presetSwitch = presetSwitch,
                                keepPresetKey = keepPresetKey,
                                opened = stored,
                            ),
                            true,
                        )
                    }
                }
                is ItemFormMode.Create -> createItem(
                    companyId, role,
                    toItemInput(currentPreset, current.draft),
                )
            }
            _uiState.update { it.copy(saving = false) }
            when (result) {
                is ItemResult.Success -> {
                    markSaved(result.itemId, mode is ItemFormMode.Create)
                }
                is ItemResult.Failure -> {
                    _uiState.update { before ->
                        val next = before.copy(formError = null)
                        when (result.reason) {
                            ItemFailure.DUPLICATE_SKU -> next.copy(
                                serverErrors = before.serverErrors + ("sku" to result.message),
                                advancedOpen = true,
                            )
                            ItemFailure.DUPLICATE_BARCODE -> next.copy(
                                serverErrors = before.serverErrors + ("barcode" to result.message),
                            )
                            ItemFailure.VALIDATION -> next.copy(
                                serverErrors = before.serverErrors + result.fieldErrors,
                                advancedOpen = if (result.fieldErrors.containsKey("sku")) {
                                    true
                                } else {
                                    before.advancedOpen
                                },
                            )
                            else -> next.copy(formError = result.message)
                        }
                    }
                }
            }
        }
    }

    /**
     * One-shot save marker. Extracted so the route can consume it after
     * handling (C8): a second open of the same ViewModel must not
     * re-fire the save/dismiss effect from a stale marker.
     */
    internal fun markSaved(itemId: String, created: Boolean) {
        _uiState.update { it.copy(savedItemId = itemId, savedCreated = created) }
    }

    /** Called by the route after it has handled the save effect once. */
    fun consumeSavedItem() {
        _uiState.update { it.copy(savedItemId = null, savedCreated = false) }
    }

    /** Undo for a just-created item archives it (recorded deviation). */
    suspend fun archiveCreated(itemId: String): ItemResult {
        val companyId = loadedCompanyId
        val role = loadedRole
        if (companyId == null || role == null) {
            return ItemResult.Failure(ItemFailure.STORAGE, "Store not ready.")
        }
        return archiveItem(companyId, role, itemId)
    }

    suspend fun createCustomPreset(input: CustomPresetInput): CustomPresetResult {
        val companyId = loadedCompanyId
        val role = loadedRole
        if (companyId == null || role == null) {
            return CustomPresetResult.Failure(CatalogFailure.STORAGE, "Store not ready.")
        }
        return createCustomPreset(companyId, role, input)
    }

    suspend fun cloneCustomPreset(
        systemKey: String,
        newLabel: String?,
        categoryId: String,
    ): CustomPresetResult {
        val companyId = loadedCompanyId
        val role = loadedRole
        if (companyId == null || role == null) {
            return CustomPresetResult.Failure(CatalogFailure.STORAGE, "Store not ready.")
        }
        return cloneFromSystem(companyId, role, systemKey, newLabel, categoryId)
    }

    suspend fun updateCustomPreset(
        customId: String,
        patch: CustomPresetPatch,
    ): CustomPresetResult {
        val companyId = loadedCompanyId
        val role = loadedRole
        if (companyId == null || role == null) {
            return CustomPresetResult.Failure(CatalogFailure.STORAGE, "Store not ready.")
        }
        return updateCustomPreset(companyId, role, customId, patch)
    }

    suspend fun archiveCustomPreset(customId: String): CustomPresetResult {
        val companyId = loadedCompanyId
        val role = loadedRole
        if (companyId == null || role == null) {
            return CustomPresetResult.Failure(CatalogFailure.STORAGE, "Store not ready.")
        }
        return archiveCustomPreset(companyId, role, customId)
    }

    suspend fun restoreCustomPreset(customId: String): CustomPresetResult {
        val companyId = loadedCompanyId
        val role = loadedRole
        if (companyId == null || role == null) {
            return CustomPresetResult.Failure(CatalogFailure.STORAGE, "Store not ready.")
        }
        return restoreCustomPreset(companyId, role, customId)
    }
}

/**
 * Item form route: DS adaptive sheet (phone bottom sheet / tablet side
 * panel via ShoppiAdaptiveSheet, predictive back and drag-dismiss from
 * the sheet) with picker and details steps (web ItemFormSheet).
 * [onRefreshCatalog] must republish the catalog list after a save
 * (CatalogViewModel.refresh). [onItemCreated] is invoked after a
 * successful create, BEFORE dismiss: the caller shows the create-Undo
 * snackbar ("Item created" + Undo) from a scope/host that outlives
 * this sheet and archives via `viewModel.archiveCreated(itemId)` on
 * Undo (web Undo hard-deletes; Android archives per spec). Hoisted
 * because a route-scoped launch would be cancelled by the dismiss.
 */
@Composable
fun ItemFormRoute(
    viewModel: ItemFormViewModel,
    onDismiss: () -> Unit,
    onSaved: (itemId: String, created: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onRefreshCatalog: () -> Unit = {},
    onItemCreated: (itemId: String) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val internalSnacks = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { message ->
            internalSnacks.showSnackbar(message, duration = SnackbarDuration.Long)
        }
    }

    LaunchedEffect(state.savedItemId) {
        val itemId = state.savedItemId ?: return@LaunchedEffect
        onRefreshCatalog()
        val created = state.savedCreated
        onSaved(itemId, created)
        // Hand the create-Undo effect to the caller BEFORE dismissing:
        // the caller's snackbar host/scope outlives this sheet (review
        // round 1 — a route-scoped launch here would be cancelled).
        if (created) onItemCreated(itemId)
        // Consume the marker before dismissing so a second open of the
        // same ViewModel cannot re-run this effect from a stale value.
        viewModel.consumeSavedItem()
        onDismiss()
    }

    ShoppiAdaptiveSheet(
        onDismiss = { if (!state.saving) onDismiss() },
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxWidth().testTag("itemFormSheet")) {
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = ShoppiSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
            ) {
                ItemFormHeaderSection(
                    state = state,
                    isEditMode = viewModel.isEditMode,
                    onChangePreset = viewModel::openPicker,
                )
                when {
                    state.restricted -> Text(
                        text = "Item form unavailable.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("itemFormRestricted"),
                    )
                    !state.ready -> Text(
                        text = "Loading…",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("itemFormLoading"),
                    )
                    state.step == ItemFormStep.PICK -> {
                        val results = remember(
                            state.pickerQuery, state.systemPresets, state.customs, state.enabledKeys,
                        ) {
                            searchPresetListForPicker(
                                query = state.pickerQuery,
                                systemPresets = state.systemPresets,
                                activeCustoms = state.customs.filter { it.isActive },
                                enabledKeys = state.enabledKeys,
                            )
                        }
                        PresetPicker(
                            query = state.pickerQuery,
                            onQueryChange = viewModel::setPickerQuery,
                            enabledResults = results.filter { it.enabled },
                            libraryResults = results.filter { !it.enabled },
                            onPick = viewModel::onPresetPicked,
                            onCreateCustom = if (state.canManagePresets) {
                                viewModel::openCustomPresetEditor
                            } else {
                                null
                            },
                        )
                        state.formError?.let { message ->
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("itemFormError"),
                            )
                        }
                    }
                    else -> ItemFormDetailsSection(
                        state = state,
                        viewModel = viewModel,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium, Alignment.End),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Spacer(modifier = Modifier.weight(1f))
                    ShoppiOutlinedButton(
                        text = "Cancel",
                        onClick = onDismiss,
                        modifier = Modifier.testTag("cancelItemButton"),
                        enabled = !state.saving,
                    )
                    if (state.step == ItemFormStep.DETAILS && state.ready && !state.restricted) {
                        ShoppiButton(
                            text = if (state.saving) "Saving…" else "Save item",
                            onClick = viewModel::save,
                            modifier = Modifier.testTag("saveItemButton"),
                            enabled = state.canSave,
                        )
                    }
                }
            }
            SnackbarHost(hostState = internalSnacks) { data ->
                ShoppiSnackbar(text = data.visuals.message)
            }
        }
    }

    val pendingEnable = state.pendingEnableKey?.let { key ->
        PresetResolver.presetFor(state.systemPresets, key, state.customs)
    }
    if (pendingEnable != null) {
        ShoppiConfirmDialog(
            title = "Add ${pendingEnable.label} to your store?",
            message = "This preset becomes available in quick-add and the enabled list. " +
                "You can disable it later in Settings → Presets.",
            confirmText = if (state.enablingPreset) "Adding…" else "Add preset",
            onConfirm = viewModel::confirmEnablePreset,
            onDismiss = viewModel::dismissEnablePreset,
            modifier = Modifier.testTag("enablePresetDialog"),
        )
    }

    val pendingSwitch = state.pendingSwitchKey?.let { key ->
        PresetResolver.presetFor(state.systemPresets, key, state.customs)
    }
    if (pendingSwitch != null) {
        val currentLabel = currentItemFormPreset(state)?.label ?: "the old preset"
        ShoppiConfirmDialog(
            title = "Switch to ${pendingSwitch.label}?",
            message = "Fields from $currentLabel will be replaced. Name, brand, model, " +
                "price, and stock stay as they are.",
            confirmText = "Switch preset",
            onConfirm = viewModel::confirmPresetSwitch,
            onDismiss = viewModel::dismissPresetSwitch,
            dismissText = "Keep $currentLabel",
            modifier = Modifier.testTag("presetSwitchDialog"),
        )
    }

    if (state.editorOpen) {
        CustomPresetEditorSheet(
            categories = state.categories,
            systemPresets = state.systemPresets,
            initialCustom = null,
            onDismiss = viewModel::closeCustomPresetEditor,
            onSaved = viewModel::onCustomPresetSaved,
            createCustom = viewModel::createCustomPreset,
            cloneCustom = viewModel::cloneCustomPreset,
            updateCustom = viewModel::updateCustomPreset,
            archiveCustom = viewModel::archiveCustomPreset,
            restoreCustom = viewModel::restoreCustomPreset,
        )
    }
}

@Composable
private fun ItemFormHeaderSection(
    state: ItemFormUiState,
    isEditMode: Boolean,
    onChangePreset: () -> Unit,
) {
    val preset = currentItemFormPreset(state)
    val title = if (isEditMode) {
        "Edit ${state.storedItem?.name ?: "Item"}"
    } else {
        preset?.let { "Add ${it.label}" } ?: "What are you adding?"
    }
    val note = if (state.step == ItemFormStep.DETAILS && state.ready) {
        itemFormCategoryNote(state, preset)
    } else {
        null
    }
    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.testTag("itemFormTitle"),
            )
            if (note != null) {
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("itemFormCategoryNote"),
                )
            }
        }
        if (state.step == ItemFormStep.DETAILS) {
            ShoppiTextButton(
                text = "Change",
                onClick = onChangePreset,
                modifier = Modifier.testTag("changePresetButton"),
            )
        }
    }
}

private fun itemFormCategoryNote(
    state: ItemFormUiState,
    preset: PresetDefinition?,
): String? {
    val categories = state.categories
    val presetCategoryName = preset?.let { def ->
        categories.firstOrNull { category ->
            (def.categorySlug.isNotBlank() && category.slug == def.categorySlug) ||
                (state.customs.firstOrNull { it.key == def.key }?.categoryId == category.id)
        }?.name
    }
    val stored = state.storedItem
    val presetSwitching = stored != null && state.presetKey != stored.presetKey
    return if (stored != null && !presetSwitching) {
        categories.firstOrNull { it.id == stored.categoryId }?.name?.let { "Category: $it" }
    } else if (presetCategoryName != null) {
        "Category: $presetCategoryName" + if (presetSwitching) " (on save)" else " (automatic)"
    } else {
        preset?.label
    }
}

@Composable
private fun ItemFormDetailsSection(
    state: ItemFormUiState,
    viewModel: ItemFormViewModel,
) {
    val preset = currentItemFormPreset(state)
    val draft = state.draft
    val errors = visibleItemFormErrors(state)
    val isService = preset != null && !preset.defaultIsStockTracked
    val showBrand = preset == null || preset.hasBrand
    val showModel = preset == null || preset.hasModelNo
    val stockVisible = stockFieldsVisible(preset, draft)

    Column(
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (viewModel.isEditMode && preset == null) {
            ShoppiOutlinedButton(
                text = "This item has no preset. Choose a preset",
                onClick = viewModel::openPicker,
                modifier = Modifier.fillMaxWidth().testTag("choosePresetButton"),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
            Text(
                text = preset?.label ?: "Item Details",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            ShoppiTextField(
                value = draft.name,
                onValueChange = viewModel::setName,
                label = "Name *",
                modifier = Modifier.fillMaxWidth().testTag("nameField"),
                isError = errors["name"] != null,
                supportingText = errors["name"],
                placeholder = preset?.let { "${it.displayNoun} name" } ?: "e.g. LG TV 43 Inch Smart",
            )
            if (showBrand) {
                ShoppiTextField(
                    value = draft.brand,
                    onValueChange = viewModel::setBrand,
                    label = "Brand / Make",
                    modifier = Modifier.fillMaxWidth().testTag("brandField"),
                    placeholder = "e.g. LG, Samsung",
                )
            }
            if (showModel) {
                ShoppiTextField(
                    value = draft.modelNo,
                    onValueChange = viewModel::setModelNo,
                    label = if (preset?.modelNoRequired == true) "Model No *" else "Model No (Optional)",
                    modifier = Modifier.fillMaxWidth().testTag("modelField"),
                    enabled = !draft.modelNoNotApplicable,
                    isError = errors["modelNo"] != null,
                    supportingText = errors["modelNo"],
                    placeholder = "Exactly as printed on the item",
                )
                ShoppiCheckboxRow(
                    text = if (preset == null) "No model number (legacy item)" else "No model number",
                    checked = draft.modelNoNotApplicable,
                    onCheckedChange = viewModel::setModelNoNotApplicable,
                    modifier = Modifier.fillMaxWidth().testTag("noModelCheckbox"),
                )
            }
            if (preset != null) {
                PresetFields(
                    preset = preset,
                    valuesRaw = draft.attributesRaw,
                    errors = errors,
                    onValueChange = viewModel::setAttributeRaw,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
            Text(
                text = "Pricing",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            ShoppiTextField(
                value = draft.costPriceRaw,
                onValueChange = viewModel::setCostPriceRaw,
                label = "Cost Price (₹)",
                modifier = Modifier.fillMaxWidth().testTag("costPriceField"),
                isError = errors["costPrice"] != null,
                supportingText = errors["costPrice"],
                placeholder = "0",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            ShoppiTextField(
                value = draft.sellingPriceRaw,
                onValueChange = viewModel::setSellingPriceRaw,
                label = "Selling Price (₹)",
                modifier = Modifier.fillMaxWidth().testTag("sellingPriceField"),
                isError = errors["sellingPrice"] != null,
                supportingText = errors["sellingPrice"],
                placeholder = "0",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
            Text(
                text = "Tax & Unit",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            ShoppiTextField(
                value = draft.hsnSac,
                onValueChange = viewModel::setHsnSac,
                label = "HSN / SAC Code",
                modifier = Modifier.fillMaxWidth().testTag("hsnField"),
                placeholder = "Blank is allowed",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            val gstOptions = (GST_SLABS + draft.gstRatePercent).distinct().sorted()
            ShoppiDropdownField(
                value = draft.gstRatePercent,
                onSelect = viewModel::setGstRatePercent,
                options = gstOptions,
                optionLabel = { gstSlabLabel(it) },
                label = "GST Slab",
                modifier = Modifier.fillMaxWidth().testTag("gstField"),
            )
            ShoppiTextField(
                value = draft.unit,
                onValueChange = viewModel::setUnit,
                label = "Unit",
                modifier = Modifier.fillMaxWidth().testTag("unitField"),
                placeholder = "Nos",
            )
            if (isService) {
                Text(
                    text = "Service item — stock is not tracked, so no stock quantities or opening movement are recorded.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(ShoppiSpacing.small).testTag("serviceStockNote"),
                )
            } else if (stockVisible) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ShoppiTextField(
                        value = draft.currentStockRaw,
                        onValueChange = viewModel::setCurrentStockRaw,
                        label = "Current Stock",
                        modifier = Modifier.weight(1f).testTag("currentStockField"),
                        isError = errors["currentStock"] != null,
                        supportingText = errors["currentStock"],
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    ShoppiTextField(
                        value = draft.reorderPointRaw,
                        onValueChange = viewModel::setReorderPointRaw,
                        label = "Reorder Point",
                        modifier = Modifier.weight(1f).testTag("reorderPointField"),
                        isError = errors["reorderPoint"] != null,
                        supportingText = errors["reorderPoint"],
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                }
            }
        }

        if (preset == null) {
            Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
                Text(
                    text = "Classification",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                ShoppiDropdownField(
                    value = state.categories.firstOrNull { it.id == draft.categoryId },
                    onSelect = { selected ->
                        viewModel.setCategoryId(selected?.id ?: "")
                    },
                    options = state.categories,
                    optionLabel = { it.name },
                    label = "Category *",
                    modifier = Modifier.fillMaxWidth().testTag("categoryField"),
                    placeholder = "Select category",
                )
                errors["categoryId"]?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("error-categoryId"),
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
            ShoppiTextButton(
                text = if (state.advancedOpen) "Hide advanced settings" else "Advanced settings",
                onClick = viewModel::toggleAdvanced,
                modifier = Modifier.testTag("advancedToggle"),
            )
            if (state.advancedOpen) {
                ShoppiTextField(
                    value = draft.sku,
                    onValueChange = viewModel::setSku,
                    label = "SKU / Code",
                    modifier = Modifier.fillMaxWidth().testTag("skuField"),
                    isError = errors["sku"] != null,
                    supportingText = errors["sku"],
                    placeholder = "STK-1001",
                )
                if (!isService) {
                    ShoppiSwitchRow(
                        text = "Track stock (uncheck for services)",
                        checked = draft.isStockTracked,
                        onCheckedChange = viewModel::setStockTracked,
                        modifier = Modifier.fillMaxWidth().testTag("trackStockSwitch"),
                    )
                }
            }
        }

        ShoppiTextField(
            value = draft.barcode,
            onValueChange = viewModel::setBarcode,
            label = "Barcode",
            modifier = Modifier.fillMaxWidth().testTag("barcodeField"),
            isError = errors["barcode"] != null,
            supportingText = errors["barcode"],
            placeholder = "Scan or type barcode (optional)",
        )

        SupplierPicker(
            suppliers = state.suppliers,
            selectedId = draft.supplierId,
            onSelect = viewModel::setSupplierId,
            modifier = Modifier.fillMaxWidth().testTag("supplierField"),
        )
        errors["supplierId"]?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("error-supplierId"),
            )
        }

        state.formError?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("itemFormError"),
            )
        }
    }
}
