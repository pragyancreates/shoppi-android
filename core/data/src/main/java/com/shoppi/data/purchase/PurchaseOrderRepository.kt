package com.shoppi.data.purchase

import androidx.paging.PagingSource
import androidx.paging.PagingSource.LoadParams
import androidx.paging.PagingSource.LoadResult
import androidx.paging.PagingState
import com.shoppi.data.catalog.stockItemOutboxPayload
import com.shoppi.data.catalog.stockMovementOutboxPayload
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.TransactionRunner
import com.shoppi.model.purchase.SupplierPerformanceAccumulator
import com.shoppi.model.purchase.SupplierPerformanceMetrics
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.data.voucher.ENTITY_TYPE_VOUCHER
import com.shoppi.data.voucher.MovementIds
import com.shoppi.database.dao.PartyDao
import com.shoppi.database.dao.PurchaseOrderDao
import com.shoppi.database.dao.PurchaseOrderItemDao
import com.shoppi.database.dao.PurchaseOrderListRow
import com.shoppi.database.dao.PurchaseOrderReceiptDao
import com.shoppi.database.dao.PurchaseOrderReceiptItemDao
import com.shoppi.database.dao.StockItemDao
import com.shoppi.database.dao.StockMovementDao
import com.shoppi.database.dao.VoucherDao
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.PurchaseOrderReceiptEntity
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderFilters
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderReceipt
import com.shoppi.model.purchase.PurchaseOrderReceiptLine
import com.shoppi.model.purchase.PurchaseOrderStatus
import com.shoppi.model.purchase.formatReceiptVoucherNumber
import com.shoppi.model.numbering.formatPurchaseOrderNumber
import com.shoppi.model.purchase.MAX_PO_MILLI
import com.shoppi.model.purchase.PO_LIMIT_ERROR
import com.shoppi.model.purchase.checkedPurchaseLine
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.UUID
import kotlinx.coroutines.CancellationException

/** Default purchase-order list page size. */
const val PURCHASE_ORDER_PAGE_SIZE = 20

/**
 * Purchase-order lifecycle transactions (M16 spec Dv3-Dv6,
 * Dv14), mirroring web mig 00046 (`create_purchase_order`,
 * `update_purchase_order`, `cancel_purchase_order` in Shoppi
 * v-1.01 `docs/migrations/00046_purchase_order_rpcs.sql`) and
 * mig 00047 (`receive_purchase_order`) step order and exception
 * strings, adapted to local transactions:
 *
 * - Permission (`PURCHASE_ORDERS`) is decided BEFORE the
 *   transaction opens (house precedent); denied writes write
 *   nothing anywhere.
 * - Validation-before-writes discipline: returning a Failure
 *   from inside `inTransaction` still COMMITS, so every
 *   validation (supplier, expected date, per-line field rules,
 *   item existence, update line-id ownership) runs as reads in
 *   a pre-pass before the first insert/update. The write phase
 *   therefore cannot fail on validation; storage/outbox
 *   exceptions propagate and roll the whole transaction back.
 * - Create replays idempotency FIRST (before any payload
 *   revalidation, mig 00046:74-90 / spec Dv3); numbering is the
 *   SQL max-parse over live rows, equivalent
 *   to the RPC's `^PO/[0-9]+$` max-parse (mig 00046:181-187)
 *   because stored numbers are only `PO/n`.
 * - Money is paise Long, quantities milli Long; line totals use
 *   the :core:model `purchaseOrderLineTotalPaise` (HALF_UP) and
 *   the header total is the sum of rounded stored lines.
 * - Outbox is the house full-snapshot convention: creates record
 *   header then lines with `baseRowVersion = null`; updates
 *   record lines in payload order, soft-removes after, header
 *   last, each with its pre-bump version as base; receive
 *   records voucher -> receipt -> receipt lines -> touched PO
 *   lines -> header -> movements -> stock items (Dv6 step 9).
 * - Receive validates EVERYTHING (including stock-item existence
 *   for all lines) before the first insert, so no Failure return
 *   can commit partial writes; storage/outbox exceptions
 *   propagate and roll the whole transaction back.
 * - The injected DAOs serve non-transactional reads (Task 5);
 *   writes use the transaction-bound `db.xxxDao()`.
 */
