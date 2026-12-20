package com.shoppi.feature.catalog.form

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.auth.SessionManager
import com.shoppi.data.catalog.CatalogResult
import com.shoppi.data.catalog.CustomPresetResult
import com.shoppi.data.catalog.ItemResult
import com.shoppi.data.clock.Clock
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.auth.Role
import com.shoppi.model.preset.PresetDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * C8 JVM guard for the per-open save/dismiss lifecycle: the one-shot
 * saved-item marker must be consumed so a second open of the same
 * ViewModel cannot auto-dismiss on a stale marker.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ItemFormViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun customPreset(): CompanyCustomPresetEntity = CompanyCustomPresetEntity(
        id = "custom-1", companyId = "company-1", key = "custom", label = "Custom",
        basePresetKey = null, fieldsJson = "[]", defaultHsn = null,
        defaultGstPercent = 18, defaultUnit = "Nos", defaultIsStockTracked = true,
        hasModelNo = true, categoryId = "cat-1", isActive = true,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun newViewModel(
        sessionManager: SessionManager? = null,
        onLoadCompany: () -> Unit = {},
    ): ItemFormViewModel {
        val session = sessionManager ?: SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        }).apply { unlock("user-1") }
        return ItemFormViewModel(
            sessionManager = session,
            loadCompanyId = {
                onLoadCompany()
                "company-1"
            },
            loadRole = { Role.ADMIN },
            loadSystemPresets = { emptyList<PresetDefinition>() },
            ensureSeededEnabledKeys = { emptySet() },
            observeEnabledKeys = { flowOf(emptySet()) },
            observeCustoms = { flowOf(emptyList<CompanyCustomPresetEntity>()) },
            observeCategories = { flowOf(emptyList<CategoryEntity>()) },
            getItem = { _, _ -> null },
            loadReorderPointRaw = { "10" },
            createItem = { _, _, _ -> ItemResult.Success("item-1") },
            updateItem = { _, _, _, _, _ -> ItemResult.Success("item-1") },
            archiveItem = { _, _, _ -> ItemResult.Success("item-1") },
            enableSystemPreset = { _, _, _ -> CatalogResult.Success() },
            enableCustomPreset = { _, _, _ -> CatalogResult.Success() },
            createCustomPreset = { _, _, _ -> CustomPresetResult.Success(customPreset()) },
            cloneFromSystem = { _, _, _, _, _ -> CustomPresetResult.Success(customPreset()) },
            updateCustomPreset = { _, _, _, _ -> CustomPresetResult.Success(customPreset()) },
            archiveCustomPreset = { _, _, _ -> CustomPresetResult.Success(customPreset()) },
            restoreCustomPreset = { _, _, _ -> CustomPresetResult.Success(customPreset()) },
            nowMillis = { 1L },
            mode = ItemFormMode.Create(),
        )
    }

    @Test
    fun itemFormSecondOpenDoesNotAutoDismiss() {
        val viewModel = newViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        // A completed save sets the marker; the route handles it once,
        // then consumes it before dismissing.
        viewModel.markSaved("item-1", created = true)
        assertThat(viewModel.uiState.value.savedItemId).isEqualTo("item-1")
        assertThat(viewModel.uiState.value.savedCreated).isTrue()

        viewModel.consumeSavedItem()
        assertThat(viewModel.uiState.value.savedItemId).isNull()

        // A second open of the same VM has no stale marker to re-fire.
        assertThat(viewModel.uiState.value.savedCreated).isFalse()
    }

    @Test
    fun closeStopsSessionCollectorAndIsIdempotent() {
        // C9 fix round: a superseded/dismissed form VM must stop its
        // session collector (and therefore all Room observers and the
        // per-unlock load) instead of accumulating one per open.
        var loads = 0
        val sessionManager = SessionManager(object : Clock {
            override fun nowMillis(): Long = 0L
        })
        val viewModel = newViewModel(sessionManager = sessionManager) { loads++ }
        sessionManager.unlock("user-1")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(loads).isGreaterThan(0)
        val beforeClose = loads

        viewModel.close()
        viewModel.close() // no double-close crash / double cancellation
        sessionManager.unlock("user-2")
        dispatcher.scheduler.advanceUntilIdle()
        assertThat(loads).isEqualTo(beforeClose)
    }
}
