package com.shoppi.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import com.shoppi.designsystem.rememberCsvExport
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CsvExportRecreationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun recreateWhilePickerOpenAndDeliverOnce() {
        val launches = AtomicInteger()
        val completed = AtomicInteger()
        val request = AtomicInteger()
        val scenario = compose.activityRule.scenario
        val saved = Bundle()
        val output = File(compose.activity.cacheDir, "rotation-test.csv")
        val registry = object : ActivityResultRegistry(), ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry get() = this
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                assertEquals("January.csv", input)
                request.set(requestCode)
                launches.incrementAndGet()
            }
        }
        fun render() {
            scenario.onActivity { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
                        val export = rememberCsvExport("rotation", onSuccess = {
                            completed.incrementAndGet()
                        }) { error("export failed") }
                        LaunchedEffect(Unit) {
                            export("January.csv") { out ->
                                repeat(100_000) { out.write("₹0.01,January\n") }
                            }
                        }
                    }
                }
            }
        }
        try {
            render()
            compose.waitUntil(30_000) { launches.get() == 1 }
            scenario.onActivity { registry.onSaveInstanceState(saved) }
            scenario.recreate()
            scenario.onActivity { registry.onRestoreInstanceState(saved) }
            render()
            compose.waitForIdle()
            scenario.onActivity {
                registry.dispatchResult(request.get(), Activity.RESULT_OK, Intent().setData(Uri.fromFile(output)))
            }
            compose.waitUntil(30_000) { completed.get() == 1 }
            assertEquals(1, launches.get())
            assertEquals("₹0.01,January\n".repeat(100_000), output.readText())
        } finally {
            output.delete()
        }
    }
}
