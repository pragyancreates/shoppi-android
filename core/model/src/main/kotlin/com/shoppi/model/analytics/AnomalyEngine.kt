package com.shoppi.model.analytics

import com.shoppi.model.stock.AnalyticsMovementKind
import com.shoppi.model.stock.formatQuantityMilli
import java.math.BigInteger
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/**
 * Port of web `src/lib/anomaly-engine.ts` (read-only source of truth):
 * quantity-spike, frequent-adjustment and unusual-timing detectors over
 * stock movements. Quantities are milli-units end to end; spike thresholds
 * compare by exact integer cross-multiplication against the prior-history
 * mean instead of floating point (spec Dv4).
 */

enum class AnomalyType(val wire: String) {
    QUANTITY_SPIKE("quantity_spike"),
    FREQUENT_ADJUSTMENTS("frequent_adjustments"),
    UNUSUAL_TIMING("unusual_timing"),
}

enum class AnomalySeverity { WARNING, CRITICAL }

/** Web `AnomalyAlert` with `detectedAt` as epoch millis. */
data class AnomalyAlert(
    val movementId: String,
    val itemId: String,
    val type: AnomalyType,
    val severity: AnomalySeverity,
    val title: String,
    val description: String,
    val detectedAtMillis: Long,
)

/** Web dismissal key `"{type}-{movementId}"` (spec \u00A75.7). */
fun anomalyDismissKey(alert: AnomalyAlert): String =
    "${alert.type.wire}-${alert.movementId}"

private const val MIN_HISTORY = 5
private const val FREQUENT_WINDOW_DAYS = 7
private const val ONE_UNIT_MILLI = 1_000L

/**
 * Web `detectQuantitySpike`: flags when |qty| exceeds 3x the mean |qty| of
 * the prior movements (critical above 5x). The description ratio renders to
 * 1 decimal and the average as Math.round(avg) whole units (half-up);
 * quantities render via [formatQuantityMilli].
 */
private fun detectQuantitySpike(
    movement: ReorderMovementInput,
    priorCount: Int,
    sumAbs: BigInteger,
): AnomalyAlert? {
    if (priorCount < MIN_HISTORY) return null

    if (sumAbs.signum() == 0) return null

    val qtyAbs = abs(movement.quantityMilli)
    val n = BigInteger.valueOf(priorCount.toLong())
    // qty > 3 * (sum / n)  <=>  qty * n > 3 * sum (milli-exact, no float drift).
    val qtyTimesN = BigInteger.valueOf(qtyAbs) * n
    if (qtyTimesN <= sumAbs * BigInteger.valueOf(3)) return null
    val isCritical = qtyTimesN > sumAbs * BigInteger.valueOf(5)

    // (qty / avg).toFixed(1): round-half-up of qty*n/sum to tenths, exactly.
    val tenths = (qtyTimesN * BigInteger.valueOf(20) + sumAbs) /
        (sumAbs * BigInteger.valueOf(2))
    val ratio = "${tenths / BigInteger.TEN}.${tenths % BigInteger.TEN}"
    // Math.round(avgUnits) half-up: floor(sum / (1000*n) + 1/2).
    val avgRoundedUnits = (sumAbs + BigInteger.valueOf(500) * n) /
        (BigInteger.valueOf(ONE_UNIT_MILLI) * n)

    val qtyText = formatQuantityMilli(qtyAbs)
    return AnomalyAlert(
        movementId = movement.id,
        itemId = movement.itemId,
        type = AnomalyType.QUANTITY_SPIKE,
        severity = if (isCritical) AnomalySeverity.CRITICAL else AnomalySeverity.WARNING,
        title = "Quantity spike: $qtyText units",
        description = "This movement of $qtyText units is $ratio\u00D7 the average of " +
            "$avgRoundedUnits units for this item.",
        detectedAtMillis = movement.createdAtMillis,
    )
}

/**
 * Web `detectFrequentAdjustments`: flags when the item has more than 3
 * ADJUSTED movements within [FREQUENT_WINDOW_DAYS] calendar days of
 * [nowMillis] (critical above 5). The MIN_HISTORY gate counts ALL of the
 * item's movements, not just the adjustments.
 */
