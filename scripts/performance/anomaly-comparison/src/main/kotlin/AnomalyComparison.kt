import anomalycomparison.new.com.shoppi.model.analytics.AnomalyAlert as NewAlert
import anomalycomparison.new.com.shoppi.model.analytics.ReorderMovementInput as NewMovement
import anomalycomparison.new.com.shoppi.model.analytics.analyzeMovements as analyzeNew
import anomalycomparison.new.com.shoppi.model.stock.AnalyticsMovementKind as NewKind
import anomalycomparison.old.com.shoppi.model.analytics.AnomalyAlert as OldAlert
import anomalycomparison.old.com.shoppi.model.analytics.ReorderMovementInput as OldMovement
import anomalycomparison.old.com.shoppi.model.analytics.analyzeMovements as analyzeOld
import anomalycomparison.old.com.shoppi.model.stock.AnalyticsMovementKind as OldKind
import java.lang.management.ManagementFactory
import java.time.LocalDate
import java.time.ZoneId

private data class TrialMetrics(val nanos: Long, val cpuNanos: Long, val allocatedBytes: Long)
private data class AlertValue(
    val movementId: String,
    val itemId: String,
    val type: String,
    val severity: String,
    val title: String,
    val description: String,
    val detectedAtMillis: Long,
)

private fun OldAlert.value() = AlertValue(
    movementId, itemId, type.wire, severity.name, title, description, detectedAtMillis,
)

private fun NewAlert.value() = AlertValue(
    movementId, itemId, type.wire, severity.name, title, description, detectedAtMillis,
)

private fun sample(movementCount: Int, nowMillis: Long): Pair<List<OldMovement>, List<NewMovement>> {
    val zone = ZoneId.systemDefault()
    val day = 86_400_000L
    val old = ArrayList<OldMovement>(movementCount)
    val new = ArrayList<NewMovement>(movementCount)
    repeat(movementCount) { index ->
        val itemNumber = index % 160
        val sequence = index / 160
        val item = "item-$itemNumber"
        val adjusted = sequence % 5 != 0
        // Most adjustments qualify; the older tail provides a deterministic
        // mixture at and beyond the seven-full-day boundary.
        val daysAgo = when {
            !adjusted -> 30L + (sequence % 20)
            sequence % 17 == 0 -> 8L
            else -> (sequence + itemNumber).toLong() % 7L
        }
        val date = LocalDate.of(2026, 12, 15).minusDays(daysAgo)
        val instant = date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val id = "movement-$index"
        val quantity = if (sequence % 29 == 0) 100_000L else 1_000L
        val oldKind = if (adjusted) OldKind.ADJUSTED else OldKind.RECEIVED
        val newKind = if (adjusted) NewKind.ADJUSTED else NewKind.RECEIVED
        old += OldMovement(id, item, oldKind, quantity, instant)
        new += NewMovement(id, item, newKind, quantity, instant)
    }
    check(old.size == movementCount && new.size == movementCount)
    check(nowMillis > day)
    return old to new
}

private fun timed(block: () -> Unit): TrialMetrics {
    val bean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        ?: error("JDK does not expose com.sun.management.ThreadMXBean")
    check(bean.isCurrentThreadCpuTimeSupported) { "Current-thread CPU time is unsupported" }
    check(bean.isThreadAllocatedMemorySupported) { "Thread allocation counters are unsupported" }
    if (!bean.isThreadAllocatedMemoryEnabled) bean.isThreadAllocatedMemoryEnabled = true
    val id = Thread.currentThread().id
    val cpuBefore = bean.currentThreadCpuTime
    val allocatedBefore = bean.getThreadAllocatedBytes(id)
    val start = System.nanoTime()
    block()
    val elapsed = System.nanoTime() - start
    return TrialMetrics(
        elapsed,
        bean.currentThreadCpuTime - cpuBefore,
        bean.getThreadAllocatedBytes(id) - allocatedBefore,
    )
}

fun main() {
    val zone = ZoneId.systemDefault()
    val nowMillis = LocalDate.of(2026, 12, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    val (oldMovements, newMovements) = sample(64_000, nowMillis)
    val oldRun = { analyzeOld(oldMovements, nowMillis).map { it.value() } }
    val newRun = { analyzeNew(newMovements, nowMillis).map { it.value() } }

    repeat(8) { if (it % 2 == 0) oldRun() else newRun() }
    check(oldRun() == newRun()) { "Full ordered alert equality failed before trials" }

    val oldTrials = ArrayList<TrialMetrics>()
    val newTrials = ArrayList<TrialMetrics>()
    repeat(15) { trial ->
        val oldFirst = trial % 2 == 0
        val first = if (oldFirst) timed { oldRun() } else timed { newRun() }
        val second = if (oldFirst) timed { newRun() } else timed { oldRun() }
        if (oldFirst) {
            oldTrials += first
            newTrials += second
        } else {
            newTrials += first
            oldTrials += second
        }
        check(oldRun() == newRun()) { "Full ordered alert equality failed at paired trial $trial" }
    }

    fun median(values: List<Long>) = values.sorted()[values.size / 2]
    println("engine=anomaly-comparison")
    println("base=afd040edf5916f3f2bd9e0c8c096fff7e013cbf4")
    println("candidate=${System.getenv("GITHUB_SHA") ?: "local-checkout"}")
    println("workload=64000 movements; 160 items; deterministic mixed kinds and 7/8+ day ages")
    println("warmup=8 interleaved calls; pairedTrials=15; firstSideAlternates=true")
    println("equalityGate=PASS; orderedAlerts=${oldRun().size}")
    println("metrics=wall-ns,thread-cpu-ns,thread-allocated-bytes; sampled on the calling thread")
    for (i in oldTrials.indices) {
        val old = oldTrials[i]
        val new = newTrials[i]
        println(
            "trial=${i + 1},oldWallNs=${old.nanos},newWallNs=${new.nanos}," +
                "oldCpuNs=${old.cpuNanos},newCpuNs=${new.cpuNanos}," +
                "oldAllocatedBytes=${old.allocatedBytes},newAllocatedBytes=${new.allocatedBytes}",
        )
    }
    for ((name, values) in listOf("old" to oldTrials, "new" to newTrials)) {
        println(
            "median.$name,wallNs=${median(values.map { it.nanos })}," +
                "cpuNs=${median(values.map { it.cpuNanos })}," +
                "allocatedBytes=${median(values.map { it.allocatedBytes })}",
        )
    }
    println("limitations=single hosted runner/JVM; no timing threshold; allocation counters are JVM-dependent; workload is synthetic")
}