class PurchaseOrderRepository(
    private val transactionRunner: TransactionRunner,
    private val purchaseOrderDao: PurchaseOrderDao,
    private val purchaseOrderItemDao: PurchaseOrderItemDao,
    private val purchaseOrderReceiptDao: PurchaseOrderReceiptDao,
    private val purchaseOrderReceiptItemDao: PurchaseOrderReceiptItemDao,
    private val partyDao: PartyDao,
    private val stockItemDao: StockItemDao,
    private val stockMovementDao: StockMovementDao,
    private val voucherDao: VoucherDao,
    private val outboxWriter: OutboxWriter,
    private val clock: Clock,
    private val permissionAllows: (Role, Permission) -> Boolean = RolePermissions::allows,
) {

    suspend fun createPurchaseOrder(
        companyId: String,
        role: Role,
        input: PurchaseOrderCreateInput,
    ): PurchaseOrderResult {
        if (!permissionAllows(role, Permission.PURCHASE_ORDERS)) {
            return PurchaseOrderResult.Failure(
                PurchaseFailure.PERMISSION_DENIED, PURCHASE_ORDER_PERMISSION_MESSAGE,
            )
        }
        return transactionRunner.inTransaction { db ->
            val purchaseOrderDaoTx = db.purchaseOrderDao()
            // Company exists (InvoiceRepository NOT_FOUND precedent; its
            // COMPANY_NOT_FOUND_MESSAGE is a private companion const, so
            // the same string is redeclared locally below).
            db.companyDao().getById(companyId)
                ?: return@inTransaction PurchaseOrderResult.Failure(
                    PurchaseFailure.NOT_FOUND, COMPANY_NOT_FOUND_MESSAGE,
                )

            // Idempotency replay FIRST: no revalidation, no writes
            // (mig 00046:74-90, spec Dv3).
            val idempotencyKey = input.idempotencyKey
            if (idempotencyKey != null) {
                val existing = purchaseOrderDaoTx.getByIdempotencyKey(companyId, idempotencyKey)
                if (existing != null) {
                    return@inTransaction PurchaseOrderResult.Created(
                        poId = existing.id,
                        poNumber = existing.poNumber,
                        totalCostPaise = existing.totalCostPaise,
                        duplicate = true,
                    )
                }
            }

            // ---- validation pre-pass (reads only) ----
            val partyDaoTx = db.partyDao()
            val header = when (val outcome = validateHeader(partyDaoTx, companyId, input.order)) {
                is HeaderOutcome.Ok -> outcome
                is HeaderOutcome.Err -> return@inTransaction outcome.failure
            }
            val stockItemDaoTx = db.stockItemDao()
            val prepared = when (
                val outcome = loadLineItemSnapshots(stockItemDaoTx, companyId, input.lines)
            ) {
                is LinesOutcome.Ok -> outcome.prepared
                is LinesOutcome.Err -> return@inTransaction outcome.failure
            }

            // ---- writes (cannot fail on validation) ----
            val now = clock.nowMillis()
            val poId = UUID.randomUUID().toString()
            // Client max-parse == RPC max-parse for ^PO/[0-9]+$ inputs
            // (mig 00046:181-187): stored numbers are only PO/n.
            val poNumber = formatPurchaseOrderNumber(purchaseOrderDaoTx.maxPoSequence(companyId) + 1)
            val totalCostPaise = prepared.sumOf { it.lineTotalPaise }
            val po = PurchaseOrderEntity(
                id = poId,
                companyId = companyId,
                poNumber = poNumber,
                idempotencyKey = idempotencyKey,
                supplierId = header.supplier.id,
                supplierName = header.supplier.name,
                status = PurchaseOrderStatus.SUBMITTED.wireValue,
                expectedDeliveryDate = header.expectedDeliveryDate,
                notes = header.notes,
                totalCostPaise = totalCostPaise,
                receivedAt = null,
                cancelledAt = null,
                createdAt = now,
                updatedAt = now,
                rowVersion = 1L,
                deletedAt = null,
            )
            purchaseOrderDaoTx.insert(po)

            val purchaseOrderItemDaoTx = db.purchaseOrderItemDao()
            // Client ids ignored on create: the RPC generates row ids
            // (mig 00046:188, 198-206).
            val lineEntities = prepared.map { prep ->
                PurchaseOrderItemEntity(
                    id = UUID.randomUUID().toString(),
                    companyId = companyId,
                    purchaseOrderId = poId,
                    itemId = prep.item.id,
                    itemName = prep.item.name,
                    sku = prep.item.sku,
                    modelNo = prep.item.modelNo,
                    quantityOrderedMilli = prep.input.quantityOrderedMilli,
                    quantityReceivedMilli = 0L,
                    unitCostPaise = prep.input.unitCostPaise,
                    lineTotalPaise = prep.lineTotalPaise,
                    removedAt = null,
                    createdAt = now,
                    updatedAt = now,
                    rowVersion = 1L,
                    deletedAt = null,
                )
            }
            purchaseOrderItemDaoTx.insertAll(lineEntities)

            val pendingOps = outboxWriter.batch()
            pendingOps.record(
                entityType = ENTITY_TYPE_PURCHASE_ORDER,
                entityId = po.id,
                opType = OP_UPSERT,
                payloadJson = PurchaseOrderPayloads.purchaseOrderPayload(po),
                baseRowVersion = null,
            )
            for (line in lineEntities) {
                pendingOps.record(
                    entityType = ENTITY_TYPE_PURCHASE_ORDER_ITEM,
                    entityId = line.id,
                    opType = OP_UPSERT,
                    payloadJson = PurchaseOrderPayloads.purchaseOrderItemPayload(line),
                    baseRowVersion = null,
                )
            }
            pendingOps.flush()
            PurchaseOrderResult.Created(
                poId = poId,
                poNumber = poNumber,
                totalCostPaise = totalCostPaise,
                duplicate = false,
            )
        }
    }

    suspend fun updatePurchaseOrder(
        companyId: String,
        role: Role,
        input: PurchaseOrderUpdateInput,
    ): PurchaseOrderResult {
        if (!permissionAllows(role, Permission.PURCHASE_ORDERS)) {
            return PurchaseOrderResult.Failure(
                PurchaseFailure.PERMISSION_DENIED, PURCHASE_ORDER_PERMISSION_MESSAGE,
            )
        }
        return transactionRunner.inTransaction { db ->
            val purchaseOrderDaoTx = db.purchaseOrderDao()
            val purchaseOrderItemDaoTx = db.purchaseOrderItemDao()

            // ---- gates in RPC order (mig 00046:273-292) ----
            val po = purchaseOrderDaoTx.getById(companyId, input.poId)
                ?: return@inTransaction PurchaseOrderResult.Failure(
                    PurchaseFailure.NOT_FOUND, "Purchase order not found.",
                )
            if (po.status != PurchaseOrderStatus.SUBMITTED.wireValue) {
                return@inTransaction PurchaseOrderResult.Failure(
                    PurchaseFailure.INVALID_STATE,
                    "Only a submitted purchase order can be updated.",
                )
            }
            if (db.purchaseOrderReceiptDao().hasAnyForPo(companyId, po.id)) {
                return@inTransaction PurchaseOrderResult.Failure(
                    PurchaseFailure.HAS_RECEIPTS,
                    "Purchase order ${po.poNumber} has receipts and cannot be updated.",
                )
            }

            // ---- validation pre-pass (reads only) ----
            val header = when (
                val outcome = validateHeader(db.partyDao(), companyId, input.order)
            ) {
                is HeaderOutcome.Ok -> outcome
                is HeaderOutcome.Err -> return@inTransaction outcome.failure
            }
            val prepared = when (
                val outcome = loadLineItemSnapshots(db.stockItemDao(), companyId, input.lines)
            ) {
                is LinesOutcome.Ok -> outcome.prepared
                is LinesOutcome.Err -> return@inTransaction outcome.failure
            }
            val activeLines = purchaseOrderItemDaoTx.listByPo(companyId, po.id, activeOnly = true)
            val activeById = activeLines.associateBy { it.id }
            validateUpdateLineIds(purchaseOrderItemDaoTx, companyId, activeById, input.lines)
                ?.let { failure -> return@inTransaction failure }

            // ---- writes: payload-order line writes (with outbox),
            // soft-removes after, header last (pinned order) ----
            val now = clock.nowMillis()
            val workingById = activeById.toMutableMap()
            val seenLineIds = LinkedHashSet<String>()
            val pendingOps = outboxWriter.batch()
            val inserts = mutableListOf<PurchaseOrderItemEntity>()
            val updates = mutableListOf<PurchaseOrderItemEntity>()
            for (prep in prepared) {
                val suppliedId = prep.input.id?.trim()?.takeIf { it.isNotEmpty() }
                val existingActive = suppliedId?.let { workingById[it] }
                if (existingActive != null) {
                    val updated = existingActive.copy(
                        itemId = prep.item.id,
                        itemName = prep.item.name,
                        sku = prep.item.sku,
                        modelNo = prep.item.modelNo,
                        quantityOrderedMilli = prep.input.quantityOrderedMilli,
                        unitCostPaise = prep.input.unitCostPaise,
                        lineTotalPaise = prep.lineTotalPaise,
                        updatedAt = now,
                        rowVersion = existingActive.rowVersion + 1,
                    )
                    updates.add(updated)
                    pendingOps.record(
                        entityType = ENTITY_TYPE_PURCHASE_ORDER_ITEM,
                        entityId = updated.id,
                        opType = OP_UPSERT,
                        payloadJson = PurchaseOrderPayloads.purchaseOrderItemPayload(updated),
                        baseRowVersion = existingActive.rowVersion,
                    )
                    workingById[updated.id] = updated
                    seenLineIds.add(updated.id)
                } else {
                    // Local-first (Dv4): a supplied non-blank id with no
                    // existing row becomes the new row's id; absent id
                    // gets a fresh UUID. Ids of lines owned elsewhere
                    // were rejected in the pre-pass (LINE_NOT_FOUND).
                    val newLine = PurchaseOrderItemEntity(
                        id = suppliedId ?: UUID.randomUUID().toString(),
                        companyId = companyId,
                        purchaseOrderId = po.id,
                        itemId = prep.item.id,
                        itemName = prep.item.name,
                        sku = prep.item.sku,
                        modelNo = prep.item.modelNo,
                        quantityOrderedMilli = prep.input.quantityOrderedMilli,
                        quantityReceivedMilli = 0L,
                        unitCostPaise = prep.input.unitCostPaise,
                        lineTotalPaise = prep.lineTotalPaise,
                        removedAt = null,
                        createdAt = now,
                        updatedAt = now,
                        rowVersion = 1L,
                        deletedAt = null,
                    )
                    inserts.add(newLine)
                    pendingOps.record(
                        entityType = ENTITY_TYPE_PURCHASE_ORDER_ITEM,
                        entityId = newLine.id,
                        opType = OP_UPSERT,
                        payloadJson = PurchaseOrderPayloads.purchaseOrderItemPayload(newLine),
                        baseRowVersion = null,
                    )
                    workingById[newLine.id] = newLine
                    seenLineIds.add(newLine.id)
                }
            }

            for (active in activeLines) {
                if (active.id in seenLineIds) continue
                val removed = active.copy(
                    removedAt = now,
                    updatedAt = now,
                    rowVersion = active.rowVersion + 1,
                )
                updates.add(removed)
                pendingOps.record(
                    entityType = ENTITY_TYPE_PURCHASE_ORDER_ITEM,
                    entityId = removed.id,
                    opType = OP_UPSERT,
                    payloadJson = PurchaseOrderPayloads.purchaseOrderItemPayload(removed),
                    baseRowVersion = active.rowVersion,
                )
            }

            purchaseOrderItemDaoTx.insertAll(inserts)
            purchaseOrderItemDaoTx.updateAll(updates)

            // Header total = sum of STORED active line totals, re-read
            // after the writes (mig 00046:419-423).
            val totalCostPaise = purchaseOrderItemDaoTx
                .listByPo(companyId, po.id, activeOnly = true)
                .sumOf { it.lineTotalPaise }
            val updatedPo = po.copy(
                supplierId = header.supplier.id,
                supplierName = header.supplier.name,
                expectedDeliveryDate = header.expectedDeliveryDate,
                notes = header.notes,
                totalCostPaise = totalCostPaise,
                updatedAt = now,
                rowVersion = po.rowVersion + 1,
            )
            purchaseOrderDaoTx.update(updatedPo)
            pendingOps.record(
                entityType = ENTITY_TYPE_PURCHASE_ORDER,
                entityId = updatedPo.id,
                opType = OP_UPSERT,
                payloadJson = PurchaseOrderPayloads.purchaseOrderPayload(updatedPo),
                baseRowVersion = po.rowVersion,
            )
            pendingOps.flush()
            PurchaseOrderResult.Updated(
                poId = po.id,
                poNumber = po.poNumber,
                totalCostPaise = totalCostPaise,
            )
        }
    }

    suspend fun cancelPurchaseOrder(
        companyId: String,
        role: Role,
        poId: String,
    ): PurchaseOrderResult {
        if (!permissionAllows(role, Permission.PURCHASE_ORDERS)) {
            return PurchaseOrderResult.Failure(
                PurchaseFailure.PERMISSION_DENIED, PURCHASE_ORDER_PERMISSION_MESSAGE,
            )
        }
        return transactionRunner.inTransaction { db ->
            val purchaseOrderDaoTx = db.purchaseOrderDao()
            val po = purchaseOrderDaoTx.getById(companyId, poId)
                ?: return@inTransaction PurchaseOrderResult.Failure(
                    PurchaseFailure.NOT_FOUND, "Purchase order not found.",
                )
            if (po.status != PurchaseOrderStatus.SUBMITTED.wireValue) {
                return@inTransaction PurchaseOrderResult.Failure(
                    PurchaseFailure.INVALID_STATE,
                    "Only a submitted purchase order can be cancelled.",
                )
            }
            val now = clock.nowMillis()
            val cancelled = po.copy(
                status = PurchaseOrderStatus.CANCELLED.wireValue,
                cancelledAt = now,
                updatedAt = now,
                rowVersion = po.rowVersion + 1,
            )
            purchaseOrderDaoTx.update(cancelled)
            outboxWriter.record(
                entityType = ENTITY_TYPE_PURCHASE_ORDER,
                entityId = cancelled.id,
                opType = OP_UPSERT,
                payloadJson = PurchaseOrderPayloads.purchaseOrderPayload(cancelled),
                baseRowVersion = po.rowVersion,
            )
            PurchaseOrderResult.Cancelled(poId = po.id, poNumber = po.poNumber)
        }
    }

    /**
     * Atomic partial/full receipt (spec Dv6/Dv7, mirroring web
     * mig 00047 `receive_purchase_order` step order and exception
     * strings): permission and the empty-lines check run before
     * the transaction; inside it, idempotency replay runs FIRST
     * (before status/qty validation, so a retry after the PO
     * became received still returns its receipt), then PO/status
     * gates, duplicate-line aggregation, and a full validation
     * pre-pass — including stock-item existence for EVERY line —
     * before the voucher/receipt/lines inserts, PO-line bumps,
     * unconditional cost overwrite with tracked-only stock +
     * `purchase` movements, status advance, and the pinned-order
     * outbox writes. Returning a Failure inside `inTransaction`
     * still commits, so the write phase cannot fail on
     * validation; storage/outbox exceptions propagate and roll
     * everything back.
     */
    suspend fun receivePurchaseOrder(
        companyId: String,
        role: Role,
        input: PurchaseOrderReceiveInput,
    ): PurchaseOrderResult {
        if (!permissionAllows(role, Permission.PURCHASE_ORDERS)) {
            return PurchaseOrderResult.Failure(
                PurchaseFailure.PERMISSION_DENIED, PURCHASE_ORDER_PERMISSION_MESSAGE,
            )
        }
        if (input.lines.isEmpty()) {
            return PurchaseOrderResult.Failure(
                PurchaseFailure.VALIDATION, "At least one receive line is required.",
            )
        }
        return transactionRunner.inTransaction { db ->
            val purchaseOrderDaoTx = db.purchaseOrderDao()
            val purchaseOrderItemDaoTx = db.purchaseOrderItemDao()
            val receiptDaoTx = db.purchaseOrderReceiptDao()
            val receiptItemDaoTx = db.purchaseOrderReceiptItemDao()
            val partyDaoTx = db.partyDao()
            val stockItemDaoTx = db.stockItemDao()
            val stockMovementDaoTx = db.stockMovementDao()
            val voucherDaoTx = db.voucherDao()

            // ---- idempotency replay FIRST (mig 00047:88-148) ----
            val existingReceipt = receiptDaoTx.getByIdempotencyKey(companyId, input.idempotencyKey)
            if (existingReceipt != null) {
                if (existingReceipt.purchaseOrderId != input.poId) {
                    return@inTransaction PurchaseOrderResult.Failure(
                        PurchaseFailure.IDEMPOTENCY_CONFLICT,
                        "Idempotency key was already used for a different purchase order.",
                    )
                }
                val existingPo = purchaseOrderDaoTx.getById(companyId, existingReceipt.purchaseOrderId)
                val existingVoucher = existingReceipt.voucherId?.let { voucherDaoTx.getById(companyId, it) }
                // RPC replay order: lines sorted by purchase_order_item_id.
                val replayLines = receiptItemDaoTx
                    .listByReceipt(companyId, existingReceipt.id)
                    .sortedBy { it.purchaseOrderItemId }
                return@inTransaction PurchaseOrderResult.Received(
                    receiptId = existingReceipt.id,
                    receiptNumber = existingReceipt.receiptNumber,
                    voucherId = existingReceipt.voucherId ?: "",
                    voucherNo = existingVoucher?.voucherNumber,
                    totalAmountPaise = existingReceipt.totalAmountPaise,
                    status = PurchaseOrderStatus.fromWire(existingPo?.status),
                    duplicate = true,
                    lines = replayLines.map { it.toReceiptLine() },
                )
            }

            // ---- PO gates (mig 00047:150-162) ----
            val po = purchaseOrderDaoTx.getById(companyId, input.poId)
                ?: return@inTransaction PurchaseOrderResult.Failure(
                    PurchaseFailure.NOT_FOUND, "Purchase order not found.",
                )
            if (po.status != PurchaseOrderStatus.SUBMITTED.wireValue) {
                return@inTransaction PurchaseOrderResult.Failure(
                    PurchaseFailure.INVALID_STATE,
                    "Only a submitted purchase order can be received.",
                )
            }

            // ---- aggregation + validation pre-pass (reads only) ----
            // Duplicate payload lines for one PO line sum together
            // (insertion order of first occurrence; mig 00047:212-220).
            val aggregatedQty = LinkedHashMap<String, Long>()
            for (line in input.lines) {
                val lineId = line.purchaseOrderItemId.trim()
                val previous = aggregatedQty[lineId] ?: 0L
                if (line.quantityMilli <= 0L) {
                    return@inTransaction PurchaseOrderResult.Failure(
                        PurchaseFailure.VALIDATION, "Quantity must be greater than 0.",
                    )
                }
                if (line.quantityMilli > MAX_PO_MILLI - previous) {
                    return@inTransaction PurchaseOrderResult.Failure(PurchaseFailure.VALIDATION, PO_LIMIT_ERROR)
                }
                aggregatedQty[lineId] = previous + line.quantityMilli
            }
            val prepared = mutableListOf<PreparedReceiveLine>()
            var totalAmountPaise = 0L
            val poLines = aggregatedQty.keys.chunked(900)
                .flatMap { purchaseOrderItemDaoTx.getByIds(companyId, it) }.associateBy { it.id }
            for ((lineId, quantityMilli) in aggregatedQty) {
                if (lineId.isEmpty()) {
                    return@inTransaction PurchaseOrderResult.Failure(
                        PurchaseFailure.VALIDATION, "Purchase order line is required.",
                    )
                }
                val poLine = poLines[lineId]
                if (poLine == null || poLine.purchaseOrderId != po.id || poLine.removedAt != null) {
                    return@inTransaction PurchaseOrderResult.Failure(
                        PurchaseFailure.LINE_NOT_FOUND, "Purchase order line not found.",
                    )
                }
                val remainingMilli = poLine.quantityOrderedMilli - poLine.quantityReceivedMilli
                if (quantityMilli > remainingMilli) {
                    return@inTransaction PurchaseOrderResult.Failure(
                        PurchaseFailure.OVER_RECEIVE,
                        "Quantity cannot exceed the remaining amount for a purchase order line.",
                    )
                }
                // Unit costs always come from the PO line (mig 00047:200-206).
                val lineTotalPaise = checkedPurchaseLine(quantityMilli, poLine.unitCostPaise, totalAmountPaise)
                    ?: return@inTransaction PurchaseOrderResult.Failure(PurchaseFailure.VALIDATION, PO_LIMIT_ERROR)
                totalAmountPaise += lineTotalPaise
                prepared.add(
                    PreparedReceiveLine(
                        poLine = poLine,
                        quantityMilli = quantityMilli,
                        lineTotalPaise = lineTotalPaise,
                    ),
                )
            }
            if (prepared.isEmpty()) {
                return@inTransaction PurchaseOrderResult.Failure(
                    PurchaseFailure.VALIDATION, "At least one receive line is required.",
                )
            }
            // Item existence for ALL lines up front (any status,
            // tombstones/missing/other-company rejected): the write
            // phase below must not be able to fail on validation,
            // because a Failure return inside the tx still commits.
            val itemById = LinkedHashMap<String, StockItemEntity>()
            val liveItems = prepared.mapNotNull { it.poLine.itemId }.distinct().chunked(900)
                .flatMap { stockItemDaoTx.getByIds(companyId, it) }.associateBy { it.id }
            for (prep in prepared) {
                val itemId = prep.poLine.itemId ?: continue
                if (itemId in itemById) continue
                val item = liveItems[itemId]
                if (item == null || item.companyId != companyId || item.deletedAt != null) {
                    return@inTransaction PurchaseOrderResult.Failure(
                        PurchaseFailure.ITEM_NOT_FOUND, "Purchase order item not found.",
                    )
                }
                itemById[itemId] = item
            }

            // ---- writes: voucher first, receipt + lines, PO-line
            // bumps with per-line movements, final stock/cost,
            // status, then outbox in pinned order ----
            val now = clock.nowMillis()
            val receiptNumber = receiptDaoTx.maxReceiptNumber(companyId, po.id) + 1
            val receiptId = UUID.randomUUID().toString()
            val voucherId = UUID.randomUUID().toString()
            val voucherNo = formatReceiptVoucherNumber(po.poNumber, receiptNumber)
            // Supplier state first (party row read including
            // tombstones, mig 00047:166-173), then company state,
            // else blank — never a hardcoded state.
            val supplierParty = partyDaoTx.getByIdIncludingTombstoned(po.supplierId)
                ?.takeIf { it.companyId == companyId }
            val company = db.companyDao().getById(companyId)
            val stateName = supplierParty?.state?.trim()?.takeIf { it.isNotEmpty() }
                ?: company?.state?.trim()?.takeIf { it.isNotEmpty() }
                ?: ""
            // Local today (spec Dv6 deviation from server current_date).
            val voucherDate = Instant.ofEpochMilli(now)
                .atZone(ZoneId.systemDefault())
                .toLocalDate()
                .format(DateTimeFormatter.ISO_LOCAL_DATE)
            val voucher = VoucherEntity(
                id = voucherId,
                companyId = companyId,
                voucherNumber = voucherNo,
                voucherType = VOUCHER_TYPE_PURCHASE,
                voucherDate = voucherDate,
                partyId = po.supplierId,
                partyName = po.supplierName,
                totalAmountPaise = totalAmountPaise,
                narration = "Purchase receipt $receiptNumber against purchase order ${po.poNumber}",
                stateName = stateName,
                paymentMode = null,
                source = SOURCE_APP,
                tallyGuid = null,
                createdAt = now,
                updatedAt = now,
                rowVersion = 1L,
                deletedAt = null,
            )
            voucherDaoTx.insert(voucher)

            val receipt = PurchaseOrderReceiptEntity(
                id = receiptId,
                companyId = companyId,
                purchaseOrderId = po.id,
                receiptNumber = receiptNumber,
                voucherId = voucherId,
                idempotencyKey = input.idempotencyKey,
                totalAmountPaise = totalAmountPaise,
                notes = trimmedOrNull(input.notes),
                createdAt = now,
                updatedAt = now,
                rowVersion = 1L,
                deletedAt = null,
            )
            receiptDaoTx.insert(receipt)
            val receiptLines = prepared.map { prep ->
                PurchaseOrderReceiptItemEntity(
                    id = UUID.randomUUID().toString(),
                    companyId = companyId,
                    receiptId = receiptId,
                    purchaseOrderItemId = prep.poLine.id,
                    quantityMilli = prep.quantityMilli,
                    unitCostPaise = prep.poLine.unitCostPaise,
                    lineTotalPaise = prep.lineTotalPaise,
                    createdAt = now,
                    updatedAt = now,
                    rowVersion = 1L,
                    deletedAt = null,
                )
            }
            receiptItemDaoTx.insertAll(receiptLines)

            val touchedLines = mutableListOf<Pair<PurchaseOrderItemEntity, PurchaseOrderItemEntity>>()
            val movements = mutableListOf<StockMovementEntity>()
            val affectedItems = LinkedHashMap<String, StockItemEntity>()
            val workingStock = mutableMapOf<String, Long>()
            val workingCost = mutableMapOf<String, Long>()
            for ((lineIndex, prep) in prepared.withIndex()) {
                val updatedLine = prep.poLine.copy(
                    quantityReceivedMilli = prep.poLine.quantityReceivedMilli + prep.quantityMilli,
                    updatedAt = now,
                    rowVersion = prep.poLine.rowVersion + 1,
                )
                touchedLines.add(prep.poLine to updatedLine)

                val itemId = prep.poLine.itemId ?: continue
                val item = itemById[itemId]!!
                if (itemId !in affectedItems) {
                    affectedItems[itemId] = item
                    workingStock[itemId] = item.currentStockMilli
                }
                // Unconditional cost overwrite (tracked or not,
                // archived or not); last line for an item wins.
                workingCost[itemId] = prep.poLine.unitCostPaise
                if (item.isStockTracked) {
                    workingStock[itemId] = workingStock[itemId]!! + prep.quantityMilli
                    // Wave #5 Dv9: deterministic local id matching the server
                    // receive RPC's client_ref (md5('receive:'||receiptId||':'||receiptLineId))
                    // so pull dedupe-by-PK updates this row instead of duplicating it.
                    val movement = StockMovementEntity(
                        id = MovementIds.receiveMovementId(receiptId, receiptLines[lineIndex].id),
                        companyId = companyId,
                        itemId = itemId,
                        movementType = MOVEMENT_PURCHASE,
                        quantityDeltaMilli = prep.quantityMilli,
                        referenceType = REFERENCE_PURCHASE_ORDER,
                        referenceId = po.id,
                        referenceNo = po.poNumber,
                        notes = "Received on purchase order ${po.poNumber} receipt $receiptNumber",
                        performedBy = null,
                        createdAt = now,
                        updatedAt = now,
                        rowVersion = 1L,
                        deletedAt = null,
                    )
                    movements.add(movement)
                }
            }

            // One final stock/cost copy per affected item (untracked
            // items ride cost-only with stock unchanged).
            val finalItems = mutableListOf<Pair<StockItemEntity, StockItemEntity>>()
            for ((itemId, original) in affectedItems) {
                val finalItem = original.copy(
                    currentStockMilli = workingStock[itemId]!!,
                    costPricePaise = workingCost[itemId]!!,
                    updatedAt = now,
                    rowVersion = original.rowVersion + 1,
                )
                finalItems.add(original to finalItem)
            }

            purchaseOrderItemDaoTx.updateAll(touchedLines.map { it.second })
            stockMovementDaoTx.insertAll(movements)
            stockItemDaoTx.updateAll(finalItems.map { it.second })
            val activeAfter = purchaseOrderItemDaoTx.listByPo(companyId, po.id, activeOnly = true)
            val hasRemaining = activeAfter.any {
                it.quantityReceivedMilli < it.quantityOrderedMilli
            }
            val updatedPo = if (hasRemaining) {
                po.copy(updatedAt = now, rowVersion = po.rowVersion + 1)
            } else {
                po.copy(
                    status = PurchaseOrderStatus.RECEIVED.wireValue,
                    receivedAt = now,
                    updatedAt = now,
                    rowVersion = po.rowVersion + 1,
                )
            }
            purchaseOrderDaoTx.update(updatedPo)
            val resultingStatus = PurchaseOrderStatus.fromWire(updatedPo.status)

            // Outbox in pinned order (spec Dv6 step 9).
            val pendingOps = outboxWriter.batch()
            pendingOps.record(
                entityType = ENTITY_TYPE_VOUCHER,
                entityId = voucher.id,
                opType = OP_UPSERT,
                payloadJson = PurchaseVoucherPayloads.purchaseVoucherPayload(
                    voucher, po.id, po.poNumber, receiptId, receiptNumber, receiptLines,
                ),
                baseRowVersion = null,
            )
            pendingOps.record(
                entityType = ENTITY_TYPE_PURCHASE_ORDER_RECEIPT,
                entityId = receipt.id,
                opType = OP_UPSERT,
                payloadJson = PurchaseOrderPayloads.purchaseOrderReceiptPayload(receipt),
                baseRowVersion = null,
            )
            for (receiptLine in receiptLines) {
                pendingOps.record(
                    entityType = ENTITY_TYPE_PURCHASE_ORDER_RECEIPT_ITEM,
                    entityId = receiptLine.id,
                    opType = OP_UPSERT,
                    payloadJson = PurchaseOrderPayloads.purchaseOrderReceiptItemPayload(receiptLine),
                    baseRowVersion = null,
                )
            }
            for ((originalLine, updatedLine) in touchedLines) {
                pendingOps.record(
                    entityType = ENTITY_TYPE_PURCHASE_ORDER_ITEM,
                    entityId = updatedLine.id,
                    opType = OP_UPSERT,
                    payloadJson = PurchaseOrderPayloads.purchaseOrderItemPayload(updatedLine, receiptId),
                    baseRowVersion = originalLine.rowVersion,
                )
            }
            pendingOps.record(
                entityType = ENTITY_TYPE_PURCHASE_ORDER,
                entityId = updatedPo.id,
                opType = OP_UPSERT,
                payloadJson = PurchaseOrderPayloads.purchaseOrderPayload(updatedPo, receiptId),
                baseRowVersion = po.rowVersion,
            )
            for (movement in movements) {
                pendingOps.record(
                    entityType = ENTITY_TYPE_MOVEMENT,
                    entityId = movement.id,
                    opType = OP_UPSERT,
                    payloadJson = stockMovementOutboxPayload(movement),
                    baseRowVersion = null,
                )
            }
            for ((originalItem, finalItem) in finalItems) {
                pendingOps.record(
                    entityType = ENTITY_TYPE_STOCK_ITEM,
                    entityId = finalItem.id,
                    opType = OP_UPSERT,
                    payloadJson = stockItemOutboxPayload(finalItem, "purchase_order_receipt:$receiptId"),
                    baseRowVersion = originalItem.rowVersion,
                )
            }

            pendingOps.flush()
            PurchaseOrderResult.Received(
                receiptId = receiptId,
                receiptNumber = receiptNumber,
                voucherId = voucherId,
                voucherNo = voucherNo,
                totalAmountPaise = totalAmountPaise,
                status = resultingStatus,
                duplicate = false,
                lines = receiptLines.map { it.toReceiptLine() },
            )
        }
    }

    // ---------- reads (spec Dv9; Task 5) ----------

    /**
     * Offset paging over the filtered list, newest first
     * (`created_at DESC, id DESC` in SQL; web `usePurchaseOrders`
     * parity). One extra row detects whether more orders follow.
     * A reversed date range simply binds an empty millis range and
     * yields an empty page.
     */
    fun pagingSource(
        companyId: String,
        filters: PurchaseOrderFilters,
    ): PagingSource<Int, PurchaseOrderListItem> {
        val bounds = filters.toFilterBounds()
        return PurchaseOrderPagingSource(
            purchaseOrderDao = purchaseOrderDao,
            companyId = companyId,
            statuses = bounds.statuses,
            supplierId = bounds.supplierId,
            createdFromMillis = bounds.createdFromMillis,
            createdToExclusiveMillis = bounds.createdToExclusiveMillis,
        )
    }

    /** Summary counts/sums over the FILTERED set (same predicates as the list). */
    suspend fun orderStats(companyId: String, filters: PurchaseOrderFilters): PurchaseOrderStats {
        val bounds = filters.toFilterBounds()
        val agg = purchaseOrderDao.stats(
            companyId,
            bounds.statuses,
            bounds.supplierId,
            bounds.createdFromMillis,
            bounds.createdToExclusiveMillis,
        )
        return PurchaseOrderStats(
            totalCount = agg.totalCount,
            submittedCount = agg.submittedCount,
            submittedTotalPaise = agg.submittedTotalPaise,
            receivedCount = agg.receivedCount,
            receivedTotalPaise = agg.receivedTotalPaise,
            cancelledCount = agg.cancelledCount,
        )
    }

    /**
     * Full detail aggregate or null when the header is missing/
     * tombstoned/other-company. Active lines in rowid order
     * (soft-removed absent); receipts newest first
     * (`receipt_number DESC`) with lines in rowid order and the
     * voucher number LEFT JOINed from live vouchers (missing -> null,
     * web DETAIL_SELECT parity). Receipt-line item names are not
     * resolved here — the model carries ids and the detail UI maps
     * names via the PO lines, as web does.
     */
    suspend fun orderDetail(companyId: String, poId: String): PurchaseOrder? {
        val header = purchaseOrderDao.getById(companyId, poId) ?: return null
        return assemblePurchaseOrderWithReceipts(
            companyId = companyId,
            header = header,
            purchaseOrderItemDao = purchaseOrderItemDao,
            purchaseOrderDao = purchaseOrderDao,
            purchaseOrderReceiptItemDao = purchaseOrderReceiptItemDao,
        )
    }

    /**
     * Every live PO of the company, newest first, with active lines
     * and receipts populated through the shared detail assembly —
     * the analytics bulk read (M19 spec 5.7): shipped list reads
     * pass receipts empty, while spend-event computation needs real
     * receipt totals and dates.
     */
    suspend fun allOrdersWithReceipts(companyId: String): List<PurchaseOrder> =
        loadAnalyticsOrders(companyId, purchaseOrderDao, purchaseOrderItemDao, purchaseOrderReceiptItemDao)

    data class SupplierPreview(
        val history: List<PurchaseOrderListItem>,
        val total: Int,
        val performance: SupplierPerformanceMetrics?,
    )

    suspend fun supplierPreview(companyId: String, supplierId: String, limit: Int): SupplierPreview =
        transactionRunner.inTransaction { db ->
            val dao = db.purchaseOrderDao()
            val history = dao.listBySupplier(companyId, supplierId, limit).map { it.toListItem() }
            val stats = dao.stats(companyId, PurchaseOrderStatus.entries.map { it.wireValue }, supplierId, null, null)
            val performance = SupplierPerformanceAccumulator()
            var afterId = ""
            var remaining = stats.receivedCount
            while (remaining > 0) {
                val page = dao.receivedSummaries(companyId, supplierId, afterId, 128)
                check(page.isNotEmpty()) { "Missing received order summaries" }
                for (row in page) {
                    performance.add(row.created, row.received, row.expected, row.lines, row.fulfilled)
                }
                remaining -= page.size
                afterId = page.last().id
            }
            SupplierPreview(history, stats.totalCount, if (stats.totalCount == 0) null else performance.metrics())
        }

    /**
     * Every live PO of one supplier (created desc) with active lines
     * populated and receipts empty — the supplier rider's input
     * (order-history counts and performance need headers + lines;
     * receipts are needed by neither rider surface, Task 5 pin).
     * Order comes from `listBySupplier(Int.MAX_VALUE)`; full header
     * fields are re-read per row (small-shop scale).
     */
    suspend fun supplierPurchaseOrders(companyId: String, supplierId: String): List<PurchaseOrder> {
        val rows = purchaseOrderDao.listBySupplier(companyId, supplierId, Int.MAX_VALUE)
        return rows.mapNotNull { row ->
            val header = purchaseOrderDao.getById(companyId, row.id) ?: return@mapNotNull null
            val items = purchaseOrderItemDao
                .listByPo(companyId, row.id, activeOnly = true)
                .map { it.toLine() }
            header.toOrder(items = items, receipts = emptyList())
        }
    }

    /**
     * Model filters -> DAO bounds. Empty status set binds all three
     * wire values (never an empty IN list); empty supplier/date
     * strings bind null, matching the pure mirror's
     * empty-means-unfiltered rule. Date bounds are inclusive local
     * days (web `purchase-order-filters`: day string compare), so
     * `dateFrom` starts at its local midnight and `dateTo` is
     * exclusive at the NEXT local midnight — `[fromStartOfDay,
     * toPlusOneDay)` at `ZoneId.systemDefault()`. Bounds are
     * validated with `LocalDate.parse`; an unparseable bound binds
     * null (the date picker only produces valid ISO dates).
     */
    private fun PurchaseOrderFilters.toFilterBounds(): PurchaseOrderFilterBounds {
        val wireStatuses = PurchaseOrderStatus.entries
            .filter { statuses.isEmpty() || it in statuses }
            .map { it.wireValue }
        return PurchaseOrderFilterBounds(
            statuses = wireStatuses,
            supplierId = supplierId?.takeIf { it.isNotEmpty() },
            createdFromMillis = dateFromIso?.let { parseFilterDateOrNull(it) }
                ?.let { startOfDayMillis(it) },
            createdToExclusiveMillis = dateToIso?.let { parseFilterDateOrNull(it) }
                ?.plusDays(1)
                ?.let { startOfDayMillis(it) },
        )
    }

    private fun startOfDayMillis(date: LocalDate): Long =
        date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun parseFilterDateOrNull(value: String): LocalDate? = try {
        LocalDate.parse(value)
    } catch (e: DateTimeException) {
        null
    }

    // ---------- shared validation helpers (reads only) ----------

    /** Supplier + expected-date + notes validation (mig 00046:92-119). */
    private suspend fun validateHeader(
        partyDaoTx: PartyDao,
        companyId: String,
        header: PurchaseOrderHeaderInput,
    ): HeaderOutcome {
        val supplier = when (val outcome = validateSupplier(partyDaoTx, companyId, header.supplierId)) {
            is SupplierOutcome.Ok -> outcome.supplier
            is SupplierOutcome.Err -> return HeaderOutcome.Err(outcome.failure)
        }
        val expectedRaw = trimmedOrNull(header.expectedDeliveryDateIso)
        val expectedDeliveryDate: String? = if (expectedRaw == null) {
            null
        } else if (parseStrictIsoDate(expectedRaw) != null) {
            expectedRaw
        } else {
            return HeaderOutcome.Err(
                PurchaseOrderResult.Failure(
                    PurchaseFailure.VALIDATION, "Expected delivery date is invalid.",
                ),
            )
        }
        return HeaderOutcome.Ok(
            supplier = supplier,
            expectedDeliveryDate = expectedDeliveryDate,
            notes = trimmedOrNull(header.notes),
        )
    }

    /**
     * Live supplier in this company (mig 00046:102-111): blank id is
     * the pinned VALIDATION; anything else unresolved — unknown,
     * other-company, customer-type, inactive, or tombstoned — is
     * SUPPLIER_NOT_FOUND with no cross-tenant leak.
     */
    private suspend fun validateSupplier(
        partyDaoTx: PartyDao,
        companyId: String,
        supplierId: String,
    ): SupplierOutcome {
        if (supplierId.isBlank()) {
            return SupplierOutcome.Err(
                PurchaseOrderResult.Failure(PurchaseFailure.VALIDATION, "Supplier is required."),
            )
        }
        val party = partyDaoTx.getByIdIncludingTombstoned(supplierId.trim())
        val isLiveSupplier = party != null &&
            party.companyId == companyId &&
            party.deletedAt == null &&
            party.partyType == TYPE_SUPPLIER &&
            party.isActive
        return if (isLiveSupplier) {
            SupplierOutcome.Ok(party)
        } else {
            SupplierOutcome.Err(
                PurchaseOrderResult.Failure(
                    PurchaseFailure.SUPPLIER_NOT_FOUND, "Supplier not found.",
                ),
            )
        }
    }

    /**
     * Per-line validation + item snapshots in payload order
     * (mig 00046:121-177): blank item, quantity, cost, then live
     * in-company item (archived allowed; tombstone/missing/other
     * company -> ITEM_NOT_FOUND). No aggregation.
     */
    private suspend fun loadLineItemSnapshots(
        stockItemDaoTx: StockItemDao,
        companyId: String,
        lines: List<PurchaseOrderLineInput>,
    ): LinesOutcome {
        if (lines.isEmpty()) {
            return LinesOutcome.Err(
                PurchaseOrderResult.Failure(
                    PurchaseFailure.VALIDATION,
                    "At least one purchase order item is required.",
                ),
            )
        }
        val prepared = mutableListOf<PreparedPoLine>()
        var subtotal = 0L
        val liveItems = lines.map { it.itemId.trim() }.distinct().chunked(900)
            .flatMap { stockItemDaoTx.getByIds(companyId, it) }.associateBy { it.id }
        for (line in lines) {
            if (line.itemId.isBlank()) {
                return LinesOutcome.Err(
                    PurchaseOrderResult.Failure(
                        PurchaseFailure.VALIDATION, "Purchase order item is required.",
                    ),
                )
            }
            if (line.quantityOrderedMilli <= 0L) {
                return LinesOutcome.Err(
                    PurchaseOrderResult.Failure(
                        PurchaseFailure.VALIDATION,
                        "Quantity ordered must be greater than 0.",
                    ),
                )
            }
            if (line.unitCostPaise < 0L) {
                return LinesOutcome.Err(
                    PurchaseOrderResult.Failure(
                        PurchaseFailure.VALIDATION, "Unit cost must not be negative.",
                    ),
                )
            }
            // getById excludes tombstones and includes archived rows
            // (mig 00046:157-165 has no status filter).
            val item = liveItems[line.itemId.trim()]
            if (item == null || item.companyId != companyId || item.deletedAt != null) {
                return LinesOutcome.Err(
                    PurchaseOrderResult.Failure(
                        PurchaseFailure.ITEM_NOT_FOUND, "Purchase order item not found.",
                    ),
                )
            }
            val amount = checkedPurchaseLine(line.quantityOrderedMilli, line.unitCostPaise, subtotal)
                ?: return LinesOutcome.Err(PurchaseOrderResult.Failure(PurchaseFailure.VALIDATION, PO_LIMIT_ERROR))
            subtotal += amount
            prepared.add(
                PreparedPoLine(
                    input = line,
                    item = item,
                    lineTotalPaise = amount,
                ),
            )
        }
        return LinesOutcome.Ok(prepared)
    }

    /**
     * Update line-id ownership pre-pass (mig 00046:372-409): a
     * non-blank payload id must name an active line of this PO to
     * update in place; an id naming an existing company line
     * elsewhere (another PO, or soft-removed here) is
     * LINE_NOT_FOUND. A completely unknown id is admitted as a
     * new-line id (local-first Dv4) and inserts in the write phase.
     */
    private suspend fun validateUpdateLineIds(
        purchaseOrderItemDaoTx: PurchaseOrderItemDao,
        companyId: String,
        activeById: Map<String, PurchaseOrderItemEntity>,
        lines: List<PurchaseOrderLineInput>,
    ): PurchaseOrderResult.Failure? {
        val knownIds = lines.mapNotNull { it.id?.trim() }.filter { it.isNotEmpty() && it !in activeById }
            .distinct().chunked(900).flatMap { purchaseOrderItemDaoTx.getByIds(companyId, it) }
            .mapTo(mutableSetOf()) { it.id }
        for (line in lines) {
            val suppliedId = line.id?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (suppliedId in activeById) continue
            if (suppliedId in knownIds) {
                return PurchaseOrderResult.Failure(
                    PurchaseFailure.LINE_NOT_FOUND, "Purchase order line not found.",
                )
            }
        }
        return null
    }

    private fun trimmedOrNull(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() }

    /** Strict ISO yyyy-MM-dd only: no lenient parsing (InvoiceRepository precedent). */
    private fun parseStrictIsoDate(value: String): LocalDate? {
        if (!ISO_DATE_PATTERN.matches(value)) return null
        return try {
            LocalDate.parse(
                value,
                DateTimeFormatter.ISO_LOCAL_DATE.withResolverStyle(ResolverStyle.STRICT),
            )
        } catch (e: DateTimeException) {
            null
        }
    }

    private companion object {
        const val OP_UPSERT = "UPSERT"
        const val TYPE_SUPPLIER = "supplier"
        const val COMPANY_NOT_FOUND_MESSAGE = "Company not found."
        const val ENTITY_TYPE_STOCK_ITEM = "stock_item"
        const val ENTITY_TYPE_MOVEMENT = "stock_movement"
        const val MOVEMENT_PURCHASE = "purchase"
        const val REFERENCE_PURCHASE_ORDER = "purchase_order"
        const val VOUCHER_TYPE_PURCHASE = "Purchase"
        const val SOURCE_APP = "app"
        val ISO_DATE_PATTERN = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    }
}