private fun detectFrequentAdjustments(
    itemMovements: List<ReorderMovementInput>,
    nowMillis: Long,
): AnomalyAlert? {
    if (itemMovements.size < MIN_HISTORY) return null

    val now = java.time.Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault())
    var adjustmentCount = 0
    var latest: ReorderMovementInput? = null
    for (movement in itemMovements) {
        if (
            movement.kind == AnalyticsMovementKind.ADJUSTED &&
            now.fullDaysSince(movement.createdAtMillis) <=
            FREQUENT_WINDOW_DAYS
        ) {
            adjustmentCount++
            // Strictly greater preserves the first maximal element on ties,
            // matching the web's stable newest-first sort.
            if (latest == null || movement.createdAtMillis > latest.createdAtMillis) {
                latest = movement
            }
        }
    }
    if (adjustmentCount <= 3) return null
    val latestMovement = latest ?: return null

    return AnomalyAlert(
        movementId = latestMovement.id,
        itemId = latestMovement.itemId,
        type = AnomalyType.FREQUENT_ADJUSTMENTS,
        severity = if (adjustmentCount > 5) {
            AnomalySeverity.CRITICAL
        } else {
            AnomalySeverity.WARNING
        },
        title = "$adjustmentCount adjustments in $FREQUENT_WINDOW_DAYS days",
        description = "This item has been adjusted $adjustmentCount times in the last " +
            "$FREQUENT_WINDOW_DAYS days, which may indicate counting issues or process problems.",
        detectedAtMillis = latestMovement.createdAtMillis,
    )
}

/** Local weekend check (web `Date.getDay()` at the system zone). */
private fun isWeekend(epochMillis: Long, zone: ZoneId): Boolean {
    val day = Instant.ofEpochMilli(epochMillis)
        .atZone(zone)
        .dayOfWeek
    return day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY
}

/**
 * Web `detectUnusualTiming`: flags a weekend movement when strictly less
 * than 10% of the prior history falls on weekends. Warning only.
 */
private fun detectUnusualTiming(
    movement: ReorderMovementInput,
    priorCount: Int,
    weekendHistory: Int,
): AnomalyAlert? {
    if (priorCount < MIN_HISTORY) return null
    // weekendHistory / priorCount < 0.1  <=>  weekendHistory * 10 < priorCount.
    if (weekendHistory * 10L >= priorCount) return null

    return AnomalyAlert(
        movementId = movement.id,
        itemId = movement.itemId,
        type = AnomalyType.UNUSUAL_TIMING,
        severity = AnomalySeverity.WARNING,
        title = "Unusual weekend activity",
        description = "This movement occurred on a weekend, while only $weekendHistory of " +
            "$priorCount prior movements were on weekends.",
        detectedAtMillis = movement.createdAtMillis,
    )
}

/**
 * Web `analyzeMovements`: per item (ascending by creation time) each
 * movement is judged for spike/timing against its priors only; one
 * frequent-adjustments alert per item at most. Result sorted critical-first,
 * then detectedAt descending (stable for ties).
 */
fun analyzeMovements(
    movements: List<ReorderMovementInput>,
    nowMillis: Long,
    checkCancellation: () -> Unit = {},
): List<AnomalyAlert> {
    checkCancellation()
    val alerts = mutableListOf<AnomalyAlert>()
    val seen = mutableSetOf<String>()

    val zone = ZoneId.systemDefault()
    val byItem = LinkedHashMap<String, MutableList<ReorderMovementInput>>()
    movements.forEachIndexed { index, movement ->
        if ((index and 255) == 0) checkCancellation()
        byItem.getOrPut(movement.itemId) { ArrayList() }.add(movement)
    }
    for ((itemId, itemMoves) in byItem) {
        checkCancellation()
        itemMoves.sortBy { it.createdAtMillis }
        var priorQuantity = BigInteger.ZERO
        var priorWeekends = 0

        for (i in itemMoves.indices) {
            if ((i and 255) == 0) checkCancellation()
            val movement = itemMoves[i]

            detectQuantitySpike(movement, i, priorQuantity)?.let { spike ->
                if (seen.add("spike-${movement.id}")) alerts.add(spike)
            }
            if (isWeekend(movement.createdAtMillis, zone)) {
                detectUnusualTiming(movement, i, priorWeekends)?.let { timing ->
                    if (seen.add("timing-${movement.id}")) alerts.add(timing)
                }
                priorWeekends++
            }
            priorQuantity += BigInteger.valueOf(abs(movement.quantityMilli))
        }

        detectFrequentAdjustments(itemMoves, nowMillis)?.let { freq ->
            if (seen.add("freq-$itemId")) alerts.add(freq)
        }
    }

    checkCancellation()
    return alerts.sortedWith(
        compareBy<AnomalyAlert> {
            if (it.severity == AnomalySeverity.CRITICAL) 0 else 1
        }.thenByDescending { it.detectedAtMillis },
    )
}
