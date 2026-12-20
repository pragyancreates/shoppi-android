package com.shoppi.feature.purchaseorders.document

import com.shoppi.database.entity.CompanyEntity
import com.shoppi.model.Quantity
import com.shoppi.model.document.packAddressRows
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.formatPurchaseOrderAmount
import com.shoppi.model.purchase.formatPurchaseOrderDate
import com.shoppi.model.purchase.formatPurchaseOrderDateMillis
import com.shoppi.model.purchase.label

/**
 * One printable PO line, fully labelled by the builder (M16 Task 11;
 * web `POPrintView.tsx` A4 branch :118-130): [skuOrModel] is
 * `sku ?: modelNo ?: "—"` (:121), [quantityOrderedDisplay] is the
 * trimmed-milli quantity (`Quantity.formatTrimmed()`), and the money
 * cells are the stored paise formatted via
 * [formatPurchaseOrderAmount] (`purchase-order-display.ts:16-19`
 * parity) — the layout plan wrap-counts these exact strings.
 */
data class POPrintLine(
    val itemName: String,
    val skuOrModel: String,
    val quantityOrderedDisplay: String,
    val unitCostDisplay: String,
    val lineTotalDisplay: String,
)

/**
 * The whole printable purchase order (M12-M15 document-stack
 * precedent, spec Dv12), built once so the Compose preview sheet and
 * the PdfDocument renderer (Task 12) draw identical content at
 * identical metrics.
 *
 * Company meta mirrors `DaybookDocument`: trimmed name, packed
 * address rows (at most two, state text riding inside the packed
 * rows per the daybook VM mapping — see [purchaseOrderDocument]),
 * GSTIN/phone/state trimmed-or-null. [companyState] is carried for
 * the renderers; the meta block does not draw it a second time
 * (the packed rows already contain it), so the layout plan counts
 * the packed rows only.
 *
 * Field parity with web A4 print (`POPrintView.tsx:78-155`):
 * [poNumber], `Status: {label}`, [supplierName], [createdDisplay],
 * [expectedDisplay] (null when no expected date — the block is
 * absent, web :99-103), the lines table, [totalDisplay] from the
 * stored [totalCostPaise] verbatim (never re-summed, web
 * `purchaseOrder.totalCost` :138), [notes] (null when absent, web
 * :144), and the footer generated string [generatedDisplay]
 * (web :152 pattern `MMM d, yyyy h:mm a`, produced by the caller/VM
 * clock in Task 12 so JVM tests pin it deterministically).
 * Received quantities and receipts are not in the document (web
 * print parity; the detail sheet carries them).
 */
data class PurchaseOrderDocument(
    val companyName: String,
    val companyAddressRows: List<String>,
    val companyGstin: String?,
    val companyPhone: String?,
    val companyState: String?,
    val poNumber: String,
    val statusLabel: String,
    val supplierName: String,
    val createdDisplay: String,
    val expectedDisplay: String?,
    val lines: List<POPrintLine>,
    val totalCostPaise: Long,
    val totalDisplay: String,
    val notes: String?,
    val generatedDisplay: String,
)

/** Trimmed-or-null (M13 `ReceiptDocumentBuilder` / M15 daybook precedent). */
private fun String?.cleaned(): String? = this?.trim()?.ifEmpty { null }

/**
 * Builds the printable [PurchaseOrderDocument] from the Task 5
 * detail read plus the live company row (daybook/invoice builder
 * precedent):
 *
 * - Company: name trimmed; address lines are
 *   line1/line2/city/state/pincode trimmed with blanks dropped (the
 *   daybook VM mapping, `DaybookDocumentViewModel.kt:92-95`), then
 *   packed with the shared `:core:model` [packAddressRows]
 *   (`DocumentFormat.kt:12`, port of web `document-format.ts`
 *   `packAddressRows`) — the helper already lives in `:core:model`,
 *   so it is reused, not copied (daybook `DaybookDocument.kt:92-94`
 *   precedent); GSTIN/phone/state trimmed-or-null.
 * - Dates: Created from epoch millis via
 *   [formatPurchaseOrderDateMillis] (local zone); Expected date-only
 *   via [formatPurchaseOrderDate], `null` when absent so the block
 *   is absent in the document (web :99-103).
 * - Lines: [POPrintLine.skuOrModel] = `line.sku ?: line.modelNo ?:
 *   "—"` (web :121); quantity = `Quantity(orderedMilli)
 *   .formatTrimmed()`; money via [formatPurchaseOrderAmount] on the
 *   stored paise (unit cost and line total verbatim per line).
 * - Total: the stored header [PurchaseOrder.totalCostPaise]
 *   verbatim (spec Dv12) — never re-summed from the lines.
 * - Status label via the model [label] (web
 *   `PURCHASE_ORDER_STATUS_LABEL`, `purchase-order-display.ts:4-8`);
 *   notes passed through (repository trims on write); supplier /
 *   PO number are the stored snapshots.
 * - [generatedDisplay] is taken verbatim from the caller (Task 12's
 *   VM owns the clock; web :152 `MMM d, yyyy h:mm a` local pattern).
 */
fun purchaseOrderDocument(
    detail: PurchaseOrder,
    company: CompanyEntity,
    generatedDisplay: String,
): PurchaseOrderDocument = PurchaseOrderDocument(
    companyName = company.name.trim(),
    companyAddressRows = packAddressRows(
        listOfNotNull(
            company.addressLine1, company.addressLine2,
            company.city, company.state, company.pincode,
        ).map { it.trim() }.filter { it.isNotEmpty() },
    ),
    companyGstin = company.gstin.cleaned(),
    companyPhone = company.phone.cleaned(),
    companyState = company.state.cleaned(),
    poNumber = detail.poNumber,
    statusLabel = detail.status.label,
    supplierName = detail.supplierName,
    createdDisplay = formatPurchaseOrderDateMillis(detail.createdAtMillis),
    expectedDisplay = detail.expectedDeliveryDateIso?.trim()?.ifEmpty { null }
        ?.let { formatPurchaseOrderDate(it) },
    lines = detail.items.map { line ->
        POPrintLine(
            itemName = line.itemName,
            skuOrModel = line.sku ?: line.modelNo ?: "—",
            quantityOrderedDisplay = Quantity(line.quantityOrderedMilli).formatTrimmed(),
            unitCostDisplay = formatPurchaseOrderAmount(line.unitCostPaise),
            lineTotalDisplay = formatPurchaseOrderAmount(line.lineTotalPaise),
        )
    },
    totalCostPaise = detail.totalCostPaise,
    totalDisplay = formatPurchaseOrderAmount(detail.totalCostPaise),
    notes = detail.notes,
    generatedDisplay = generatedDisplay,
)
