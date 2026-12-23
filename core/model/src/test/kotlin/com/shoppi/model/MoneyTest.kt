package com.shoppi.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MoneyTest {
    @Test fun extremeExponentsCannotExpandIntoUnboundedDecimals() {
        assertThat(parseMoneyTextPaise("1e2147483647")).isNull()
        assertThat(parseMoneyTextPaise("1e-2147483647")).isNull()
        assertThat(Quantity.parse("1e2147483647")).isNull()
        assertThat(parseMoneyTextPaise("0.0049")).isEqualTo(0L)
        assertThat(parseMoneyTextPaise("0.005")).isEqualTo(1L)
    }

    @Test fun `parses rupees to paise`() {
        assertThat(Money.fromRupees("11800")).isEqualTo(Money(1_180_000))
        assertThat(Money.fromRupees("999.99")).isEqualTo(Money(99_999))
    }

    @Test fun `rounds half up to paise`() {
        assertThat(Money.fromRupees("1.005")).isEqualTo(Money(101))
        assertThat(Money.fromRupees("-1.234")).isEqualTo(Money(-123))
    }

    @Test fun `formats Indian grouping`() {
        assertThat(Money(123_456_750).formatInr()).isEqualTo("₹12,34,567.50")
        assertThat(Money(-123_450).formatInr()).isEqualTo("-₹1,234.50")
    }

    @Test fun `adds subtracts and multiplies exactly`() {
        assertThat(Money(100) + Money(250)).isEqualTo(Money(350))
        assertThat(Money(350) - Money(250)).isEqualTo(Money(100))
        assertThat(Money(999) * 3).isEqualTo(Money(2_997))
    }

    @Test fun `rounds to whole rupee`() {
        assertThat(Money(99_999).roundToRupee()).isEqualTo(Money(100_000))
        assertThat(Money(100_001).roundToRupee()).isEqualTo(Money(100_000))
    }

    @Test fun `formats plain Indian grouping without rupee sign`() {
        assertThat(Money(12_345_600).formatInrPlain()).isEqualTo("1,23,456.00")
        assertThat(Money(-123_400).formatInrPlain()).isEqualTo("-1,234.00")
        assertThat(Money(0).formatInrPlain()).isEqualTo("0.00")
    }

    @Test fun `percent uses basis points`() {
        assertThat(MoneyMath.percentOf(Money(1_000_000).paise, 900)).isEqualTo(Money(90_000))
    }
}
