package com.shoppi.benchmark

import android.os.SystemClock
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Catalog scroll journey on the external (release-like) app process.
 *
 * State setup is UI-driven (onboarding/login taps + 8 synthetic
 * "Bench TV 01..08" items created through the item form); no
 * in-process seeding. Each measured iteration starts from a fresh
 * login and the top of the catalog list. Numbers are evidence only (Dv3).
 */
@RunWith(AndroidJUnit4::class)
class CatalogScrollBenchmark {
    init {
        // Work around trace processor HTTP keep-alive hang seen on the physical device.
        System.setProperty("http.keepAlive", "false")
    }

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun catalogScroll() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        BenchAppDriver.ensureSeeded(device)

        benchmarkRule.measureRepeated(
            packageName = BenchAppDriver.PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            iterations = 5,
            setupBlock = {
                pressHome()
                killProcess()
                startActivityAndWait()
                BenchAppDriver.loginIfNeeded(device)
            },
        ) {
            check(device.clickText("Stock", 5_000)) { "Stock tab not found" }
            check(device.waitText("Product Catalog", 5_000)) { "Catalog not opened" }
            device.waitForIdle(500)

            val w = device.displayWidth
            val h = device.displayHeight
            val fromY = (h * 0.76).toInt()
            val toY = (h * 0.26).toInt()
            repeat(3) {
                device.swipe(w / 2, fromY, w / 2, toY, 250)
                SystemClock.sleep(350)
            }
        }
    }
}
