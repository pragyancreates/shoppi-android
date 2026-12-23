package com.shoppi.data.analytics

import com.shoppi.data.catalog.ItemPatch
import com.shoppi.data.catalog.ItemRepository
import com.shoppi.data.catalog.ItemResult
import com.shoppi.data.clock.Clock
import com.shoppi.data.party.PartyRepository
import com.shoppi.data.party.SupplierListItem
import com.shoppi.data.purchase.loadAnalyticsOrders
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.MovementWindowRow
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.model.Quantity
import com.shoppi.model.analytics.AnalyticsItemLite
import com.shoppi.model.analytics.ReorderMovementInput
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.stock.analyticsKindOfWire
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.Dispatchers

data class InsightWindow(
    val movements: List<ReorderMovementInput> = emptyList(),
    val earlierByItem: Map<String, Long> = emptyMap(),
)

/** One live category row for analytics filters (id + display name). */
data class AnalyticsCategoryRow(
    val id: String,
    val name: String,
)

/**
 * Outcome of a reorder-point apply (M19 spec 5.3/5.7): the previous
 * point is returned on success so the caller can Undo with a second
 * apply of the previous value (Dv5). Only the point is persisted —
 * the suggested quantity is display/dismissal input only (Dv9).
 */
sealed interface ReorderApplyResult {
    data class Applied(val previousPointMilli: Long) : ReorderApplyResult

    data class Failed(val message: String) : ReorderApplyResult
}

/**
 * Analytics/insights read paths (M19 spec 5.5/5.7): the
 * archived-inclusive item universe (Dv6), movements since a cutoff
 * and the full movement history, categories, suppliers (delegated
 * to [PartyRepository]), purchase orders with real receipts, and
 * the per-item reorder-point apply behind the suggestion cards.
 * Movement rows map quantityDeltaMilli signed as stored and null
 * item ids to "" (kept for trend counts; item-scoped transforms
 * skip them).
 */
interface AnalyticsRepository {

    /** All non-tombstoned items incl. archived, name order (DAO order). */
    fun observeAllItems(companyId: String): Flow<List<AnalyticsItemLite>>

    /** Movements with created_at >= [sinceMillis], oldest first. */
    fun observeMovementsSince(companyId: String, sinceMillis: Long): Flow<List<ReorderMovementInput>>

    fun observeInsightWindow(companyId: String, sinceMillis: Long): Flow<InsightWindow> =
        observeMovementsSince(companyId, sinceMillis).map { InsightWindow(it) }

    /** Full company movement history, oldest first. */
    suspend fun allMovements(companyId: String): List<ReorderMovementInput>

    /** Live categories of the company, name order. */
    fun observeCategories(companyId: String): Flow<List<AnalyticsCategoryRow>>

    /** Live suppliers via [PartyRepository.observeSuppliers]. */
    fun observeSuppliers(companyId: String): Flow<List<SupplierListItem>>

    /** Every live PO newest first, receipts populated (detail assembly). */
    suspend fun purchaseOrdersWithReceipts(companyId: String): List<PurchaseOrder>

    /**
     * Persists [pointMilli] as the item's reorder point through the
     * shipped item-update write path (EDIT_ITEM enforced inside it).
     * The previous point is read first (company-checked) and
     * returned on success for Undo; failures carry the shipped
     * item-write message. Quantity is never written (Dv9).
     */
    suspend fun applyReorderPoint(
        companyId: String,
        actorRole: Role,
        itemId: String,
        pointMilli: Long,
    ): ReorderApplyResult
}

internal fun Flow<List<AnalyticsItemLite>>.analyticsStock() =
    distinctUntilChanged().buffer(0).flowOn(Dispatchers.Default)

