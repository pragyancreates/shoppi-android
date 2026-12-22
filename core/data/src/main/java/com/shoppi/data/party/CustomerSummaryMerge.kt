package com.shoppi.data.party

import com.shoppi.database.dao.PartySpendAgg
import com.shoppi.database.entity.PartyEntity

/**
 * Pure grouped merge for the customer directory (Step 10): combines
 * the constant number of grouped DAO aggregates into one
 * [CustomerDebtSummary] per supplied party, in input order. This
 * is the grouped counterpart of the unchanged per-party oracle in
 * [PartyRepository.customerById] (openingPaidPaise +
 * invoiceDebtPaise + spendPaise + orderCount per party), with
 * equivalence claimed on static snapshots only (the grouped
 * statements are not read-transactional; see PartyRepository);
 * the merge itself performs NO aggregation:
 * - [spendByParty] values arrive already summed per party by a
 *   single SQL GROUP BY (linked + unlinked-by-name-key), so
 *   nothing here adds two partial spend sums (a Kotlin Long
 *   addition would wrap silently where SQLite SUM throws).
 * - Absent map entries read as the oracle's zero aggregates
 *   (no opening allocations / no due app invoices / no spend
 *   invoices for that party).
 * - Entries for ids not in [parties] (supplier, tombstoned,
 *   other-company or dangling groups) are ignored; name_key is
 *   never consulted here because the spend SQL already fanned
 *   unlinked invoices out to live parties by stored name key.
 * - orderCount is narrowed from the grouped Long count with
 *   [Long.toInt], matching the counts contract of the per-party
 *   COUNT(*) readers at realistic invoice volumes.
 * Pure and DAO-free so JVM tests can pin every trap offline.
 */
internal fun mergeCustomerDebtSummaries(
    parties: List<PartyEntity>,
    openingPaidByParty: Map<String, Long>,
    invoiceDebtByParty: Map<String, Long>,
    spendByParty: Map<String, PartySpendAgg>,
): List<CustomerDebtSummary> = parties.map { party ->
    val spend = spendByParty[party.id]
    party.toCustomerDebtSummary(
        openingPaidPaise = openingPaidByParty[party.id] ?: 0L,
        invoiceDebtPaise = invoiceDebtByParty[party.id] ?: 0L,
        spendPaise = spend?.spendPaise ?: 0L,
        orderCount = spend?.orderCount?.toInt() ?: 0,
    )
}

/**
 * Debt derivation for one party from already-resolved aggregates
 * (spec D3 + section 11): openingDue clamps at zero and total
 * debt adds invoice debt; spend/orders pass through. Moved
 * verbatim from PartyRepository's former private builder so the
 * single-party oracle ([PartyRepository.customerById]) and the
 * grouped merge above share one formula and cannot drift.
 */
internal fun PartyEntity.toCustomerDebtSummary(
    openingPaidPaise: Long,
    invoiceDebtPaise: Long,
    spendPaise: Long,
    orderCount: Int,
): CustomerDebtSummary {
    val openingPaid = openingPaidPaise
    val openingDuePaise = maxOf(openingBalancePaise - openingPaid, 0L)
    return CustomerDebtSummary(
        partyId = id,
        name = name,
        phone = phone,
        email = email,
        address = address,
        city = city,
        state = state,
        stateCode = stateCode,
        gstin = gstin,
        openingBalancePaise = openingBalancePaise,
        openingPaidPaise = openingPaid,
        openingDuePaise = openingDuePaise,
        invoiceDebtPaise = invoiceDebtPaise,
        totalDebtPaise = openingDuePaise + invoiceDebtPaise,
        openingBalanceDate = openingBalanceDate,
        openingBalanceNote = openingBalanceNote,
        isActive = isActive,
        spendPaise = spendPaise,
        orderCount = orderCount,
    )
}
