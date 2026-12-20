package com.shoppi.data.dashboard

import com.shoppi.data.catalog.CompanyPresetRepository
import com.shoppi.data.catalog.PresetResolver
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.CompanyCustomPresetDao
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.dashboard.QuickAddPresetOption
import com.shoppi.model.dashboard.StockSummaryRow
import com.shoppi.model.dashboard.selectQuickAddPresets
import com.shoppi.model.purchase.isExpectedOverdue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/** One tracked needs-attention row (web NeedsAttentionRow fields). */
data class NeedsAttentionItem(
    val id: String,
    val name: String,
    val sku: String,
    val stockMilli: Long,
    val reorderMilli: Long,
    val supplierId: String?,
)

/**
 * Full tracked-only needs-attention lists in catalog name order
 * (StockItemDao.observeLiveByCompany order, spec 5.3 builder pin);
 * the UI slices out max 3 / low max 4 (web NeedsAttention caps).
 */
data class NeedsAttentionData(
    val outItems: List<NeedsAttentionItem>,
    val lowItems: List<NeedsAttentionItem>,
)

/** Submitted-PO panel counts (web NeedsAttention PO panel). */
data class PoPanelCounts(
    val pendingCount: Int,
    val overdueCount: Int,
)

/** One recent stock movement with its item's current name/unit. */
data class RecentMovement(
    val itemId: String,
    val itemName: String?,
    val itemUnit: String?,
    val typeWire: String,
    val quantityMilli: Long,
    val performedBy: String?,
    val createdAtMillis: Long,
)

/**
 * Quick-add selection: top enabled presets by web
 * `selectQuickAddPresets` (limit 4, applied in the repository —
 * selection pin for M18 Task 4) plus the enabled total for the
 * "{shown} of {total} presets" header. Labels are resolved in the
 * dashboard ViewModel from preset definitions.
 */
data class QuickAddData(
    val shownPresets: List<QuickAddPresetOption>,
    val enabledTotal: Int,
)

/**
 * Dashboard reads (M18): tracked stock summary rows, needs-attention
 * lists, PO panel counts, the recent-movements window, preset seeding
 * and quick-add selection. All reads are company-scoped flows over
 * the live (non-archived, non-tombstoned) item universe.
 */
interface DashboardRepository {

    fun observeStockRows(companyId: String): Flow<List<StockSummaryRow>>

    /** Full tracked-only out/low lists, name order; UI slices 3/4. */
    fun observeNeedsAttention(companyId: String): Flow<NeedsAttentionData>

    /** Pending = submitted count; overdue via [isExpectedOverdue]. */
    suspend fun poPanelCounts(companyId: String, todayKey: String): PoPanelCounts

    /** Newest 20 movements (created_at DESC, rowid DESC), LEFT JOIN items. */
    fun observeRecentMovements(companyId: String): Flow<List<RecentMovement>>

    /** Seeds default enabled presets so quick-add works pre-Catalog. */
    suspend fun ensurePresetsSeeded(companyId: String)

    fun observeQuickAdd(companyId: String): Flow<QuickAddData>
}

class DefaultDashboardRepository(
    database: ShoppiDatabase,
    private val companyPresetRepository: CompanyPresetRepository,
    private val presetResolver: PresetResolver,
    private val customPresetDao: CompanyCustomPresetDao,
) : DashboardRepository {

    private val stockItemDao = database.stockItemDao()
    private val stockMovementDao = database.stockMovementDao()
    private val purchaseOrderDao = database.purchaseOrderDao()

    override fun observeStockRows(companyId: String): Flow<List<StockSummaryRow>> =
        stockItemDao.observeLiveByCompany(companyId).map { items ->
            items.map { item ->
                StockSummaryRow(
                    stockMilli = item.currentStockMilli,
                    reorderMilli = item.reorderPointMilli,
                    isStockTracked = item.isStockTracked,
                )
            }
        }

    override fun observeNeedsAttention(companyId: String): Flow<NeedsAttentionData> =
        stockItemDao.observeLiveByCompany(companyId).map { items ->
            val tracked = items.filter { it.isStockTracked }
            NeedsAttentionData(
                outItems = tracked.filter { it.currentStockMilli == 0L }.map { it.toNeedsAttentionItem() },
                lowItems = tracked
                    .filter { it.currentStockMilli > 0 && it.currentStockMilli <= it.reorderPointMilli }
                    .map { it.toNeedsAttentionItem() },
            )
        }

    override suspend fun poPanelCounts(companyId: String, todayKey: String): PoPanelCounts {
        val submitted = purchaseOrderDao.listSubmittedForAlerts(companyId)
        return PoPanelCounts(
            pendingCount = submitted.size,
            overdueCount = submitted.count { isExpectedOverdue(it.expectedDeliveryIso, todayKey) },
        )
    }

    override fun observeRecentMovements(companyId: String): Flow<List<RecentMovement>> =
        stockMovementDao.observeRecentWithItem(companyId, RECENT_LIMIT).map { rows ->
            rows.map { row ->
                RecentMovement(
                    itemId = row.itemId ?: "",
                    itemName = row.itemName,
                    itemUnit = row.itemUnit,
                    typeWire = row.typeWire,
                    quantityMilli = row.quantityMilli,
                    performedBy = row.performedBy,
                    createdAtMillis = row.createdAtMillis,
                )
            }
        }

    override suspend fun ensurePresetsSeeded(companyId: String) {
        // Seeding result is intentionally not surfaced here: the
        // quick-add flow reads current rows either way, and the next
        // dashboard entry retries seeding (CompanyPresetRepository
        // enabledKeys precedent).
        companyPresetRepository.ensureSeeded(companyId)
    }

    override fun observeQuickAdd(companyId: String): Flow<QuickAddData> = combine(
        companyPresetRepository.observeEnabledKeys(companyId),
        stockItemDao.observePresetCountsByCompany(companyId),
        customPresetDao.observeLiveByCompany(companyId),
    ) { enabledKeys, counts, customs ->
        val countsByKey = counts.associate { it.presetKey to it.itemCount }
        val customKeys = customs.map { it.key }.toSet()
        val shown = selectQuickAddPresets(
            enabledKeys = enabledKeys,
            itemCountsByKey = countsByKey,
            registryOrder = presetResolver.systemDefinitions.map { it.key },
            customKeys = customKeys,
            limit = QUICK_ADD_LIMIT,
        )
        QuickAddData(shownPresets = shown, enabledTotal = enabledKeys.size)
    }

    private fun StockItemEntity.toNeedsAttentionItem() =
        NeedsAttentionItem(
            id = id,
            name = name,
            sku = sku,
            stockMilli = currentStockMilli,
            reorderMilli = reorderPointMilli,
            supplierId = supplierId,
        )

    private companion object {
        /** Web useMovements(20) window (RecentActivity.tsx). */
        const val RECENT_LIMIT = 20

        /** Web PresetQuickAdd chip cap (PresetQuickAdd.tsx:26-29). */
        const val QUICK_ADD_LIMIT = 4
    }
}
