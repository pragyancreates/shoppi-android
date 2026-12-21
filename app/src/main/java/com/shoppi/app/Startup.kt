package com.shoppi.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class StartupCompany(val completed: Boolean, val exists: Boolean)

/** Called under the graph init mutex by foreground and headless starts alike. */
internal suspend fun validateStartup(
    build: suspend () -> Unit,
    repair: suspend () -> Unit,
    readCompany: suspend () -> StartupCompany,
    publish: () -> Unit,
): StartupCompany {
    build()
    repair()
    val company = readCompany()
    currentCoroutineContext().ensureActive()
    publish()
    return company
}

/** Each dialog can release only its own attempt. Success exits the loop permanently. */
internal suspend fun awaitStartup(
    attempt: suspend () -> StartupCompany,
    showRetry: ((() -> Unit)?) -> Unit,
): StartupCompany {
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            val company = attempt()
            currentCoroutineContext().ensureActive()
            return company
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            val retry = CompletableDeferred<Unit>()
            showRetry { retry.complete(Unit) }
            try {
                retry.await()
            } finally {
                showRetry(null)
            }
        }
    }
}
