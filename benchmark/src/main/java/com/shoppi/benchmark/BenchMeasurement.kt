package com.shoppi.benchmark

import android.os.SystemClock
import android.util.Log
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.Metric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice

internal fun iterations(): Int {
    // Keep the M21 HTTP workaround until a real run establishes whether it is still needed.
    System.setProperty("http.keepAlive", "false")
    // One iteration is for isolating the M21 capture hang only, never baseline evidence.
    val count = InstrumentationRegistry.getArguments().getString("benchmarkIterations", "5").toInt()
    require(count == 1 || count == 5) { "benchmarkIterations must be 1 (diagnostic) or 5 (baseline)" }
    return count
}

/**
 * [loginTimeoutMs] bounds only the untraced setup wait for the login
 * screen (default 15s); raise it only where first-launch bootstrap
 * work gates login appearance. The measured block is unchanged.
 */
internal fun MacrobenchmarkRule.measureScenario(
    device: UiDevice,
    fixture: BenchAppDriver.Fixture,
    metrics: List<Metric>,
    loginTimeoutMs: Long = BenchAppDriver.WAIT_MS,
    setup: MacrobenchmarkScope.() -> Unit = {},
    measure: MacrobenchmarkScope.() -> Unit,
) {
    BenchAppDriver.prepare(device, fixture)
    measureRepeated(
        packageName = BenchAppDriver.PACKAGE,
        metrics = metrics,
        compilationMode = CompilationMode.None(),
        iterations = iterations(),
        setupBlock = {
            pressHome()
            killProcess()
            startActivityAndWait()
            BenchAppDriver.login(device, loginTimeoutMs = loginTimeoutMs)
            setup()
        },
        measureBlock = measure,
    )
}

/** Observer-side wall time includes polling/input overhead. It is not a frame or trace metric. */
internal inline fun recordLatency(stage: String, operation: () -> Unit) {
    val start = SystemClock.elapsedRealtime()
    operation()
    Log.i("ShoppiBenchmark", "checkpoint=$stage elapsedMs=${SystemClock.elapsedRealtime() - start}")
}
