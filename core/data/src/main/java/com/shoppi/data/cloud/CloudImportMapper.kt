package com.shoppi.data.cloud

import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.InvoiceSerialEntity
import com.shoppi.database.entity.LocalUserEntity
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
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.model.Money
import com.shoppi.model.Quantity
import com.shoppi.model.numbering.parseInvoiceSequence
import com.shoppi.model.numbering.parseReceiptSequence
import com.shoppi.model.numbering.resolveInvoicePrefix
import com.shoppi.model.party.partyNameKey
import com.shoppi.model.party.phoneNormalized
import com.shoppi.model.search.normalizeSerial
import com.shoppi.model.search.serialKey
import kotlinx.serialization.json.JsonElement
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A corrupt/odd cloud row aborts the whole import (spec §6.6 failure surface).
 * The message carries only the entity kind and cloud id — never row values,
 * emails, or any other PII.
 */
class ImportMappingException(val entityKind: String, val cloudId: String) :
    RuntimeException("Import mapping failed for $entityKind record $cloudId")

/** Declared import drops, disclosed in the post-import summary (Dv7). */
data class ImportSkipReport(
    val skippedPartyIds: List<String>,
    val droppedCategoryFieldRows: Int,
    val placeholderEmails: Int,
    /** I3 ruling: archived custom presets whose category is null/dangling. */
    val skippedCustomPresetCount: Int = 0,
)

data class MappedMasterData(
    val company: CompanyEntity,
    val users: List<LocalUserEntity>,
    val categories: List<CategoryEntity>,
    val companyPresets: List<CompanyPresetEntity>,
    val customPresets: List<CompanyCustomPresetEntity>,
    val parties: List<PartyEntity>,
    val items: List<StockItemEntity>,
    val report: ImportSkipReport,
    /** I4: cloud `companies.status` carrier for Task 5's `sync_state` flag (Dv6). */
    val companyStatus: String = "active",
)

/** Declared financial drops, disclosed in the post-import summary (Dv7). */
data class FinancialSkipReport(
    /** Receipt vouchers whose `raw_payload.source != 'app'` (C4) — no local receipt synthesized. */
    val nonAppReceiptVouchers: Int = 0,
    /** Allocations belonging to non-app receipts — never copied. */
    val skippedNonAppAllocations: Int = 0,
    val droppedLineItemsRows: Int = 0,
    val droppedRawPayloadRows: Int = 0,
    /**
     * Rows carrying provenance with **no local column**, counted once per row:
     * invoice `tally_guid`/`import_batch_id` and voucher `import_batch_id`.
     * Voucher `tally_guid` is deliberately NOT counted — `VoucherEntity.kt:80-81`
     * carries it for Tally adoption/backfill matching, so it is retained verbatim
     * (R-T4-1). Name kept for stability; meaning is "dropped" provenance only.
     */
    val droppedTallyProvenanceRows: Int = 0,
    val droppedPerformedByRows: Int = 0,
)

/** Task 4 output bundle — every list is inserted by Task 5 inside one transaction. */
data class MappedFinancialData(
    val invoices: List<InvoiceEntity>,
    val invoiceItems: List<InvoiceLineEntity>,
    val serials: List<InvoiceSerialEntity>,
    val vouchers: List<VoucherEntity>,
    val receipts: List<ReceiptEntity>,
    val allocations: List<ReceiptAllocationEntity>,
    val purchaseOrders: List<PurchaseOrderEntity>,
    val purchaseOrderItems: List<PurchaseOrderItemEntity>,
    val purchaseOrderReceipts: List<PurchaseOrderReceiptEntity>,
    val purchaseOrderReceiptItems: List<PurchaseOrderReceiptItemEntity>,
    val movements: List<StockMovementEntity>,
    val sequences: List<NumberSequenceEntity>,
    val report: FinancialSkipReport,
)

/**
 * Pure DTO → Room-entity mapping for master data (spec §6.6, C1/C3/C5).
 * Gate fix (PRIMARY): master sites adopt DTO `row_version` (fallback 1);
 * company_presets has no local row_version column and is intentionally
 * unchanged. Financial sites in mapFinancial keep `rowVersion = 1L`
 * because 00058 adds row_version to master tables only — never to
 * invoices/lines/serials/vouchers/allocations/POs/movements.
 * The only impurity is the caller-supplied [randomUserPasswordHash] factory
 * (unusable hashes for non-signing users, spec §6.5). Every conversion reuses
 * `:core:model` primitives; no value is written to Room here.
 */
object CloudImportMapper {

