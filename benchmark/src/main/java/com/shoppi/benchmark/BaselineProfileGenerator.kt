package com.shoppi.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline profile generator (M21 T6) for the R8-minified, non-debuggable
 * "benchmark" variant (same R8 config as release). External UI only:
 * cold startup to the onboarding Welcome screen, then UI-driven onboarding,
 * login, dashboard and catalog open/scroll once the app is installed fresh.
 *
 * Synthetic data only. Output is pulled from the connected test's
 * additional output dir and committed to app/src/main/baseline-prof.txt.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun startupAndCoreJourney() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        // Seed onboarding + login + catalog via UI outside capture so the
        // captured journey exercises the unlocked shell deterministically.
        BenchAppDriver.ensureSeeded(device)

        baselineProfileRule.collect(
            packageName = BenchAppDriver.PACKAGE,
            includeInStartupProfile = true,
            maxIterations = 8,
            stableIterations = 2,
        ) {
            pressHome()
            killProcess()
            startActivityAndWait()
            BenchAppDriver.loginIfNeeded(device)
            check(device.clickText("Stock", 5_000)) { "Stock tab not found" }
            check(device.waitText("Product Catalog", 5_000)) { "Catalog not opened" }
            device.waitForIdle(500)
            val w = device.displayWidth
            val h = device.displayHeight
            device.swipe(w / 2, (h * 0.76).toInt(), w / 2, (h * 0.26).toInt(), 250)
            device.waitForIdle(500)
        }
    }
}
