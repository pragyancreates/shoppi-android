package com.shoppi.data.documents

import android.content.Context
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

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
