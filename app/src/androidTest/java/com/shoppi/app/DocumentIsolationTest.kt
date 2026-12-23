package com.shoppi.app

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.shoppi.data.documents.newShareFile
import com.shoppi.data.documents.writeShareFile
import com.shoppi.feature.catalog.print.LabelItem
import com.shoppi.feature.catalog.print.LabelPrintAdapter
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DocumentIsolationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val labels = List(100) { LabelItem("Item $it", "SKU$it", null) }

    /** Interactive Samsung check: pass -e spoolPages 1 or 100 and save in the system UI. */
    @Test fun openSystemSpooler() {
        val count = InstrumentationRegistry.getArguments().getString("spoolPages")?.toInt()
        org.junit.Assume.assumeTrue(count != null)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var job: android.print.PrintJob
            scenario.onActivity { activity ->
                job = activity.getSystemService(android.print.PrintManager::class.java)!!.print(
                    "Shoppi38-$count",
                    LabelPrintAdapter(activity, labels.take(requireNotNull(count))),
                    LabelPrintAdapter.labelPrintAttributes(),
                )
            }
            val deadline = android.os.SystemClock.elapsedRealtime() + 180_000
            while (!job.isCompleted && !job.isFailed && !job.isCancelled &&
                android.os.SystemClock.elapsedRealtime() < deadline
            ) android.os.SystemClock.sleep(500)
            // Save as PDF can discard the printer job after exporting. Check the file separately.
            assertTrue(job.isCompleted || job.isCancelled)
        }
    }

    @Test fun verifySavedPdf() {
        val expected = InstrumentationRegistry.getArguments().getString("expectedPages")?.toInt()
        org.junit.Assume.assumeTrue(expected != null)
        val file = File(context.cacheDir, "saved-38.pdf")
        PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use {
            assertEquals(expected, it.pageCount)
        }
    }

    @Test fun delayedReceiverReadsBothSameNameStatements() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val exports = listOf("customer A", "customer B").map { customer ->
                pool.submit<File> {
                    runBlocking {
                        writeShareFile(newShareFile(context, "statements", "Statement_Asha.pdf")) { out, _ ->
                            out.write(customer.toByteArray())
                        }
                    }
                }
            }
            val files = exports.map { it.get(10, TimeUnit.SECONDS) }
            val uris = files.map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) }
            assertNotEquals(uris.first(), uris.last())
            assertEquals(listOf("customer A", "customer B"), uris.map {
                assertEquals("Statement_Asha.pdf", it.lastPathSegment)
                context.contentResolver.openInputStream(it)!!.bufferedReader().use { reader -> reader.readText() }
            })
            files.forEach { it.delete() }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun write(
        fd: ParcelFileDescriptor,
        pages: Array<PageRange>,
        items: List<LabelItem> = labels,
        during: (CancellationSignal) -> Unit = {},
    ): Throwable? {
        val adapter = LabelPrintAdapter(context, items)
        val signal = CancellationSignal()
        val done = CountDownLatch(1)
        val calls = AtomicInteger()
        var error: Throwable? = null
        adapter.writeSelection(pages, fd, signal) {
            error = it
            calls.incrementAndGet()
            done.countDown()
        }
        during(signal)
        assertTrue(done.await(30, TimeUnit.SECONDS))
        assertEquals(1, calls.get())
        assertFalse(fd.fileDescriptor.valid())
        return error
    }

    @Test fun singleSparseAndFullJobs() {
        for ((pages, count) in listOf(
            arrayOf(PageRange(4, 4)) to 1,
            arrayOf(PageRange(0, 0), PageRange(98, 99)) to 3,
            arrayOf(PageRange.ALL_PAGES) to 100,
        )) {
            val pdf = File.createTempFile("printed", ".pdf", context.cacheDir)
            try {
                assertNull(write(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_WRITE_ONLY), pages))
                PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use {
                    assertEquals(count, it.pageCount)
                }
            } finally {
                pdf.delete()
            }
        }
    }

    @Test fun cancelAfterFirstBytesAndFailReadOnlyDestination() {
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        val all = arrayOf(PageRange.ALL_PAGES)
        ParcelFileDescriptor.AutoCloseInputStream(reader).use { input ->
            // Exceed the phone's pipe capacity even with compressed label content.
            val error = write(writer, all, List(400) { labels[it % labels.size] }) { signal ->
                val poll = android.system.StructPollfd().apply {
                    fd = reader.fileDescriptor
                    events = android.system.OsConstants.POLLIN.toShort()
                }
                assertTrue(android.system.Os.poll(arrayOf(poll), 20000) > 0)
                assertEquals(37, input.read())
                signal.cancel()
            }
            assertTrue(error is android.os.OperationCanceledException)
        }
        val pdf = File.createTempFile("readonly", ".pdf", context.cacheDir)
        try {
            assertTrue(write(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY), all) is java.io.IOException)
        } finally {
            pdf.delete()
        }
    }
}
