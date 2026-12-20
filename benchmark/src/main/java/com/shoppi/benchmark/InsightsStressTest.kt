package com.shoppi.benchmark

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.benchmark.BenchAppDriver.requireText
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InsightsStressTest {
    @Test
    fun baselineEnterAndBackTenTimes() {
        val device = BenchAppDriver.device()
        BenchAppDriver.prepare(device, BenchAppDriver.Fixture.BASELINE)
        val launch = device.executeShellCommand(
            "am start -S -n ${BenchAppDriver.PACKAGE}/com.shoppi.app.MainActivity",
        )
        check(!launch.contains("Error") && !launch.contains("Exception")) { launch }
        BenchAppDriver.login(device)
        device.requireText("Total SKUs")
        device.requireText("2000")
        // Wait for the same short idle interval before each memory sample.
        fun logMemory(label: String) {
            SystemClock.sleep(1_500)
            val memory = device.executeShellCommand("dumpsys -t 5 meminfo ${BenchAppDriver.PACKAGE}")
            val pss = TOTAL_PSS.find(memory)?.groupValues?.get(1)
            val javaHeap = JAVA_HEAP.find(memory)?.groupValues?.get(1)
            val nativeHeap = NATIVE_HEAP.find(memory)?.groupValues?.get(1)
            check(pss != null && javaHeap != null && nativeHeap != null) { "Missing app memory sample at $label" }
            Log.i("ShoppiBenchmark", "insights-stress $label pssKiB=$pss javaPssKiB=$javaHeap nativePssKiB=$nativeHeap")
        }

        logMemory("before")
        repeat(10) { index ->
            recordLatency("insights-stress-visit-${index + 1}") {
                BenchAppDriver.navigate(device, "AI Insights")
                device.requireText("AI insights")
                device.requireText("2000 orders", 30_000)
            }
            // UiDevice may report false even when Back was dispatched. Verify
            // the destination screen, which is the behavior this test needs.
            device.pressBack()
            device.waitForIdle(5_000)
            device.requireText(BenchAppDriver.DASHBOARD)
            logMemory("after-${index + 1}")
        }
    }

    private companion object {
        val TOTAL_PSS = Regex("TOTAL PSS:\\s*(\\d+)")
        val JAVA_HEAP = Regex("Java Heap:\\s*(\\d+)")
        val NATIVE_HEAP = Regex("Native Heap:\\s*(\\d+)")
    }
}
