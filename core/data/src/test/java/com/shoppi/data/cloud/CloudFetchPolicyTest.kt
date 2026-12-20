package com.shoppi.data.cloud

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Wave #5 Important: fetchRowsByIds chunking and companies table filter special-case. */
class CloudFetchPolicyTest {

    @Test
    fun `fetch rows chunks ids at 100 distinct preserving order`() {
        val ids = (1..201).map { it.toString() }
        val chunks = fetchRowsChunks(ids)
        assertThat(chunks.map { it.size }).containsExactly(100, 100, 1).inOrder()
        assertThat(chunks.flatten()).containsExactlyElementsIn(ids).inOrder()

        val dedup = fetchRowsChunks(listOf("b", "a", "b", "c"))
        assertThat(dedup).containsExactly(listOf("b", "a", "c"))
        assertThat(fetchRowsChunks(emptyList())).isEmpty()
    }

    @Test
    fun `companies has no company_id column and is matched by id only`() {
        assertThat(tableFiltersByCompany("companies")).isFalse()
        assertThat(tableFiltersByCompany("parties")).isTrue()
        assertThat(tableFiltersByCompany("vouchers")).isTrue()
        assertThat(tableFiltersByCompany("stock_movements")).isTrue()
        assertThat(FETCH_ROWS_CHUNK).isEqualTo(100)
    }
}
