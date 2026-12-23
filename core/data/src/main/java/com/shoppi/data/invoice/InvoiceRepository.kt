package com.shoppi.data.invoice

import androidx.paging.PagingSource
import com.shoppi.database.InvoiceRevision
import com.shoppi.database.invoiceRevision
import androidx.paging.PagingState
import com.shoppi.data.catalog.MOVEMENT_INVOICE_REVERSAL
import com.shoppi.data.catalog.MOVEMENT_SALE
import com.shoppi.data.catalog.REFERENCE_INVOICE
import com.shoppi.data.catalog.stockItemOutboxPayload
import com.shoppi.data.catalog.stockMovementOutboxPayload
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.party.CustomerInput
import com.shoppi.data.party.insertCustomerInTx
import com.shoppi.data.party.partyOutboxPayload
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.data.voucher.ENTITY_TYPE_VOUCHER
import com.shoppi.data.voucher.MovementIds
import com.shoppi.data.voucher.VoucherIds
import com.shoppi.data.voucher.VoucherPayloads
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.InvoiceDao
import com.shoppi.database.dao.InvoiceDraftDao
import com.shoppi.database.dao.InvoiceLineDao
import com.shoppi.database.dao.InvoiceSerialDao
import com.shoppi.database.dao.PartyDao
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.InvoiceDraftEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.InvoiceSerialEntity
import com.shoppi.database.entity.NumberSequenceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.model.Money
import com.shoppi.model.NegativeStockInput
import com.shoppi.model.TrackedLineInput
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.countTrackedLines
import com.shoppi.model.formatNegativeStockDetail
import com.shoppi.model.gst.GstRate
import com.shoppi.model.gst.IndianState
import com.shoppi.model.gst.InvoiceTaxPolicy
import com.shoppi.model.gst.InvoiceTaxPolicyInput
import com.shoppi.model.gst.InvoiceTotalsHeader
import com.shoppi.model.gst.InvoiceTotalsInput
import com.shoppi.model.gst.InvoiceTotalsLine
import com.shoppi.model.gst.ResolvedInvoiceStates
import com.shoppi.model.gst.TaxContextInput
import com.shoppi.model.gst.TaxLineInput
import com.shoppi.model.gst.computeLineTax
import com.shoppi.model.gst.invoiceTaxPolicyFromStates
import com.shoppi.model.gst.resolveInvoiceStates
import com.shoppi.model.gst.sumProcessedTax
import com.shoppi.model.gst.validateInvoiceTotals
import com.shoppi.model.idempotency.fingerprintInvoicePayload
import com.shoppi.model.negativeStockEntries
import com.shoppi.model.numbering.formatInvoiceNumber
import com.shoppi.model.numbering.isValidInvoiceNo
import com.shoppi.model.numbering.resolveInvoicePrefix
import com.shoppi.model.party.partyNameKey
import com.shoppi.model.party.phoneNormalized
import com.shoppi.model.search.normalizeSerials
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.DateTimeException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID

/**
 * Atomic invoice save (M11 spec section 9), mirroring the web
 * create RPC (docs/migrations/00043_invoice_fingerprint_stability.sql
 * in Shoppi v-1.01) adapted to local transactions:
 *
 * - Permission (BILLING) is checked before the transaction opens;
 *   every write below commits or rolls back together, including a
 *   party created at save (deviation Dv5: the shared in-tx customer
 *   insert extracted from PartyRepository.createCustomer).
 * - Tax is recomputed in-tx from line inputs via the :core:model
 *   engine and identity-checked with validateInvoiceTotals
 *   (deviation Dv3: stronger than the web RPC's sum validation).
 *   The editor preview uses the same core functions.
 * - Linked items must be live company items and not archived
 *   (deviation Dv13); the line's own tracked flag stays
 *   authoritative for the stock decrement (RPC payload semantics).
 * - Stock moves per tracked line in position order with one sale
 *   movement per line and intermediate-stock negative entries
 *   (correction C1, web RPC loop): never aggregate by item.
 *   Movements carry performed_by = null like every Android
 *   movement (M9 ruling; display-name resolution is deferred).
 * - Idempotency: one local fingerprint over the normalized stored
 *   payload excluding party_id / idempotency_key / invoice_no
 *   (deviation Dv2; party_id exclusion mirrors mig 00043). MATCH
 *   refreshes the stored party, deletes the draft and returns the
 *   stored invoice with zeroed warnings; a diverging fingerprint
 *   on the same key is a CONFLICT with no writes.
 * - M15 Dv3: each saved invoice writes its Sales Daybook voucher
 *   (deterministic id, web mig 00043 columns) and carries the
 *   backlink in the same insert, so the invoice outbox snapshot
 *   already names it. Delete hard-deletes the voucher (backlink
 *   first, then the mig 00020 Sales/number fallback) and writes a
 *   full-snapshot voucher DELETE row; a missing voucher is a no-op.
 * - The injected invoice/line/serial/draft/party DAOs serve the
 *   non-transactional reads (Task 4); writes use the
 *   transaction-bound DAOs from the tx block, following
 *   ItemRepository/PartyRepository. The delete transaction's
 *   receipt guard counts live allocations via the tx-bound
 *   receiptAllocationDao (M13 flipped the counter seam,
 *   deviation Dv13): invoices with allocations are refused.
 */