    fun mapMaster(
        download: CloudDownload,
        signingAuthUserId: String,
        signingPasswordHash: String,
        randomUserPasswordHash: () -> String,
        nowMillis: Long,
    ): MappedMasterData {
        val companyId = download.company.id
        val company = mapCompany(download.company, companyId, nowMillis)

        val users = mutableListOf<LocalUserEntity>()
        val seenUsernames = HashSet<String>()
        val seenEmails = HashSet<String>()
        var placeholderEmails = 0
        for (profile in download.profiles) {
            val username = profile.username?.takeIf { it.isNotBlank() } ?: "user"
            // C5: profile email verbatim when present; deterministic placeholder
            // otherwise (signing user included if the live email is null — the
            // session-email substitution, when wanted, belongs in the caller
            // filling the DTO before mapping).
            val email = profile.email?.takeIf { it.isNotBlank() }
                ?: "$username@imported.local".also { placeholderEmails++ }
            // Post-mapping, case-insensitive duplicates abort (spec §6.6).
            if (!seenUsernames.add(username.lowercase(Locale.ROOT)) ||
                !seenEmails.add(email.lowercase(Locale.ROOT))
            ) {
                throw ImportMappingException(ENTITY_PROFILES, profile.id)
            }
            users += LocalUserEntity(
                id = profile.id,
                companyId = companyId,
                username = username,
                email = email,
                displayName = profile.fullName?.takeIf { it.isNotBlank() } ?: username,
                role = profile.role?.takeIf { it.isNotBlank() } ?: "inventor",
                passwordHash = if (profile.id == signingAuthUserId) signingPasswordHash else randomUserPasswordHash(),
                passwordSalt = "",
                passwordParams = "",
                isActive = true,
                failedAttempts = 0,
                lockedUntil = null,
                lastLoginAt = null,
                createdAt = timestamp(profile.createdAt, nowMillis),
                updatedAt = timestamp(profile.updatedAt, nowMillis),
                // Gate fix (PRIMARY): adopt the server version. Server row_version
                // bumps on every UPDATE (incl. RPC side-effects), so hardcoding 1
                // makes the first conditional push mismatch. Absent -> 1 keeps
                // legacy fixtures and pre-00058 DTOs valid.
                rowVersion = profile.rowVersion ?: 1L,
                deletedAt = null,
                cloudUserId = profile.id,
            )
        }

        var droppedCategoryFieldRows = 0
        val categories = download.categories.map { c ->
            if (c.parentId != null || !c.aliases.isNullOrEmpty() ||
                (c.sortOrder ?: 0) != 0 || c.isActive == false
            ) {
                droppedCategoryFieldRows++
            }
            CategoryEntity(
                id = c.id,
                companyId = companyId,
                name = c.name,
                slug = c.slug,
                createdAt = timestamp(c.createdAt, nowMillis),
                updatedAt = timestamp(c.updatedAt, nowMillis),
                rowVersion = c.rowVersion ?: 1L,
                deletedAt = null,
            )
        }

        val companyPresets = download.companyPresets.map { p ->
            CompanyPresetEntity(
                companyId = companyId,
                presetKey = p.presetKey,
                source = p.source ?: "system",
                createdAt = timestamp(p.enabledAt, nowMillis),
            )
        }

        // I3 ruling: a custom preset's web category_id is nullable (ON DELETE
        // SET NULL) and null/dangling is reachable in a valid store. Skip and
        // count those low-value rows instead of aborting the whole cutover;
        // never fabricate a category or remap to Uncategorized.
        val importedCategoryIds = categories.map { it.id }.toSet()
        var skippedCustomPresetCount = 0
        val customPresets = download.customPresets.mapNotNull { p ->
            val categoryId = p.categoryId
            if (categoryId == null || categoryId !in importedCategoryIds) {
                skippedCustomPresetCount++
                return@mapNotNull null
            }
            CompanyCustomPresetEntity(
                id = p.id,
                companyId = companyId,
                key = p.key,
                label = p.label,
                basePresetKey = p.basePresetKey,
                fieldsJson = jsonText(p.fields, "[]"),
                defaultHsn = p.defaultHsn,
                defaultGstPercent = gstPercent(p.defaultGst, 18, ENTITY_CUSTOM_PRESETS, p.id),
                defaultUnit = p.defaultUnit ?: "Nos",
                defaultIsStockTracked = p.defaultIsStockTracked ?: true,
                hasModelNo = p.hasModelNo ?: false,
                categoryId = categoryId,
                isActive = p.isActive ?: true,
                createdAt = timestamp(p.createdAt, nowMillis),
                updatedAt = timestamp(p.updatedAt, nowMillis),
                rowVersion = p.rowVersion ?: 1L,
                deletedAt = null,
            )
        }

        val skippedPartyIds = mutableListOf<String>()
        val parties = download.parties.mapNotNull { p ->
            val type = p.partyType
            if (type == null || (type != "customer" && type != "supplier")) {
                skippedPartyIds += p.id
                return@mapNotNull null
            }
            PartyEntity(
                id = p.id,
                companyId = companyId,
                name = p.name,
                nameKey = partyNameKey(p.name),
                partyType = type,
                parentGroup = p.parentGroup ?: "",
                balanceType = p.balanceType ?: "Dr",
                phone = p.phone,
                phoneNormalized = phoneNormalized(p.phone),
                email = p.email,
                address = p.address,
                city = p.city,
                state = p.state,
                stateCode = p.stateCode,
                gstin = p.gstin,
                openingBalancePaise = rupees(p.openingBalance, ENTITY_PARTIES, p.id, 0L),
                openingBalanceDate = p.openingBalanceDate,
                openingBalanceNote = p.openingBalanceNote,
                // Cloud current_balance is legacy/dead for customers (audit 01 §1.3);
                // local debt is always derived (D3/Dv7). Never imported.
                currentBalancePaise = 0L,
                contactPerson = p.contactPerson,
                notes = p.notes,
                leadTimeDays = p.leadTimeDays,
                paymentTerms = p.paymentTerms,
                minOrderQtyMilli = p.minOrderQty?.let { quantityOrThrow(it, ENTITY_PARTIES, p.id) },
                isActive = p.isActive ?: true,
                tallyGuid = p.tallyGuid,
                createdAt = timestamp(p.createdAt, nowMillis),
                updatedAt = timestamp(p.updatedAt, nowMillis),
                rowVersion = p.rowVersion ?: 1L,
                deletedAt = null,
            )
        }
        val importedSupplierIds = parties.filter { it.partyType == "supplier" }.map { it.id }.toSet()

        val items = download.items.map { i ->
            // Web category_id is SET NOT NULL (mig 00015); a null here is a
            // corrupt row — abort rather than insert a dangling FK.
            val categoryId = i.categoryId ?: throw ImportMappingException(ENTITY_ITEMS, i.id)
            StockItemEntity(
                id = i.id,
                companyId = companyId,
                sku = i.sku,
                barcode = i.barcode,
                barcodeKey = i.barcode?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() },
                name = i.name,
                brand = i.brand,
                modelNo = i.modelNo,
                categoryId = categoryId,
                // mig 00015 backfills web `source_name = name` when absent.
                sourceName = i.sourceName ?: i.name,
                hsnSac = i.hsnSac,
                gstRateBp = gstRateBp(i.gstRate, i.id),
                unit = i.unit ?: "Nos",
                // current_stock is the cutover truth: imported verbatim, never
                // recomputed by replaying movements (spec §6.6 rule 3).
                // Gate fix: current_stock is a signed cutover snapshot (negative
                // stock is legal, audit 01 §6 "159 intentional negative-stock items",
                // M9). Reuse the T4 movement signed parser so scale/sign agree
                // exactly with stock_movements; Quantity.parse stays unsigned.
                currentStockMilli = signedQuantity(i.currentStock, ENTITY_ITEMS, i.id),
                // Reorder point is a snapshot too (no web CHECK; default 2) —
                // signed-verbatim, never a reason to abort a whole store.
                reorderPointMilli = signedQuantity(i.reorderPoint, ENTITY_ITEMS, i.id, 2_000L),
                costPricePaise = rupees(i.costPrice, ENTITY_ITEMS, i.id, 0L),
                sellingPricePaise = rupees(i.sellingPrice, ENTITY_ITEMS, i.id, 0L),
                supplierId = i.supplierId?.takeIf { it in importedSupplierIds },
                status = i.status ?: "active",
                isStockTracked = i.isStockTracked ?: true,
                attributesJson = jsonText(i.attributes, "{}"),
                presetKey = i.presetKey,
                modelNoNotApplicable = i.modelNoNotApplicable ?: false,
                needsReview = i.needsReview ?: false,
                tallyGuid = i.tallyGuid,
                createdAt = timestamp(i.createdAt, nowMillis),
                updatedAt = timestamp(i.updatedAt, nowMillis),
                rowVersion = i.rowVersion ?: 1L,
                deletedAt = null,
            )
        }