/**
 * Detail assembly shared by [PurchaseOrderRepository.orderDetail],
 * [PurchaseOrderRepository.allOrdersWithReceipts] and the M19
 * analytics repository: active lines in rowid order, receipts
 * newest first with their lines grouped by receipt, header mapped
 * through [toOrder] last. Identical output to the pre-M19 inline
 * detail assembly (pinned by PurchaseOrderReadTest).
 */
internal suspend fun assemblePurchaseOrderWithReceipts(
    companyId: String,
    header: PurchaseOrderEntity,
    purchaseOrderItemDao: PurchaseOrderItemDao,
    purchaseOrderDao: PurchaseOrderDao,
    purchaseOrderReceiptItemDao: PurchaseOrderReceiptItemDao,
): PurchaseOrder {
    return assembleOrders(companyId, listOf(header), purchaseOrderDao, purchaseOrderItemDao, purchaseOrderReceiptItemDao).single()
}

// Leave space for the company bind on SQLite versions limited to 999 parameters.
private const val ORDER_BATCH = 900

private suspend fun assembleOrders(
    companyId: String,
    headers: List<PurchaseOrderEntity>,
    orders: PurchaseOrderDao,
    items: PurchaseOrderItemDao,
    lines: PurchaseOrderReceiptItemDao,
): List<PurchaseOrder> {
    val ids = headers.map { it.id }
    val itemsByOrder = items.activeByOrders(companyId, ids).groupBy({ it.purchaseOrderId }, { it.toLine() })
    val receiptRows = orders.listReceiptsWithVoucherNo(companyId, ids)
    val linesByReceiptId = receiptRows.chunked(ORDER_BATCH).flatMap { batch ->
        lines.listByReceiptIds(companyId, batch.map { it.id })
    }.groupBy { it.receiptId }
    val byOrder = receiptRows.groupBy({ it.orderId }) { row ->
        PurchaseOrderReceipt(
            id = row.id,
            receiptNumber = row.receiptNumber,
            voucherId = row.voucherId,
            voucherNo = row.voucherNo,
            totalAmountPaise = row.totalAmountPaise,
            notes = row.notes,
            createdAtMillis = row.createdAt,
            lines = linesByReceiptId[row.id].orEmpty().map { it.toReceiptLine() },
        )
    }
    return headers.map { it.toOrder(itemsByOrder[it.id].orEmpty(), byOrder[it.id].orEmpty()) }
}

