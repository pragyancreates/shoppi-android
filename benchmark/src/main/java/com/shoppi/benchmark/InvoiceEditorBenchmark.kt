package com.shoppi.benchmark

import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Small bounded reproduction of the original invoice editor harness journey. */
@RunWith(AndroidJUnit4::class)
class InvoiceEditorBenchmark {
    @get:Rule val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun openInvoiceEditor() {
        val device = BenchAppDriver.device()
        benchmarkRule.measureScenario(device, BenchAppDriver.Fixture.SMOKE, listOf(FrameTimingMetric())) {
            recordLatency("open-invoice-editor") { BenchAppDriver.openInvoiceEditor(device) }
        }
    }
}
