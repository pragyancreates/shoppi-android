package com.shoppi.scanner

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Test

class PhotoSelectionTest {
    @Test fun reverseCompletionAndDismissalCannotPublish() = runTest {
        val selection = PhotoSelection(this)
        val seen = mutableListOf<PhotoDecodeOutcome>()
        val old = CompletableDeferred<Unit>()
        selection.start({
            withContext(NonCancellable) { old.await() }
            PhotoDecodeOutcome.NoBarcode
        }) { seen.add(it) }
        yield()
        val latest = PhotoDecodeOutcome.Decoded("NEW")
        selection.start({ latest }) { seen.add(it) }
        yield()
        old.complete(Unit)
        yield()
        selection.start({ PhotoDecodeOutcome.NoBarcode }) { seen.add(it) }
        selection.cancel()
        yield()
        assertThat(seen).containsExactly(latest)
    }
}
