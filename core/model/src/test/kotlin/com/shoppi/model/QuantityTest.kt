package com.shoppi.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class QuantityTest {
    @Test fun `parses up to three decimals`() {
        assertThat(Quantity.parse("1.5")).isEqualTo(Quantity(1_500))
        assertThat(Quantity.parse("0.001")).isEqualTo(Quantity(1))
        assertThat(Quantity.parse("10")).isEqualTo(Quantity(10_000))
    }

    @Test fun `rejects invalid input`() {
        assertThat(Quantity.parse("1.2345")).isNull()
        assertThat(Quantity.parse("abc")).isNull()
        assertThat(Quantity.parse("")).isNull()
        assertThat(Quantity.parse("-1")).isNull()
    }

    @Test fun `accepts trailing zeros beyond three decimals when representable`() {
        assertThat(Quantity.parse("1.0000")).isEqualTo(Quantity(1_000))
        assertThat(Quantity.parse("0.0000")).isEqualTo(Quantity(0))
        assertThat(Quantity.parse("1.2300")).isEqualTo(Quantity(1_230))
        assertThat(Quantity.parse("10.0000")).isEqualTo(Quantity(10_000))
    }

    @Test fun `rejects negatives and more than three significant decimals`() {
        assertThat(Quantity.parse("-1.0000")).isNull()
        assertThat(Quantity.parse("0.00001")).isNull()
    }

    @Test fun `formats two and three decimals`() {
        assertThat(Quantity(1_500).format(2)).isEqualTo("1.50")
        assertThat(Quantity(1_500).format(3)).isEqualTo("1.500")
        assertThat(Quantity(1_250).format(2)).isEqualTo("1.25")
    }

    @Test fun `formats trimmed up to three decimals`() {
        assertThat(Quantity(2_000).formatTrimmed()).isEqualTo("2")
        assertThat(Quantity(2_500).formatTrimmed()).isEqualTo("2.5")
        assertThat(Quantity(2_125).formatTrimmed()).isEqualTo("2.125")
        assertThat(Quantity(0).formatTrimmed()).isEqualTo("0")
        assertThat(Quantity(100_000).formatTrimmed()).isEqualTo("100")
    }

    @Test fun `adds and subtracts exactly`() {
        assertThat(Quantity(1_500) + Quantity(250)).isEqualTo(Quantity(1_750))
        assertThat(Quantity(1_500) - Quantity(250)).isEqualTo(Quantity(1_250))
    }
}
