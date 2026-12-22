package com.shoppi.data.party

import com.google.common.truth.Truth.assertThat
import com.shoppi.database.dao.PartySpendAgg
import com.shoppi.database.entity.PartyEntity
import com.shoppi.model.party.partyNameKey
import org.junit.Test

/**
 * Step 10 JVM merge pins: [mergeCustomerDebtSummaries] must
 * reproduce the per-party oracle formula (openingDue clamp,
 * total = openingDue + invoiceDebt, spend/orders passthrough)
 * from grouped aggregates alone, with absent groups reading as
 * zero and unrelated groups never leaking across parties.
 * The SQL fan-out itself (tally inclusion, live-customer scoping,
 * name-key reuse) is pinned differentially in Room by
 * PartyInvoiceDebtTest against the unchanged customerById oracle.
 */
class CustomerSummaryMergeTest {

    @Test
    fun `absent groups read as zero aggregates and clamp opening due`() {
        val solo = party(id = "cust-solo", name = "Solo Person", openingBalancePaise = 40_00L)
        val overpaid = party(id = "cust-over", name = "Over Paid", openingBalancePaise = 10_00L)

        val merged = mergeCustomerDebtSummaries(
            parties = listOf(solo, overpaid),
            openingPaidByParty = mapOf("cust-over" to 25_00L),
            invoiceDebtByParty = emptyMap(),
            spendByParty = emptyMap(),
        )

        assertThat(merged.map { it.partyId }).containsExactly("cust-solo", "cust-over").inOrder()
        val soloSummary = merged[0]
        assertThat(soloSummary.openingPaidPaise).isEqualTo(0L)
        assertThat(soloSummary.openingDuePaise).isEqualTo(40_00L)
        assertThat(soloSummary.invoiceDebtPaise).isEqualTo(0L)
        assertThat(soloSummary.totalDebtPaise).isEqualTo(40_00L)
        assertThat(soloSummary.spendPaise).isEqualTo(0L)
        assertThat(soloSummary.orderCount).isEqualTo(0)
        val overpaidSummary = merged[1]
        assertThat(overpaidSummary.openingPaidPaise).isEqualTo(25_00L)
        assertThat(overpaidSummary.openingDuePaise).isEqualTo(0L)
        assertThat(overpaidSummary.totalDebtPaise).isEqualTo(0L)
    }

    @Test
    fun `grouped values pass through per party without cross-party leakage`() {
        val jiban = party(id = "cust-jiban", name = "Jiban Das", openingBalancePaise = 100_00L)
        val meera = party(id = "cust-meera", name = "Meera Nair")

        val merged = mergeCustomerDebtSummaries(
            parties = listOf(jiban, meera),
            openingPaidByParty = mapOf("cust-jiban" to 40_00L),
            invoiceDebtByParty = mapOf("cust-jiban" to 15_000L, "cust-meera" to 50_000L),
            spendByParty = mapOf(
                "cust-jiban" to PartySpendAgg(partyId = "cust-jiban", spendPaise = 115_000L, orderCount = 5L),
                "cust-meera" to PartySpendAgg(partyId = "cust-meera", spendPaise = 80_000L, orderCount = 2L),
            ),
        )

        val jibanSummary = merged.single { it.partyId == "cust-jiban" }
        assertThat(jibanSummary.openingDuePaise).isEqualTo(60_00L)
        assertThat(jibanSummary.totalDebtPaise).isEqualTo(60_00L + 15_000L)
        assertThat(jibanSummary.spendPaise).isEqualTo(115_000L)
        assertThat(jibanSummary.orderCount).isEqualTo(5)
        val meeraSummary = merged.single { it.partyId == "cust-meera" }
        assertThat(meeraSummary.openingPaidPaise).isEqualTo(0L)
        assertThat(meeraSummary.totalDebtPaise).isEqualTo(50_000L)
        assertThat(meeraSummary.spendPaise).isEqualTo(80_000L)
        assertThat(meeraSummary.orderCount).isEqualTo(2)
    }

    @Test
    fun `unrelated supplier deleted and dangling groups are ignored`() {
        val jiban = party(id = "cust-jiban", name = "Jiban Das")

        val merged = mergeCustomerDebtSummaries(
            parties = listOf(jiban),
            openingPaidByParty = mapOf("sup-jiban" to 777L, "cust-deleted" to 888L),
            invoiceDebtByParty = mapOf("sup-jiban" to 60_000L, "cust-missing" to 11_000L),
            spendByParty = mapOf(
                "sup-jiban" to PartySpendAgg(partyId = "sup-jiban", spendPaise = 60_000L, orderCount = 1L),
                "cust-deleted" to PartySpendAgg(partyId = "cust-deleted", spendPaise = 11_000L, orderCount = 1L),
            ),
        )

        assertThat(merged).hasSize(1)
        assertThat(merged[0].openingPaidPaise).isEqualTo(0L)
        assertThat(merged[0].invoiceDebtPaise).isEqualTo(0L)
        assertThat(merged[0].spendPaise).isEqualTo(0L)
        assertThat(merged[0].orderCount).isEqualTo(0)
    }

    @Test
    fun `merge never looks up spend by name key`() {
        // Two parties sharing a stored name key (the SQL unlinked
        // fan-out writes one group per live party id): the merge
        // must apply each party's own group only, never the
        // other same-name party's spend.
        val first = party(id = "cust-a", name = "Old Das")
        val second = party(id = "cust-b", name = "Old Das")

        val merged = mergeCustomerDebtSummaries(
            parties = listOf(first, second),
            openingPaidByParty = emptyMap(),
            invoiceDebtByParty = emptyMap(),
            spendByParty = mapOf(
                "cust-b" to PartySpendAgg(partyId = "cust-b", spendPaise = 13_000L, orderCount = 1L),
            ),
        )

        assertThat(merged[0].partyId).isEqualTo("cust-a")
        assertThat(merged[0].spendPaise).isEqualTo(0L)
        assertThat(merged[0].orderCount).isEqualTo(0)
        assertThat(merged[1].partyId).isEqualTo("cust-b")
        assertThat(merged[1].spendPaise).isEqualTo(13_000L)
        assertThat(merged[1].orderCount).isEqualTo(1)
    }

    private fun party(
        id: String,
        name: String,
        openingBalancePaise: Long = 0L,
    ): PartyEntity = PartyEntity(
        id = id,
        companyId = COMPANY_ID,
        name = name,
        nameKey = partyNameKey(name),
        partyType = "customer",
        parentGroup = "Sundry Debtors",
        balanceType = "Dr",
        phone = null,
        phoneNormalized = null,
        email = null,
        address = null,
        city = null,
        state = null,
        stateCode = null,
        gstin = null,
        openingBalancePaise = openingBalancePaise,
        openingBalanceDate = null,
        openingBalanceNote = null,
        currentBalancePaise = 0L,
        contactPerson = null,
        notes = null,
        leadTimeDays = null,
        paymentTerms = null,
        minOrderQtyMilli = null,
        isActive = true,
        tallyGuid = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private companion object {
        const val COMPANY_ID = "seed-company"
    }
}