class DefaultAnalyticsRepository(
    database: ShoppiDatabase,
    private val partyRepository: PartyRepository,
    private val itemRepository: ItemRepository,
    @Suppress("unused") private val clock: Clock,
) : AnalyticsRepository {

    private val stockItemDao = database.stockItemDao()
    private val stockMovementDao = database.stockMovementDao()
    private val categoryDao = database.categoryDao()
    private val purchaseOrderDao = database.purchaseOrderDao()
    private val purchaseOrderItemDao = database.purchaseOrderItemDao()
    private val purchaseOrderReceiptItemDao = database.purchaseOrderReceiptItemDao()

    override fun observeAllItems(companyId: String): Flow<List<AnalyticsItemLite>> =
        stockItemDao.analyticsItems(companyId).analyticsStock()

    override fun observeMovementsSince(
        companyId: String,
        sinceMillis: Long,
    ): Flow<List<ReorderMovementInput>> =
        stockMovementDao.analyticsWindow(companyId, sinceMillis, false).map { rows ->
            rows.map { it.toInput() }
        }.flowOn(Dispatchers.Default)

    override fun observeInsightWindow(companyId: String, sinceMillis: Long): Flow<InsightWindow> =
        stockMovementDao.analyticsWindow(companyId, sinceMillis, true).map { rows ->
            val earlier = mutableMapOf<String, Long>()
            val recent = rows.mapNotNull { row ->
                if (row.id != null) row.toInput() else {
                    earlier[requireNotNull(row.itemId)] = row.createdAt
                    null
                }
            }
            InsightWindow(recent, earlier)
        }.flowOn(Dispatchers.Default)

    override suspend fun allMovements(companyId: String): List<ReorderMovementInput> =
        stockMovementDao.listByCompany(companyId).map { it.toReorderMovementInput() }

    override fun observeCategories(companyId: String): Flow<List<AnalyticsCategoryRow>> =
        categoryDao.observeLiveByCompany(companyId).map { rows ->
            rows.map { row -> AnalyticsCategoryRow(id = row.id, name = row.name) }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun observeSuppliers(companyId: String): Flow<List<SupplierListItem>> =
        partyRepository.observeSuppliers(companyId)

    override suspend fun purchaseOrdersWithReceipts(companyId: String): List<PurchaseOrder> =
        loadAnalyticsOrders(companyId, purchaseOrderDao, purchaseOrderItemDao, purchaseOrderReceiptItemDao)

    override suspend fun applyReorderPoint(
        companyId: String,
        actorRole: Role,
        itemId: String,
        pointMilli: Long,
    ): ReorderApplyResult {
        val stored = stockItemDao.getById(itemId)
            ?.takeIf { it.companyId == companyId }
            ?: return ReorderApplyResult.Failed(ITEM_NOT_FOUND_MESSAGE)
        val previousPointMilli = stored.reorderPointMilli
        return when (
            val result = itemRepository.updateItem(
                companyId = companyId,
                actorRole = actorRole,
                itemId = itemId,
                patch = ItemPatch(reorderPoint = Quantity(pointMilli)),
                fromFormSave = false,
            )
        ) {
            is ItemResult.Success -> ReorderApplyResult.Applied(previousPointMilli)
            is ItemResult.Failure -> ReorderApplyResult.Failed(result.message)
        }
    }

    private fun MovementWindowRow.toInput() = ReorderMovementInput(
        id = requireNotNull(id), itemId = itemId.orEmpty(),
        kind = analyticsKindOfWire(requireNotNull(movementType)),
        quantityMilli = requireNotNull(quantity), createdAtMillis = createdAt, referenceNo = referenceNo,
    )

    private fun StockMovementEntity.toReorderMovementInput(): ReorderMovementInput =
        ReorderMovementInput(
            id = id,
            itemId = itemId ?: "",
            kind = analyticsKindOfWire(movementType),
            quantityMilli = quantityDeltaMilli,
            createdAtMillis = createdAt,
            referenceNo = referenceNo,
        )

    private companion object {
        /** Shipped ItemRepository ITEM_NOT_FOUND wording (kept in sync). */
        const val ITEM_NOT_FOUND_MESSAGE = "Item not found for this company."
    }
}