class InvoiceRepository(
    private val transactionRunner: TransactionRunner,
    private val invoiceDao: InvoiceDao,
    private val invoiceLineDao: InvoiceLineDao,
    private val invoiceSerialDao: InvoiceSerialDao,
    private val invoiceDraftDao: InvoiceDraftDao,
    private val partyDao: PartyDao,
    private val outboxWriter: OutboxWriter,
    private val clock: Clock,
    private val permissionAllows: (Role, Permission) -> Boolean = RolePermissions::allows,
) {

    suspend fun saveInvoice(companyId: String, role: Role, input: InvoiceSaveInput): InvoiceResult {
        if (!permissionAllows(role, Permission.BILLING)) {
            return InvoiceResult.Error(InvoiceErrorCode.PERMISSION_DENIED, PERMISSION_MESSAGE)
        }
        return transactionRunner.inTransaction { db ->
            val company = db.companyDao().getById(companyId)
                ?: return@inTransaction InvoiceResult.Error(
                    InvoiceErrorCode.NOT_FOUND, COMPANY_NOT_FOUND_MESSAGE,
                )

            // ---- shape validation (spec section 9 step 2) ----
            val invoiceDate = parseStrictIsoDate(input.invoiceDateIso)
                ?: return@inTransaction validationError("Invoice date is invalid.")
            val paymentTerms = resolvePaymentTerms(input.paymentTerms)
                ?: return@inTransaction validationError("Invalid payment terms.")
            val manualNo = input.manualInvoiceNo?.trim()?.takeIf { it.isNotEmpty() }
            if (manualNo != null && !isValidInvoiceNo(manualNo)) {
                return@inTransaction validationError("Invoice number is invalid.")
            }
            if (input.lines.isEmpty()) {
                return@inTransaction validationError("At least one invoice line is required.")
            }

            val buyer = input.buyer
            val buyerNameTrimmed = buyer.name.trim()
            val buyerName = buyerNameTrimmed.ifEmpty { CASH_CUSTOMER }
            // Web parity (mig 00043): Cash Customer matching is case-insensitive.
            val walkInName = buyerNameTrimmed.isEmpty() ||
                buyerNameTrimmed.equals(CASH_CUSTOMER, ignoreCase = true)
            val buyerPhone = clearedPhone(buyer.phone)
            val buyerAddress = trimmedOrNull(buyer.address)
            val buyerGstin = trimmedOrNull(buyer.gstin)

            // One resolution feeds the tax decision AND every persisted
            // buyer/POS/customer field, so an IGST charge can never be
            // recorded with a CGST-state snapshot (or vice versa).
            val buyerStateResolution = resolveInvoiceBuyerState(
                buyerStateName = buyer.stateName,
                buyerStateCode = buyer.stateCode,
                buyerGstin = buyer.gstin,
                companyStateName = company.state,
                companyStateCode = company.stateCode,
                companyGstin = company.gstin,
                placeOfSupplyName = buyer.placeOfSupplyName,
                placeOfSupplyCode = buyer.placeOfSupplyCode,
            )
            val states = buyerStateResolution.taxStates
            if (states.sellerState == null) {
                return@inTransaction validationError("Seller state is not configured.")
            }
            val policy = invoiceTaxPolicyFromStates(states)
            if (policy == InvoiceTaxPolicy.BLOCKED) {
                return@inTransaction validationError("Buyer state is invalid.")
            }
            val interState = policy == InvoiceTaxPolicy.INTER

            val stockItemDaoTx = db.stockItemDao()
            val liveItems = input.lines.mapNotNull { it.itemId }.distinct().chunked(900)
                .flatMap { stockItemDaoTx.getByIds(companyId, it) }.associateBy { it.id }
            val itemsById = LinkedHashMap<String, StockItemEntity>()
            val prepared = mutableListOf<PreparedLine>()
            for (line in input.lines) {
                if (line.description.trim().isEmpty()) {
                    return@inTransaction validationError("Every invoice line must have a description.")
                }
                if (line.quantity < 1) {
                    return@inTransaction validationError("Every invoice line must have a positive quantity.")
                }
                if (line.rateInclusivePaise <= 0L) {
                    return@inTransaction validationError("Every invoice line must have a positive rate.")
                }
                if (line.unit.trim().isEmpty()) {
                    return@inTransaction validationError("Every invoice line must have a unit.")
                }
                if (line.gstRatePercent !in GstRate.ALLOWED) {
                    return@inTransaction validationError(
                        "Every invoice line must have a GST rate of 0, 5, 12, 18, or 28 percent.",
                    )
                }
                if (line.discountBps !in 0..10_000) {
                    return@inTransaction validationError(
                        "Every invoice line discount must be between 0 and 100 percent.",
                    )
                }
                val serials = normalizeSerials(line.serials)
                if (serials.any { it.length > MAX_SERIAL_LENGTH }) {
                    return@inTransaction validationError("Serial number is too long.")
                }
                if (serials.size > line.quantity) {
                    return@inTransaction validationError(
                        "Serial count (${serials.size}) cannot exceed the line quantity (${line.quantity}).",
                    )
                }
                val serviceNote = trimmedOrNull(line.serviceNote)
                if (serviceNote != null && serviceNote.length > NOTE_MAX_LENGTH) {
                    return@inTransaction validationError("Note is too long.")
                }
                val itemId = line.itemId
                if (itemId != null && itemId !in itemsById) {
                    // getById excludes tombstones; any other mismatch is a
                    // validation failure, never a silent skip (Dv13).
                    val item = liveItems[itemId]
                    if (item == null || item.companyId != companyId) {
                        return@inTransaction validationError(
                            "Invoice line references an item that does not belong to this company.",
                        )
                    }
                    if (item.status == STATUS_ARCHIVED) {
                        return@inTransaction validationError(
                            "Invoice line references an archived item.",
                        )
                    }
                    itemsById[itemId] = item
                }
                prepared.add(PreparedLine(input = line, serials = serials, serviceNote = serviceNote))
            }

            // ---- recompute + range + selected-party validity (step 3) ----
            val taxResults = prepared.map { prep ->
                try {
                    computeLineTax(
                        TaxLineInput(
                            quantity = prep.input.quantity,
                            rateInclusive = Money(prep.input.rateInclusivePaise),
                            discountBps = prep.input.discountBps,
                            gstRate = GstRate(prep.input.gstRatePercent),
                        ),
                        interState,
                    )
                } catch (_: IllegalArgumentException) {
                    return@inTransaction validationError("Invoice line exceeds the permitted amount.")
                }
            }
            val totals = try {
                sumProcessedTax(taxResults)
            } catch (_: IllegalArgumentException) {
                return@inTransaction validationError("Invoice total exceeds the permitted amount.")
            }
            val identity = validateInvoiceTotals(
                InvoiceTotalsInput(
                    header = InvoiceTotalsHeader(
                        taxableSubtotal = totals.taxable,
                        cgstTotal = totals.cgst,
                        sgstTotal = totals.sgst,
                        igstTotal = totals.igst,
                        roundOff = totals.roundOff,
                        grandTotal = totals.grandTotal,
                    ),
                    lines = taxResults.map { result ->
                        InvoiceTotalsLine(
                            taxableAmount = result.taxable,
                            cgstAmount = result.cgst,
                            sgstAmount = result.sgst,
                            igstAmount = result.igst,
                            lineTotal = result.lineTotal,
                        )
                    },
                ),
            )
            if (!identity.ok) {
                return@inTransaction validationError(identity.errors.first())
            }
            if (input.amountPaidPaise < 0L || input.amountPaidPaise > totals.grandTotal.paise) {
                return@inTransaction validationError(
                    "Amount paid must be between zero and the invoice total.",
                )
            }

            val partyDaoTx = db.partyDao()
            val selectedParty: PartyEntity? = if (input.selectedPartyId != null) {
                val selected = partyDaoTx.getById(input.selectedPartyId)
                if (selected == null || selected.companyId != companyId ||
                    selected.partyType != TYPE_CUSTOMER
                ) {
                    // Checked before the idempotency return (mig 00043 order).
                    return@inTransaction validationError(
                        "The selected customer does not belong to this company.",
                    )
                }
                selected
            } else {
                null
            }

            // Stored buyer/POS snapshot: the SAME resolved buyer state the
            // tax policy used, with the live company-state fallback for
            // blank input exactly like web mig 00043. The fallback never
            // reaches the existing-party refresh path (web reuseParty).
            val buyerStateStored = buyerStateResolution.stateName
            val buyerStateCodeStored = buyerStateResolution.stateCode
            val placeOfSupplyStored = trimmedOrNull(buyer.placeOfSupplyName) ?: buyerStateStored
            val placeOfSupplyCodeStored = trimmedOrNull(buyer.placeOfSupplyCode) ?: buyerStateCodeStored

            val fingerprint = fingerprintInvoicePayload(
                buildFingerprintPayload(
                    buyerName = buyerName,
                    buyerPhone = buyerPhone,
                    buyerAddress = buyerAddress,
                    buyerGstin = buyerGstin,
                    buyerState = buyerStateStored,
                    buyerStateCode = buyerStateCodeStored,
                    placeOfSupply = placeOfSupplyStored,
                    placeOfSupplyCode = placeOfSupplyCodeStored,
                    paymentTerms = paymentTerms,
                    invoiceDateIso = invoiceDate.toString(),
                    amountPaidPaise = input.amountPaidPaise,
                    prepared = prepared,
                    taxResults = taxResults,
                    totals = totals,
                ),
            )

            // ---- idempotency decision (step 4) ----
            val invoiceDaoTx = db.invoiceDao()
            val existingInvoice = invoiceDaoTx.getByIdempotencyKey(companyId, input.idempotencyKey)
            if (existingInvoice != null) {
                if (existingInvoice.payloadFingerprint != fingerprint) {
                    return@inTransaction InvoiceResult.Error(
                        InvoiceErrorCode.CONFLICT, IDEMPOTENCY_CONFLICT_MESSAGE,
                    )
                }
                val storedPartyId = existingInvoice.partyId
                if (storedPartyId != null) {
                    val storedParty = partyDaoTx.getById(storedPartyId)
                    if (storedParty != null && storedParty.companyId == companyId &&
                        storedParty.partyType == TYPE_CUSTOMER
                    ) {
                        refreshPartyInTx(
                            partyDaoTx = partyDaoTx,
                            existing = storedParty,
                            phone = buyerPhone,
                            address = buyerAddress,
                            gstin = buyerGstin,
                            resolvedState = states.buyerState,
                        )
                    }
                }
                deleteDraftForSave(db, companyId, input.draftId)
                return@inTransaction InvoiceResult.Success(
                    invoiceId = existingInvoice.id,
                    invoiceNo = existingInvoice.invoiceNo,
                    paymentStatus = derivedStatus(
                        existingInvoice.amountPaidPaise, existingInvoice.grandTotalPaise,
                    ),
                    balanceDuePaise = existingInvoice.grandTotalPaise - existingInvoice.amountPaidPaise,
                    trackedLineCount = 0,
                    negativeDetail = null,
                    duplicateSerials = emptyList(),
                    partyCreated = false,
                    duplicate = true,
                )
            }

            // Manual-number uniqueness before any write, so a taken
            // number leaves no party behind (auto numbers skip instead).
            if (manualNo != null && invoiceDaoTx.existsByInvoiceNo(companyId, manualNo)) {
                return@inTransaction InvoiceResult.Error(
                    InvoiceErrorCode.DUPLICATE_INVOICE_NO,
                    "Invoice number $manualNo is already in use. Refresh the invoice number and try again.",
                )
            }

            // ---- party resolution (step 5) ----
            var partyCreated = false
            val resolvedParty: PartyEntity? = when {
                selectedParty != null -> selectedParty
                walkInName -> null
                else -> {
                    val matched = partyDaoTx.getLiveByNameKey(
                        companyId, TYPE_CUSTOMER, partyNameKey(buyerName),
                    )
                    if (matched != null) {
                        matched
                    } else {
                        partyCreated = true
                        insertCustomerInTx(
                            partyDaoTx = partyDaoTx,
                            outboxWriter = outboxWriter,
                            clock = clock,
                            companyId = companyId,
                            input = CustomerInput(
                                name = buyerName,
                                phone = buyerPhone.orEmpty(),
                                address = buyerAddress.orEmpty(),
                                // Web mig 00043:208-213: a customer created
                                // in this save inherits the resolved buyer
                                // state, or the company state when blank.
                                state = buyerStateStored.orEmpty(),
                                stateCode = buyerStateCodeStored.orEmpty(),
                                gstin = buyerGstin.orEmpty(),
                            ),
                        )
                    }
                }
            }
            if (resolvedParty != null && !partyCreated) {
                refreshPartyInTx(
                    partyDaoTx = partyDaoTx,
                    existing = resolvedParty,
                    phone = buyerPhone,
                    address = buyerAddress,
                    gstin = buyerGstin,
                    resolvedState = states.buyerState,
                )
            }
            val partyId = resolvedParty?.id
            if (input.amountPaidPaise < totals.grandTotal.paise && partyId == null) {
                // Only reachable on the walk-in path, which wrote nothing.
                return@inTransaction validationError(
                    "A customer is required for a credit or part-paid sale.",
                )
            }

            // ---- numbering (step 6) ----
            val now = clock.nowMillis()
            val invoiceId = UUID.randomUUID().toString()
            // Deterministic Daybook backlink id (spec Dv3): generated before
            // the invoice insert so the single insert and its outbox snapshot
            // already carry it.
            val voucherId = VoucherIds.voucherIdForSales(invoiceId)
            val invoiceNo: String = if (manualNo != null) {
                manualNo
            } else {
                val prefix = resolveInvoicePrefix(company.invoicePrefix)
                val dateSegment = yyyymmdd(invoiceDate)
                val sequenceDaoTx = db.numberSequenceDao()
                val last = sequenceDaoTx.get(companyId, prefix, dateSegment)?.lastSequence ?: 0
                val sequence = invoiceDaoTx.firstFreeSequence(companyId, "$prefix/$dateSegment/", last + 1)
                val candidate = formatInvoiceNumber(prefix, invoiceDate, sequence)
                sequenceDaoTx.upsert(
                    NumberSequenceEntity(
                        companyId = companyId, prefix = prefix,
                        dateYyyymmdd = dateSegment, lastSequence = sequence,
                    ),
                )
                candidate
            }

            // ---- insert invoice (step 7) ----
            val invoiceEntity = InvoiceEntity(
                id = invoiceId,
                companyId = companyId,
                invoiceNo = invoiceNo,
                invoiceDate = invoiceDate.toString(),
                buyerName = buyerName,
                buyerNameKey = partyNameKey(buyerName),
                buyerContact = buyerPhone,
                buyerAddress = buyerAddress,
                buyerGstin = buyerGstin,
                buyerState = buyerStateStored,
                buyerStateCode = buyerStateCodeStored,
                placeOfSupply = placeOfSupplyStored,
                placeOfSupplyCode = placeOfSupplyCodeStored,
                paymentTerms = paymentTerms,
                taxableSubtotalPaise = totals.taxable.paise,
                cgstTotalPaise = totals.cgst.paise,
                sgstTotalPaise = totals.sgst.paise,
                igstTotalPaise = totals.igst.paise,
                grandTotalPaise = totals.grandTotal.paise,
                roundOffPaise = totals.roundOff.paise,
                amountPaidPaise = input.amountPaidPaise,
                partyId = partyId,
                sellerName = company.name,
                sellerGstin = company.gstin,
                sellerAddressLine1 = company.addressLine1,
                sellerAddressLine2 = company.addressLine2,
                sellerCity = company.city,
                sellerState = company.state,
                sellerStateCode = company.stateCode,
                sellerPincode = company.pincode,
                sellerPhone = company.phone,
                sellerEmail = company.email,
                sellerBankName = company.bankName,
                sellerBankAccountHolder = company.bankAccountHolder,
                sellerBankAccountNumber = company.bankAccountNumber,
                sellerBankBranch = company.bankBranch,
                sellerBankIfsc = company.bankIfsc,
                voucherId = voucherId,
                idempotencyKey = input.idempotencyKey,
                payloadFingerprint = fingerprint,
                source = SOURCE_APP,
                createdAt = now,
                updatedAt = now,
                rowVersion = 1L,
                deletedAt = null,
            )
            invoiceDaoTx.insert(invoiceEntity)

            // Daybook Sales voucher, adjacent to the source insert and in the
            // same transaction (spec Dv3). Web mig 00043 writes the same
            // columns: number/date/party/total/narration, no state or mode.
            val voucher = VoucherEntity(
                id = voucherId,
                companyId = companyId,
                voucherNumber = invoiceNo,
                voucherType = VOUCHER_TYPE_SALES,
                voucherDate = invoiceDate.toString(),
                partyId = partyId,
                partyName = buyerName,
                totalAmountPaise = totals.grandTotal.paise,
                narration = "Tax Invoice $invoiceNo to $buyerName",
                stateName = null,
                paymentMode = null,
                source = SOURCE_APP,
                tallyGuid = null,
                createdAt = now,
                updatedAt = now,
                rowVersion = 1L,
                deletedAt = null,
            )
            db.voucherDao().insert(voucher)

            // ---- lines loop (step 8, position order) ----
            val invoiceLineDaoTx = db.invoiceLineDao()
            val invoiceSerialDaoTx = db.invoiceSerialDao()
            val stockMovementDaoTx = db.stockMovementDao()
            val lineEntities = mutableListOf<InvoiceLineEntity>()
            val serialsByLineId = LinkedHashMap<String, List<InvoiceSerialEntity>>()
            val duplicateSerials = mutableListOf<String>()
            val negativeInputs = mutableListOf<NegativeStockInput>()
            val movements = mutableListOf<StockMovementEntity>()
            val decrementedItemIds = LinkedHashSet<String>()
            val workingStock = itemsById.mapValues { it.value.currentStockMilli }.toMutableMap()

            val seenSerials = prepared.flatMap { it.serials }.map { it.uppercase(Locale.ROOT) }
                .distinct().chunked(900).flatMap { invoiceSerialDaoTx.existingSerials(companyId, it) }
                .toMutableSet()
            for ((index, prep) in prepared.withIndex()) {
                val line = prep.input
                val tax = taxResults[index]
                val lineId = UUID.randomUUID().toString()
                // Match persisted rows and earlier lines, never peers on this line.
                for (serial in prep.serials) {
                    if (serial.uppercase(Locale.ROOT) in seenSerials) duplicateSerials.add(serial)
                }
                prep.serials.mapTo(seenSerials) { it.uppercase(Locale.ROOT) }
                val lineEntity = InvoiceLineEntity(
                    id = lineId,
                    companyId = companyId,
                    invoiceId = invoiceId,
                    itemId = line.itemId,
                    position = index + 1,
                    description = line.description.trim(),
                    modelNo = trimmedOrNull(line.modelNo),
                    hsnSac = trimmedOrNull(line.hsnSac),
                    quantityMilli = line.quantity * 1_000L,
                    unit = line.unit.trim(),
                    rateInclusivePaise = line.rateInclusivePaise,
                    gstRatePercent = line.gstRatePercent,
                    discountBps = line.discountBps,
                    taxableAmountPaise = tax.taxable.paise,
                    cgstAmountPaise = tax.cgst.paise,
                    sgstAmountPaise = tax.sgst.paise,
                    igstAmountPaise = tax.igst.paise,
                    lineTotalPaise = tax.lineTotal.paise,
                    serialNo = prep.serials.joinToString(", "),
                    isStockTracked = line.isStockTracked,
                    serviceNote = prep.serviceNote,
                    createdAt = now,
                    updatedAt = now,
                    rowVersion = 1L,
                    deletedAt = null,
                )
                val serialEntities = prep.serials.map { serial ->
                    InvoiceSerialEntity(
                        id = UUID.randomUUID().toString(),
                        companyId = companyId,
                        invoiceId = invoiceId,
                        invoiceLineId = lineId,
                        serialNumber = serial,
                        serialNormalized = serial.uppercase(Locale.ROOT),
                        createdAt = now,
                        updatedAt = now,
                        rowVersion = 1L,
                        deletedAt = null,
                    )
                }
                lineEntities.add(lineEntity)
                serialsByLineId[lineId] = serialEntities

                val itemId = line.itemId
                if (itemId != null && line.isStockTracked) {
                    val quantityMilli = line.quantity * 1_000L
                    val resultingStock = (workingStock[itemId] ?: 0L) - quantityMilli
                    workingStock[itemId] = resultingStock
                    decrementedItemIds.add(itemId)
                    negativeInputs.add(
                        NegativeStockInput(
                            itemId = itemId,
                            name = itemsById[itemId]!!.name,
                            isStockTracked = true,
                            resultingStockMilli = resultingStock,
                        ),
                    )
                    // Wave #5 Dv9: deterministic local id matching the server
                    // RPC's client_ref (md5('sale:'||invoiceId||':'||lineId))
                    // so pull dedupe-by-PK updates this row instead of duplicating it.
                    val movement = StockMovementEntity(
                        id = MovementIds.saleMovementId(invoiceId, lineId),
                        companyId = companyId,
                        itemId = itemId,
                        movementType = MOVEMENT_SALE,
                        quantityDeltaMilli = -quantityMilli,
                        referenceType = REFERENCE_INVOICE,
                        referenceId = invoiceId,
                        referenceNo = invoiceNo,
                        notes = "Sold on invoice $invoiceNo",
                        performedBy = null,
                        createdAt = now,
                        updatedAt = now,
                        rowVersion = 1L,
                        deletedAt = null,
                    )
                    movements.add(movement)
                }
            }

            invoiceLineDaoTx.insertAll(lineEntities)
            invoiceSerialDaoTx.insertAll(serialsByLineId.values.flatten())
            // One stock_item UPSERT per affected item with the final
            // stock; row_version bumps once per item per transaction.
            val pendingOps = outboxWriter.batch()
            stockMovementDaoTx.insertAll(movements)
                        val finalItems = mutableListOf<StockItemEntity>()
                        for (itemId in decrementedItemIds) {
                val original = itemsById[itemId]!!
                val finalItem = original.copy(
                    currentStockMilli = workingStock[itemId]!!,
                    updatedAt = now,
                    rowVersion = original.rowVersion + 1,
                )
                finalItems.add(finalItem)
                pendingOps.record(
                    entityType = ENTITY_TYPE_STOCK_ITEM,
                    entityId = finalItem.id,
                    opType = OP_UPSERT,
                    payloadJson = stockItemOutboxPayload(finalItem),
                    baseRowVersion = original.rowVersion,
                )
            }
            stockItemDaoTx.updateAll(finalItems)
            for (movement in movements) {
                pendingOps.record(
                    entityType = ENTITY_TYPE_MOVEMENT,
                    entityId = movement.id,
                    opType = OP_UPSERT,
                    payloadJson = stockMovementOutboxPayload(movement),
                    baseRowVersion = null,
                )
            }
            pendingOps.record(
                entityType = ENTITY_TYPE_VOUCHER,
                entityId = voucher.id,
                opType = OP_UPSERT,
                payloadJson = VoucherPayloads.voucherPayload(voucher),
                baseRowVersion = null,
            )
            pendingOps.record(
                entityType = ENTITY_TYPE_INVOICE,
                entityId = invoiceId,
                opType = OP_UPSERT,
                payloadJson = InvoicePayloads.invoicePayload(invoiceEntity, lineEntities, serialsByLineId),
                baseRowVersion = null,
            )

            // ---- draft delete + success (step 10) ----
            deleteDraftForSave(db, companyId, input.draftId)
            val negativeEntries = negativeStockEntries(negativeInputs)
            pendingOps.flush()
            InvoiceResult.Success(
                invoiceId = invoiceId,
                invoiceNo = invoiceNo,
                paymentStatus = derivedStatus(input.amountPaidPaise, totals.grandTotal.paise),
                balanceDuePaise = totals.grandTotal.paise - input.amountPaidPaise,
                trackedLineCount = countTrackedLines(
                    input.lines.map { line ->
                        TrackedLineInput(
                            itemId = line.itemId,
                            isStockTracked = line.isStockTracked,
                            isService = line.isService,
                        )
                    },
                ),
                negativeDetail = if (negativeEntries.isEmpty()) {
                    null
                } else {
                    formatNegativeStockDetail(negativeEntries)
                },
                duplicateSerials = duplicateSerials,
                partyCreated = partyCreated,
                duplicate = false,
            )
        }
    }

    /**
     * M23 Wave #4 (spec §6.5/C9): true only for an invoice that has never been
     * uploaded — an outbox invoice UPSERT create op (baseRowVersion == null)
     * is still PENDING/FAILED or waiting in CONFLICT (e.g. collision). A
     * synced invoice's later update/delete ops carry a base version and return
     * false, hiding the Edit number action. Uses the standard outbox queries
     * only (pendingForEntity + conflicts).
     */
    suspend fun isLocallyOnlyInvoice(companyId: String, invoiceId: String): Boolean =
        transactionRunner.inTransaction { db ->
            if (db.invoiceDao().getById(companyId, invoiceId) == null) return@inTransaction false
            locallyOnlyCreateOps(db.syncOutboxDao(), invoiceId).isNotEmpty()
        }

    /**
     * M23 Wave #4 renumber for locally-only invoices (spec §6.5/C9): validate
     * shape (same guard as create) + local uniqueness excluding self, update
     * `invoice_no` in one transaction with clearing the invoice's create
     * CONFLICT op(s) back to PENDING. The push payload is rebuilt from current
     * local state, so Retry / Sync now re-pushes the create with the new
     * number (no payload rewrite, no server update RPC).
     */
    suspend fun renumberInvoice(
        companyId: String,
        role: Role,
        invoiceId: String,
        newInvoiceNo: String,
    ): RenumberInvoiceResult {
        if (!permissionAllows(role, Permission.BILLING)) {
            return RenumberInvoiceResult.Error(
                InvoiceErrorCode.PERMISSION_DENIED, RENUMBER_PERMISSION_MESSAGE,
            )
        }
        val trimmed = newInvoiceNo.trim()
        if (trimmed.isEmpty() || !isValidInvoiceNo(trimmed)) {
            return RenumberInvoiceResult.Error(
                InvoiceErrorCode.VALIDATION, RENUMBER_INVALID_MESSAGE,
            )
        }
        return transactionRunner.inTransaction { db ->
            val invoiceDaoTx = db.invoiceDao()
            val invoice = invoiceDaoTx.getById(companyId, invoiceId)
                ?: return@inTransaction RenumberInvoiceResult.Error(
                    InvoiceErrorCode.NOT_FOUND, INVOICE_NOT_FOUND_MESSAGE,
                )
            val outbox = db.syncOutboxDao()
            if (locallyOnlyCreateOps(outbox, invoiceId).isEmpty()) {
                return@inTransaction RenumberInvoiceResult.Error(
                    InvoiceErrorCode.VALIDATION, RENUMBER_NOT_LOCALLY_ONLY_MESSAGE,
                )
            }
            if (trimmed != invoice.invoiceNo && invoiceDaoTx.existsByInvoiceNo(companyId, trimmed)) {
                return@inTransaction RenumberInvoiceResult.Error(
                    InvoiceErrorCode.DUPLICATE_INVOICE_NO,
                    "Invoice number $trimmed is already in use. Choose a different number.",
                )
            }
            invoiceDaoTx.update(invoice.copy(invoiceNo = trimmed))
            // Daybook searches both fields. Never look up a voucher by the
            // disputed number: another sale can legitimately own it.
            val vouchers = db.voucherDao()
            invoice.voucherId?.let { vouchers.getById(companyId, it) }
                ?.takeIf { it.source == SOURCE_APP && it.voucherType == VOUCHER_TYPE_SALES }
                ?.let { voucher ->
                    vouchers.upsert(
                        voucher.copy(
                            voucherNumber = trimmed,
                            narration = "Tax Invoice $trimmed to ${voucher.partyName}",
                        ),
                    )
                }
            // FinancialPush rejects the whole group, including any receipt
            // updates. Leaving those conflicted blocks the receipt indefinitely.
            val conflicts = outbox.conflicts().filter {
                it.entityType == ENTITY_TYPE_INVOICE && it.entityId == invoiceId && it.opType == OP_UPSERT
            }
            val createErrors = conflicts.filter { it.baseRowVersion == null }.map { it.error }.toSet()
            conflicts.filter { it.error in createErrors }
                .forEach { outbox.updateStatus(it.opId, STATUS_PENDING, null) }
            RenumberInvoiceResult.Success(trimmed)
        }
    }

    /**
     * Create-shaped invoice outbox ops for one entity: PENDING/FAILED rows via
     * pendingForEntity plus CONFLICT rows via conflicts() (the standard DAO
     * query surface — no new query needed). Only an UPSERT with no base version
     * is a never-uploaded create.
     */
    private suspend fun locallyOnlyCreateOps(
        outbox: SyncOutboxDao,
        invoiceId: String,
    ): List<SyncOutboxEntity> {
        val conflicts = outbox.conflicts().filter {
            it.entityType == ENTITY_TYPE_INVOICE && it.entityId == invoiceId
        }
        return (outbox.pendingForEntity(ENTITY_TYPE_INVOICE, invoiceId) + conflicts).filter {
            it.opType == OP_UPSERT && it.baseRowVersion == null
        }
    }

    /**
     * Admin-only delete transaction (spec section 10, mirroring web
     * delete_sales_invoice mig 00050): DELETE_INVOICE gate before
     * the tx, tally-source refusal, receipt guard via live
     * allocation count, per-tracked-line stock restore with
     * invoice_reversal movements ('Invoice N deleted; stock
     * restored', performed_by null), hard delete of
     * serials/lines/invoice (FK cascade; frees invoice_no), and
     * outbox rows (invoice DELETE full snapshot, one movement row
     * per reversal, one stock_item UPSERT per restored item).
     * A tracked line whose item no longer resolves live in this
     * company (tombstoned/missing) deletes without restore: the
     * frozen tombstone stock is invisible, and hard-deleted items
     * already leave item_id null via SET NULL.
     */
    suspend fun deleteInvoice(
        companyId: String,
        role: Role,
        invoiceId: String,
    ): DeleteInvoiceResult {
        if (!permissionAllows(role, Permission.DELETE_INVOICE)) {
            return DeleteInvoiceResult.Error(
                InvoiceErrorCode.PERMISSION_DENIED, DELETE_PERMISSION_MESSAGE,
            )
        }
        return transactionRunner.inTransaction { db ->
            val invoiceDaoTx = db.invoiceDao()
            val invoice = invoiceDaoTx.getById(companyId, invoiceId)
                ?: return@inTransaction DeleteInvoiceResult.Error(
                    InvoiceErrorCode.NOT_FOUND, INVOICE_NOT_FOUND_MESSAGE,
                )
            if (invoice.source == SOURCE_TALLY) {
                return@inTransaction DeleteInvoiceResult.Error(
                    InvoiceErrorCode.HAS_HISTORY,
                    "Imported invoice ${invoice.invoiceNo} cannot be deleted.",
                )
            }
            if (db.receiptAllocationDao().countForInvoice(companyId, invoiceId) > 0) {
                return@inTransaction DeleteInvoiceResult.Error(
                    InvoiceErrorCode.HAS_HISTORY, RECEIPTS_APPLIED_MESSAGE,
                )
            }
            // Daybook voucher to hard-delete with the invoice (spec Dv3):
            // backlink first, then the web mig 00020 legacy fallback by
            // (company, 'Sales', invoice_no). Missing means no voucher.
            val voucherDaoTx = db.voucherDao()
            val voucher = invoice.voucherId?.let { voucherDaoTx.getById(companyId, it) }
                ?: voucherDaoTx.findByNumberAndType(
                    companyId, VOUCHER_TYPE_SALES, invoice.invoiceNo,
                )
            val now = clock.nowMillis()
            val lineDaoTx = db.invoiceLineDao()
            val lines = lineDaoTx.listForInvoice(companyId, invoiceId)
            val serialsByLineId = db.invoiceSerialDao()
                .listForInvoice(companyId, invoiceId)
                .groupBy { it.invoiceLineId }
            val stockItemDaoTx = db.stockItemDao()
            val stockMovementDaoTx = db.stockMovementDao()
            val movements = mutableListOf<StockMovementEntity>()
            val restoredItems = LinkedHashMap<String, StockItemEntity>()
            val workingStock = mutableMapOf<String, Long>()
            val liveItems = lines.mapNotNull { it.itemId }.distinct().chunked(900)
                .flatMap { stockItemDaoTx.getByIds(companyId, it) }.associateBy { it.id }
            for (line in lines) {
                val itemId = line.itemId
                if (itemId == null || !line.isStockTracked) continue
                val item = liveItems[itemId] ?: continue
                if (item.companyId != companyId) continue
                if (itemId !in restoredItems) {
                    restoredItems[itemId] = item
                    workingStock[itemId] = item.currentStockMilli
                }
                workingStock[itemId] = workingStock[itemId]!! + line.quantityMilli
                val movement = StockMovementEntity(
                    id = UUID.randomUUID().toString(),
                    companyId = companyId,
                    itemId = itemId,
                    movementType = MOVEMENT_INVOICE_REVERSAL,
                    quantityDeltaMilli = line.quantityMilli,
                    referenceType = REFERENCE_INVOICE,
                    referenceId = invoiceId,
                    referenceNo = invoice.invoiceNo,
                    notes = "Invoice ${invoice.invoiceNo} deleted; stock restored",
                    performedBy = null,
                    createdAt = now,
                    updatedAt = now,
                    rowVersion = 1L,
                    deletedAt = null,
                )
                movements.add(movement)
            }
            val pendingOps = outboxWriter.batch()
            stockMovementDaoTx.insertAll(movements)
                        val finalItems = mutableListOf<StockItemEntity>()
                        for ((itemId, original) in restoredItems) {
                val finalItem = original.copy(
                    currentStockMilli = workingStock[itemId]!!,
                    updatedAt = now,
                    rowVersion = original.rowVersion + 1,
                )
                finalItems.add(finalItem)
                pendingOps.record(
                    entityType = ENTITY_TYPE_STOCK_ITEM,
                    entityId = itemId,
                    opType = OP_UPSERT,
                    payloadJson = stockItemOutboxPayload(finalItem),
                    baseRowVersion = original.rowVersion,
                )
            }
            stockItemDaoTx.updateAll(finalItems)
            for (movement in movements) {
                pendingOps.record(
                    entityType = ENTITY_TYPE_MOVEMENT,
                    entityId = movement.id,
                    opType = OP_UPSERT,
                    payloadJson = stockMovementOutboxPayload(movement),
                    baseRowVersion = null,
                )
            }
            // Hard delete (Dv2): lines cascade to serials, invoice last;
            // the voucher snapshot (loaded before any delete) becomes its
            // DELETE payload.
            lineDaoTx.deleteForInvoice(companyId, invoiceId)
            invoiceDaoTx.deleteById(companyId, invoiceId)
            if (voucher != null) {
                voucherDaoTx.deleteById(companyId, voucher.id)
                pendingOps.record(
                    entityType = ENTITY_TYPE_VOUCHER,
                    entityId = voucher.id,
                    opType = OP_DELETE,
                    payloadJson = VoucherPayloads.voucherDeletePayload(voucher),
                    baseRowVersion = voucher.rowVersion,
                )
            }
            pendingOps.record(
                entityType = ENTITY_TYPE_INVOICE,
                entityId = invoiceId,
                opType = OP_DELETE,
                payloadJson = InvoicePayloads.invoiceDeletePayload(
                    invoice, lines, serialsByLineId,
                ),
                baseRowVersion = invoice.rowVersion,
            )
            pendingOps.flush()
            DeleteInvoiceResult.Success(invoice.invoiceNo)
        }
    }

    // ---------- reads (Task 4) ----------

    suspend fun listRevision(companyId: String): InvoiceRevision =
        transactionRunner.inTransaction { it.invoiceRevision(companyId) }

    /**
     * SQL offset paging. Order is invoice_date DESC, id DESC
     * (web useInvoices). [query] matches web search_text
     * semantics (mig 00055): trimmed/lowercased substring over
     * invoice_no, buyer_name, buyer_contact, invoice_date and
     * line description/model_no/serial_no. [status] filters on
     * the derived payment status in SQL.
     */
    fun invoicePagingSource(
        companyId: String,
        query: String,
        status: PaymentStatus?,
    ): PagingSource<Int, InvoiceListRow> {
        val pattern = searchPattern(query)
        var revision: InvoiceRevision? = null
        var total = 0
        return InvoiceSqlPagingSource { params ->
            // Room serializes writer transactions, including concurrent loads of this source.
            transactionRunner.inTransaction { db ->
                val current = db.invoiceRevision(companyId)
                val dao = db.invoiceDao()
                if (revision == null) {
                    total = dao.countForListQuery(companyId, pattern, status?.name)
                    revision = current
                } else if (current != revision) {
                    return@inTransaction null
                }
                // Clamp against this generation's count before computing the exclusive prepend end.
                val boundary = (params.key ?: 0).coerceIn(0, total)
                val offset = when {
                    params is PagingSource.LoadParams.Prepend -> maxOf(0, boundary - params.loadSize)
                    params is PagingSource.LoadParams.Refresh && boundary == total ->
                        maxOf(0, total - params.loadSize)
                    else -> boundary
                }
                val limit = if (params is PagingSource.LoadParams.Prepend) boundary - offset else params.loadSize
                val rows = dao.pageForListQuery(companyId, pattern, status?.name, limit, offset)
                InvoicePagingPerfTrace.rowsFetched(rows.size)
                InvoicePage(total, offset, rows.map { it.toListRow() })
            }
        }
    }

    /** Snapshot-faithful detail read, company-scoped (spec section 11). */
    suspend fun invoiceById(companyId: String, invoiceId: String): InvoiceDetail? {
        val invoice = invoiceDao.getById(companyId, invoiceId) ?: return null
        val lines = invoiceLineDao.listForInvoice(companyId, invoiceId)
        val serialsByLineId = invoiceSerialDao.listForInvoice(companyId, invoiceId)
            .groupBy { it.invoiceLineId }
        return InvoiceDetail(
            invoice = invoice.toListRow(),
            buyer = InvoiceBuyerInput(
                name = invoice.buyerName,
                phone = invoice.buyerContact.orEmpty(),
                address = invoice.buyerAddress.orEmpty(),
                gstin = invoice.buyerGstin.orEmpty(),
                stateName = invoice.buyerState.orEmpty(),
                stateCode = invoice.buyerStateCode.orEmpty(),
                placeOfSupplyName = invoice.placeOfSupply.orEmpty(),
                placeOfSupplyCode = invoice.placeOfSupplyCode.orEmpty(),
            ),
            paymentTerms = invoice.paymentTerms,
            taxableSubtotalPaise = invoice.taxableSubtotalPaise,
            cgstTotalPaise = invoice.cgstTotalPaise,
            sgstTotalPaise = invoice.sgstTotalPaise,
            igstTotalPaise = invoice.igstTotalPaise,
            roundOffPaise = invoice.roundOffPaise,
            partyId = invoice.partyId,
            sellerName = invoice.sellerName,
            sellerGstin = invoice.sellerGstin.orEmpty(),
            sellerAddressLines = listOfNotNull(
                invoice.sellerAddressLine1, invoice.sellerAddressLine2,
                invoice.sellerCity, invoice.sellerState, invoice.sellerPincode,
            ).map { it.trim() }.filter { it.isNotEmpty() },
            sellerStateName = invoice.sellerState.orEmpty(),
            sellerCity = invoice.sellerCity?.trim().orEmpty(),
            sellerStateCode = invoice.sellerStateCode?.trim().orEmpty(),
            sellerPincode = invoice.sellerPincode?.trim().orEmpty(),
            sellerPhone = invoice.sellerPhone?.trim().orEmpty(),
            sellerEmail = invoice.sellerEmail?.trim().orEmpty(),
            sellerBankName = invoice.sellerBankName?.trim().orEmpty(),
            sellerBankAccountHolder = invoice.sellerBankAccountHolder?.trim().orEmpty(),
            sellerBankAccountNumber = invoice.sellerBankAccountNumber?.trim().orEmpty(),
            sellerBankBranch = invoice.sellerBankBranch?.trim().orEmpty(),
            sellerBankIfsc = invoice.sellerBankIfsc?.trim().orEmpty(),
            lines = lines.map { line ->
                StoredInvoiceLine(
                    id = line.id,
                    position = line.position,
                    itemId = line.itemId,
                    description = line.description,
                    modelNo = line.modelNo,
                    hsnSac = line.hsnSac,
                    quantityMilli = line.quantityMilli,
                    unit = line.unit,
                    rateInclusivePaise = line.rateInclusivePaise,
                    gstRatePercent = line.gstRatePercent,
                    discountBps = line.discountBps,
                    taxableAmountPaise = line.taxableAmountPaise,
                    cgstAmountPaise = line.cgstAmountPaise,
                    sgstAmountPaise = line.sgstAmountPaise,
                    igstAmountPaise = line.igstAmountPaise,
                    lineTotalPaise = line.lineTotalPaise,
                    serials = serialsByLineId[line.id].orEmpty().map { it.serialNumber },
                    isStockTracked = line.isStockTracked,
                    serviceNote = line.serviceNote,
                )
            },
        )
    }

    /**
     * Purchase-history backing read (spec section 11): the shared
     * spend predicate (Task 2 InvoiceDao.listForCustomer) -
     * party-linked OR unlinked buyer_name_key match - newest
     * first. A missing/other-company/tombstoned party reads empty.
     */
    suspend fun customerInvoices(companyId: String, partyId: String, limit: Int = -1): List<InvoiceListRow> {
        val party = partyDao.getById(partyId) ?: return emptyList()
        if (party.companyId != companyId) return emptyList()
        return invoiceDao.listForCustomer(companyId, partyId, party.nameKey, limit)
            .map { it.toListRow() }
    }

    // ---------- drafts (Task 4) ----------

    /** The company's single editor draft, or null (spec section 7.4). */
    fun observeDraft(companyId: String): Flow<InvoiceDraftEntity?> =
        invoiceDraftDao.observeForCompany(companyId)

    /**
     * Persist editor state; returns the draft id. An existing
     * draft keeps its id AND idempotency key across upserts (the
     * passed key only seeds a first draft), so autosave retries
     * keep MATCHing after process death. One row per company.
     */
    suspend fun upsertDraft(companyId: String, idempotencyKey: String, payloadJson: String): String =
        transactionRunner.inTransaction { db ->
            val draftDaoTx = db.invoiceDraftDao()
            val existing = draftDaoTx.getForCompany(companyId)
            val now = clock.nowMillis()
            if (existing != null) {
                draftDaoTx.upsert(
                    existing.copy(
                        payloadJson = payloadJson,
                        updatedAt = now,
                        rowVersion = existing.rowVersion + 1,
                    ),
                )
                existing.id
            } else {
                val id = UUID.randomUUID().toString()
                draftDaoTx.upsert(
                    InvoiceDraftEntity(
                        id = id,
                        companyId = companyId,
                        payloadJson = payloadJson,
                        idempotencyKey = idempotencyKey,
                        createdAt = now,
                        updatedAt = now,
                        rowVersion = 1L,
                    ),
                )
                id
            }
        }

    /**
     * Rotate the draft's idempotency key after a fingerprint
     * CONFLICT (spec section 9 step 4, fix round 1): updates the
     * idempotency_key COLUMN and the payload JSON in one
     * transaction, so a process-death resume can never resurrect
     * the spent key while the payload carries the rotated one
     * (or vice versa). Deliberately separate from [upsertDraft],
     * whose seed-only key preservation stays as designed for
     * ordinary autosaves. The caller serializes [payloadJson]
     * from state already carrying [newIdempotencyKey]. With no
     * draft row yet, seeds one exactly like a first upsert.
     * Returns the draft id.
     */
    suspend fun rotateDraftKey(
        companyId: String,
        newIdempotencyKey: String,
        payloadJson: String,
    ): String =
        transactionRunner.inTransaction { db ->
            val draftDaoTx = db.invoiceDraftDao()
            val existing = draftDaoTx.getForCompany(companyId)
            val now = clock.nowMillis()
            if (existing != null) {
                draftDaoTx.upsert(
                    existing.copy(
                        idempotencyKey = newIdempotencyKey,
                        payloadJson = payloadJson,
                        updatedAt = now,
                        rowVersion = existing.rowVersion + 1,
                    ),
                )
                existing.id
            } else {
                val id = UUID.randomUUID().toString()
                draftDaoTx.upsert(
                    InvoiceDraftEntity(
                        id = id,
                        companyId = companyId,
                        payloadJson = payloadJson,
                        idempotencyKey = newIdempotencyKey,
                        createdAt = now,
                        updatedAt = now,
                        rowVersion = 1L,
                    ),
                )
                id
            }
        }

    /** Discard the company's draft (editor Discard action). */
    suspend fun deleteDraft(companyId: String) {
        transactionRunner.inTransaction { db ->
            db.invoiceDraftDao().deleteForCompany(companyId)
        }
    }

    private fun InvoiceEntity.toListRow(): InvoiceListRow = InvoiceListRow(
        id = id,
        invoiceNo = invoiceNo,
        invoiceDateIso = invoiceDate,
        buyerName = buyerName,
        grandTotalPaise = grandTotalPaise,
        amountPaidPaise = amountPaidPaise,
        balanceDuePaise = grandTotalPaise - amountPaidPaise,
        paymentStatus = derivedStatus(amountPaidPaise, grandTotalPaise),
    )

    /** Web search query -> escaped LIKE pattern, or null when blank. */
    private fun searchPattern(query: String): String? {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return null
        val escaped = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return "%$escaped%"
    }
    /**
     * Existing-party refresh (web reuseParty, spec section 9 step
     * 5): only non-blank changed values write â€” phone (already
     * sentinel-cleared by the caller), address, GSTIN, and the
     * state name+code pair only when the buyer state independently
     * resolves (never the seller fallback). No city exists on the
     * invoice buyer model. A change bumps row_version once and
     * writes the snake_case party UPSERT with the pre-write base
     * version; no change writes nothing.
     */
    private suspend fun refreshPartyInTx(
        partyDaoTx: PartyDao,
        existing: PartyEntity,
        phone: String?,
        address: String?,
        gstin: String?,
        resolvedState: IndianState?,
    ) {
        var updated = existing
        if (phone != null && phone != existing.phone) {
            updated = updated.copy(phone = phone, phoneNormalized = phoneNormalized(phone))
        }
        if (address != null && address != existing.address) {
            updated = updated.copy(address = address)
        }
        if (resolvedState != null &&
            (resolvedState.name != existing.state || resolvedState.code != existing.stateCode)
        ) {
            updated = updated.copy(state = resolvedState.name, stateCode = resolvedState.code)
        }
        if (gstin != null && gstin != existing.gstin) {
            updated = updated.copy(gstin = gstin)
        }
        if (updated != existing) {
            val saved = updated.copy(
                updatedAt = clock.nowMillis(),
                rowVersion = existing.rowVersion + 1,
            )
            partyDaoTx.update(saved)
            outboxWriter.record(
                entityType = ENTITY_TYPE_PARTY,
                entityId = saved.id,
                opType = OP_UPSERT,
                payloadJson = partyOutboxPayload(saved),
                baseRowVersion = existing.rowVersion,
            )
        }
    }

    /**
     * Single-draft store: a non-null [draftId] means the caller is
     * finishing the live draft, so delete the company's draft row
     * unconditionally on success and MATCH â€” a stale/mismatched id
     * must not let the draft survive the save and resurrect.
     */
    private suspend fun deleteDraftForSave(db: ShoppiDatabase, companyId: String, draftId: String?) {
        if (draftId == null) return
        db.invoiceDraftDao().deleteForCompany(companyId)
    }

    /**
     * Canonical fingerprint payload over the normalized stored
     * values (spec section 8): recomputed totals, fallback-resolved
     * buyer/POS snapshot fields and normalized serials, excluding
     * party_id (mig 00043), the idempotency key and the invoice
     * number (allocated in-tx on Android). The fingerprint itself
     * skips volatile keys at any depth.
     */
    private fun buildFingerprintPayload(
        buyerName: String,
        buyerPhone: String?,
        buyerAddress: String?,
        buyerGstin: String?,
        buyerState: String?,
        buyerStateCode: String?,
        placeOfSupply: String?,
        placeOfSupplyCode: String?,
        paymentTerms: String,
        invoiceDateIso: String,
        amountPaidPaise: Long,
        prepared: List<PreparedLine>,
        taxResults: List<com.shoppi.model.gst.TaxLineResult>,
        totals: com.shoppi.model.gst.ProcessedTaxTotals,
    ) = buildJsonObject {
        put("invoice_date", invoiceDateIso)
        put("buyer_name", buyerName)
        put("buyer_contact", buyerPhone)
        put("buyer_address", buyerAddress)
        put("buyer_gstin", buyerGstin)
        put("buyer_state", buyerState)
        put("buyer_state_code", buyerStateCode)
        put("place_of_supply", placeOfSupply)
        put("place_of_supply_code", placeOfSupplyCode)
        put("payment_terms", paymentTerms)
        put("amount_paid_paise", amountPaidPaise)
        put("taxable_subtotal_paise", totals.taxable.paise)
        put("cgst_total_paise", totals.cgst.paise)
        put("sgst_total_paise", totals.sgst.paise)
        put("igst_total_paise", totals.igst.paise)
        put("round_off_paise", totals.roundOff.paise)
        put("grand_total_paise", totals.grandTotal.paise)
        put("lines", buildJsonArray {
            for ((index, prep) in prepared.withIndex()) {
                val line = prep.input
                val tax = taxResults[index]
                add(buildJsonObject {
                    put("item_id", line.itemId)
                    put("description", line.description.trim())
                    put("model_no", trimmedOrNull(line.modelNo))
                    put("hsn_sac", trimmedOrNull(line.hsnSac))
                    put("quantity", line.quantity)
                    put("quantity_milli", line.quantity * 1_000L)
                    put("unit", line.unit.trim())
                    put("rate_inclusive_paise", line.rateInclusivePaise)
                    put("gst_rate_percent", line.gstRatePercent)
                    put("discount_bps", line.discountBps)
                    put("taxable_amount_paise", tax.taxable.paise)
                    put("cgst_amount_paise", tax.cgst.paise)
                    put("sgst_amount_paise", tax.sgst.paise)
                    put("igst_amount_paise", tax.igst.paise)
                    put("line_total_paise", tax.lineTotal.paise)
                    put("serials", buildJsonArray {
                        for (serial in prep.serials) {
                            add(serial)
                        }
                    })
                    put("is_stock_tracked", line.isStockTracked)
                    put("service_note", prep.serviceNote)
                })
            }
        })
    }

    private fun validationError(message: String): InvoiceResult.Error =
        InvoiceResult.Error(InvoiceErrorCode.VALIDATION, message)

    private fun derivedStatus(amountPaidPaise: Long, grandTotalPaise: Long): PaymentStatus = when {
        amountPaidPaise >= grandTotalPaise -> PaymentStatus.PAID
        amountPaidPaise > 0L -> PaymentStatus.PARTIAL
        else -> PaymentStatus.UNPAID
    }

    private fun trimmedOrNull(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() }

    /** Editor phone with the "+91-"/"+91" sentinels treated as blank (spec section 9 step 5). */
    private fun clearedPhone(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == PHONE_SENTINEL_DASH || trimmed == PHONE_SENTINEL) {
            return null
        }
        return trimmed
    }

    private fun resolvePaymentTerms(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return DEFAULT_PAYMENT_TERMS
        return trimmed.takeIf { it in ALLOWED_PAYMENT_TERMS }
    }

    /** Strict ISO yyyy-MM-dd only: no lenient parsing, no today fallback (spec Dv4). */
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

    private fun yyyymmdd(date: LocalDate): String = String.format(
        Locale.ROOT, "%04d%02d%02d", date.year, date.monthValue, date.dayOfMonth,
    )

    private companion object {
        const val ENTITY_TYPE_PARTY = "party"
        const val ENTITY_TYPE_STOCK_ITEM = "stock_item"
        const val ENTITY_TYPE_MOVEMENT = "stock_movement"
        const val OP_UPSERT = "UPSERT"
        const val TYPE_CUSTOMER = "customer"
        const val STATUS_ARCHIVED = "archived"
        const val SOURCE_APP = "app"
        const val SOURCE_TALLY = "tally"
        const val OP_DELETE = "DELETE"
        const val VOUCHER_TYPE_SALES = "Sales"
        const val CASH_CUSTOMER = "Cash Customer"
        const val DEFAULT_PAYMENT_TERMS = "Cash / UPI"
        val ALLOWED_PAYMENT_TERMS = setOf("Cash", "Cash / UPI", "Bank / UPI")
        const val PHONE_SENTINEL = "+91"
        const val PHONE_SENTINEL_DASH = "+91-"
        const val MAX_SERIAL_LENGTH = 120
        const val NOTE_MAX_LENGTH = 500
        const val PERMISSION_MESSAGE = "You do not have permission to create invoices."
        const val DELETE_PERMISSION_MESSAGE = "You do not have permission to delete invoices."
        const val RENUMBER_PERMISSION_MESSAGE = "You do not have permission to edit this invoice."
        const val RENUMBER_INVALID_MESSAGE = "Invoice number is invalid."
        const val RENUMBER_NOT_LOCALLY_ONLY_MESSAGE =
            "This invoice has already been uploaded. Only invoices waiting to upload can be renumbered."
        const val STATUS_PENDING = "PENDING"
        const val INVOICE_NOT_FOUND_MESSAGE = "Invoice not found for this company."
        const val RECEIPTS_APPLIED_MESSAGE =
            "This invoice has receipts applied. Reverse the receipts first."
        const val COMPANY_NOT_FOUND_MESSAGE = "Company not found."
        const val IDEMPOTENCY_CONFLICT_MESSAGE =
            "An invoice with this idempotency key already exists with different details."
        val ISO_DATE_PATTERN = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    }
}