        return MappedMasterData(
            company = company,
            users = users,
            categories = categories,
            companyPresets = companyPresets,
            customPresets = customPresets,
            parties = parties,
            items = items,
            report = ImportSkipReport(
                skippedPartyIds = skippedPartyIds,
                droppedCategoryFieldRows = droppedCategoryFieldRows,
                placeholderEmails = placeholderEmails,
                skippedCustomPresetCount = skippedCustomPresetCount,
            ),
            // I4: the cloud company DTO is the only carrier of web `status`;
            // Task 5 writes it to sync_state (Dv6), never to CompanyEntity.
            companyStatus = download.company.status?.takeIf { it.isNotBlank() } ?: "active",
        )
    }

    /**
     * Pure financial mapping (spec §6.6, C4/C6/Dv7). Consumes the Task 3 master
     * output for FK-safe party/item backlinks and the company prefix (numbering).
     * Cloud UUIDs are preserved everywhere; `row_version=1`, `deleted_at=null`.
     */
    fun mapFinancial(
        download: CloudDownload,
        master: MappedMasterData,
        nowMillis: Long,
    ): MappedFinancialData {
        val companyId = master.company.id
        val importedPartyIds = master.parties.map { it.id }.toSet()
        val importedPartyById = master.parties.associateBy { it.id }
        val importedCustomerIds = master.parties.filter { it.partyType == "customer" }.map { it.id }.toSet()
        val importedItemIds = master.items.map { it.id }.toSet()

        // ---- invoices (header generated/dropped columns intentionally not stored) ----
        val invoiceById = HashMap<String, InvoiceEntity>()
        val invoices = download.invoices.map { d ->
            val entity = InvoiceEntity(
                id = d.id,
                companyId = companyId,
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
                // Web has only the state name; local code mirrors the save path's
                // `buyer.placeOfSupplyCode ?: buyerStateCode` (InvoiceRepository:310).
                placeOfSupplyCode = d.buyerStateCode ?: master.company.stateCode,
                paymentTerms = d.paymentTerms ?: "Cash / UPI",
                taxableSubtotalPaise = rupees(d.taxableSubtotal, ENTITY_INVOICES, d.id, 0L),
                cgstTotalPaise = rupees(d.cgstTotal, ENTITY_INVOICES, d.id, 0L),
                sgstTotalPaise = rupees(d.sgstTotal, ENTITY_INVOICES, d.id, 0L),
                igstTotalPaise = rupees(d.igstTotal, ENTITY_INVOICES, d.id, 0L),
                grandTotalPaise = rupees(d.grandTotal, ENTITY_INVOICES, d.id, 0L),
                roundOffPaise = rupees(d.roundOff, ENTITY_INVOICES, d.id, 0L),
                amountPaidPaise = rupees(d.amountPaid, ENTITY_INVOICES, d.id, 0L),
                partyId = d.partyId?.takeIf { it in importedPartyIds },
                // Web invoices carry no seller snapshot: take it from the imported
                // company, matching the local save-time snapshot semantics (M11).
                sellerName = master.company.name,
                sellerGstin = master.company.gstin,
                sellerAddressLine1 = master.company.addressLine1,
                sellerAddressLine2 = master.company.addressLine2,
                sellerCity = master.company.city,
                sellerState = master.company.state,
                sellerStateCode = master.company.stateCode,
                sellerPincode = master.company.pincode,
                sellerPhone = master.company.phone,
                sellerEmail = master.company.email,
                sellerBankName = master.company.bankName,
                sellerBankAccountHolder = master.company.bankAccountHolder,
                sellerBankAccountNumber = master.company.bankAccountNumber,
                sellerBankBranch = master.company.bankBranch,
                sellerBankIfsc = master.company.bankIfsc,
                voucherId = d.voucherId,
                // Null cloud keys are uniquely defaulted to the preserved cloud id so
                // the local (company,idempotency_key) unique index stays collision-safe.
                idempotencyKey = d.idempotencyKey?.takeIf { it.isNotBlank() } ?: d.id,
                payloadFingerprint = d.payloadFingerprint.orEmpty(),
                source = d.source ?: "app",
                createdAt = timestamp(d.createdAt, nowMillis),
                updatedAt = timestamp(d.updatedAt, nowMillis),
                rowVersion = 1L,
                deletedAt = null,
            )
            invoiceById[entity.id] = entity
            entity
        }

        // ---- normalized serial registry is the source of truth for display text ----
        val serialsByLine = download.serials.groupBy { it.invoiceItemId }
        // Web invoice_items has no `position` column (audit 01 §1.7); local reads
        // order by 1-based editor position, so rebuild it from created_at then id
        // within each invoice (deterministic; matches the RPC's created_at order).
        val linePositionById = HashMap<String, Int>()
        download.invoiceItems.groupBy { it.invoiceId }.forEach { (_, lines) ->
            lines.sortedWith(compareBy({ it.createdAt ?: "" }, { it.id }))
                .forEachIndexed { index, line -> linePositionById[line.id] = index + 1 }
        }
        val invoiceItems = download.invoiceItems.map { d ->
            val serialText = serialsByLine[d.id].orEmpty().joinToString(", ") { normalizeSerial(it.serialNumber) }
            InvoiceLineEntity(
                id = d.id,
                companyId = companyId,
                invoiceId = d.invoiceId,
                itemId = d.itemId?.takeIf { it in importedItemIds },
                position = linePositionById[d.id] ?: 1,
                description = d.description,
                modelNo = d.modelNo,
                hsnSac = d.hsnSac,
                quantityMilli = quantity(d.quantity, ENTITY_INVOICE_ITEMS, d.id, 0L),
                unit = d.unit ?: "Nos",
                rateInclusivePaise = rupees(d.rateInclusive, ENTITY_INVOICE_ITEMS, d.id, 0L),
                gstRatePercent = gstPercent(d.gstRate, 18, ENTITY_INVOICE_ITEMS, d.id),
                discountBps = rupees(d.discountPercent, ENTITY_INVOICE_ITEMS, d.id, 0L).toInt(),
                taxableAmountPaise = rupees(d.taxableAmount, ENTITY_INVOICE_ITEMS, d.id, 0L),
                cgstAmountPaise = rupees(d.cgstAmount, ENTITY_INVOICE_ITEMS, d.id, 0L),
                sgstAmountPaise = rupees(d.sgstAmount, ENTITY_INVOICE_ITEMS, d.id, 0L),
                igstAmountPaise = rupees(d.igstAmount, ENTITY_INVOICE_ITEMS, d.id, 0L),
                lineTotalPaise = rupees(d.lineTotal, ENTITY_INVOICE_ITEMS, d.id, 0L),
                // Cloud `serial_no` legacy joined text is dropped; rebuild from registry.
                serialNo = serialText,
                isStockTracked = d.isStockTracked ?: false,
                serviceNote = d.serviceNote,
                createdAt = timestamp(d.createdAt, nowMillis),
                updatedAt = timestamp(d.updatedAt, nowMillis),
                rowVersion = 1L,
                deletedAt = null,
            )
        }
        val serials = download.serials.map { d ->
            InvoiceSerialEntity(
                id = d.id,
                companyId = companyId,
                invoiceId = d.invoiceId,
                invoiceLineId = d.invoiceItemId,
                serialNumber = normalizeSerial(d.serialNumber),
                // Generated cloud column is never trusted; recompute with :core:model.
                serialNormalized = serialKey(d.serialNumber),
                createdAt = timestamp(d.createdAt, nowMillis),
                updatedAt = timestamp(d.updatedAt, nowMillis),
                rowVersion = 1L,
                deletedAt = null,
            )
        }

        // ---- vouchers (all types) + C4 receipt classification from raw_payload ----
        val appReceiptVoucherIds = HashSet<String>()
        var nonAppReceiptVouchers = 0
        val vouchers = download.vouchers.map { d ->
            val isAppReceipt = isAppReceiptVoucher(d)
            if (isAppReceipt) appReceiptVoucherIds += d.id
            else if (d.voucherType == VOUCHER_TYPE_RECEIPT) nonAppReceiptVouchers++
            val mode = if (isAppReceipt) recoveredPaymentMode(d.rawPayload) else null
            VoucherEntity(
                id = d.id,
                companyId = companyId,
                voucherNumber = d.voucherNumber,
                voucherType = d.voucherType,
                voucherDate = d.voucherDate,
                // Snapshot party_name is always kept; the FK is null when the party
                // was skipped (bank/cash/tax) or absent.
                partyId = d.partyId?.takeIf { it in importedPartyIds },
                partyName = d.partyName,
                totalAmountPaise = rupees(d.totalAmount, ENTITY_VOUCHERS, d.id, 0L),
                narration = d.narration.orEmpty(),
                stateName = d.stateName,
                paymentMode = mode,
                source = d.source ?: "app",
                tallyGuid = d.tallyGuid,
                createdAt = timestamp(d.createdAt, nowMillis),
                updatedAt = timestamp(d.updatedAt, nowMillis),
                rowVersion = 1L,
                deletedAt = null,
            )
        }

        // ---- C6: synthesize local receipts ONLY for app-receipt vouchers ----
        val receipts = mutableListOf<ReceiptEntity>()
        val receiptByVoucherId = HashMap<String, ReceiptEntity>()
        for (d in download.vouchers) {
            if (d.id !in appReceiptVoucherIds) continue
            val partyId = d.partyId
            if (partyId == null || partyId !in importedCustomerIds) {
                throw ImportMappingException(ENTITY_RECEIPTS, d.id)
            }
            val party = importedPartyById.getValue(partyId)
            val receipt = mapReceipt(d, companyId, party.name, party.phone, nowMillis)
            receipts += receipt
            receiptByVoucherId[d.id] = receipt
        }

        var skippedNonAppAllocations = 0
        val allocations = download.allocations.mapNotNull { a ->
            if (a.receiptVoucherId !in receiptByVoucherId) {
                skippedNonAppAllocations++
                return@mapNotNull null
            }
            ReceiptAllocationEntity(
                id = a.id,
                companyId = companyId,
                receiptId = a.receiptVoucherId,
                invoiceId = a.invoiceId,
                allocationType = a.allocationType,
                invoiceNo = a.invoiceId?.let { invoiceById[it]?.invoiceNo },
                amountPaise = rupees(a.amount, ENTITY_ALLOCATIONS, a.id, 0L),
                createdAt = timestamp(a.createdAt, nowMillis),
                updatedAt = timestamp(a.createdAt, nowMillis),
                rowVersion = 1L,
                deletedAt = null,
            )
        }

        // ---- purchase orders (no parallel number store: web/Android allocate PO/n by max-parse) ----
        val purchaseOrders = download.purchaseOrders.map { d ->
            PurchaseOrderEntity(
                id = d.id,
                companyId = companyId,
                poNumber = d.poNumber,
                idempotencyKey = d.idempotencyKey,
                supplierId = d.supplierId,
                supplierName = d.supplierName,
                status = d.status,
                expectedDeliveryDate = d.expectedDeliveryDate,
                notes = d.notes,
                totalCostPaise = rupees(d.totalCost, ENTITY_PURCHASE_ORDERS, d.id, 0L),
                receivedAt = isoToEpochMillis(d.receivedAt),
                cancelledAt = isoToEpochMillis(d.cancelledAt),
                createdAt = timestamp(d.createdAt, nowMillis),
                updatedAt = timestamp(d.updatedAt, nowMillis),
                rowVersion = 1L,
                deletedAt = null,
            )
        }
        val purchaseOrderItems = download.purchaseOrderItems.map { d ->
            PurchaseOrderItemEntity(
                id = d.id,
                companyId = companyId,
                purchaseOrderId = d.purchaseOrderId,
                itemId = d.itemId?.takeIf { it in importedItemIds },
                itemName = d.itemName,
                sku = d.sku,
                modelNo = d.modelNo,
                quantityOrderedMilli = quantity(d.quantityOrdered, ENTITY_PO_ITEMS, d.id, 0L),
                quantityReceivedMilli = quantity(d.quantityReceived, ENTITY_PO_ITEMS, d.id, 0L),
                unitCostPaise = rupees(d.unitCost, ENTITY_PO_ITEMS, d.id, 0L),
                lineTotalPaise = rupees(d.lineTotal, ENTITY_PO_ITEMS, d.id, 0L),
                removedAt = isoToEpochMillis(d.removedAt),
                createdAt = timestamp(d.createdAt, nowMillis),
                updatedAt = timestamp(d.updatedAt, nowMillis),
                rowVersion = 1L,
                deletedAt = null,
            )
        }
        val purchaseOrderReceipts = download.purchaseOrderReceipts.map { d ->
            PurchaseOrderReceiptEntity(
                id = d.id,
                companyId = companyId,
                purchaseOrderId = d.purchaseOrderId,
                receiptNumber = d.receiptNumber,
                voucherId = d.voucherId,
                idempotencyKey = d.idempotencyKey,
                totalAmountPaise = rupees(d.totalAmount, ENTITY_PO_RECEIPTS, d.id, 0L),
                notes = d.notes,
                createdAt = timestamp(d.createdAt, nowMillis),
                // Web PO receipts have no updated_at column (audit 01 §1.11).
                updatedAt = timestamp(d.createdAt, nowMillis),
                rowVersion = 1L,
                deletedAt = null,
            )
        }
        val purchaseOrderReceiptItems = download.purchaseOrderReceiptItems.map { d ->
            PurchaseOrderReceiptItemEntity(
                id = d.id,
                companyId = companyId,
                receiptId = d.receiptId,
                purchaseOrderItemId = d.purchaseOrderItemId,
                quantityMilli = quantity(d.quantity, ENTITY_PO_RECEIPT_ITEMS, d.id, 0L),
                unitCostPaise = rupees(d.unitCost, ENTITY_PO_RECEIPT_ITEMS, d.id, 0L),
                lineTotalPaise = rupees(d.lineTotal, ENTITY_PO_RECEIPT_ITEMS, d.id, 0L),
                createdAt = timestamp(d.createdAt, nowMillis),
                updatedAt = timestamp(d.createdAt, nowMillis),
                rowVersion = 1L,
                deletedAt = null,
            )
        }

        val movements = download.movements.map { d ->
            StockMovementEntity(
                id = d.id,
                companyId = companyId,
                itemId = d.itemId?.takeIf { it in importedItemIds },
                movementType = d.movementType,
                quantityDeltaMilli = signedQuantity(d.quantityDelta, ENTITY_MOVEMENTS, d.id),
                referenceType = d.referenceType,
                referenceId = d.referenceId,
                referenceNo = d.referenceNo,
                notes = d.notes,
                // No local `performed_by` reader in 1.0 scope (Dv7): dropped.
                performedBy = null,
                createdAt = timestamp(d.createdAt, nowMillis),
                updatedAt = timestamp(d.createdAt, nowMillis),
                rowVersion = 1L,
                deletedAt = null,
            )
        }

        // ---- number_sequences (invoices + receipts only; PO is max-parse) ----
        val prefix = resolveInvoicePrefix(master.company.invoicePrefix)
        val invoiceMaxByDate = HashMap<String, Int>()
        val invoiceDateFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")
        for (d in download.invoices) {
            val dateSegment = dateSegment(d.invoiceDate, invoiceDateFormatter) ?: continue
            if (!d.invoiceNo.startsWith("$prefix/", ignoreCase = true)) continue
            val seq = parseInvoiceSequence(d.invoiceNo) ?: continue
            invoiceMaxByDate[dateSegment] = maxOf(invoiceMaxByDate[dateSegment] ?: 0, seq)
        }
        val receiptMaxByDate = HashMap<String, Int>()
        for (d in download.vouchers) {
            if (d.id !in appReceiptVoucherIds) continue
            if (!d.voucherNumber.startsWith("RCPT/")) continue
            val dateSegment = dateSegment(d.voucherDate, invoiceDateFormatter) ?: continue
            val seq = parseReceiptSequence(d.voucherNumber) ?: continue
            receiptMaxByDate[dateSegment] = maxOf(receiptMaxByDate[dateSegment] ?: 0, seq)
        }
        val sequences = buildList {
            invoiceMaxByDate.toSortedMap().forEach { (date, max) ->
                add(NumberSequenceEntity(companyId, prefix, date, max))
            }
            receiptMaxByDate.toSortedMap().forEach { (date, max) ->
                add(NumberSequenceEntity(companyId, "RCPT", date, max))
            }
        }

        return MappedFinancialData(
            invoices = invoices,
            invoiceItems = invoiceItems,
            serials = serials,
            vouchers = vouchers,
            receipts = receipts,
            allocations = allocations,
            purchaseOrders = purchaseOrders,
            purchaseOrderItems = purchaseOrderItems,
            purchaseOrderReceipts = purchaseOrderReceipts,
            purchaseOrderReceiptItems = purchaseOrderReceiptItems,
            movements = movements,
            sequences = sequences,
            report = FinancialSkipReport(
                nonAppReceiptVouchers = nonAppReceiptVouchers,
                skippedNonAppAllocations = skippedNonAppAllocations,
                droppedLineItemsRows = download.invoices.count { it.lineItems != null },
                droppedRawPayloadRows = download.vouchers.count { it.rawPayload != null },
                droppedTallyProvenanceRows = download.invoices.count {
                    it.tallyGuid != null || it.importBatchId != null
                } + download.vouchers.count { it.importBatchId != null },
                droppedPerformedByRows = download.movements.count { it.performedBy != null },
            ),
        )
    }

    /**
     * Wave #5: shared app-receipt predicate (import + pull synthesis). Only
     * vouchers with `voucher_type = "Receipt"` and `raw_payload.source = "app"`
     * represent local receipts; web/Tally receipt vouchers stay vouchers only.
     */
    internal fun isAppReceiptVoucher(d: CloudVoucherDto): Boolean =
        d.voucherType == VOUCHER_TYPE_RECEIPT && payloadString(d.rawPayload, KEY_SOURCE) == "app"

    /**
     * Wave #5: shared receipt synthesis rule (import + delta/snapshot pull).
     * Caller resolves and validates the linked customer party exactly like
     * [mapFinancial] (party must belong to the company and be a customer).
     */
    internal fun mapReceipt(
        d: CloudVoucherDto,
        companyId: String,
        partyName: String,
        partyPhone: String?,
        nowMillis: Long,
    ): ReceiptEntity = ReceiptEntity(
        id = d.id,
        companyId = companyId,
        receiptNo = d.voucherNumber,
        receiptDate = d.voucherDate,
        partyId = d.partyId.orEmpty(),
        partyName = partyName,
        partyPhone = partyPhone,
        amountPaise = rupees(d.totalAmount, ENTITY_RECEIPTS, d.id, 0L),
        paymentMode = recoveredPaymentMode(d.rawPayload),
        note = payloadString(d.rawPayload, KEY_NOTE)?.trim()?.ifEmpty { null },
        idempotencyKey = d.idempotencyKey?.takeIf { it.isNotBlank() } ?: d.id,
        createdAt = timestamp(d.createdAt, nowMillis),
        updatedAt = timestamp(d.updatedAt, nowMillis),
        rowVersion = 1L,
        deletedAt = null,
        voucherId = d.id,
    )

    internal fun recoveredPaymentMode(rawPayload: JsonElement?): String =
        payloadString(rawPayload, KEY_PAYMENT_MODE)?.trim()?.ifEmpty { null } ?: "Cash"

    internal fun dateSegment(value: String, formatter: DateTimeFormatter): String? = try {
        LocalDate.parse(value).format(formatter)
    } catch (_: Exception) {
        null
    }

    /**
     * `Quantity.parse` refuses negatives by design (non-negative business quantities);
     * web `stock_movements.quantity_delta` is signed (mig 00016) and
     * `stock_items.current_stock` is a signed snapshot (audit 01 §6), so mirror the
     * same BigDecimal scale rule (3dp milli, exact scaling, no rounding change)
     * and keep the sign. Invalid values abort the import. Shared with
     * [CloudReconciliation] so the pre-commit stock sum agrees with the mapper.
     */
    internal fun signedQuantity(
        value: String?,
        entityKind: String,
        cloudId: String,
        fallback: Long = 0L,
    ): Long {
        if (value == null) return fallback
        return try {
            BigDecimal(value).setScale(3).movePointRight(3).longValueExact()
        } catch (_: Exception) {
            throw ImportMappingException(entityKind, cloudId)
        }
    }

    internal fun mapCompany(dto: CloudCompanyDto, companyId: String, nowMillis: Long) = CompanyEntity(
        id = dto.id,
        name = dto.name,
        gstin = dto.gstin,
        phone = dto.phone,
        email = dto.email,
        // Web baseline `address` is the local first address line (mig 00039 note).
        addressLine1 = dto.address,
        addressLine2 = dto.addressLine2,
        city = dto.city,
        state = dto.state,
        stateCode = dto.stateCode,
        pincode = dto.pincode,
        invoicePrefix = dto.invoicePrefix?.takeIf { it.isNotBlank() } ?: "INV",
        bankName = dto.bankName,
        bankAccountHolder = dto.bankAccountHolder,
        bankAccountNumber = dto.bankAccountNumber,
        // Android split the web's single "Branch & IFSC" field (ShopOwnerSection.kt);
        // preserve the combined value verbatim in IFSC, leave Branch null.
        bankBranch = null,
        bankIfsc = dto.bankBranchIfsc,
        shopType = dto.shopType,
        // C1: null cloud stamp → local import time so start routing reaches Login.
        onboardingCompletedAt = isoToEpochMillis(dto.onboardingCompletedAt) ?: nowMillis,
        cloudCompanyId = companyId,
        createdAt = timestamp(dto.createdAt, nowMillis),
        updatedAt = timestamp(dto.updatedAt, nowMillis),
        rowVersion = dto.rowVersion ?: 1L,
        deletedAt = null,
    )

    internal fun timestamp(value: String?, nowMillis: Long): Long = isoToEpochMillis(value) ?: nowMillis

    internal fun jsonText(value: JsonElement?, fallback: String): String = value?.toString() ?: fallback

    internal fun rupees(value: String?, entityKind: String, cloudId: String, fallback: Long): Long {
        if (value == null) return fallback
        return try {
            Money.fromRupees(value).paise
        } catch (_: Exception) {
            throw ImportMappingException(entityKind, cloudId)
        }
    }

    internal fun quantity(value: String?, entityKind: String, cloudId: String, fallback: Long): Long {
        if (value == null) return fallback
        return quantityOrThrow(value, entityKind, cloudId)
    }

    internal fun quantityOrThrow(value: String, entityKind: String, cloudId: String): Long =
        Quantity.parse(value)?.milli ?: throw ImportMappingException(entityKind, cloudId)

    /** Web GST percent → local basis points (×100), reusing Money's decimal scaling. */
    internal fun gstRateBp(value: String?, cloudId: String): Long {
        if (value == null) return 1_800L
        return try {
            Money.fromRupees(value).paise
        } catch (_: Exception) {
            throw ImportMappingException(ENTITY_ITEMS, cloudId)
        }
    }

    internal fun gstPercent(value: String?, fallback: Int, entityKind: String, cloudId: String): Int {
        if (value == null) return fallback
        return try {
            BigDecimal(value).setScale(0, RoundingMode.HALF_UP).toInt()
        } catch (_: Exception) {
            throw ImportMappingException(entityKind, cloudId)
        }
    }

    private const val ENTITY_PROFILES = "user_profiles"
    private const val ENTITY_CUSTOM_PRESETS = "company_custom_presets"
    private const val ENTITY_PARTIES = "parties"
    private const val ENTITY_ITEMS = "stock_items"
    private const val ENTITY_INVOICES = "invoices"
    private const val ENTITY_INVOICE_ITEMS = "invoice_items"
    private const val ENTITY_VOUCHERS = "vouchers"
    private const val ENTITY_RECEIPTS = "receipts"
    private const val ENTITY_ALLOCATIONS = "receipt_allocations"
    private const val ENTITY_PURCHASE_ORDERS = "purchase_orders"
    private const val ENTITY_PO_ITEMS = "purchase_order_items"
    private const val ENTITY_PO_RECEIPTS = "purchase_order_receipts"
    private const val ENTITY_PO_RECEIPT_ITEMS = "purchase_order_receipt_items"
    private const val ENTITY_MOVEMENTS = "stock_movements"
    private const val VOUCHER_TYPE_RECEIPT = "Receipt"
    // Exact keys from web mig 00050 raw_payload construction (lines 320-325).
    private const val KEY_SOURCE = "source"
    private const val KEY_PAYMENT_MODE = "payment_mode"
    private const val KEY_NOTE = "note"
}
