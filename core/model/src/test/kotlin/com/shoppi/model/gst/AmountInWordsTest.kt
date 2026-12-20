package com.shoppi.model.gst

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.Money
import org.junit.Test

class AmountInWordsTest {
    @Test fun `converts Indian amounts`() {
        assertThat(numberToWordsInr(Money.fromRupees("0"))).isEqualTo("INR Zero Only")
        assertThat(numberToWordsInr(Money.fromRupees("34000"))).isEqualTo("INR Thirty Four Thousand Only")
        assertThat(numberToWordsInr(Money.fromRupees("100000"))).isEqualTo("INR One Lakh Only")
        assertThat(numberToWordsInr(Money.fromRupees("10000000"))).isEqualTo("INR One Crore Only")
        assertThat(numberToWordsInr(Money.fromRupees("1234.56")))
            .isEqualTo("INR One Thousand Two Hundred Thirty Four and Fifty Six Paise Only")
    }
}