internal suspend fun loadAnalyticsOrders(
    companyId: String,
    orders: PurchaseOrderDao,
    items: PurchaseOrderItemDao,
    lines: PurchaseOrderReceiptItemDao,
): List<PurchaseOrder> =
    orders.liveHeaders(companyId, PurchaseOrderStatus.entries.map { it.wireValue })
        .chunked(ORDER_BATCH).flatMap { assembleOrders(companyId, it, orders, items, lines) }

internal fun PurchaseOrderEntity.toOrder(
    items: List<PurchaseOrderLine>,
    receipts: List<PurchaseOrderReceipt>,
): PurchaseOrder = PurchaseOrder(
    id = id,
    poNumber = poNumber,
    supplierId = supplierId,
    supplierName = supplierName,
    status = PurchaseOrderStatus.fromWire(status),
    expectedDeliveryDateIso = expectedDeliveryDate,
    notes = notes,
    totalCostPaise = totalCostPaise,
    createdAtMillis = createdAt,
    updatedAtMillis = updatedAt,
    receivedAtMillis = receivedAt,
    cancelledAtMillis = cancelledAt,
    items = items,
    receipts = receipts,
)

internal fun PurchaseOrderItemEntity.toLine(): PurchaseOrderLine = PurchaseOrderLine(
    id = id,
    purchaseOrderId = purchaseOrderId,
    itemId = itemId,
    itemName = itemName,
    sku = sku,
    modelNo = modelNo,
    quantityOrderedMilli = quantityOrderedMilli,
    quantityReceivedMilli = quantityReceivedMilli,
    unitCostPaise = unitCostPaise,
    lineTotalPaise = lineTotalPaise,
)

