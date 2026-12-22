package com.shoppi.designsystem

import androidx.lifecycle.SavedStateHandle
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class CsvExportTest {
    @get:Rule val folder = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private val cache get() = folder.root
    private fun drain() = dispatcher.scheduler.advanceUntilIdle()
    private fun model(saved: SavedStateHandle = SavedStateHandle()) =
        CsvExportModel(saved).also { it.io = dispatcher }

    @Before fun setup() = Dispatchers.setMain(dispatcher)
    @After fun teardown() = Dispatchers.resetMain()

    @Test fun recreationAndRestoredPickerUseOneFrozenSnapshot() {
        val saved = SavedStateHandle()
        val vm = model(saved)
        val launches = mutableListOf<String>()
        vm.start(cache, "January.csv") { out -> repeat(100_000) { out.write("January,₹0.01\n") } }
        vm.start(cache, "February.csv") { error("duplicate") }
        drain()
        vm.launchPicker(cache) { launches.add(it) }
        vm.launchPicker(cache) { launches.add(it) }
        val id = checkNotNull(saved.get<String>("pendingCsvId"))
        assertEquals(36, id.length)
        val restored = model(SavedStateHandle(mapOf("pendingCsvId" to id)))
        restored.launchPicker(cache) { launches.add(it) }
        val output = ByteArrayOutputStream()
        restored.finish(cache, { output })
        restored.finish(cache, { error("second result") })
        drain()
        assertEquals(listOf("January.csv"), launches)
        assertEquals("January,₹0.01\n".repeat(100_000), output.toString("UTF-8"))
        assertEquals(ExportPhase.Done, restored.phase.value)
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun fullDiskCancelMissingCacheAndRetry() {
        val vm = model()
        vm.start(cache, "test.csv") { throw IOException("ENOSPC") }
        drain()
        assertEquals(ExportPhase.Failed, vm.phase.value)
        for (attempt in 1..4) {
            assertTrue(cache.listFiles()!!.isEmpty())
            vm.phase.value = ExportPhase.Idle
            vm.start(cache, "test.csv") { it.write("ok") }
            drain()
            vm.launchPicker(cache) {}
            when (attempt) {
                1 -> vm.finish(cache, null)
                2 -> vm.finish(cache, { object : OutputStream() {
                    override fun write(b: Int) { throw IOException("ENOSPC") }
                } })
                3 -> {
                    cache.listFiles()!!.single().delete()
                    vm.finish(cache, { error("must not open destination") })
                }
                else -> vm.finish(cache, { ByteArrayOutputStream() })
            }
            drain()
            val expected = when (attempt) {
                1 -> ExportPhase.Cancelled
                4 -> ExportPhase.Done
                else -> ExportPhase.Failed
            }
            assertEquals(expected, vm.phase.value)
        }
        assertTrue(cache.listFiles()!!.isEmpty())
    }
}
