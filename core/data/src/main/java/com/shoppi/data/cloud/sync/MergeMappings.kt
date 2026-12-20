package com.shoppi.data.cloud.sync

import com.shoppi.data.cloud.CloudCategoryDto
import com.shoppi.data.cloud.CloudCompanyDto
import com.shoppi.data.cloud.CloudCompanyPresetDto
import com.shoppi.data.cloud.CloudCustomPresetDto
import com.shoppi.data.cloud.CloudInvoiceDto
import com.shoppi.data.cloud.CloudInvoiceItemDto
import com.shoppi.data.cloud.CloudInvoiceSerialDto
import com.shoppi.data.cloud.CloudItemDto
import com.shoppi.data.cloud.CloudPartyDto
import com.shoppi.data.cloud.CloudProfileDto
import com.shoppi.data.cloud.CloudPurchaseOrderDto
import com.shoppi.data.cloud.CloudPurchaseOrderItemDto
import com.shoppi.data.cloud.CloudPurchaseOrderReceiptDto
import com.shoppi.data.cloud.CloudPurchaseOrderReceiptItemDto
import com.shoppi.data.cloud.CloudReceiptAllocationDto
import com.shoppi.data.cloud.CloudStockMovementDto
import com.shoppi.data.cloud.CloudVoucherDto
import com.shoppi.data.cloud.CloudImportMapper
import com.shoppi.data.cloud.cloudJson
import com.shoppi.data.cloud.isoToEpochMillis
import com.shoppi.data.cloud.payloadString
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
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.model.party.partyNameKey
import com.shoppi.model.party.phoneNormalized
import com.shoppi.model.search.normalizeSerial
import com.shoppi.model.search.serialKey
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale
import java.util.UUID

/**
 * M23 Task 7 field-ownership merger. Cloud rows fetched from the change log or
 * the repair snapshot are decoded into the SAME [com.shoppi.data.cloud.CloudDtos]
 * used by M22 import, then derived with the SAME [CloudImportMapper] helpers
 * (rupees/quantity/timestamp/gst/tally-key). Import behaviour is untouched —
 * only helper visibility (private -> internal) changed.
 *
 * Server-owned fields are always taken from the row; local-only fields are
 * preserved on update. See task-7-report.md for the per-table ownership table.
 *
 * Wave #5 null semantics: malformed/unusable/bad-FK rows THROW
 * [MergeMappingException] (F3: never advance the cursor or absence-delete over
 * lost data). The ONLY null result is the declared skip for
 * `company_custom_presets` with a null/dangling category (mirrored from M22
 * import's I3 ruling) or an unknown table name; callers count the preset skip.
 */
/**
 * A server row that cannot be mapped (bad JSON, unsupported business key,
 * dangling FK) aborts the whole pull/repair pass. It must never be silently
 * skipped: a skipped delta row would advance the cursor over lost data, and a
 * skipped repair row would become an absence-delete candidate (F3).
 */
class MergeMappingException(table: String, id: String, reason: String) :
    RuntimeException("Merge mapping failed for $table row $id: $reason")
object MergeMappings {

    fun map(
        table: String,
        row: JsonObject,
        companyId: String,
        current: Any?,
        now: Long,
        company: CompanyEntity? = null,
        categoryExists: (String) -> Boolean = { true },
    ): Any? = when (table) {
        "companies" -> company(row, current, now)
        "user_profiles" -> user(row, companyId, current, now)
        "categories" -> category(row, companyId, current, now)
        "company_presets" -> preset(row, companyId, now)
        "company_custom_presets" -> customPreset(row, companyId, current, now, categoryExists)
        "parties" -> party(row, companyId, current, now)
        "stock_items" -> item(row, companyId, current, now)
        "invoices" -> invoice(row, companyId, current, now, company)
        "invoice_items" -> invoiceLine(row, companyId, current, now)
        "invoice_item_serial_numbers" -> serial(row, companyId, now)
        "vouchers" -> voucher(row, companyId, current, now)
        "receipt_allocations" -> allocation(row, companyId, now)
        "purchase_orders" -> purchaseOrder(row, companyId, current, now)
        "purchase_order_items" -> purchaseOrderItem(row, companyId, current, now)
        "purchase_order_receipts" -> purchaseOrderReceipt(row, companyId, now)
        "purchase_order_receipt_items" -> purchaseOrderReceiptItem(row, companyId, now)
        "stock_movements" -> movement(row, companyId, current, now)
        else -> null
    }

