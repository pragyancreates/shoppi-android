package com.shoppi.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shoppi.benchmark.BenchAppDriver.requireText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun coldStartupToFirstFrame() {
        val device = BenchAppDriver.device()
        val destination = when (InstrumentationRegistry.getArguments().getString("benchmarkStartup", "seeded")) {
            "seeded" -> {
                BenchAppDriver.prepare(device, BenchAppDriver.Fixture.SMOKE)
                BenchAppDriver.LOGIN
            }
            // First run of the intentionally cloud-disabled variant skips M22's Mode Choice.
            // The caller must start with a fresh sandbox. Never clear it inside a measure block.
            "fresh" -> BenchAppDriver.ONBOARDING
            else -> error("benchmarkStartup must be seeded or fresh")
        }
        benchmarkRule.measureRepeated(
            packageName = BenchAppDriver.PACKAGE,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = CompilationMode.None(),
            startupMode = StartupMode.COLD,
            iterations = iterations(),
            setupBlock = { pressHome() },
        ) {
            recordLatency("cold-to-$destination") {
                startActivityAndWait()
                device.requireText(destination)
            }
        }
    }
}
