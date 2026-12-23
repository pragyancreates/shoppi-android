package com.shoppi.model

import java.math.BigDecimal
import java.math.RoundingMode

data class Money(val paise: Long) {
    operator fun plus(other: Money): Money = Money(paise + other.paise)

    operator fun minus(other: Money): Money = Money(paise - other.paise)

    operator fun times(factor: Int): Money = Money(paise * factor)

    operator fun unaryMinus(): Money = Money(-paise)

    fun roundToRupee(): Money = Money(
        BigDecimal.valueOf(paise)
            .movePointLeft(2)
            .setScale(0, RoundingMode.HALF_UP)
            .movePointRight(2)
            .longValueExact(),
    )

    fun formatInr(): String = formatInrPlain().let { plain ->
        if (plain.startsWith("-")) "-₹" + plain.substring(1) else "₹$plain"
    }

    fun formatInrPlain(): String {
        val sign = if (paise < 0) "-" else ""
        val rupees = BigDecimal.valueOf(paise).abs().movePointLeft(2).setScale(2).toPlainString()
        val dot = rupees.indexOf('.')
        val integerPart = rupees.substring(0, dot)
        val fractionPart = rupees.substring(dot + 1)
        return sign + groupIndian(integerPart) + "." + fractionPart
    }

    companion object {
        // PostgreSQL numeric(15,2), in paise.
        const val MAX_DOCUMENT_PAISE = 999_999_999_999_999L
        val ZERO: Money = Money(0)

        fun fromRupees(value: String): Money = Money(
            BigDecimal(value)
                .also { require(it.scale() in -16..(value.length + 3)) }
                .setScale(2, RoundingMode.HALF_UP)
                .movePointRight(2)
                .longValueExact(),
        )
    }
}

object MoneyMath {
    fun percentOf(paise: Long, bps: Int): Money = Money(
        BigDecimal.valueOf(paise)
            .multiply(BigDecimal.valueOf(bps.toLong()))
            .divide(BigDecimal.valueOf(10_000L), 0, RoundingMode.HALF_UP)
            .longValueExact(),
    )
}

private fun groupIndian(digits: String): String {
    if (digits.length <= 3) return digits
    val lastThree = digits.takeLast(3)
    var front = digits.dropLast(3)
    val groups = mutableListOf<String>()
    while (front.isNotEmpty()) {
        groups.add(0, front.takeLast(2))
        front = front.dropLast(2)
    }
    return (groups + lastThree).joinToString(",")
}
