package com.shoppi.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.benchmark.BenchAppDriver.swipeCatalog
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Optional capture. Never treat a passing launch or a Perfetto trace as an ART profile. */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule val baselineProfileRule = BaselineProfileRule()

    @Test
    fun startupAndCoreJourney() {
        val device = BenchAppDriver.device()
        BenchAppDriver.prepare(device, BenchAppDriver.Fixture.SMOKE)
        baselineProfileRule.collect(
            packageName = BenchAppDriver.PACKAGE,
            includeInStartupProfile = true,
            maxIterations = 8,
            stableIterations = 2,
        ) {
            pressHome()
            killProcess()
            startActivityAndWait()
            BenchAppDriver.login(device)
            BenchAppDriver.openCatalog(device)
            device.swipeCatalog()
        }
    }
}