/** One validated line plus its normalized serials/note, before tax recomputation. */
private data class PreparedLine(
    val input: InvoiceLineInput,
    val serials: List<String>,
    val serviceNote: String?,
)

private data class InvoicePage(val total: Int, val offset: Int, val rows: List<InvoiceListRow>)

private class InvoiceSqlPagingSource(
    private val read: suspend (PagingSource.LoadParams<Int>) -> InvoicePage?,
) : PagingSource<Int, InvoiceListRow>() {

    override suspend fun load(
        params: LoadParams<Int>,
    ): LoadResult<Int, InvoiceListRow> {
        InvoicePagingPerfTrace.loadAttempt()
        return try {
            val page = read(params)
            if (page == null) {
                InvoicePagingPerfTrace.loadOutcome("invalid")
                return LoadResult.Invalid()
            }
            val start = page.offset
            val data = page.rows
            val end = start + data.size
            InvoicePagingPerfTrace.rowsReturned(data.size)
            InvoicePagingPerfTrace.loadOutcome("success")
            LoadResult.Page(
                data = data,
                prevKey = start.takeIf { it > 0 },
                nextKey = end.takeIf { it < page.total },
                itemsBefore = start,
                itemsAfter = page.total - end,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            InvoicePagingPerfTrace.loadOutcome("cancelled")
            throw e
        } catch (e: Exception) {
            InvoicePagingPerfTrace.loadOutcome("error")
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, InvoiceListRow>): Int? {
        val anchor = state.anchorPosition ?: return null
        val item = state.closestItemToPosition(anchor) ?: return null
        val page = state.closestPageToPosition(anchor) ?: return null
        val absolute = (page.prevKey ?: 0) + page.data.indexOf(item)
        val size = state.config.pageSize
        val pagesBefore = (state.config.initialLoadSize / size - 1).coerceAtLeast(0) / 2
        return (absolute / size - pagesBefore).coerceAtLeast(0) * size
    }
}

/**
 * The buyer state resolved once per save and shared by the tax-policy
 * lookup and every persisted buyer/POS/customer field.
 *
 * [taxStates] is the model resolution over the submitted buyer fields
 * (explicit state code/name -> GSTIN state code -> state name); it keeps
 * the unknown-state and malformed-GSTIN blocking behavior intact.
 * [stateName]/[stateCode] are the values written to the invoice snapshot
 * and to a customer created in the same transaction: the very same
 * resolved state, falling back to the live company row only when no
 * buyer state resolves (web mig 00043: "the company state is the only
 * fallback for blank buyer state/place of supply"). The fallback is
 * deliberately NOT fed back into [taxStates], so a bad buyer state or
 * GSTIN still BLOCKs instead of silently looking intra-state.
 */
internal data class ResolvedInvoiceBuyerState(
    val taxStates: ResolvedInvoiceStates,
    val stateName: String?,
    val stateCode: String?,
)

internal fun resolveInvoiceBuyerState(
    buyerStateName: String?,
    buyerStateCode: String?,
    buyerGstin: String?,
    companyStateName: String?,
    companyStateCode: String?,
    companyGstin: String? = null,
    placeOfSupplyName: String? = null,
    placeOfSupplyCode: String? = null,
): ResolvedInvoiceBuyerState {
    val taxStates = resolveInvoiceStates(
        InvoiceTaxPolicyInput(
            context = TaxContextInput(
                sellerStateCode = companyStateCode,
                sellerState = companyStateName,
                sellerGstin = companyGstin,
                buyerStateCode = buyerStateCode,
                buyerState = buyerStateName,
                buyerGstin = buyerGstin,
                placeOfSupplyCode = placeOfSupplyCode,
                placeOfSupply = placeOfSupplyName,
            ),
            buyerHasState = false,
        ),
    )
    val resolved = taxStates.buyerState
    return ResolvedInvoiceBuyerState(
        taxStates = taxStates,
        stateName = resolved?.name ?: companyStateName?.trim()?.takeIf { it.isNotEmpty() },
        stateCode = resolved?.code ?: companyStateCode?.trim()?.takeIf { it.isNotEmpty() },
    )
}
