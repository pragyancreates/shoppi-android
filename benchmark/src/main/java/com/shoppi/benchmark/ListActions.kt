package com.shoppi.benchmark

import android.view.KeyEvent
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.shoppi.benchmark.BenchAppDriver.PACKAGE
import com.shoppi.benchmark.BenchAppDriver.WAIT_MS
import com.shoppi.benchmark.BenchAppDriver.requireText
import com.shoppi.benchmark.BenchAppDriver.requireVisible
import java.util.regex.Pattern

internal class ListActions(private val device: UiDevice) {
    private val field = By.clazz("android.widget.EditText").pkg(PACKAGE)
    private val row = By.text(Pattern.compile("BINV-[0-9]{4}")).pkg(PACKAGE)

    fun openKeyboard() {
        val ime = device.executeShellCommand("settings get secure default_input_method")
            .trim().substringBefore('/')
        check(ime.isNotBlank() && ime != "null" && !device.hasObject(By.pkg(ime)))
        device.requireVisible(field).click()
        device.requireVisible(By.pkg(ime), WAIT_MS)
        device.requireVisible(By.clazz("android.widget.EditText").pkg(PACKAGE).focused(true))
    }

    fun run(stage: String, phase: String) = recordLatency("$phase-$stage") {
        android.util.Log.i("ShoppiProbe", "begin=$phase-$stage")
        when (stage) {
            "keyboard" -> openKeyboard()
            "search" -> {
                val keys = intArrayOf(KeyEvent.KEYCODE_V, KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_0,
                    KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_4)
                keys.forEach { check(device.pressKeyCode(it)) }
                recordLatency("$phase-last-key-to-row") {
                    check(device.pressKeyCode(KeyEvent.KEYCODE_2))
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
        val viewport = device.requireVisible(By.scrollable(true).pkg(PACKAGE)).visibleBounds
        var previous = 1000
        repeat(5) {
            check(device.swipe(viewport.centerX(), viewport.bottom - 10,
                viewport.centerX(), viewport.top + 10, 12))
            device.waitForIdle(5_000)
            val newest = device.findObjects(row).maxOf { it.text.takeLast(4).toInt() }
            check(newest < previous) { "Fling did not advance" }
            previous = newest
        }
        val anchor = device.findObjects(row).minBy { kotlin.math.abs(it.visibleBounds.centerY() - viewport.centerY()) }
        val number = anchor.text
        val y = anchor.visibleBounds.centerY()
        anchor.click()
        device.requireText("Print / Share")
        device.requireText(number)
        check(device.pressBack())
        check(device.wait(Until.gone(BenchAppDriver.text("Print / Share")), WAIT_MS))
        device.requireVisible(field)
        check(device.requireText(number).visibleBounds.centerY() == y) { "Invoice anchor moved" }
    }
}
