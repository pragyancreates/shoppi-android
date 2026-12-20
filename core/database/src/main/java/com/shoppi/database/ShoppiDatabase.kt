package com.shoppi.database

import androidx.room.Database
import androidx.room.RoomDatabase
import com.shoppi.database.dao.AppSettingDao
import com.shoppi.database.dao.CategoryDao
import com.shoppi.database.dao.CompanyCustomPresetDao
import com.shoppi.database.dao.CompanyDao
import com.shoppi.database.dao.CompanyPresetDao
import com.shoppi.database.dao.InvoiceDao
import com.shoppi.database.dao.InvoiceDraftDao
import com.shoppi.database.dao.InvoiceLineDao
import com.shoppi.database.dao.InvoiceSerialDao
import com.shoppi.database.dao.ImportPurgeDao
import com.shoppi.database.dao.LocalUserDao
import com.shoppi.database.dao.NotificationDao
import com.shoppi.database.dao.NumberSequenceDao
import com.shoppi.database.dao.PartyDao
import com.shoppi.database.dao.PurchaseOrderDao
import com.shoppi.database.dao.PurchaseOrderItemDao
import com.shoppi.database.dao.PurchaseOrderReceiptDao
import com.shoppi.database.dao.PurchaseOrderReceiptItemDao
import com.shoppi.database.dao.ReceiptAllocationDao
import com.shoppi.database.dao.ReceiptDao
import com.shoppi.database.dao.StockItemDao
import com.shoppi.database.dao.StockMovementDao
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.dao.SyncStateDao
import com.shoppi.database.dao.VoucherDao
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.entity.InvoiceDraftEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.InvoiceSerialEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.NotificationEntity
import com.shoppi.database.entity.NumberSequenceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.PurchaseOrderReceiptEntity
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import com.shoppi.database.entity.VoucherEntity

@Database(
    entities = [
        CompanyEntity::class,
        LocalUserEntity::class,
        AppSettingEntity::class,
        SyncStateEntity::class,
        SyncOutboxEntity::class,
        CategoryEntity::class,
        StockItemEntity::class,
        StockMovementEntity::class,
        CompanyPresetEntity::class,
        CompanyCustomPresetEntity::class,
        PartyEntity::class,
        InvoiceEntity::class,
        InvoiceLineEntity::class,
        InvoiceSerialEntity::class,
        InvoiceDraftEntity::class,
        NumberSequenceEntity::class,
        ReceiptEntity::class,
        ReceiptAllocationEntity::class,
        VoucherEntity::class,
        PurchaseOrderEntity::class,
        PurchaseOrderItemEntity::class,
        PurchaseOrderReceiptEntity::class,
        PurchaseOrderReceiptItemEntity::class,
        NotificationEntity::class,
    ],
    version = 11,
    exportSchema = true,
)
abstract class ShoppiDatabase : RoomDatabase() {

    abstract fun companyDao(): CompanyDao

    abstract fun localUserDao(): LocalUserDao

    abstract fun appSettingDao(): AppSettingDao

    abstract fun syncStateDao(): SyncStateDao

    abstract fun syncOutboxDao(): SyncOutboxDao

    abstract fun categoryDao(): CategoryDao

    abstract fun stockItemDao(): StockItemDao

    abstract fun stockMovementDao(): StockMovementDao

    abstract fun companyPresetDao(): CompanyPresetDao

    abstract fun companyCustomPresetDao(): CompanyCustomPresetDao

    abstract fun partyDao(): PartyDao

    abstract fun invoiceDao(): InvoiceDao

    abstract fun invoiceLineDao(): InvoiceLineDao

    abstract fun invoiceSerialDao(): InvoiceSerialDao

    abstract fun invoiceDraftDao(): InvoiceDraftDao

    abstract fun numberSequenceDao(): NumberSequenceDao

    abstract fun receiptDao(): ReceiptDao

    abstract fun receiptAllocationDao(): ReceiptAllocationDao

    abstract fun voucherDao(): VoucherDao

    abstract fun purchaseOrderDao(): PurchaseOrderDao

    abstract fun purchaseOrderItemDao(): PurchaseOrderItemDao

    abstract fun purchaseOrderReceiptDao(): PurchaseOrderReceiptDao

    abstract fun purchaseOrderReceiptItemDao(): PurchaseOrderReceiptItemDao

    abstract fun notificationDao(): NotificationDao

    /** M22 T5 fix round 1: FK-safe physical purge of a replaced/purged company. */
    abstract fun importPurgeDao(): ImportPurgeDao
}
