package com.shoppi.feature.parties.suppliers

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.party.SupplierListItem
import com.shoppi.model.catalog.CsvEngine
import org.junit.Test
import java.time.LocalDate

/**
 * Supplier CSV export pins (M10 Task 8, spec section 5.2 CSV + Dv4).
 * Columns/BOM/filename mirror web app.suppliers.tsx
 * supplierCsvColumns, CSVExportButton.tsx (UTF-8 BOM, filename
 * shoppi-suppliers-{date}.csv) and lib/csv.ts escapeCsvCell via the
 * shared :core:model CsvEngine - assertions compose CsvEngine.format
 * instead of reimplementing escaping. Export rows preserve input
 * order; the screen passes all suppliers unfiltered (Dv4 web quirk).
 */
class SupplierCsvExportTest {
    @Test fun streamedSuppliersMatchLegacyBytes() {
        val suppliers = listOf(supplier(name = "+A,\"₹\"\nB"))
        val actual = buildString { CsvEngine.write(this, supplierCsvRowsSequence(suppliers), bom = true) }
        assertThat(actual.toByteArray()).isEqualTo(supplierCsvBytes(supplierCsvRows(suppliers)))
    }

    private fun supplier(
        id: String = "sup-1",
        name: String = "Alpha Traders",
        contactPerson: String? = "Rahul",
        email: String? = "alpha@example.com",
        phone: String? = "9000011111",
        address: String? = "1 Park Street",
        city: String? = "Kolkata",
        state: String? = "West Bengal",
        stateCode: String? = "19",
        gstin: String? = "19AAAAA0000A1Z5",
        paymentTerms: String? = "Net 30",
        leadTimeDays: Int? = 7,
        minOrderQtyMilli: Long? = 15_000L,
        notes: String? = "Preferred vendor",
        isActive: Boolean = true,
    ): SupplierListItem = SupplierListItem(
        partyId = id,
        name = name,
        contactPerson = contactPerson,
        email = email,
        phone = phone,
        address = address,
        city = city,
        state = state,
        stateCode = stateCode,
        gstin = gstin,
        paymentTerms = paymentTerms,
        leadTimeDays = leadTimeDays,
        minOrderQtyMilli = minOrderQtyMilli,
        notes = notes,
        isActive = isActive,
        itemCount = 3,
    )

    @Test
    fun headerOrder_matchesWebSupplierCsvColumnsVerbatim() {
        val rows = supplierCsvRows(listOf(supplier()))

        assertThat(rows[0]).containsExactly(
            "Name",
            "Contact Person",
            "Email",
            "Phone",
            "Address",
            "City",
            "State",
            "GSTIN",
            "Payment Terms",
            "Lead Time Days",
            "Min Order Qty",
            "Active",
            "Notes",
        ).inOrder()
    }

    @Test
    fun emptyInput_yieldsHeaderOnly() {
        assertThat(supplierCsvRows(emptyList())).hasSize(1)
        assertThat(supplierCsvRows(emptyList())[0]).hasSize(13)
    }

    @Test
    fun fullRow_mapsStoredFieldsInWebColumnOrder() {
        val rows = supplierCsvRows(listOf(supplier(stateCode = "19")))

        // State column carries the state name (web s.state), not the code.
        assertThat(rows[1]).containsExactly(
            "Alpha Traders",
            "Rahul",
            "alpha@example.com",
            "9000011111",
            "1 Park Street",
            "Kolkata",
            "West Bengal",
            "19AAAAA0000A1Z5",
            "Net 30",
            "7",
            "15",
            "Yes",
            "Preferred vendor",
        ).inOrder()
    }

    @Test
    fun nullOptionals_becomeBlankCells() {
        val rows = supplierCsvRows(
            listOf(
                supplier(
                    contactPerson = null,
                    email = null,
                    phone = null,
                    address = null,
                    city = null,
                    state = null,
                    stateCode = null,
                    gstin = null,
                    paymentTerms = null,
                    leadTimeDays = null,
                    minOrderQtyMilli = null,
                    notes = null,
                ),
            ),
        )

        assertThat(rows[1]).containsExactly(
            "Alpha Traders",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "",
            "Yes",
            "",
        ).inOrder()
    }

    @Test
    fun activeFlag_rendersYesNo() {
        val rows = supplierCsvRows(
            listOf(
                supplier(id = "sup-a", name = "Active One", isActive = true),
                supplier(id = "sup-b", name = "Inactive One", isActive = false),
            ),
        )

        assertThat(rows[1][11]).isEqualTo("Yes")
        assertThat(rows[2][11]).isEqualTo("No")
    }

