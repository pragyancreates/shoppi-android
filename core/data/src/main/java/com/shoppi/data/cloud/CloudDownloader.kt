package com.shoppi.data.cloud

import kotlinx.serialization.KSerializer

/** Exact detection counts (spec §6.4); `company_presets` deliberately absent (T1 incident 3). */
data class CloudCounts(
    val items: Int,
    val parties: Int,
    val invoices: Int,
    val vouchers: Int,
    val purchaseOrders: Int,
    val movements: Int,
) {
    val isEmpty: Boolean
        get() = items == 0 && parties == 0 && invoices == 0 && vouchers == 0 &&
            purchaseOrders == 0 && movements == 0
}

/** One paged-fetch progress event; `total` is null until an exact count is known. */
data class CloudDownloadProgress(
    val entityKind: String,
    val downloaded: Int,
    val total: Int?,
)

/** Everything downloaded before the import transaction starts (spec §6.6). */
data class CloudDownload(
    val company: CloudCompanyDto,
    val profiles: List<CloudProfileDto>,
    val categories: List<CloudCategoryDto>,
    val companyPresets: List<CloudCompanyPresetDto>,
    val customPresets: List<CloudCustomPresetDto>,
    val parties: List<CloudPartyDto>,
    val items: List<CloudItemDto>,
    val counts: CloudCounts,
    // Task 4 financial bundles. Defaults keep Task 3 test constructors unchanged.
    val invoices: List<CloudInvoiceDto> = emptyList(),
    val invoiceItems: List<CloudInvoiceItemDto> = emptyList(),
    val serials: List<CloudInvoiceSerialDto> = emptyList(),
    val vouchers: List<CloudVoucherDto> = emptyList(),
    val allocations: List<CloudReceiptAllocationDto> = emptyList(),
    val purchaseOrders: List<CloudPurchaseOrderDto> = emptyList(),
    val purchaseOrderItems: List<CloudPurchaseOrderItemDto> = emptyList(),
    val purchaseOrderReceipts: List<CloudPurchaseOrderReceiptDto> = emptyList(),
    val purchaseOrderReceiptItems: List<CloudPurchaseOrderReceiptItemDto> = emptyList(),
    val movements: List<CloudStockMovementDto> = emptyList(),
    /**
     * Wave #5 cursor provenance: maxChangeSeq captured BEFORE any paging began.
     * Bootstrap/repair set the cursor to THIS captured head (changes committed
     * during the download are re-delivered by the next delta), never to a
     * post-download head.
     */
    val capturedHeadSeq: Long? = null,
)

/**
 * Owns the 1000-row paging loop (web `fetchAllRows` parity, `src/lib/supabase.ts:48-74`)
 * and the accumulation of DTO lists. Ranges are inclusive and contiguous and
 * termination is **short-page only**: a full page always fetches one more, so
 * rows added between count and paging can never silently truncate the store.
 * The exact count is used for progress display only — never as a limit (a
 * missing-count fallback of 0 must not cap the download). Task 4 extends
 * [CloudDownload] with financial DTOs.
 *
 * Per controller ruling: staged as DTO lists (spec §11 plan-decides). A
 * download failure propagates before any Room write, so nothing is imported.
 */
class CloudDownloader(private val gateway: CloudGateway) {

    suspend fun fetchCounts(companyId: String): CloudCounts = CloudCounts(
        items = gateway.fetchCount(TABLE_ITEMS, companyId),
        parties = gateway.fetchCount(TABLE_PARTIES, companyId),
        invoices = gateway.fetchCount(TABLE_INVOICES, companyId),
        vouchers = gateway.fetchCount(TABLE_VOUCHERS, companyId),
        purchaseOrders = gateway.fetchCount(TABLE_PURCHASE_ORDERS, companyId),
        movements = gateway.fetchCount(TABLE_MOVEMENTS, companyId),
    )

