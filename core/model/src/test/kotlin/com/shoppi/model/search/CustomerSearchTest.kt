package com.shoppi.model.search

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CustomerSearchTest {
    @Test fun repeatedSearchReusesOnlyUnchangedTextAndReturnsCurrentRows() {
        val cache = CustomerSearchKeys()
        val original = TestCustomer("1", "Ji-ban  Das", "98-76", "Market\u00a0Road", "AB-123")
        val first = cache.prepare(listOf(original)).single()
        val copy = original.copy(id = "2")
        assertThat(cache.prepare(listOf(copy)).single()).isSameInstanceAs(first)
        val edited = original.copy(phone = "444", address = null, gstin = "XYZ", name = "Rohan")
        for (rows in listOf(listOf(original), listOf(copy), listOf(edited, original))) {
            for (query in listOf("jiban", "jibon", "9876", "market road", "ab123", "444", "xyz", "roh")) {
                assertThat(rankCustomers(query, rows, cache = cache)).isEqualTo(rankCustomers(query, rows))
            }
        }
    }

    private data class TestCustomer(
        override val id: String,
        override val name: String,
        override val phone: String? = null,
        override val address: String? = null,
        override val gstin: String? = null,
    ) : SearchableCustomer

    private val jiban = TestCustomer(
        id = "c1",
        name = "Jiban Das",
        phone = "9876500001",
        address = "12 Market Road",
        gstin = "27AABCU9603R1ZM",
    )
    private val jibonPaul = TestCustomer(
        id = "c2",
        name = "Jibon Paul",
        phone = "9876500002",
        address = "8 Station Road",
        gstin = null,
    )
    private val rohan = TestCustomer(
        id = "c3",
        name = "Rohan Sharma",
        phone = "9876500003",
        address = "4 Lake Street",
        gstin = null,
    )
    private val phoneCustomer = TestCustomer(
        id = "c4",
        name = "Unknown Buyer",
        phone = "+91 98765 43210",
        address = "5 Hill Road",
        gstin = null,
    )
    private val shortName = TestCustomer(id = "c5", name = "Ravi")

    @Test fun `Jibon ranks Jibon Paul prefix first and Jiban Das similar at distance 1`() {
        val results = rankCustomers("Jibon", listOf(jiban, jibonPaul, rohan))

        assertThat(results[0].customer.name).isEqualTo("Jibon Paul")
        assertThat(results[0].kind).isEqualTo(CustomerMatchKind.PREFIX)
        assertThat(results.map { it.customer.name }).contains("Jiban Das")

        val jibanMatch = results.first { it.customer.id == jiban.id }
        assertThat(jibanMatch.kind).isEqualTo(CustomerMatchKind.SIMILAR)
        assertThat(jibanMatch.distance).isEqualTo(1)
    }

    @Test fun `Jiban ranks prefix first and Jibon Paul similar`() {
        val near = rankCustomers("Jiban", listOf(jiban, jibonPaul, rohan))

        assertThat(near[0].customer).isEqualTo(jiban)
        assertThat(near[0].kind).isEqualTo(CustomerMatchKind.PREFIX)
        assertThat(near.first { it.customer.name == "Jibon Paul" }.kind)
            .isEqualTo(CustomerMatchKind.SIMILAR)
    }

    @Test fun `zzzz matches nothing`() {
        assertThat(rankCustomers("zzzz", listOf(jiban, rohan))).isEmpty()
    }

    @Test fun `98765 matches phone customer as contact`() {
        val results = rankCustomers("98765", listOf(phoneCustomer))

        assertThat(results[0].kind).isEqualTo(CustomerMatchKind.CONTACT)
    }

    @Test fun `empty query returns input order as exact`() {
        assertThat(rankCustomers("", listOf(jiban, rohan)))
            .containsExactly(
                CustomerMatch(jiban, CustomerMatchKind.EXACT),
                CustomerMatch(rohan, CustomerMatchKind.EXACT),
            )
            .inOrder()
        assertThat(rankCustomers("", listOf(jiban, rohan), 1))
            .containsExactly(CustomerMatch(jiban, CustomerMatchKind.EXACT))
            .inOrder()
    }

    @Test fun `two edits allowed for long names`() {
        val twoEditLong = rankCustomers("Rohan Shorme", listOf(rohan))

        assertThat(twoEditLong).hasSize(1)
        assertThat(twoEditLong[0].kind).isEqualTo(CustomerMatchKind.SIMILAR)
        assertThat(twoEditLong[0].distance).isEqualTo(2)
    }

    @Test fun `two edits not allowed for Ravi`() {
        assertThat(rankCustomers("Rvvo", listOf(shortName))).isEmpty()
    }

    @Test fun `iban is substring and JIBON! is prefix after normalization`() {
        assertThat(rankCustomers("iban", listOf(jiban, jibonPaul, rohan))[0].kind)
            .isEqualTo(CustomerMatchKind.SUBSTRING)
        assertThat(rankCustomers("JIBON!", listOf(jibonPaul))[0].kind)
            .isEqualTo(CustomerMatchKind.PREFIX)
    }

    @Test fun `NBSP separated name matches space separated query as PREFIX`() {
        val nbspName = TestCustomer(id = "c6", name = "Asha\u00A0Rani Devi")
        val results = rankCustomers("Asha Rani", listOf(nbspName))

        assertThat(results).hasSize(1)
        assertThat(results[0].kind).isEqualTo(CustomerMatchKind.PREFIX)
    }

    @Test fun `non-ASCII letters are preserved during normalization`() {
        val accented = TestCustomer(id = "c7", name = "Ren\u00E9e Roy")

        val exact = rankCustomers("Ren\u00E9e", listOf(accented))
        assertThat(exact[0].kind).isEqualTo(CustomerMatchKind.PREFIX)

        // Discriminating query: with \u00E9 preserved, "Rene" vs word
        // "ren\u00E9e" is distance 1 (SIMILAR) and not a prefix; under a
        // strip-\u00E9 mutant the name becomes "rene roy" and "Rene"
        // would prefix-match (PREFIX), failing this assertion.
        val unaccented = rankCustomers("Rene", listOf(accented))
        assertThat(unaccented[0].kind).isEqualTo(CustomerMatchKind.SIMILAR)
    }

    @Test fun `dedupes by id and respects limit`() {
        assertThat(rankCustomers("Jiban", listOf(jiban, jiban.copy(phone = "99999"))))
            .hasSize(1)
        assertThat(rankCustomers("Ji", listOf(jiban, jibonPaul, rohan), 1)).hasSize(1)
        assertThat(rankCustomers("Jiban", listOf(jiban), 1)).hasSize(1)
    }
}
