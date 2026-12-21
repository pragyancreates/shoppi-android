package com.shoppi.app.benchmark

import androidx.room.withTransaction
import com.shoppi.app.di.AppGraph
import com.shoppi.data.onboarding.FinishOnboardingResult
import com.shoppi.data.onboarding.OnboardingDraft
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.feature.purchaseorders.document.PurchaseOrderLayoutPlan
import com.shoppi.feature.purchaseorders.document.purchaseOrderDocument
import com.shoppi.model.gst.ShopType
import com.shoppi.model.party.partyNameKey
import com.shoppi.model.preset.CategoryDefinitions
import com.shoppi.model.purchase.PurchaseOrderStatus
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.ZoneOffset

private const val FIXTURE_KEY = "benchmark_fixture"
private const val STORE = "BenchStore"
private const val USERNAME = "benchowner"
private const val PASSWORD = "BenchPass123"
private const val SUPPLIER_NAME = "Bench Supplier"
private const val CUSTOMER_NAME = "Bench Customer"
private const val COST_PAISE = 10_000L
private const val INVOICE_CGST_PAISE = 900L
private const val INVOICE_GRAND_PAISE = 11_800L
private const val INVOICE_PAYMENT_TERMS = "Cash / UPI"
private const val INVOICES_PER_DAY = 50
private const val DAY_MS = 86_400_000L
private const val UNIT_MILLI = 1_000L