    suspend fun downloadMasterAndCounts(
        companyId: String,
        onProgress: (CloudDownloadProgress) -> Unit,
    ): CloudDownload {
        // Wave #5: capture the log head before downloading any row so the
        // bootstrap/repair cursor can never skip changes committed mid-download.
        val capturedHead = gateway.maxChangeSeq(companyId)
        val counts = fetchCounts(companyId)
        val companyRow = gateway.fetchCompanyById(companyId)
            ?: throw ImportMappingException("companies", companyId)
        val company = cloudJson.decodeFromJsonElement(CloudCompanyDto.serializer(), companyRow)
        onProgress(CloudDownloadProgress("companies", 1, 1))

        val profiles = paged(TABLE_PROFILES, companyId, null, CloudProfileDto.serializer(), onProgress)
        val categories = paged(TABLE_CATEGORIES, companyId, null, CloudCategoryDto.serializer(), onProgress)
        val companyPresets = paged(TABLE_COMPANY_PRESETS, companyId, null, CloudCompanyPresetDto.serializer(), onProgress)
        val customPresets = paged(TABLE_CUSTOM_PRESETS, companyId, null, CloudCustomPresetDto.serializer(), onProgress)
        val parties = paged(TABLE_PARTIES, companyId, counts.parties, CloudPartyDto.serializer(), onProgress)
        val items = paged(TABLE_ITEMS, companyId, counts.items, CloudItemDto.serializer(), onProgress)
        // Task 4: same short-page-only loop and deterministic id order for every
        // financial table (gateway orders by `id`; only company_presets differs).
        val invoices = paged(TABLE_INVOICES, companyId, counts.invoices, CloudInvoiceDto.serializer(), onProgress)
        val invoiceItems = paged(TABLE_INVOICE_ITEMS, companyId, null, CloudInvoiceItemDto.serializer(), onProgress)
        val serials = paged(TABLE_SERIALS, companyId, null, CloudInvoiceSerialDto.serializer(), onProgress)
        val vouchers = paged(TABLE_VOUCHERS, companyId, counts.vouchers, CloudVoucherDto.serializer(), onProgress)
        val allocations = paged(TABLE_ALLOCATIONS, companyId, null, CloudReceiptAllocationDto.serializer(), onProgress)
        val purchaseOrders = paged(TABLE_PURCHASE_ORDERS, companyId, counts.purchaseOrders, CloudPurchaseOrderDto.serializer(), onProgress)
        val purchaseOrderItems = paged(TABLE_PO_ITEMS, companyId, null, CloudPurchaseOrderItemDto.serializer(), onProgress)
        val purchaseOrderReceipts = paged(TABLE_PO_RECEIPTS, companyId, null, CloudPurchaseOrderReceiptDto.serializer(), onProgress)
        val purchaseOrderReceiptItems = paged(TABLE_PO_RECEIPT_ITEMS, companyId, null, CloudPurchaseOrderReceiptItemDto.serializer(), onProgress)
        val movements = paged(TABLE_MOVEMENTS, companyId, counts.movements, CloudStockMovementDto.serializer(), onProgress)

        return CloudDownload(
            company = company,
            profiles = profiles,
            categories = categories,
            companyPresets = companyPresets,
            customPresets = customPresets,
            parties = parties,
            items = items,
            counts = counts,
            invoices = invoices,
            invoiceItems = invoiceItems,
            serials = serials,
            vouchers = vouchers,
            allocations = allocations,
            purchaseOrders = purchaseOrders,
            purchaseOrderItems = purchaseOrderItems,
            purchaseOrderReceipts = purchaseOrderReceipts,
            purchaseOrderReceiptItems = purchaseOrderReceiptItems,
            movements = movements,
            capturedHeadSeq = capturedHead,
        )
    }

    private suspend fun <T> paged(
        table: String,
        companyId: String,
        total: Int?,
        serializer: KSerializer<T>,
        onProgress: (CloudDownloadProgress) -> Unit,
    ): List<T> {
        val rows = mutableListOf<T>()
        var pageIndex = 0
        while (true) {
            val from = pageIndex * PAGE_SIZE
            val page = gateway.fetchPage(table, companyId, from, from + PAGE_SIZE - 1)
            page.forEach { rows += cloudJson.decodeFromJsonElement(serializer, it) }
            onProgress(CloudDownloadProgress(table, rows.size, total))
            // Short-page-only termination (web parity). A full final page
            // triggers one trailing empty fetch — safe and never truncating.
            if (page.size < PAGE_SIZE) break
            pageIndex++
        }
        return rows
    }

    private companion object {
        const val PAGE_SIZE = 1000
        const val TABLE_PROFILES = "user_profiles"
        const val TABLE_CATEGORIES = "categories"
        const val TABLE_COMPANY_PRESETS = "company_presets"
        const val TABLE_CUSTOM_PRESETS = "company_custom_presets"
        const val TABLE_PARTIES = "parties"
        const val TABLE_ITEMS = "stock_items"
        const val TABLE_INVOICES = "invoices"
        const val TABLE_INVOICE_ITEMS = "invoice_items"
        const val TABLE_SERIALS = "invoice_item_serial_numbers"
        const val TABLE_VOUCHERS = "vouchers"
        const val TABLE_ALLOCATIONS = "receipt_allocations"
        const val TABLE_PURCHASE_ORDERS = "purchase_orders"
        const val TABLE_PO_ITEMS = "purchase_order_items"
        const val TABLE_PO_RECEIPTS = "purchase_order_receipts"
        const val TABLE_PO_RECEIPT_ITEMS = "purchase_order_receipt_items"
        const val TABLE_MOVEMENTS = "stock_movements"
    }
}