    @Test
    fun rows_preserveInputOrder() {
        val rows = supplierCsvRows(
            listOf(
                supplier(id = "sup-z", name = "Zulu Traders", isActive = false),
                supplier(id = "sup-a", name = "Alpha Traders", isActive = true),
            ),
        )

        assertThat(rows[1][0]).isEqualTo("Zulu Traders")
        assertThat(rows[1][11]).isEqualTo("No")
        assertThat(rows[2][0]).isEqualTo("Alpha Traders")
        assertThat(rows[2][11]).isEqualTo("Yes")
    }

    @Test
    fun minOrderQty_formattedFromMilliWithTrailingZerosTrimmed() {
        // Web numeric(15,3) arrives as a JS number, so String(number)
        // drops trailing zeros (15.500 -> "15.5", 15.000 -> "15").
        // Android milli goes through Quantity.format(3) trimmed.
        fun minOrderCell(milli: Long): String =
            supplierCsvRows(listOf(supplier(minOrderQtyMilli = milli)))[1][10]

        assertThat(minOrderCell(15_000L)).isEqualTo("15")
        assertThat(minOrderCell(15_500L)).isEqualTo("15.5")
        assertThat(minOrderCell(15_123L)).isEqualTo("15.123")
        assertThat(minOrderCell(1_000L)).isEqualTo("1")
        assertThat(minOrderCell(0L)).isEqualTo("0")
        assertThat(minOrderCell(250L)).isEqualTo("0.25")
    }

    @Test
    fun leadTimeDays_rendersDaysOrBlank() {
        assertThat(
            supplierCsvRows(listOf(supplier(leadTimeDays = 30)))[1][9],
        ).isEqualTo("30")
        assertThat(
            supplierCsvRows(listOf(supplier(leadTimeDays = null)))[1][9],
        ).isEqualTo("")
        assertThat(
            supplierCsvRows(listOf(supplier(leadTimeDays = 0)))[1][9],
        ).isEqualTo("0")
    }

    @Test
    fun formulaGuard_nameStartingWithEquals_isPrefixedThroughCsvEngine() {
        val rows = supplierCsvRows(listOf(supplier(name = "=2+5")))
        val formatted = CsvEngine.format(rows)
        val dataLine = formatted.lines()[1]

        // Compose with CsvEngine instead of reimplementing the guard:
        // the cell emerges exactly as escapeCsvCell produces it.
        assertThat(dataLine.startsWith(CsvEngine.escapeCsvCell("=2+5"))).isTrue()
        assertThat(dataLine).contains("'=2+5")
        assertThat(formatted).isEqualTo(CsvEngine.format(rows))
    }

    @Test
    fun quoting_commaInCell_isHandledByCsvEngineFormat() {
        val rows = supplierCsvRows(listOf(supplier(name = "Acme, Inc")))
        val formatted = CsvEngine.format(rows)

        assertThat(formatted.lines()[1]).startsWith("\"Acme, Inc\"")
        assertThat(formatted).isEqualTo(CsvEngine.format(rows))
    }

    @Test
    fun supplierCsvBytes_prefixesUtf8BomAndFormatsRows() {
        val rows = supplierCsvRows(listOf(supplier()))
        val bytes = supplierCsvBytes(rows)

        // EF BB BF is the UTF-8 encoding of U+FEFF (web BOM const).
        assertThat(bytes[0]).isEqualTo(0xEF.toByte())
        assertThat(bytes[1]).isEqualTo(0xBB.toByte())
        assertThat(bytes[2]).isEqualTo(0xBF.toByte())
        assertThat(String(bytes, Charsets.UTF_8))
            .isEqualTo("\uFEFF" + CsvEngine.format(rows))
    }

    @Test
    fun supplierCsvBytes_ofHeaderOnly_stillCarriesBom() {
        val bytes = supplierCsvBytes(supplierCsvRows(emptyList()))

        assertThat(String(bytes, Charsets.UTF_8))
            .isEqualTo("\uFEFF" + CsvEngine.format(supplierCsvRows(emptyList())))
    }

    @Test
    fun filename_isShoppiSuppliersWithLocalDate() {
        assertThat(supplierCsvFileName(LocalDate.of(2026, 12, 12)))
            .isEqualTo("shoppi-suppliers-2026-12-12.csv")
        assertThat(supplierCsvFileName(LocalDate.of(2026, 1, 5)))
            .isEqualTo("shoppi-suppliers-2026-01-05.csv")
    }
}
