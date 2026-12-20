package com.shoppi.model.receipt

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReceiptAllocationTest {
    private fun opening(balancePaise: Long, dateIso: String = "2026-01-01") = ReceiptDebtItem(
        kind = DebtKind.OPENING,
        invoiceId = null,
        invoiceNo = null,
        dateIso = dateIso,
        balancePaise = balancePaise,
    )

    private fun invoice(
        id: String,
        no: String,
        dateIso: String,
        balancePaise: Long,
    ) = ReceiptDebtItem(
        kind = DebtKind.INVOICE,
        invoiceId = id,
        invoiceNo = no,
        dateIso = dateIso,
        balancePaise = balancePaise,
    )

    private fun preview(
        kind: DebtKind,
        invoiceId: String?,
        invoiceNo: String?,
        amountPaise: Long,
    ) = ReceiptAllocationPreview(
        kind = kind,
        invoiceId = invoiceId,
        invoiceNo = invoiceNo,
        amountPaise = amountPaise,
    )

    @Test fun `opening-only partial payment allocates to opening`() {
        val result = allocateReceipt(listOf(opening(80_000)), 50_000)

        assertThat(result).isEqualTo(
            ReceiptAllocationResult.Allocated(
                listOf(preview(DebtKind.OPENING, null, null, 50_000)),
            ),
        )
    }

    @Test fun `opening exhausted spills to oldest invoice, opening first regardless of date`() {
        // Opening carries the latest dateIso on purpose: it is always first.
        val items = listOf(
            invoice("inv-2", "INV/2", "2026-02-01", 40_000),
            opening(30_000, dateIso = "2026-12-31"),
            invoice("inv-1", "INV/1", "2026-01-05", 50_000),
        )

        val result = allocateReceipt(items, 65_000)

        assertThat(result).isEqualTo(
            ReceiptAllocationResult.Allocated(
                listOf(
                    preview(DebtKind.OPENING, null, null, 30_000),
                    preview(DebtKind.INVOICE, "inv-1", "INV/1", 35_000),
                ),
            ),
        )
    }

    @Test fun `spans three invoices oldest-first by dateIso`() {
        val items = listOf(
            invoice("inv-mar", "INV/3", "2026-03-01", 10_000),
            invoice("inv-jan", "INV/1", "2026-01-01", 20_000),
            invoice("inv-feb", "INV/2", "2026-02-01", 30_000),
        )

        val result = allocateReceipt(items, 55_000)

        assertThat(result).isEqualTo(
            ReceiptAllocationResult.Allocated(
                listOf(
                    preview(DebtKind.INVOICE, "inv-jan", "INV/1", 20_000),
                    preview(DebtKind.INVOICE, "inv-feb", "INV/2", 30_000),
                    preview(DebtKind.INVOICE, "inv-mar", "INV/3", 5_000),
                ),
            ),
        )
    }

    @Test fun `same-date tie breaks by invoiceNo then invoiceId`() {
        val items = listOf(
            invoice("inv-b", "INV/2", "2026-01-10", 10_000),
            invoice("inv-a2", "INV/1", "2026-01-10", 10_000),
            invoice("inv-a1", "INV/1", "2026-01-10", 10_000),
        )

        val result = allocateReceipt(items, 25_000)

        assertThat(result).isEqualTo(
            ReceiptAllocationResult.Allocated(
                listOf(
                    preview(DebtKind.INVOICE, "inv-a1", "INV/1", 10_000),
                    preview(DebtKind.INVOICE, "inv-a2", "INV/1", 10_000),
                    preview(DebtKind.INVOICE, "inv-b", "INV/2", 5_000),
                ),
            ),
        )
    }

    @Test fun `zero and negative balance items are skipped and do not reduce the total`() {
        val items = listOf(
            invoice("inv-neg", "INV/1", "2026-01-01", -5_000),
            invoice("inv-zero", "INV/2", "2026-01-02", 0),
            invoice("inv-pos", "INV/3", "2026-01-03", 50_000),
        )

        val result = allocateReceipt(items, 50_000)

        assertThat(result).isEqualTo(
            ReceiptAllocationResult.Allocated(
                listOf(preview(DebtKind.INVOICE, "inv-pos", "INV/3", 50_000)),
            ),
        )
    }

    @Test fun `zero amount is InvalidAmount even with no debt`() {
        assertThat(allocateReceipt(listOf(opening(80_000)), 0))
            .isEqualTo(ReceiptAllocationResult.InvalidAmount)
        assertThat(allocateReceipt(emptyList(), 0))
            .isEqualTo(ReceiptAllocationResult.InvalidAmount)
    }

    @Test fun `negative amount is InvalidAmount`() {
        assertThat(allocateReceipt(listOf(opening(80_000)), -1))
            .isEqualTo(ReceiptAllocationResult.InvalidAmount)
    }

    @Test fun `empty items with positive amount is ExceedsDebt zero`() {
        assertThat(allocateReceipt(emptyList(), 1))
            .isEqualTo(ReceiptAllocationResult.ExceedsDebt(0))
    }

    @Test fun `amount one paise over the total is ExceedsDebt carrying the total`() {
        val items = listOf(
            opening(30_000),
            invoice("inv-1", "INV/1", "2026-01-05", 50_000),
        )

        assertThat(allocateReceipt(items, 80_001))
            .isEqualTo(ReceiptAllocationResult.ExceedsDebt(80_000))
    }

    @Test fun `exact total succeeds and allocates every debt in full`() {
        val items = listOf(
            invoice("inv-2", "INV/2", "2026-02-01", 40_000),
            opening(30_000),
            invoice("inv-1", "INV/1", "2026-01-05", 50_000),
        )

        val result = allocateReceipt(items, 120_000)

        assertThat(result).isEqualTo(
            ReceiptAllocationResult.Allocated(
                listOf(
                    preview(DebtKind.OPENING, null, null, 30_000),
                    preview(DebtKind.INVOICE, "inv-1", "INV/1", 50_000),
                    preview(DebtKind.INVOICE, "inv-2", "INV/2", 40_000),
                ),
            ),
        )
    }

    @Test fun `input list order and content are not mutated`() {
        val input = mutableListOf(
            invoice("inv-2", "INV/2", "2026-02-01", 40_000),
            opening(30_000),
            invoice("inv-1", "INV/1", "2026-01-05", 50_000),
        )
        val snapshot = input.toList()

        allocateReceipt(input, 65_000)

        assertThat(input).isEqualTo(snapshot)
    }
}