    /** Wave #5: category id for the custom-preset dangling check (null when the column is null/blank). */
    fun customPresetCategoryId(row: JsonObject): String? =
        decode(row, CloudCustomPresetDto.serializer()).categoryId?.takeIf { it.isNotBlank() }

    /** Wave #5: true when a voucher row is an app-source Receipt voucher (needs receipt synthesis). */
    fun isAppReceiptVoucherRow(row: JsonObject): Boolean =
        CloudImportMapper.isAppReceiptVoucher(decode(row, CloudVoucherDto.serializer()))

    /**
     * Wave #5: synthesize/upsert the local ReceiptEntity for an app-receipt
     * voucher row using the SAME rule as M22 import ([CloudImportMapper.mapReceipt]).
     * Returns null for non-app receipt vouchers. Party must resolve to a
     * customer (server row preferred, else the local live party); a missing or
     * non-customer party is a contained mapping failure, never guessed.
     */
    fun receiptForVoucher(
        row: JsonObject,
        companyId: String,
        partyRow: JsonObject?,
        localParty: Any?,
        now: Long,
    ): ReceiptEntity? {
        val d = decode(row, CloudVoucherDto.serializer())
        if (!CloudImportMapper.isAppReceiptVoucher(d)) return null
        if (d.partyId.isNullOrBlank()) {
            throw MergeMappingException("receipts", d.id, "missing party")
        }
        val resolved: Pair<String, String?> = if (partyRow != null) {
            val p = decode(partyRow, CloudPartyDto.serializer())
            if (p.partyType != "customer") {
                throw MergeMappingException("receipts", d.id, "non-customer party")
            }
            p.name to p.phone
        } else {
            val p = (localParty as? PartyEntity)
                ?.takeIf { it.partyType == "customer" && it.deletedAt == null }
                ?: throw MergeMappingException("receipts", d.id, "party not found")
            p.name to p.phone
        }
        return CloudImportMapper.mapReceipt(d, companyId, resolved.first, resolved.second, now)
    }

    private inline fun <reified T : Any> decode(row: JsonObject, s: KSerializer<T>): T = try {
        cloudJson.decodeFromJsonElement(s, row)
    } catch (e: Exception) {
        throw MergeMappingException("decode", row.toString().take(80), e::class.java.simpleName)
    }

    private fun company(row: JsonObject, current: Any?, now: Long): CompanyEntity? {
        val d = decode(row, CloudCompanyDto.serializer()) ?: return null
        val fresh = CloudImportMapper.mapCompany(d, d.id, now)
            .copy(rowVersion = d.rowVersion ?: 1L, deletedAt = null)
        // Never touch cloud_company_id / local id / local creation stamp.
        val c = current as? CompanyEntity ?: return fresh
        return fresh.copy(id = c.id, cloudCompanyId = c.cloudCompanyId, createdAt = c.createdAt)
    }

    /** Server owns profile identity/role; auth bookkeeping stays local-only. */
    private fun user(row: JsonObject, companyId: String, current: Any?, now: Long): LocalUserEntity? {
        val d = decode(row, CloudProfileDto.serializer()) ?: return null
        val c = current as? LocalUserEntity
        if (c == null) {
            // F1: a cloud profile with no local row CREATES a local user with a
            // generated local id (cloud_user_id carries the server identity).
            // Wave #5: mirror CloudImportMapper.mapMaster derivation exactly:
            // deterministic placeholder `<username>@imported.local` (so two
            // email-less profiles with distinct usernames never collide) and a
            // generated unique unusable password hash (never empty, never
            // matches Argon2 verify -> fail-closed).
            val username = d.username?.takeIf { it.isNotBlank() } ?: "user"
            val email = d.email?.takeIf { it.isNotBlank() } ?: "$username@imported.local"
            return LocalUserEntity(
                id = UUID.randomUUID().toString(),
                companyId = companyId,
                username = username,
                email = email,
                displayName = d.fullName?.takeIf { it.isNotBlank() } ?: username,
                role = d.role?.takeIf { it.isNotBlank() } ?: "inventor",
                passwordHash = "!imported-unusable-${UUID.randomUUID()}",
                passwordSalt = "", passwordParams = "",
                isActive = true, failedAttempts = 0, lockedUntil = null, lastLoginAt = null,
                createdAt = CloudImportMapper.timestamp(d.createdAt, now),
                updatedAt = CloudImportMapper.timestamp(d.updatedAt, now),
                rowVersion = d.rowVersion ?: 1L, deletedAt = null, cloudUserId = d.id,
            )
        }
        return c.copy(
            username = d.username?.takeIf { it.isNotBlank() } ?: c.username,
            email = d.email?.takeIf { it.isNotBlank() } ?: c.email,
            displayName = d.fullName?.takeIf { it.isNotBlank() } ?: c.displayName,
            role = d.role?.takeIf { it.isNotBlank() } ?: c.role,
            updatedAt = CloudImportMapper.timestamp(d.updatedAt, now),
            rowVersion = d.rowVersion ?: 1L,
            deletedAt = null, // active on server resurrects a locally soft-deleted row
        )
    }