internal enum class BenchmarkFixture(
    private val itemCount: Int,
    private val movementCount: Int,
    private val busySales: Int,
    private val orderCount: Int,
    private val invoiceCount: Int,
) {
    SMOKE(8, 8, 0, 0, 0),
    BASELINE(2_000, 50_000, 4_000, 500, 0),
    // One opening movement per item consumes this fixture's movement budget.
    ITEMS_ISOLATION(2_000, 2_000, 0, 500, 0),
    MOVEMENTS_ISOLATION(200, 50_000, 4_000, 500, 0),
    ANALYTICS_OFF(2_000, 50_000, 4_000, 500, 0),
    POPULATED(2_000, 50_000, 4_000, 500, 1_000);

    suspend fun prepare(graph: AppGraph, anchor: LocalDate): String {
        val id = "shoppi-b04-v1/$name/$anchor"
        val db = graph.databaseProvider.database()
        val currentCompany = graph.companyDao.getFirstLiveCompany()
        check(currentCompany == null || currentCompany.name == STORE) { "Not a disposable benchmark company" }
        val previous = graph.appSettingDao.getByKey(FIXTURE_KEY)?.value
        check(previous == null || previous == id) { "Fixture is $previous, not $id. Clear the benchmark package only." }
        val password = PASSWORD.toCharArray()
        val result = try {
            graph.onboardingRepository.finish(
                OnboardingDraft(
                    companyName = STORE, state = "Odisha", stateCode = "21", invoicePrefix = "BNCH",
                    shopType = ShopType.MIXED, adminDisplayName = "Bench Owner",
                    adminUsername = USERNAME, adminEmail = "bench@example.invalid",
                ),
                password,
            )
        } finally {
            password.fill('\u0000')
        }
        val account = result as? FinishOnboardingResult.Success
            ?: error("Fixture onboarding failed: $result")
        val companyId = account.companyId
        check(graph.localUserDao.getById(account.userId)?.username == USERNAME) { "Not a benchmark admin" }
        val categoryId = checkNotNull(graph.categoryDao.getLiveBySlug(companyId, CategoryDefinitions.UNCATEGORIZED_SLUG)).id
        val anchorMs = anchor.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        if (previous == null) {
            db.withTransaction {
                check(db.stockItemDao().countLiveByCompany(companyId) == 0)
                check(db.stockMovementDao().countLiveByCompany(companyId) == 0)
                check(db.purchaseOrderDao().countLiveByCompany(companyId) == 0)
                check(db.invoiceDao().countLiveByCompany(companyId) == 0)
                seed(db, companyId, account.userId, categoryId, anchorMs, anchor)
                validate(graph, db, companyId, anchor)
                graph.appSettingDao.put(AppSettingEntity(key = FIXTURE_KEY, value = id, updatedAt = anchorMs))
            }
        } else {
            validate(graph, db, companyId, anchor)
        }
        if (this == POPULATED) {
            val pattern = "%v-0042%"
            check(db.invoiceDao().listForListQuery(companyId, pattern, null).single().invoiceNo == invoiceNo(42))
            val query = com.shoppi.database.dao.InvoiceDao.LIST_SQL
                .replace(":companyId", "?1").replace(":status", "?2").replace(":pattern", "?3")
            for (filter in listOf(null, pattern)) {
                db.openHelper.readableDatabase.query(
                    androidx.sqlite.db.SimpleSQLiteQuery("EXPLAIN QUERY PLAN $query", arrayOf(companyId, null, filter)),
                ).use { cursor ->
                    check(cursor.count > 0)
                    while (cursor.moveToNext()) {
                        android.util.Log.i("ShoppiPlan", "filtered=${filter != null} ${cursor.getString(3)}")
                    }
                }
            }
        }
        val busySku = db.stockMovementDao().observeByItem(companyId, "bench-item-0001").first()
        check(busySku.count { it.movementType == "sale" } == busySales) { "Busy SKU history drifted" }
        val counts = "$itemCount items | $movementCount movements | $orderCount orders" +
            if (invoiceCount > 0) " | $invoiceCount invoices" else ""
        return "$id | $counts"
    }

    private suspend fun validate(graph: AppGraph, db: ShoppiDatabase, companyId: String, anchor: LocalDate) {
        check(db.stockItemDao().countLiveByCompany(companyId) == itemCount) { "Catalog count drifted" }
        check(db.stockMovementDao().countLiveByCompany(companyId) == movementCount) { "Movement count drifted" }
        check(db.purchaseOrderDao().countLiveByCompany(companyId) == orderCount) { "Order count drifted" }
        check(db.invoiceDao().countLiveByCompany(companyId) == invoiceCount) { "Invoice count drifted" }
        if (invoiceCount > 0) validateInvoices(db, companyId, anchor)
        check(db.stockMovementDao().countStockDriftByCompany(companyId) == 0) { "Fixture ledger and stock disagree" }
        val company = checkNotNull(graph.companyDao.getFirstLiveCompany())
        documents().forEach { (index, expectedPages, rows) ->
            val order = checkNotNull(graph.purchaseOrderRepository.orderDetail(companyId, orderId(index)))
            check(order.items.size == rows) { "${order.poNumber}: expected $rows lines" }
            val document = purchaseOrderDocument(order, company, generatedDisplay = "Benchmark fixture")
            val actual = PurchaseOrderLayoutPlan.compute(document).pages.size
            check(actual == expectedPages) { "${order.poNumber}: expected $expectedPages pages, got $actual" }
        }
    }

    // Runs on seed and on reuse, so drift and the one-time startup voucher
    // backfill (which only sets voucher_id/row_version) are both caught/tolerated:
    // voucher_id and row_version are deliberately not asserted here.
    private suspend fun validateInvoices(db: ShoppiDatabase, companyId: String, anchor: LocalDate) {
        val dao = db.invoiceDao()
        val company = checkNotNull(db.companyDao().getById(companyId))
        val all = dao.listForListQuery(companyId, null, null)
        check(all.map { it.id } == (invoiceCount downTo 1).map { invoiceId(it) }) { "Invoice list order drifted" }
        check(all.map { it.idempotencyKey }.toSet().size == invoiceCount) { "Invoice idempotency keys not unique" }
        all.forEach { invoice ->
            val n = invoice.id.substringAfterLast('-').toInt()
            check(invoice.invoiceNo == invoiceNo(n)) { "${invoice.id}: invoice number drifted" }
            check(invoice.invoiceDate == invoiceDateFor(anchor, n).toString()) { "${invoice.invoiceNo}: date drifted" }
            check(invoice.buyerName == CUSTOMER_NAME) { "${invoice.invoiceNo}: buyer drifted" }
            check(invoice.buyerNameKey == partyNameKey(CUSTOMER_NAME)) { "${invoice.invoiceNo}: buyer key drifted" }
            check(invoice.buyerContact == null && invoice.buyerAddress == null && invoice.buyerGstin == null) {
                "${invoice.invoiceNo}: buyer snapshot drifted"
            }
            check(invoice.buyerState == "Odisha" && invoice.buyerStateCode == "21") {
                "${invoice.invoiceNo}: buyer state drifted"
            }
            check(invoice.placeOfSupply == "Odisha" && invoice.placeOfSupplyCode == "21") {
                "${invoice.invoiceNo}: place of supply drifted"
            }
            check(invoice.partyId == "bench-customer") { "${invoice.invoiceNo}: party link drifted" }
            check(invoice.paymentTerms == INVOICE_PAYMENT_TERMS) { "${invoice.invoiceNo}: payment terms drifted" }
            check(invoice.source == "app" && invoice.deletedAt == null) { "${invoice.invoiceNo}: source/state drifted" }
            check(invoice.sellerName == company.name && invoice.sellerGstin == company.gstin &&
                invoice.sellerAddressLine1 == company.addressLine1 &&
                invoice.sellerAddressLine2 == company.addressLine2 && invoice.sellerCity == company.city &&
                invoice.sellerState == company.state && invoice.sellerStateCode == company.stateCode &&
                invoice.sellerPincode == company.pincode && invoice.sellerPhone == company.phone &&
                invoice.sellerEmail == company.email && invoice.sellerBankName == company.bankName &&
                invoice.sellerBankAccountHolder == company.bankAccountHolder &&
                invoice.sellerBankAccountNumber == company.bankAccountNumber &&
                invoice.sellerBankBranch == company.bankBranch && invoice.sellerBankIfsc == company.bankIfsc) {
                "${invoice.invoiceNo}: seller snapshot drifted"
            }
            check(invoice.taxableSubtotalPaise == COST_PAISE && invoice.cgstTotalPaise == INVOICE_CGST_PAISE &&
                invoice.sgstTotalPaise == INVOICE_CGST_PAISE && invoice.igstTotalPaise == 0L &&
                invoice.roundOffPaise == 0L && invoice.grandTotalPaise == INVOICE_GRAND_PAISE) {
                "${invoice.invoiceNo}: totals drifted"
            }
            check(invoice.grandTotalPaise == invoice.taxableSubtotalPaise + invoice.cgstTotalPaise +
                invoice.sgstTotalPaise + invoice.igstTotalPaise + invoice.roundOffPaise) {
                "${invoice.invoiceNo}: totals do not add up"
            }
            check(invoice.amountPaidPaise == invoice.grandTotalPaise) { "${invoice.invoiceNo}: not fully paid" }
            check(invoice.idempotencyKey == invoiceKey(n)) { "${invoice.invoiceNo}: idempotency key drifted" }
            check(invoice.payloadFingerprint == invoiceFingerprint(n)) { "${invoice.invoiceNo}: fingerprint drifted" }
        }
        // Derived-status filter (SQL CASE over amount_paid vs grand_total): all paid.
        check(dao.listForListQuery(companyId, null, "PAID").map { it.id } == all.map { it.id }) {
            "Paid invoice filter drifted"
        }
        check(dao.listForListQuery(companyId, null, "PARTIAL").isEmpty()) { "Unexpected partial invoices" }
        check(dao.listForListQuery(companyId, null, "UNPAID").isEmpty()) { "Unexpected unpaid invoices" }
        check(dao.listForListQuery(companyId, "%binv-1000%", null).map { it.invoiceNo } == listOf("BINV-1000")) {
            "Invoice-number search drifted"
        }
        check(dao.listForListQuery(companyId, "%bench customer%", null).size == invoiceCount) {
            "Buyer search drifted"
        }
        // The list has no date-range picker; invoice_date substring search is the
        // only date narrowing (DAO matches invoice_date as text, web search_text parity).
        val newestDay = dao.listForListQuery(companyId, "%${invoiceDateFor(anchor, invoiceCount)}%", null)
        check(newestDay.size == INVOICES_PER_DAY && newestDay.first().invoiceNo == "BINV-1000") {
            "Newest-day date search drifted"
        }
        check(dao.listForListQuery(companyId, "%${invoiceDateFor(anchor, 1)}%", null).size == INVOICES_PER_DAY) {
            "Oldest-day date search drifted"
        }
    }

    private suspend fun seed(
        db: ShoppiDatabase, companyId: String, userId: String, categoryId: String, anchor: Long, anchorDate: LocalDate,
    ) {
        val openingAt = anchor - 21 * DAY_MS
        db.partyDao().insert(party(companyId, SUPPLIER_NAME, "supplier", openingAt))
        db.partyDao().insert(party(companyId, CUSTOMER_NAME, "customer", openingAt))
        val sales = movementCount - itemCount
        val byItem = IntArray(itemCount)
        repeat(sales) { byItem[soldItem(it)]++ }
        val items = List(itemCount) { i -> item(companyId, categoryId, i, openingAt) }
        items.forEachIndexed { i, item ->
            db.stockItemDao().insert(item)
            db.stockMovementDao().insert(
                movement(companyId, userId, i, item.id, "opening", item.currentStockMilli + byItem[i] * UNIT_MILLI, openingAt),
            )
        }
        repeat(sales) { i ->
            val at = anchor - 20 * DAY_MS + (20 * DAY_MS) * i / sales
            db.stockMovementDao().insert(
                movement(companyId, userId, itemCount + i, items[soldItem(i)].id, "sale", -UNIT_MILLI, at),
            )
        }
        val docs = documents().associateBy { it.first }
        repeat(orderCount) { i ->
            val doc = docs[i]
            val orderId = orderId(i)
            val at = anchor - (i + 1) * 60_000L
            val rows = doc?.third ?: 1
            db.purchaseOrderDao().insert(
                PurchaseOrderEntity(
                    id = orderId, companyId = companyId,
                    poNumber = if (doc == null) "BPO-${format(i + 1)}" else "BPO-DOC-${doc.second}",
                    idempotencyKey = null, supplierId = "bench-supplier", supplierName = SUPPLIER_NAME,
                    status = PurchaseOrderStatus.SUBMITTED.wireValue, expectedDeliveryDate = null, notes = null,
                    totalCostPaise = COST_PAISE * rows, receivedAt = null, cancelledAt = null,
                    createdAt = at, updatedAt = at, rowVersion = 1, deletedAt = null,
                ),
            )
            (0 until rows).chunked(250).forEach { indices ->
                db.purchaseOrderItemDao().insertAll(indices.map { line ->
                    val item = items[(i + line) % items.size]
                    PurchaseOrderItemEntity(
                        id = "$orderId-line-$line", companyId = companyId, purchaseOrderId = orderId,
                        itemId = item.id, itemName = item.name, sku = item.sku, modelNo = item.modelNo,
                        quantityOrderedMilli = UNIT_MILLI, quantityReceivedMilli = 0,
                        unitCostPaise = COST_PAISE, lineTotalPaise = COST_PAISE, removedAt = null,
                        createdAt = at, updatedAt = at, rowVersion = 1, deletedAt = null,
                    )
                })
            }
        }
        if (invoiceCount > 0) {
            // Header-only synthetic invoices for the list journey (no lines, serials,
            // vouchers or stock effects): seller snapshot copied from the company row
            // exactly as InvoiceRepository does at save, buyer snapshot mirrors the
            // seeded customer party. voucherId stays null, so the one-time startup
            // voucher backfill adopts these rows on first app launch (untraced setup);
            // see validateInvoices for what is deliberately not asserted.
            val company = checkNotNull(db.companyDao().getById(companyId))
            repeat(invoiceCount) { index ->
                val n = index + 1
                val date = invoiceDateFor(anchorDate, n)
                val at = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() +
                    (n - 1) % INVOICES_PER_DAY * 60_000L
                db.invoiceDao().insert(
                    InvoiceEntity(
                        id = invoiceId(n), companyId = companyId,
                        invoiceNo = invoiceNo(n), invoiceDate = date.toString(),
                        buyerName = CUSTOMER_NAME, buyerNameKey = partyNameKey(CUSTOMER_NAME),
                        buyerContact = null, buyerAddress = null, buyerGstin = null,
                        buyerState = "Odisha", buyerStateCode = "21",
                        placeOfSupply = "Odisha", placeOfSupplyCode = "21",
                        paymentTerms = INVOICE_PAYMENT_TERMS,
                        taxableSubtotalPaise = COST_PAISE, cgstTotalPaise = INVOICE_CGST_PAISE,
                        sgstTotalPaise = INVOICE_CGST_PAISE, igstTotalPaise = 0,
                        grandTotalPaise = INVOICE_GRAND_PAISE, roundOffPaise = 0,
                        amountPaidPaise = INVOICE_GRAND_PAISE, partyId = "bench-customer",
                        sellerName = company.name, sellerGstin = company.gstin,
                        sellerAddressLine1 = company.addressLine1, sellerAddressLine2 = company.addressLine2,
                        sellerCity = company.city, sellerState = company.state,
                        sellerStateCode = company.stateCode, sellerPincode = company.pincode,
                        sellerPhone = company.phone, sellerEmail = company.email,
                        sellerBankName = company.bankName,
                        sellerBankAccountHolder = company.bankAccountHolder,
                        sellerBankAccountNumber = company.bankAccountNumber,
                        sellerBankBranch = company.bankBranch, sellerBankIfsc = company.bankIfsc,
                        voucherId = null, idempotencyKey = invoiceKey(n),
                        payloadFingerprint = invoiceFingerprint(n), source = "app",
                        createdAt = at, updatedAt = at, rowVersion = 1, deletedAt = null,
                    ),
                )
            }
        }
    }

    private fun invoiceDateFor(anchor: LocalDate, n: Int): LocalDate =
        anchor.minusDays(((invoiceCount - n) / INVOICES_PER_DAY).toLong())

    private fun soldItem(saleIndex: Int): Int {
        // Spread the busy SKU across the measurement window, not just over its first days.
        val busyEvery = 12
        return if (saleIndex % busyEvery == 0 && saleIndex / busyEvery < busySales) 0
        else 1 + saleIndex % (itemCount - 1)
    }

    // Fixed row counts, not chosen dynamically from the planner: before/after must use the same input.
    // Document orders are the three newest orders. Page count is verified through the real planner.
    private fun documents() = if (this == BASELINE || this == POPULATED || this == ANALYTICS_OFF) listOf(Triple(0, 1, 1), Triple(1, 20, 820), Triple(2, 100, 4_270))
    else emptyList()
}

