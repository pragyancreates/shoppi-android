package com.shoppi.data.documents

import android.content.Context
import android.os.CancellationSignal
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine

/** Keep the receiver-visible filename while giving every grant its own path. */
fun newShareFile(context: Context, folder: String, name: String): File {
    require(folder in setOf("statements", "daybook", "receipts", "invoices", "purchase-orders"))
    require(name == File(name).name && name.endsWith(".pdf"))
    val root = File(context.cacheDir, folder)
    root.mkdirs()
    // Allow delayed readers a day. Only sweep directories we allocated.
    val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
    root.listFiles()?.asSequence()
        ?.filter { it.name.startsWith("share-") && it.lastModified() < cutoff }
        ?.take(16)?.forEach { it.deleteRecursively() }
    val snapshot = File(root, "share-${UUID.randomUUID()}")
    check(snapshot.mkdir()) { "Cannot create a private document snapshot." }
    return File(snapshot, name)
}

/** Called inside the share action's IO context. Propagate screen dismissal to the page loop. */
suspend fun writeShareFile(file: File, render: (OutputStream, CancellationSignal) -> Unit): File =
    suspendCancellableCoroutine { continuation ->
        val signal = CancellationSignal()
        continuation.invokeOnCancellation { signal.cancel() }
        continuation.resumeWith(runCatching {
            try {
                signal.throwIfCanceled()
                file.outputStream().use { render(it, signal) }
                signal.throwIfCanceled()
                file
            } catch (failure: Throwable) {
                file.delete()
                file.parentFile?.delete()
                throw failure
            }
        })
    }
