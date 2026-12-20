package com.shoppi.benchmark

import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold-start macrobenchmark on the external (release-like) app process.
 *
 * The target is installed fresh by the connected-test runner (onboarding
 * Welcome state); synthetic data only. Numbers are evidence only (spec Dv3).
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    init {
        // Work around trace processor HTTP keep-alive hang on the physical device.
        System.setProperty("http.keepAlive", "false")
    }

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun coldStartupToFirstFrame() {
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(StartupTimingMetric()),
            iterations = 5,
            startupMode = StartupMode.COLD,
            setupBlock = {
                pressHome()
            },
        ) {
            startActivityAndWait()
        }
    }

    companion object {
        const val TARGET_PACKAGE = "com.shoppi.app"
    }
}