private fun format(i: Int) = i.toString().padStart(4, '0')
private fun orderId(i: Int) = "bench-po-${format(i + 1)}"
private fun invoiceId(n: Int) = "bench-invoice-${format(n)}"
private fun invoiceNo(n: Int) = "BINV-${format(n)}"
private fun invoiceKey(n: Int) = "bench-invoice-key-${format(n)}"
private fun invoiceFingerprint(n: Int) = "bench-invoice-fingerprint-${format(n)}"

private fun item(companyId: String, categoryId: String, i: Int, at: Long): StockItemEntity {
    val suffix = format(i + 1)
    val name = "Bench TV $suffix"
    return StockItemEntity(
        id = "bench-item-$suffix", companyId = companyId, sku = "BSKU-$suffix",
        barcode = "SHOPPI$suffix", barcodeKey = "shoppi$suffix", name = name, brand = "Bench",
        modelNo = "BMODEL-$suffix", categoryId = categoryId, sourceName = name, hsnSac = null,
        gstRateBp = 0, unit = "pcs", currentStockMilli = if (i % 5 == 0) 2_000 else 12_000,
        reorderPointMilli = 4_000, costPricePaise = COST_PAISE, sellingPricePaise = 15_000,
        supplierId = "bench-supplier", status = "active", isStockTracked = true, attributesJson = "{}",
        presetKey = null, modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
        createdAt = at, updatedAt = at, rowVersion = 1, deletedAt = null,
    )
}

private fun movement(companyId: String, userId: String, i: Int, itemId: String, type: String, delta: Long, at: Long) =
    StockMovementEntity(
        id = "bench-movement-$i", companyId = companyId, itemId = itemId, movementType = type,
        quantityDeltaMilli = delta, referenceType = null, referenceId = null, referenceNo = null,
        notes = null, performedBy = userId, createdAt = at, updatedAt = at, rowVersion = 1, deletedAt = null,
    )

private fun party(companyId: String, name: String, type: String, at: Long): PartyEntity {
    val supplier = type == "supplier"
    return PartyEntity(
        id = "bench-$type", companyId = companyId, name = name, nameKey = "bench $type", partyType = type,
        parentGroup = if (supplier) "Sundry Creditors" else "Sundry Debtors", balanceType = if (supplier) "Cr" else "Dr",
        phone = null, phoneNormalized = null, email = null, address = null, city = null,
        state = "Odisha", stateCode = "21", gstin = null, openingBalancePaise = 0,
        openingBalanceDate = null, openingBalanceNote = null, currentBalancePaise = 0,
        contactPerson = null, notes = null, leadTimeDays = if (supplier) 5 else null,
        paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = at, updatedAt = at, rowVersion = 1, deletedAt = null,
    )
}
