package com.shoppi.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Tracked-only negative-stock detection and web-verbatim warning formatting.
 *
 * Web sources (Shoppi v-1.01, read-only):
 * src/lib/invoice-save-helpers.ts:48-52 (trackedSuffix),
 * :62-69 (formatNegativeStockDetail), :72-78 (formatNegativeStockWarning).
 * Audit: docs/audit/04-catalog-inventory.md section 2.5 (invoice RPC returns
 * negative_stock[]; untracked lines skipped by invoice RPC, mig 00017).
 */
class NegativeStockTest {

    private fun input(
        itemId: String = "item-1",
        name: String = "Widget",
        isStockTracked: Boolean = true,
        resultingStockMilli: Long = -2_500,
    ): NegativeStockInput = NegativeStockInput(
        itemId = itemId,
        name = name,
        isStockTracked = isStockTracked,
        resultingStockMilli = resultingStockMilli,
    )

    @Test fun untrackedNegativeIsExcluded() {
        val entries = negativeStockEntries(
            listOf(input(isStockTracked = false, resultingStockMilli = -5_000)),
        )
        assertThat(entries).isEmpty()
    }

    @Test fun trackedZeroAndPositiveAreExcluded() {
        val entries = negativeStockEntries(
            listOf(
                input(itemId = "zero", resultingStockMilli = 0),
                input(itemId = "positive", resultingStockMilli = 1_000),
            ),
        )
        assertThat(entries).isEmpty()
    }

    @Test fun trackedNegativeIsIncludedWithFieldsPreserved() {
        val entries = negativeStockEntries(
            listOf(input(itemId = "item-9", name = "Gadget", resultingStockMilli = -1_250)),
        )
        assertThat(entries).containsExactly(
            NegativeStockEntry(itemId = "item-9", name = "Gadget", resultingStockMilli = -1_250),
        ).inOrder()
    }

    @Test fun inputOrderIsPreserved() {
        val entries = negativeStockEntries(
            listOf(
                input(itemId = "b", name = "Beta", resultingStockMilli = -1_000),
                input(itemId = "skip-untracked", name = "Nope", isStockTracked = false, resultingStockMilli = -9_000),
                input(itemId = "a", name = "Alpha", resultingStockMilli = -2_000),
                input(itemId = "skip-positive", name = "Fine", resultingStockMilli = 500),
                input(itemId = "c", name = "Gamma", resultingStockMilli = -3_000),
            ),
        )
        assertThat(entries.map { it.itemId }).containsExactly("b", "a", "c").inOrder()
    }

    @Test fun detailJoinsEntriesWithCommaSpaceInInputOrder() {
        val detail = formatNegativeStockDetail(
            listOf(
                NegativeStockEntry(itemId = "b", name = "Beta", resultingStockMilli = -1_000),
                NegativeStockEntry(itemId = "a", name = "Alpha", resultingStockMilli = -2_500),
            ),
        )
        assertThat(detail).isEqualTo("Beta: -1, Alpha: -2.5")
    }

    @Test fun fractionalStockRendersTrimmed() {
        assertThat(
            formatNegativeStockDetail(
                listOf(NegativeStockEntry(itemId = "x", name = "Widget", resultingStockMilli = -2_500)),
            ),
        ).isEqualTo("Widget: -2.5")
        assertThat(
            formatNegativeStockDetail(
                listOf(NegativeStockEntry(itemId = "x", name = "Widget", resultingStockMilli = -3_000)),
            ),
        ).isEqualTo("Widget: -3")
        assertThat(
            formatNegativeStockDetail(
                listOf(NegativeStockEntry(itemId = "x", name = "Widget", resultingStockMilli = -1_250)),
            ),
        ).isEqualTo("Widget: -1.25")
        assertThat(
            formatNegativeStockDetail(
                listOf(NegativeStockEntry(itemId = "x", name = "Widget", resultingStockMilli = -1)),
            ),
        ).isEqualTo("Widget: -0.001")
    }

    @Test fun emptyInputsGiveEmptyDetail() {
        assertThat(negativeStockEntries(emptyList())).isEmpty()
        assertThat(formatNegativeStockDetail(emptyList())).isEqualTo("")
        assertThat(formatNegativeStockDetail(negativeStockEntries(emptyList()))).isEqualTo("")
    }

    @Test fun warningWithZeroTrackedLinesHasNoSuffix() {
        assertThat(formatNegativeStockWarning("INV-1", 0, "Widget: -2.5"))
            .isEqualTo("Invoice INV-1 saved. Negative stock: Widget: -2.5")
    }

    @Test fun warningWithOneTrackedLineUsesSingular() {
        assertThat(formatNegativeStockWarning("INV-1", 1, "Widget: -2.5"))
            .isEqualTo("Invoice INV-1 saved (stock updated for 1 tracked line). Negative stock: Widget: -2.5")
    }

    @Test fun warningWithTwoTrackedLinesUsesPlural() {
        assertThat(formatNegativeStockWarning("INV-1", 2, "Widget: -2.5"))
            .isEqualTo("Invoice INV-1 saved (stock updated for 2 tracked lines). Negative stock: Widget: -2.5")
    }

    @Test fun warningComposesWithFormattedDetail() {
        val detail = formatNegativeStockDetail(
            negativeStockEntries(
                listOf(
                    input(itemId = "a", name = "Alpha", resultingStockMilli = -2_500),
                    input(itemId = "b", name = "Beta", isStockTracked = false, resultingStockMilli = -9_000),
                ),
            ),
        )
        assertThat(formatNegativeStockWarning("INV-7", 1, detail))
            .isEqualTo("Invoice INV-7 saved (stock updated for 1 tracked line). Negative stock: Alpha: -2.5")
    }

    @Test fun trackedLineCountMatrix() {
        val lines = listOf(
            TrackedLineInput(itemId = "item-1", isStockTracked = true, isService = false),
            TrackedLineInput(itemId = "svc", isStockTracked = true, isService = true),
            TrackedLineInput(itemId = null, isStockTracked = true, isService = false),
            TrackedLineInput(itemId = "item-2", isStockTracked = false, isService = false),
            TrackedLineInput(itemId = "item-3", isStockTracked = true, isService = false),
        )
        assertThat(countTrackedLines(lines)).isEqualTo(2)
        assertThat(countTrackedLines(emptyList())).isEqualTo(0)
    }

    @Test fun savedMessageWordingForZeroOneAndTwoTrackedLines() {
        assertThat(formatSavedInvoiceMessage("INV-1", 0)).isEqualTo("Invoice INV-1 saved.")
        assertThat(formatSavedInvoiceMessage("INV-1", 1))
            .isEqualTo("Invoice INV-1 saved and stock updated for 1 tracked line.")
        assertThat(formatSavedInvoiceMessage("INV-1", 2))
            .isEqualTo("Invoice INV-1 saved and stock updated for 2 tracked lines.")
    }

    @Test fun duplicateSerialsMessageJoinsWithCommaSpace() {
        assertThat(formatDuplicateSerialsMessage(listOf("SN-1", "SN-2")))
            .isEqualTo("Serial number already recorded: SN-1, SN-2")
        assertThat(formatDuplicateSerialsMessage(listOf("SN-1")))
            .isEqualTo("Serial number already recorded: SN-1")
    }
}
