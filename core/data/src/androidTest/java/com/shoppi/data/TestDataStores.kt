package com.shoppi.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File

/**
 * Creates test DataStores with scopes owned by the test.
 *
 * DataStore keeps an actor and a file lock until its scope is cancelled.
 * Instrumented tests that never cancel accumulate actors and locks across
 * the suite, which eventually crashes or stalls the single test process.
 * Call [close] in `@After` after the last DataStore read/write.
 */
class TestDataStores {

    private val scopes = mutableListOf<CoroutineScope>()

    fun create(file: File): DataStore<Preferences> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scopes += scope
        return PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
    }

    fun close() {
        scopes.forEach { it.cancel() }
        scopes.clear()
    }
}
