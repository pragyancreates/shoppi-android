package com.shoppi.data.search

import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.InvoiceDao
import com.shoppi.database.dao.PartyDao
import com.shoppi.database.dao.PurchaseOrderDao
import com.shoppi.database.dao.StockItemDao
import com.shoppi.model.dashboard.SearchCustomerResult
import com.shoppi.model.dashboard.SearchInvoiceResult
import com.shoppi.model.dashboard.SearchItemResult
import com.shoppi.model.dashboard.SearchPoResult
import com.shoppi.model.dashboard.SearchSupplierResult
import java.util.Locale

/** Per-section result cap for global search (spec 5.9: palette items cap = 8). */
const val GLOBAL_SEARCH_SECTION_LIMIT = 8

/**
 * Shared caller-escaped LIKE pattern (M18 Task 7): lowercase-
 * trimmed query, escape backslash/%/_, wrapped in %...% for
 * substring matching under `LIKE :pattern ESCAPE '\'`.
 * Mirrors the shipped InvoiceRepository.searchPattern /
 * DaybookRepository.searchPattern / receiptSearchPattern bodies
 * exactly; those callers keep their private nullable forms
 * (blank -> null) untouched, this shared form always returns a
 * wrapped pattern and the repository guards blank queries before
 * calling.
 */
internal fun likeContainsPattern(query: String): String {
    val q = query.trim().lowercase(Locale.ROOT)
    val escaped = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
    return "%$escaped%"
}

/**
 * Global search reads (M18 spec 5.9, Dv5: per-section escaped
 * LIKE, no FTS). Each search is company-scoped, LIMIT-capped at
 * [GLOBAL_SEARCH_SECTION_LIMIT], and returns empty for a blank
 * query (the ViewModel shows pages/actions only then and never
 * calls in anyway - the guard keeps direct callers honest).
 *
 * Matching:
 * - Items: name / sku / barcode / model over non-archived,
 *   non-tombstoned rows (Dv6: barcode+model here, unlike the
 *   catalog list haystack).
 * - Customers/suppliers: name / phone / phone_normalized over
 *   live parties of the one type. The shipped directory search
 *   ranks in memory over getLiveByCompany (PartyRepository);
 *   global search needs only the top-8 projection, so it uses
 *   one SQL LIKE query per type instead of the debt-ranked
 *   directory pipeline.
 * - Invoices: invoice number OR current party name (LEFT JOIN
 *   parties on party_id, falling back to the buyer_name
 *   snapshot for unlinked invoices).
 * - Purchase orders: PO number OR supplier name (LEFT JOIN
 *   parties on supplier_id, falling back to the supplier_name
 *   snapshot).
 */
interface GlobalSearchRepository {

    suspend fun searchItems(companyId: String, query: String): List<SearchItemResult>

    suspend fun searchCustomers(companyId: String, query: String): List<SearchCustomerResult>

    suspend fun searchInvoices(companyId: String, query: String): List<SearchInvoiceResult>

    suspend fun searchSuppliers(companyId: String, query: String): List<SearchSupplierResult>

    suspend fun searchPurchaseOrders(companyId: String, query: String): List<SearchPoResult>
}

class DefaultGlobalSearchRepository(
    database: ShoppiDatabase,
) : GlobalSearchRepository {

    private val stockItemDao: StockItemDao = database.stockItemDao()
    private val partyDao: PartyDao = database.partyDao()
    private val invoiceDao: InvoiceDao = database.invoiceDao()
    private val purchaseOrderDao: PurchaseOrderDao = database.purchaseOrderDao()

    override suspend fun searchItems(
        companyId: String,
        query: String,
    ): List<SearchItemResult> {
        if (query.isBlank()) return emptyList()
        return stockItemDao.searchForGlobalSearch(
            companyId = companyId,
            pattern = likeContainsPattern(query),
            limit = GLOBAL_SEARCH_SECTION_LIMIT,
        ).map { item ->
            SearchItemResult(id = item.id, name = item.name, sku = item.sku)
        }
    }

    override suspend fun searchCustomers(
        companyId: String,
        query: String,
    ): List<SearchCustomerResult> {
        if (query.isBlank()) return emptyList()
        return partyDao.searchForGlobalSearch(
            companyId = companyId,
            partyType = TYPE_CUSTOMER,
            pattern = likeContainsPattern(query),
            limit = GLOBAL_SEARCH_SECTION_LIMIT,
        ).map { party ->
            SearchCustomerResult(id = party.id, name = party.name, phone = party.phone)
        }
    }

    override suspend fun searchSuppliers(
        companyId: String,
        query: String,
    ): List<SearchSupplierResult> {
        if (query.isBlank()) return emptyList()
        return partyDao.searchForGlobalSearch(
            companyId = companyId,
            partyType = TYPE_SUPPLIER,
            pattern = likeContainsPattern(query),
            limit = GLOBAL_SEARCH_SECTION_LIMIT,
        ).map { party ->
            SearchSupplierResult(id = party.id, name = party.name, phone = party.phone)
        }
    }

    override suspend fun searchInvoices(
        companyId: String,
        query: String,
    ): List<SearchInvoiceResult> {
        if (query.isBlank()) return emptyList()
        return invoiceDao.searchForGlobalSearch(
            companyId = companyId,
            pattern = likeContainsPattern(query),
            limit = GLOBAL_SEARCH_SECTION_LIMIT,
        ).map { row ->
            SearchInvoiceResult(id = row.id, number = row.invoiceNo, partyName = row.partyName)
        }
    }

    override suspend fun searchPurchaseOrders(
        companyId: String,
        query: String,
    ): List<SearchPoResult> {
        if (query.isBlank()) return emptyList()
        return purchaseOrderDao.searchForGlobalSearch(
            companyId = companyId,
            pattern = likeContainsPattern(query),
            limit = GLOBAL_SEARCH_SECTION_LIMIT,
        ).map { row ->
            SearchPoResult(id = row.id, poNumber = row.poNumber, supplierName = row.supplierName)
        }
    }

    private companion object {
        const val TYPE_CUSTOMER = "customer"
        const val TYPE_SUPPLIER = "supplier"
    }
}