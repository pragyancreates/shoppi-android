package com.shoppi.data.documents

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

abstract class CachedPrintAdapter(context: Context) : PrintDocumentAdapter() {
    protected val appContext: Context = context.applicationContext

    abstract fun buildDocumentInfo(): PrintDocumentInfo
    abstract fun writePdfTo(
        output: OutputStream,
        pageIndices: List<Int>,
        cancellationSignal: CancellationSignal? = null,
    )

    final override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes?,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        if (cancellationSignal?.isCanceled == true) callback.onLayoutCancelled()
        else callback.onLayoutFinished(buildDocumentInfo(), newAttributes != oldAttributes)
    }

    fun resolvePageIndices(pages: Array<PageRange>): List<Int> {
        val all = 0 until buildDocumentInfo().pageCount
        if (pages.isEmpty() || PageRange.ALL_PAGES in pages) return all.toList()
        return pages.flatMap { it.start..minOf(it.end, all.last) }.distinct().ifEmpty { all.toList() }
    }

    final override fun onWrite(
        pages: Array<PageRange>,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback,
    ) {
        val requested = pages.ifEmpty { arrayOf(PageRange.ALL_PAGES) }
        writeSelection(requested, destination, cancellationSignal ?: CancellationSignal()) { failure ->
            when (failure) {
                null -> callback.onWriteFinished(requested)
                is OperationCanceledException -> callback.onWriteCancelled()
                else -> callback.onWriteFailed(failure.message)
            }
        }
    }

    /** Own the descriptor until close. Completion runs once on IO, outside the error handler. */
    fun writeSelection(
        pages: Array<PageRange>,
        destination: ParcelFileDescriptor,
        signal: CancellationSignal,
        complete: (Exception?) -> Unit,
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            val failure = try {
                ParcelFileDescriptor.AutoCloseOutputStream(destination).use { output ->
                    signal.throwIfCanceled()
                    val indices = resolvePageIndices(pages)
                    val pdf = File.createTempFile("print-", ".pdf", appContext.cacheDir)
                    try {
                        pdf.outputStream().use { writePdfTo(it, indices, signal) }
                        // A full spooler pipe can block indefinitely between cancellation checks.
                        // Poll before each PIPE_BUF-sized write, including the first.
                        val poll = StructPollfd().apply {
                            fd = destination.fileDescriptor
                            events = OsConstants.POLLOUT.toShort()
                        }
                        val descriptors = arrayOf(poll)
                        pdf.inputStream().use { input ->
                            val buffer = ByteArray(4096)
                            while (true) {
                                signal.throwIfCanceled()
                                val count = input.read(buffer)
                                if (count < 0) break
                                while (Os.poll(descriptors, 100) == 0) signal.throwIfCanceled()
                                signal.throwIfCanceled()
                                output.write(buffer, 0, count)
                            }
                        }
                    } finally {
                        pdf.delete()
                    }
                }
                signal.throwIfCanceled()
                null
            } catch (e: Exception) {
                if (signal.isCanceled) OperationCanceledException() else e
            }
            complete(failure)
        }
    }
}