    private fun category(row: JsonObject, companyId: String, current: Any?, now: Long): CategoryEntity? {
        val d = decode(row, CloudCategoryDto.serializer()) ?: return null
        return CategoryEntity(
            id = d.id,
            companyId = (current as? CategoryEntity)?.companyId ?: companyId,
            name = d.name,
            slug = d.slug,
            createdAt = (current as? CategoryEntity)?.createdAt
                ?: CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = CloudImportMapper.timestamp(d.updatedAt, now),
            rowVersion = d.rowVersion ?: 1L,
            deletedAt = null,
        )
    }

    private fun preset(row: JsonObject, companyId: String, now: Long): CompanyPresetEntity? {
        val d = decode(row, CloudCompanyPresetDto.serializer()) ?: return null
        return CompanyPresetEntity(
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            presetKey = d.presetKey,
            source = d.source ?: "system",
            createdAt = CloudImportMapper.timestamp(d.enabledAt, now),
        )
    }

    private fun customPreset(
        row: JsonObject,
        companyId: String,
        current: Any?,
        now: Long,
        categoryExists: (String) -> Boolean,
    ): CompanyCustomPresetEntity? {
        val d = decode(row, CloudCustomPresetDto.serializer()) ?: return null
        // Wave #5 (mirror M22 import I3 ruling): a custom preset's web category_id
        // is nullable/dangling in a valid store. Null/dangling rows are skipped
        // and counted by the caller, never thrown and never fabricated.
        val categoryId = d.categoryId?.takeIf { it.isNotBlank() && categoryExists(it) } ?: return null
        return CompanyCustomPresetEntity(
            id = d.id,
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            key = d.key,
            label = d.label,
            basePresetKey = d.basePresetKey,
            fieldsJson = CloudImportMapper.jsonText(d.fields, "[]"),
            defaultHsn = d.defaultHsn,
            defaultGstPercent = CloudImportMapper.gstPercent(d.defaultGst, 18, "company_custom_presets", d.id),
            defaultUnit = d.defaultUnit ?: "Nos",
            defaultIsStockTracked = d.defaultIsStockTracked ?: true,
            hasModelNo = d.hasModelNo ?: false,
            categoryId = categoryId,
            isActive = d.isActive ?: true,
            createdAt = (current as? CompanyCustomPresetEntity)?.createdAt
                ?: CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = CloudImportMapper.timestamp(d.updatedAt, now),
            rowVersion = d.rowVersion ?: 1L,
            deletedAt = null,
        )
    }

    /** Cloud current_stock wins on update; pending local stock ops defer upstream. */
    private fun party(row: JsonObject, companyId: String, current: Any?, now: Long): PartyEntity? {
        val d = decode(row, CloudPartyDto.serializer()) ?: return null
        val type = d.partyType
        if (type != "customer" && type != "supplier") throw MergeMappingException("parties", d.id, "unsupported party_type")
        val c = current as? PartyEntity
        return PartyEntity(
            id = d.id,
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            name = d.name,
            nameKey = partyNameKey(d.name),
            partyType = type,
            parentGroup = d.parentGroup ?: "",
            balanceType = d.balanceType ?: "Dr",
            phone = d.phone,
            phoneNormalized = phoneNormalized(d.phone),
            email = d.email,
            address = d.address,
            city = d.city,
            state = d.state,
            stateCode = d.stateCode,
            gstin = d.gstin,
            openingBalancePaise = CloudImportMapper.rupees(d.openingBalance, "parties", d.id, 0L),
            openingBalanceDate = d.openingBalanceDate,
            openingBalanceNote = d.openingBalanceNote,
            // Local derived debt is never a server field: preserved verbatim.
            currentBalancePaise = c?.currentBalancePaise ?: 0L,
            contactPerson = d.contactPerson,
            notes = d.notes,
            leadTimeDays = d.leadTimeDays,
            paymentTerms = d.paymentTerms,
            minOrderQtyMilli = d.minOrderQty?.let { CloudImportMapper.quantityOrThrow(it, "parties", d.id) },
            isActive = d.isActive ?: true,
            tallyGuid = d.tallyGuid, // mapper-derived: preserved across merge
            createdAt = c?.createdAt ?: CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = CloudImportMapper.timestamp(d.updatedAt, c?.updatedAt ?: now),
            rowVersion = d.rowVersion ?: 1L, // align with server for next conditional push
            deletedAt = null, // server-active resurrects; pending delete deferred upstream
        )
    }

