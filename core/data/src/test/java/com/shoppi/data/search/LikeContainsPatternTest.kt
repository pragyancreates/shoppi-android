package com.shoppi.data.search

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Pins the shared escaped-LIKE pattern (M18 Task 7) to the exact
 * shipped InvoiceRepository.searchPattern body semantics:
 * trim, lowercase (ROOT), escape backslash/%/_, wrap in %...%.
 */
class LikeContainsPatternTest {

    @Test
    fun wrapsTrimmedLowercasedQuery() {
        assertThat(likeContainsPattern("asha")).isEqualTo("%asha%")
        assertThat(likeContainsPattern("  AbC ")).isEqualTo("%abc%")
    }

    @Test
    fun escapesLikeWildcardsAndBackslash() {
        assertThat(likeContainsPattern("  Ab_C% ")).isEqualTo("%ab\\_c\\%%")
        assertThat(likeContainsPattern("a\\b")).isEqualTo("%a\\\\b%")
        assertThat(likeContainsPattern("100%")).isEqualTo("%100\\%%")
    }
}