package com.shoppi.data.cloud.sync

import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.InvoiceSerialEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.PurchaseOrderReceiptEntity
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity

/**
 * M23 T8 production [MasterEntityReader] over the real Room DAOs. Entity ids
 * are globally unique UUIDs, so the master reads are not company-scoped except
 * [companyPreset], whose (companyId, key) key the caller supplies (the link).
 */
class ProductionMasterEntityReader(private val db: ShoppiDatabase) : MasterEntityReader {
    override suspend fun company(id: String): CompanyEntity? = db.companyDao().getById(id)
    override suspend fun category(id: String): CategoryEntity? = db.categoryDao().getById(id)
    override suspend fun party(id: String): PartyEntity? = db.partyDao().getById(id)
    override suspend fun stockItem(id: String): StockItemEntity? = db.stockItemDao().getById(id)
    override suspend fun companyPreset(companyId: String, presetKey: String): CompanyPresetEntity? =
        db.companyPresetDao().getByKey(companyId, presetKey)
    override suspend fun customPreset(id: String): CompanyCustomPresetEntity? =
        db.companyCustomPresetDao().getById(id)
    override suspend fun user(id: String): LocalUserEntity? = db.localUserDao().getById(id)
}

/**
 * M23 T8 production [FinancialEntityReader] over the real Room DAOs. The link
 * company is read per call (not captured at construction) so a sign-out/relink
 * cannot leave a stale company filter on the next pass.
 */
class ProductionFinancialEntityReader(
    private val db: ShoppiDatabase,
    private val linkCompanyId: suspend () -> String?,
) : FinancialEntityReader {
    override suspend fun invoice(id: String): InvoiceEntity? {
        val c = linkCompanyId() ?: return null
        return db.invoiceDao().getById(c, id)
    }
    override suspend fun invoiceLines(invoiceId: String): List<InvoiceLineEntity> {
        val c = linkCompanyId() ?: return emptyList()
        return db.invoiceLineDao().listForInvoice(c, invoiceId)
    }
    override suspend fun invoiceSerials(invoiceId: String): List<InvoiceSerialEntity> {
        val c = linkCompanyId() ?: return emptyList()
        return db.invoiceSerialDao().listForInvoice(c, invoiceId)
    }
    override suspend fun receipt(id: String): ReceiptEntity? {
        val c = linkCompanyId() ?: return null
        return db.receiptDao().getById(c, id)
    }
    override suspend fun allocationsForReceipt(receiptId: String): List<ReceiptAllocationEntity> {
        val c = linkCompanyId() ?: return emptyList()
        return db.receiptAllocationDao().listForReceipt(c, receiptId)
    }
    override suspend fun purchaseOrder(id: String): PurchaseOrderEntity? {
        val c = linkCompanyId() ?: return null
        return db.purchaseOrderDao().getById(c, id)
    }
    override suspend fun poItems(poId: String): List<PurchaseOrderItemEntity> {
        val c = linkCompanyId() ?: return emptyList()
        return db.purchaseOrderItemDao().listByPo(c, poId, activeOnly = false)
    }
    override suspend fun poReceipt(receiptId: String): PurchaseOrderReceiptEntity? {
        val c = linkCompanyId() ?: return null
        return db.purchaseOrderReceiptDao().getById(c, receiptId)
    }
    override suspend fun poReceiptItems(receiptId: String): List<PurchaseOrderReceiptItemEntity> {
        val c = linkCompanyId() ?: return emptyList()
        return db.purchaseOrderReceiptItemDao().listByReceipt(c, receiptId)
    }
    override suspend fun stockMovement(id: String): StockMovementEntity? = db.stockMovementDao().getById(id)
}

/**
 * Narrow live-business-row count for the legacy first-pass guard (M23 T8):
 * a pre-M23 imported store has rows but cursor=0 and no verified stamp. Uses
 * the existing count DAOs — no new query surface — and is false while unlinked.
 */
suspend fun hasLocalBusinessRows(db: ShoppiDatabase, companyId: String?): Boolean {
    if (companyId.isNullOrBlank()) return false
    return db.stockItemDao().countLiveByCompany(companyId) > 0 ||
        db.partyDao().countLiveByCompany(companyId) > 0 ||
        db.invoiceDao().countLiveByCompany(companyId) > 0 ||
        db.voucherDao().countLiveByCompany(companyId) > 0 ||
        db.purchaseOrderDao().countLiveByCompany(companyId) > 0 ||
        db.stockMovementDao().countLiveByCompany(companyId) > 0
}
