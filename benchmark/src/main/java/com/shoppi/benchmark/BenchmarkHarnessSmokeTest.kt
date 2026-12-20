package com.shoppi.benchmark

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.shoppi.benchmark.BenchAppDriver.requireText
import com.shoppi.benchmark.BenchAppDriver.requireVisible
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies fixture shape, idempotent preparation and real app visibility without Perfetto. */
@RunWith(AndroidJUnit4::class)
class BenchmarkHarnessSmokeTest {
    @Test
    fun offlineFirstRun() {
        val device = BenchAppDriver.device()
        launch(device)
        device.requireText(BenchAppDriver.ONBOARDING)
    }

    @Test
    fun seedFixture() {
        BenchAppDriver.prepare(BenchAppDriver.device(), requestedFixture())
    }

    @Test
    fun fixtureAndVisibleCatalog() {
        val fixture = requestedFixture()
        val device = BenchAppDriver.device()
        BenchAppDriver.prepare(device, fixture)
        BenchAppDriver.prepare(device, fixture)
        launch(device)
        BenchAppDriver.login(device)
        BenchAppDriver.openCatalog(device)
        val expectedItems = fixture.counts.substringBefore(" |")
        device.requireVisible(By.textStartsWith(expectedItems).pkg(BenchAppDriver.PACKAGE))
    }

    private fun requestedFixture(): BenchAppDriver.Fixture = BenchAppDriver.Fixture.valueOf(
        InstrumentationRegistry.getArguments().getString("benchmarkFixture", "SMOKE"),
    )

    private fun launch(device: UiDevice) {
        val started = device.executeShellCommand("am start -S -n ${BenchAppDriver.PACKAGE}/com.shoppi.app.MainActivity")
        check(!started.contains("Error") && !started.contains("Exception")) { started }
    }
}