internal fun PurchaseOrderReceiptItemEntity.toReceiptLine(): PurchaseOrderReceiptLine =
    PurchaseOrderReceiptLine(
        id = id,
        purchaseOrderItemId = purchaseOrderItemId,
        quantityMilli = quantityMilli,
        unitCostPaise = unitCostPaise,
        lineTotalPaise = lineTotalPaise,
    )

/** One aggregated, validated receive line against its PO line. */
private data class PreparedReceiveLine(
    val poLine: PurchaseOrderItemEntity,
    val quantityMilli: Long,
    val lineTotalPaise: Long,
)

/** One validated payload line plus its item snapshot and rounded total. */
private data class PreparedPoLine(
    val input: PurchaseOrderLineInput,
    val item: StockItemEntity,
    val lineTotalPaise: Long,
)

private sealed interface SupplierOutcome {
    data class Ok(val supplier: PartyEntity) : SupplierOutcome
    data class Err(val failure: PurchaseOrderResult.Failure) : SupplierOutcome
}

private sealed interface HeaderOutcome {
    data class Ok(
        val supplier: PartyEntity,
        val expectedDeliveryDate: String?,
        val notes: String?,
    ) : HeaderOutcome

    data class Err(val failure: PurchaseOrderResult.Failure) : HeaderOutcome
}

