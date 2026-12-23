package com.shoppi.model

import java.math.BigDecimal
import java.math.RoundingMode

data class Quantity(val milli: Long) {
    operator fun plus(other: Quantity): Quantity = Quantity(milli + other.milli)

    operator fun minus(other: Quantity): Quantity = Quantity(milli - other.milli)

    fun format(decimals: Int): String = BigDecimal.valueOf(milli)
        .movePointLeft(3)
        .setScale(decimals, RoundingMode.HALF_UP)
        .toPlainString()

    fun formatTrimmed(): String = format(3).trimEnd('0').trimEnd('.')

    companion object {
        const val MAX_CATALOG_MILLI = 9_999_999_999_990L // numeric(12,2) in milli-units
        fun parse(value: String): Quantity? = try {
            // Drop meaningless trailing zeros first: "1.0000" represents the
            // same 1.000 as "1", so only *significant* decimals matter. A
            // value like "1.2345" still has scale 4 after stripping and is
            // rejected. stripTrailingZeros may yield a negative scale (for
            // "10"), which setScale(3) handles normally.
            val parsed = BigDecimal(value).stripTrailingZeros()
            if (parsed.signum() < 0 || parsed.scale() > 3 || parsed.scale() < -15) {
                null
            } else {
                Quantity(parsed.setScale(3).movePointRight(3).longValueExact())
            }
        } catch (e: NumberFormatException) {
            null
        } catch (e: ArithmeticException) {
            null
        }
    }
}
