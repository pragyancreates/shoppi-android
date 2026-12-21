package com.shoppi.benchmark

import android.view.KeyEvent
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Searchable
import androidx.test.uiautomator.SearchCondition
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until
import com.shoppi.benchmark.BenchAppDriver.PACKAGE
import com.shoppi.benchmark.BenchAppDriver.WAIT_MS
import com.shoppi.benchmark.BenchAppDriver.requireText
import com.shoppi.benchmark.BenchAppDriver.requireVisible
import java.util.regex.Pattern

internal class ListActions(private val device: UiDevice) {
    private val field = By.clazz("android.widget.EditText").pkg(PACKAGE)
    private val row = By.text(Pattern.compile("BINV-[0-9]{4}")).pkg(PACKAGE)
    private val settled = By.res("benchmarkListSettled").pkg(PACKAGE)

    private fun stableBounds(selector: androidx.test.uiautomator.BySelector): android.graphics.Rect {
        var previous: android.graphics.Rect? = null
        return device.wait(object : SearchCondition<android.graphics.Rect>() {
            override fun apply(searchable: Searchable): android.graphics.Rect? {
                val bounds = try {
                    searchable.findObject(selector)?.visibleBounds?.takeUnless { it.isEmpty }
                } catch (_: StaleObjectException) { null }
                val stable = bounds?.takeIf { it == previous }
                previous = bounds
                return stable
            }
        }, WAIT_MS) ?: error("No stable bounds: $selector")
    }

    fun openKeyboard() {
        val ime = device.executeShellCommand("settings get secure default_input_method")
            .trim().substringBefore('/')
        check(ime.isNotBlank() && ime != "null" && !device.hasObject(By.pkg(ime)))
        device.requireVisible(field).click()
        stableBounds(By.pkg(ime))
        device.requireVisible(By.clazz("android.widget.EditText").pkg(PACKAGE).focused(true))
    }

    fun run(stage: String, phase: String) = recordLatency("$phase-$stage") {
        android.util.Log.i("ShoppiProbe", "begin=$phase-$stage")
        when (stage) {
            "keyboard" -> openKeyboard()
            "search" -> {
                val keys = intArrayOf(KeyEvent.KEYCODE_V, KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_0,
                    KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_4)
                // Ticket 15 burst probe: bypass UiDevice's idle wait between keys.
                val automation = androidx.test.platform.app.InstrumentationRegistry
                    .getInstrumentation().uiAutomation
                fun send(key: Int) {
                    check(automation.injectInputEvent(KeyEvent(KeyEvent.ACTION_DOWN, key), false))
                    check(automation.injectInputEvent(KeyEvent(KeyEvent.ACTION_UP, key), false))
                }
                keys.forEach { send(it) }
                recordLatency("$phase-last-key-to-row") {
                    send(KeyEvent.KEYCODE_2)
                    device.requireText("BINV-0042", 30_000)
                    check(device.requireVisible(field).text.equals("v-0042", ignoreCase = true))
                    check(device.findObjects(row).single().text == "BINV-0042")
                }
            }
            "fling" -> flingAndReturn()
            "suppliers" -> {
                BenchAppDriver.navigate(device, "Suppliers")
                device.requireText("Bench Supplier", 45_000)
            }
            else -> error("Unknown stage")
        }
        android.util.Log.i("ShoppiProbe", "end=$phase-$stage")
    }

    private fun flingAndReturn() {
        val viewport = stableBounds(settled)
        var previous = 1000
        repeat(5) {
            check(device.swipe(viewport.centerX(), viewport.bottom - 10,
                viewport.centerX(), viewport.top + 10, 12))
            stableBounds(settled)
            val newest = device.findObjects(row).maxOf { it.text.takeLast(4).toInt() }
            check(newest < previous) { "Fling did not advance" }
            previous = newest
        }
        val anchor = device.findObjects(row).minBy { kotlin.math.abs(it.visibleBounds.centerY() - viewport.centerY()) }
        val number = anchor.text
        val y = anchor.visibleBounds.centerY()
        android.util.Log.i("ShoppiProbe", "detail-open")
        anchor.click()
        device.requireText("Print / Share")
        device.requireText(number)
        android.util.Log.i("ShoppiProbe", "detail-return")
        // Samsung can report false even when the app processes Back. Never inject
        // a second Back: require the actual detail exit and restored list below.
        device.pressBack()
        check(device.wait(Until.gone(BenchAppDriver.text("Print / Share")), WAIT_MS))
        device.requireVisible(field)
        stableBounds(settled)
        val delta = stableBounds(BenchAppDriver.text(number)).centerY() - y
        android.util.Log.i("ShoppiProbe", "anchorDeltaPx=$delta")
        check(kotlin.math.abs(delta) <= 1) { "Invoice anchor moved" }
    }
}
