package com.shoppi.model.stock

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** `formatQuantityMilli`: decimal render of milli-units, trailing zeros trimmed. */
class QuantityFormatTest {

    @Test fun trimmedDecimalTable() {
        val rows = listOf(
            0L to "0",
            2_000L to "2",
            1_500L to "1.5",
            1_000L to "1",
            1L to "0.001",
            10L to "0.01",
            100L to "0.1",
            1_234L to "1.234",
            1_200L to "1.2",
            -1_500L to "-1.5",
            -2_000L to "-2",
            -1L to "-0.001",
            -500L to "-0.5",
            1_000_000L to "1000",
        )
        for ((milli, expected) in rows) {
            assertThat(formatQuantityMilli(milli)).isEqualTo(expected)
        }
    }
}