    private fun item(row: JsonObject, companyId: String, current: Any?, now: Long): StockItemEntity? {
        val d = decode(row, CloudItemDto.serializer()) ?: return null
        val categoryId = d.categoryId ?: throw MergeMappingException("stock_items", d.id, "missing category")
        val c = current as? StockItemEntity
        return StockItemEntity(
            id = d.id,
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            sku = d.sku,
            barcode = d.barcode,
            barcodeKey = d.barcode?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() },
            name = d.name,
            brand = d.brand,
            modelNo = d.modelNo,
            categoryId = categoryId,
            sourceName = d.sourceName ?: d.name,
            hsnSac = d.hsnSac,
            gstRateBp = CloudImportMapper.gstRateBp(d.gstRate, d.id),
            unit = d.unit ?: "Nos",
            currentStockMilli = CloudImportMapper.signedQuantity(d.currentStock, "stock_items", d.id),
            reorderPointMilli = CloudImportMapper.signedQuantity(d.reorderPoint, "stock_items", d.id, 2_000L),
            costPricePaise = CloudImportMapper.rupees(d.costPrice, "stock_items", d.id, 0L),
            sellingPricePaise = CloudImportMapper.rupees(d.sellingPrice, "stock_items", d.id, 0L),
            supplierId = d.supplierId,
            status = d.status ?: "active",
            isStockTracked = d.isStockTracked ?: true,
            attributesJson = CloudImportMapper.jsonText(d.attributes, "{}"),
            presetKey = d.presetKey,
            modelNoNotApplicable = d.modelNoNotApplicable ?: false,
            needsReview = d.needsReview ?: false,
            tallyGuid = d.tallyGuid,
            createdAt = c?.createdAt ?: CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = CloudImportMapper.timestamp(d.updatedAt, c?.updatedAt ?: now),
            rowVersion = d.rowVersion ?: 1L,
            deletedAt = null,
        )
    }

    private fun invoice(
        row: JsonObject,
        companyId: String,
        current: Any?,
        now: Long,
        company: CompanyEntity?,
    ): InvoiceEntity? {
        val d = decode(row, CloudInvoiceDto.serializer()) ?: return null
        val c = current as? InvoiceEntity
        return InvoiceEntity(
            id = d.id,
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            invoiceNo = d.invoiceNo,
            invoiceDate = d.invoiceDate,
            buyerName = d.buyerName,
            buyerNameKey = partyNameKey(d.buyerName),
            buyerContact = d.buyerContact,
            buyerAddress = d.buyerAddress,
            buyerGstin = d.buyerGstin,
            buyerState = d.buyerState,
            buyerStateCode = d.buyerStateCode,
            placeOfSupply = d.placeOfSupply,
            placeOfSupplyCode = d.buyerStateCode ?: c?.placeOfSupplyCode,
            paymentTerms = d.paymentTerms ?: "Cash / UPI",
            taxableSubtotalPaise = CloudImportMapper.rupees(d.taxableSubtotal, "invoices", d.id, 0L),
            cgstTotalPaise = CloudImportMapper.rupees(d.cgstTotal, "invoices", d.id, 0L),
            sgstTotalPaise = CloudImportMapper.rupees(d.sgstTotal, "invoices", d.id, 0L),
            igstTotalPaise = CloudImportMapper.rupees(d.igstTotal, "invoices", d.id, 0L),
            grandTotalPaise = CloudImportMapper.rupees(d.grandTotal, "invoices", d.id, 0L),
            roundOffPaise = CloudImportMapper.rupees(d.roundOff, "invoices", d.id, 0L),
            // Derived server columns arrive via the DTO (amount_paid/payment_status).
            amountPaidPaise = CloudImportMapper.rupees(d.amountPaid, "invoices", d.id, 0L),
            partyId = d.partyId,
            // Wave #5 (mirror M22 import): web invoices carry no seller snapshot;
            // a newly-pulled invoice fills it from the company row, while an
            // existing local invoice keeps its own snapshot verbatim.
            sellerName = c?.sellerName ?: company?.name.orEmpty(),
            sellerGstin = c?.sellerGstin ?: company?.gstin,
            sellerAddressLine1 = c?.sellerAddressLine1 ?: company?.addressLine1,
            sellerAddressLine2 = c?.sellerAddressLine2 ?: company?.addressLine2,
            sellerCity = c?.sellerCity ?: company?.city,
            sellerState = c?.sellerState ?: company?.state,
            sellerStateCode = c?.sellerStateCode ?: company?.stateCode,
            sellerPincode = c?.sellerPincode ?: company?.pincode,
            sellerPhone = c?.sellerPhone ?: company?.phone,
            sellerEmail = c?.sellerEmail ?: company?.email,
            sellerBankName = c?.sellerBankName ?: company?.bankName,
            sellerBankAccountHolder = c?.sellerBankAccountHolder ?: company?.bankAccountHolder,
            sellerBankAccountNumber = c?.sellerBankAccountNumber ?: company?.bankAccountNumber,
            sellerBankBranch = c?.sellerBankBranch ?: company?.bankBranch,
            sellerBankIfsc = c?.sellerBankIfsc ?: company?.bankIfsc,
            voucherId = d.voucherId ?: c?.voucherId,
            idempotencyKey = c?.idempotencyKey ?: d.idempotencyKey?.takeIf { it.isNotBlank() } ?: d.id,
            payloadFingerprint = d.payloadFingerprint?.takeIf { it.isNotBlank() } ?: c?.payloadFingerprint.orEmpty(),
            source = d.source ?: "app",
            createdAt = c?.createdAt ?: CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = CloudImportMapper.timestamp(d.updatedAt, now),
            rowVersion = c?.rowVersion ?: 1L,
            deletedAt = null,
        )
    }

    private fun invoiceLine(row: JsonObject, companyId: String, current: Any?, now: Long): InvoiceLineEntity? {
        val d = decode(row, CloudInvoiceItemDto.serializer()) ?: return null
        val c = current as? InvoiceLineEntity
        return InvoiceLineEntity(
            id = d.id,
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            invoiceId = d.invoiceId,
            itemId = d.itemId,
            position = c?.position ?: 1,
            description = d.description,
            modelNo = d.modelNo,
            hsnSac = d.hsnSac,
            quantityMilli = CloudImportMapper.quantity(d.quantity, "invoice_items", d.id, 0L),
            unit = d.unit ?: "Nos",
            rateInclusivePaise = CloudImportMapper.rupees(d.rateInclusive, "invoice_items", d.id, 0L),
            gstRatePercent = CloudImportMapper.gstPercent(d.gstRate, 18, "invoice_items", d.id),
            discountBps = CloudImportMapper.rupees(d.discountPercent, "invoice_items", d.id, 0L).toInt(),
            taxableAmountPaise = CloudImportMapper.rupees(d.taxableAmount, "invoice_items", d.id, 0L),
            cgstAmountPaise = CloudImportMapper.rupees(d.cgstAmount, "invoice_items", d.id, 0L),
            sgstAmountPaise = CloudImportMapper.rupees(d.sgstAmount, "invoice_items", d.id, 0L),
            igstAmountPaise = CloudImportMapper.rupees(d.igstAmount, "invoice_items", d.id, 0L),
            lineTotalPaise = CloudImportMapper.rupees(d.lineTotal, "invoice_items", d.id, 0L),
            serialNo = c?.serialNo.orEmpty(), // rebuilt locally from the serial registry
            isStockTracked = d.isStockTracked ?: false,
            serviceNote = d.serviceNote,
            createdAt = c?.createdAt ?: CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = CloudImportMapper.timestamp(d.updatedAt, now),
            rowVersion = c?.rowVersion ?: 1L,
            deletedAt = null,
        )
    }

    private fun serial(row: JsonObject, companyId: String, now: Long): InvoiceSerialEntity? {
        val d = decode(row, CloudInvoiceSerialDto.serializer()) ?: return null
        return InvoiceSerialEntity(
            id = d.id,
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            invoiceId = d.invoiceId,
            invoiceLineId = d.invoiceItemId,
            serialNumber = normalizeSerial(d.serialNumber),
            serialNormalized = serialKey(d.serialNumber),
            createdAt = CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = CloudImportMapper.timestamp(d.updatedAt, now),
            rowVersion = 1L,
            deletedAt = null,
        )
    }

    private fun voucher(row: JsonObject, companyId: String, current: Any?, now: Long): VoucherEntity? {
        val d = decode(row, CloudVoucherDto.serializer()) ?: return null
        return VoucherEntity(
            id = d.id,
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            voucherNumber = d.voucherNumber,
            voucherType = d.voucherType,
            voucherDate = d.voucherDate,
            partyId = d.partyId,
            partyName = d.partyName,
            totalAmountPaise = CloudImportMapper.rupees(d.totalAmount, "vouchers", d.id, 0L),
            narration = d.narration.orEmpty(),
            stateName = d.stateName,
            // Wave #5 (mirror M22 import): only app-source Receipt vouchers carry
            // a recovered payment mode; every other voucher keeps null.
            paymentMode = if (CloudImportMapper.isAppReceiptVoucher(d)) {
                CloudImportMapper.recoveredPaymentMode(d.rawPayload)
            } else {
                null
            },
            source = d.source ?: "app",
            tallyGuid = d.tallyGuid,
            createdAt = (current as? VoucherEntity)?.createdAt ?: CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = CloudImportMapper.timestamp(d.updatedAt, now),
            rowVersion = 1L,
            deletedAt = null,
        )
    }

    private fun allocation(row: JsonObject, companyId: String, now: Long): ReceiptAllocationEntity? {
        val d = decode(row, CloudReceiptAllocationDto.serializer()) ?: return null
        return ReceiptAllocationEntity(
            id = d.id,
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            receiptId = d.receiptVoucherId,
            invoiceId = d.invoiceId,
            allocationType = d.allocationType,
            invoiceNo = null,
            amountPaise = CloudImportMapper.rupees(d.amount, "receipt_allocations", d.id, 0L),
            createdAt = CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = CloudImportMapper.timestamp(d.createdAt, now),
            rowVersion = 1L,
            deletedAt = null,
        )
    }

    private fun purchaseOrder(row: JsonObject, companyId: String, current: Any?, now: Long): PurchaseOrderEntity? {
        val d = decode(row, CloudPurchaseOrderDto.serializer()) ?: return null
        val c = current as? PurchaseOrderEntity
        return PurchaseOrderEntity(
            id = d.id,
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            poNumber = d.poNumber,
            idempotencyKey = d.idempotencyKey ?: c?.idempotencyKey,
            supplierId = d.supplierId,
            supplierName = d.supplierName,
            status = d.status,
            expectedDeliveryDate = d.expectedDeliveryDate,
            notes = d.notes,
            totalCostPaise = CloudImportMapper.rupees(d.totalCost, "purchase_orders", d.id, 0L),
            receivedAt = isoToEpochMillis(d.receivedAt),
            cancelledAt = isoToEpochMillis(d.cancelledAt),
            createdAt = c?.createdAt ?: CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = CloudImportMapper.timestamp(d.updatedAt, now),
            rowVersion = c?.rowVersion ?: 1L,
            deletedAt = null,
        )
    }

    private fun purchaseOrderItem(row: JsonObject, companyId: String, current: Any?, now: Long): PurchaseOrderItemEntity? {
        val d = decode(row, CloudPurchaseOrderItemDto.serializer()) ?: return null
        val c = current as? PurchaseOrderItemEntity
        return PurchaseOrderItemEntity(
            id = d.id,
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            purchaseOrderId = d.purchaseOrderId,
            itemId = d.itemId,
            itemName = d.itemName,
            sku = d.sku,
            modelNo = d.modelNo,
            quantityOrderedMilli = CloudImportMapper.quantity(d.quantityOrdered, "purchase_order_items", d.id, 0L),
            quantityReceivedMilli = CloudImportMapper.quantity(d.quantityReceived, "purchase_order_items", d.id, 0L),
            unitCostPaise = CloudImportMapper.rupees(d.unitCost, "purchase_order_items", d.id, 0L),
            lineTotalPaise = CloudImportMapper.rupees(d.lineTotal, "purchase_order_items", d.id, 0L),
            removedAt = isoToEpochMillis(d.removedAt),
            createdAt = c?.createdAt ?: CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = CloudImportMapper.timestamp(d.updatedAt, now),
            rowVersion = c?.rowVersion ?: 1L,
            deletedAt = null,
        )
    }

    private fun purchaseOrderReceipt(row: JsonObject, companyId: String, now: Long): PurchaseOrderReceiptEntity? {
        val d = decode(row, CloudPurchaseOrderReceiptDto.serializer()) ?: return null
        return PurchaseOrderReceiptEntity(
            id = d.id,
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            purchaseOrderId = d.purchaseOrderId,
            receiptNumber = d.receiptNumber,
            voucherId = d.voucherId,
            idempotencyKey = d.idempotencyKey,
            totalAmountPaise = CloudImportMapper.rupees(d.totalAmount, "purchase_order_receipts", d.id, 0L),
            notes = d.notes,
            createdAt = CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = CloudImportMapper.timestamp(d.createdAt, now),
            rowVersion = 1L,
            deletedAt = null,
        )
    }

    private fun purchaseOrderReceiptItem(row: JsonObject, companyId: String, now: Long): PurchaseOrderReceiptItemEntity? {
        val d = decode(row, CloudPurchaseOrderReceiptItemDto.serializer()) ?: return null
        return PurchaseOrderReceiptItemEntity(
            id = d.id,
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            receiptId = d.receiptId,
            purchaseOrderItemId = d.purchaseOrderItemId,
            quantityMilli = CloudImportMapper.quantity(d.quantity, "purchase_order_receipt_items", d.id, 0L),
            unitCostPaise = CloudImportMapper.rupees(d.unitCost, "purchase_order_receipt_items", d.id, 0L),
            lineTotalPaise = CloudImportMapper.rupees(d.lineTotal, "purchase_order_receipt_items", d.id, 0L),
            createdAt = CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = CloudImportMapper.timestamp(d.createdAt, now),
            rowVersion = 1L,
            deletedAt = null,
        )
    }

    private fun movement(row: JsonObject, companyId: String, current: Any?, now: Long): StockMovementEntity? {
        val d = decode(row, CloudStockMovementDto.serializer()) ?: return null
        // Wave #5 Dv9 deterministic dedupe: RPC-caused sale/receive movements
        // carry a deterministic server `client_ref` (md5('sale:'||invoice:line)
        // or md5('receive:'||receipt:line)); the local rows are created with the
        // IDENTICAL deterministic id, so mapping the fetched row to that id makes
        // pull upsert the existing local row by PK instead of inserting a second
        // server-id duplicate. Local schema v11 has no client_ref column, so the
        // local deterministic id is the dedupe mechanism. Standalone movements
        // (reference_type = "manual") already use the local id as server id via
        // p_client_movement_id and keep their server id; legacy/web rows with a
        // null ref keep their server id.
        val referenceType = d.referenceType
        val deterministic = if (referenceType == "invoice" || referenceType == "purchase_order") {
            (row["client_ref"] as? JsonPrimitive)?.content?.takeIf(::isUuid)
        } else {
            null
        }
        return StockMovementEntity(
            id = deterministic ?: d.id,
            companyId = d.companyId?.takeIf { it.isNotBlank() } ?: companyId,
            itemId = d.itemId,
            movementType = d.movementType,
            quantityDeltaMilli = CloudImportMapper.signedQuantity(d.quantityDelta, "stock_movements", d.id),
            referenceType = d.referenceType,
            referenceId = d.referenceId,
            referenceNo = d.referenceNo,
            notes = d.notes,
            performedBy = null,
            createdAt = (current as? StockMovementEntity)?.createdAt ?: CloudImportMapper.timestamp(d.createdAt, now),
            updatedAt = (current as? StockMovementEntity)?.updatedAt ?: CloudImportMapper.timestamp(d.createdAt, now),
            rowVersion = 1L,
            deletedAt = null,
        )
    }

    private fun isUuid(value: String): Boolean = try {
        value.length == 36 && UUID.fromString(value).toString().equals(value, ignoreCase = true)
    } catch (_: Exception) {
        false
    }
}
