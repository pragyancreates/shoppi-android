package com.shoppi.data.cloud

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Synthetic-only fixture builders shared by the M22 T4 JVM suites. No real store data. */
internal object FinancialFixtures {
    const val COMPANY_ID = "company-1"
    const val NOW = 1_800_000_000_000L
    const val TS = "2026-12-16T10:00:00Z"

    fun company(prefix: String = "INV") = CloudCompanyDto(
        id = COMPANY_ID,
        name = "Synthetic Store",
        gstin = "SYNGST1",
        state = "Assam",
        stateCode = "18",
        address = "1 Synthetic St",
        invoicePrefix = prefix,
        onboardingCompletedAt = TS,
        createdAt = TS,
        updatedAt = TS,
    )

    fun signingProfile() = CloudProfileDto(
        id = "user-signing",
        companyId = COMPANY_ID,
        username = "owner",
        email = "owner@example.invalid",
        role = "admin",
        createdAt = TS,
    )

    fun category() = CloudCategoryDto(id = "cat-1", companyId = COMPANY_ID, name = "Synthetic", slug = "synthetic")

    fun party(
        id: String = "cust-1",
        type: String = "customer",
        name: String = "Synthetic Customer",
        openingBalance: String? = null,
        phone: String? = "9876543210",
    ) = CloudPartyDto(
        id = id,
        companyId = COMPANY_ID,
        name = name,
        partyType = type,
        phone = phone,
        openingBalance = openingBalance,
        createdAt = TS,
    )

    fun item(id: String = "item-1", stock: String = "12.500") = CloudItemDto(
        id = id,
        companyId = COMPANY_ID,
        name = "Synthetic Item",
        sku = "SKU-$id",
        categoryId = "cat-1",
        currentStock = stock,
        createdAt = TS,
    )

    fun payload(
        source: String? = "app",
        paymentMode: String? = null,
        note: String? = null,
    ): JsonObject = buildJsonObject {
        if (source != null) put("source", JsonPrimitive(source))
        if (paymentMode != null) put("payment_mode", JsonPrimitive(paymentMode))
        if (note != null) put("note", JsonPrimitive(note))
        put("allocations", buildJsonObject { })
    }

    fun download(
        companyDto: CloudCompanyDto = company(),
        parties: List<CloudPartyDto> = listOf(party()),
        items: List<CloudItemDto> = listOf(item()),
        invoices: List<CloudInvoiceDto> = emptyList(),
        invoiceItems: List<CloudInvoiceItemDto> = emptyList(),
        serials: List<CloudInvoiceSerialDto> = emptyList(),
        vouchers: List<CloudVoucherDto> = emptyList(),
        allocations: List<CloudReceiptAllocationDto> = emptyList(),
        purchaseOrders: List<CloudPurchaseOrderDto> = emptyList(),
        purchaseOrderItems: List<CloudPurchaseOrderItemDto> = emptyList(),
        purchaseOrderReceipts: List<CloudPurchaseOrderReceiptDto> = emptyList(),
        purchaseOrderReceiptItems: List<CloudPurchaseOrderReceiptItemDto> = emptyList(),
        movements: List<CloudStockMovementDto> = emptyList(),
    ) = CloudDownload(
        company = companyDto,
        profiles = listOf(signingProfile()),
        categories = listOf(category()),
        companyPresets = emptyList(),
        customPresets = emptyList(),
        parties = parties,
        items = items,
        counts = CloudCounts(0, 0, 0, 0, 0, 0),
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
    )

    fun mapMasterAndFinancial(bundle: CloudDownload): Pair<MappedMasterData, MappedFinancialData> {
        val master = CloudImportMapper.mapMaster(
            download = bundle,
            signingAuthUserId = "user-signing",
            signingPasswordHash = "signing-hash",
            randomUserPasswordHash = { "random-hash" },
            nowMillis = NOW,
        )
        val financial = CloudImportMapper.mapFinancial(bundle, master, NOW)
        return master to financial
    }
}