private sealed interface LinesOutcome {
    data class Ok(val prepared: List<PreparedPoLine>) : LinesOutcome
    data class Err(val failure: PurchaseOrderResult.Failure) : LinesOutcome
}

/** DAO-ready filter bounds: wire statuses (never empty) + half-open created range. */
private data class PurchaseOrderFilterBounds(
    val statuses: List<String>,
    val supplierId: String?,
    val createdFromMillis: Long?,
    val createdToExclusiveMillis: Long?,
)

/** List-row mapping: wire status decoded, retained fields renamed to model terms. */
private fun PurchaseOrderListRow.toListItem(): PurchaseOrderListItem = PurchaseOrderListItem(
    id = id,
    poNumber = poNumber,
    supplierId = supplierId,
    supplierName = supplierName,
    status = PurchaseOrderStatus.fromWire(status),
    expectedDeliveryDateIso = expectedDeliveryDate,
    totalCostPaise = totalCostPaise,
    itemCount = itemCount,
    createdAtMillis = createdAt,
)

/**
 * Keys are absolute offsets in the filtered result. A prepend ends
 * immediately before its key, even when adjacent loads differ in size.
 */
private class PurchaseOrderPagingSource(
    private val purchaseOrderDao: PurchaseOrderDao,
    private val companyId: String,
    private val statuses: List<String>,
    private val supplierId: String?,
    private val createdFromMillis: Long?,
    private val createdToExclusiveMillis: Long?,
) : PagingSource<Int, PurchaseOrderListItem>() {

    override suspend fun load(
        params: LoadParams<Int>,
    ): LoadResult<Int, PurchaseOrderListItem> {
        return try {
            val boundary = (params.key ?: 0).coerceAtLeast(0)
            val prepend = params is LoadParams.Prepend
            val size = if (prepend) minOf(boundary, params.loadSize) else params.loadSize
            var offset = if (prepend) boundary - size else boundary
            suspend fun read(start: Int) = purchaseOrderDao.listPage(
                companyId,
                statuses,
                supplierId,
                createdFromMillis,
                createdToExclusiveMillis,
                size + 1,
                start,
            )
            var rows = read(offset)
            // A stale boundary can outlive orders removed from the filtered list.
            if (boundary > 0 && (rows.isEmpty() || (prepend && rows.size < size))) {
                val count = purchaseOrderDao.stats(
                    companyId, statuses, supplierId, createdFromMillis, createdToExclusiveMillis,
                ).totalCount
                if (params is LoadParams.Append) {
                    offset = count
                } else {
                    offset = maxOf(0, count - size)
                    rows = read(offset)
                }
            }
            LoadResult.Page(
                data = rows.take(size).map { it.toListItem() },
                prevKey = offset.takeIf { it > 0 },
                nextKey = if (rows.size > size) offset + size else null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, PurchaseOrderListItem>): Int? {
        val anchor = state.anchorPosition ?: return null
        val page = state.closestPageToPosition(anchor) ?: return null
        val item = state.closestItemToPosition(anchor) ?: return null
        val absolute = (page.prevKey ?: 0) + page.data.indexOf(item)
        val size = state.config.pageSize
        val pagesBefore = (state.config.initialLoadSize / size - 1).coerceAtLeast(0) / 2
        return (absolute / size - pagesBefore).coerceAtLeast(0) * size
    }
}
