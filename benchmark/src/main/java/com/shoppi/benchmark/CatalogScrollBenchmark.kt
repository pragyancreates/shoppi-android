package com.shoppi.benchmark

import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.benchmark.BenchAppDriver.swipeCatalog
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Eight-item harness smoke. See WorkloadBenchmark for catalog paging measurements. */
@RunWith(AndroidJUnit4::class)
class CatalogScrollBenchmark {
    @get:Rule val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun catalogScroll() {
        val device = BenchAppDriver.device()
        benchmarkRule.measureScenario(device, BenchAppDriver.Fixture.SMOKE, listOf(FrameTimingMetric())) {
            // Include navigation to guarantee work even at widths where eight cards fit.
            BenchAppDriver.openCatalog(device)
            repeat(3) { device.swipeCatalog() }
        }
    }
}
