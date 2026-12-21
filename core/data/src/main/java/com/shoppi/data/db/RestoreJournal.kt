package com.shoppi.data.db

import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

internal enum class Boundary(val rollback: Boolean = false, val committed: Boolean = false) {
    STAGED, PREPARE_SYNCED, PREPARED, ORIGINAL_MOVED, REPLACED, COMMIT_SYNCED,
    ROLLBACK_COPIED(rollback = true), REINSTATED(rollback = true),
    COMMITTED(committed = true), BEFORE_READ(committed = true), REPROVED(committed = true),
    ROLLBACK_REMOVED(committed = true), CLEARED(committed = true)
}

/** Each digest identifies the complete checkpointed store, including company,
 * invoices and outbox. PREPARED always undoes an interrupted replacement.
 * COMMITTED is the only point at which a replacement wins over the original. */
internal data class RestoreRecord(val committed: Boolean, val candidate: String, val original: String?) {
    fun encode() = "v1:${if (committed) "commit" else "prepare"}:$candidate:${original ?: "-"}"

    companion object {
        private val digest = Regex("[a-f0-9]{64}")
        fun decode(text: String): RestoreRecord {
            val parts = text.split(':')
            check(parts.size == 4 && parts[0] == "v1" && parts[1] in setOf("prepare", "commit"))
            check(digest.matches(parts[2]))
            val original = parts[3].takeUnless { it == "-" }
            check(original == null || digest.matches(original))
            return RestoreRecord(parts[1] == "commit", parts[2], original)
        }
    }
}

internal class RestoreJournal(
    private val live: File,
    private val marker: File,
    private val rollback: File,
    private val boundary: (Boundary) -> Unit,
) {
    private val stage = File(live.path + ".restore-stage")
    private val pending = File(marker.path + ".new")
    private val established = File(live.path + ".established")
    private val sidecars = listOf("-wal", "-shm", "-journal")

    fun clean() = !marker.exists() && !rollback.exists() &&
        sidecars.none { File(rollback.path + it).exists() }

    fun pristine() = clean() && !live.exists() && !stage.exists() && !pending.exists() &&
        sidecars.none { File(live.path + it).exists() }

    // Independent of the key preferences. Losing both the main and the wrapped
    // key must not turn the next launch into first-run onboarding.
    fun wasOpened() = established.exists()

    fun rememberStore() {
        if (!wasOpened()) {
            check(established.createNewFile())
            syncDirectory()
        }
    }

    private fun syncDirectory() {
        val fd = Os.open(live.parent!!, OsConstants.O_RDONLY, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }

    private fun publish(source: File, destination: File) {
        Os.rename(source.path, destination.path)
        syncDirectory()
    }

    private fun record(value: RestoreRecord) {
        pending.outputStream().use {
            it.write(value.encode().toByteArray())
            it.fd.sync()
        }
        boundary(if (value.committed) Boundary.COMMIT_SYNCED else Boundary.PREPARE_SYNCED)
        check(RestoreRecord.decode(pending.readText()) == value)
        publish(pending, marker)
    }

    private suspend fun stage(source: File, digest: String) {
        check(RecoveryValidator.closedDigest(source) == digest)
        source.inputStream().use { input ->
            stage.outputStream().use { output ->
                check(input.copyTo(output) == source.length())
                output.fd.sync()
            }
        }
        check(RecoveryValidator.closedDigest(stage) == digest)
        check(RecoveryValidator.closedDigest(source) == digest)
        currentCoroutineContext().ensureActive()
    }

    suspend fun install(candidate: File, digest: String, key: ByteArray) {
        check(clean() && (live.exists() || pristine()))
        check(sidecars.none { File(live.path + it).exists() })
        val original = if (live.exists()) RecoveryValidator.closedDigest(live) else null
        val prepared = RestoreRecord(false, digest, original)
        stage(candidate, digest)
        syncDirectory()
        boundary(Boundary.STAGED)
        record(prepared)
        boundary(Boundary.PREPARED)
        if (original != null) {
            publish(live, rollback)
            check(RecoveryValidator.closedDigest(rollback) == original)
            boundary(Boundary.ORIGINAL_MOVED)
        }
        publish(stage, live)
        boundary(Boundary.REPLACED)
        RecoveryValidator.revalidate(live, key, digest)
        record(prepared.copy(committed = true))
        boundary(Boundary.COMMITTED)
    }

    private suspend fun reinstate(key: ByteArray, expected: String) {
        check(sidecars.none { File(live.path + it).exists() })
        RecoveryValidator.revalidate(rollback, key, expected)
        stage(rollback, expected)
        boundary(Boundary.ROLLBACK_COPIED)
        check(RecoveryValidator.closedDigest(stage) == expected)
        currentCoroutineContext().ensureActive()
        publish(stage, live)
        boundary(Boundary.REINSTATED)
    }

    suspend fun recover(key: ByteArray, readLive: suspend () -> Unit) {
        check(marker.isFile && marker.length() <= 160)
        val text = marker.readText()
        check(sidecars.none { File(rollback.path + it).length() > 0 })
        val expected = when {
            text.isEmpty() || text.matches(Regex("[0-9a-f]{64}")) -> {
                // Upgrade a legacy undo to a durable decision before publishing it.
                if (!live.exists() || (text.isEmpty() && live.isFile && live.length() in 1L..511L)) {
                    val old = RecoveryValidator.closedDigest(rollback)
                    RecoveryValidator.revalidate(rollback, key, old)
                    record(RestoreRecord(false, text.ifEmpty { old }, old))
                    reinstate(key, old)
                    old
                } else text.ifEmpty { RecoveryValidator.closedDigest(live) }
            }
            else -> {
                val state = RestoreRecord.decode(text)
                val old = state.original
                if (rollback.exists()) check(RecoveryValidator.closedDigest(rollback) == old)
                when {
                    state.committed -> state.candidate
                    old == null -> {
                        // Explicit import onto a new device has no previous store.
                        if (!live.exists()) {
                            RecoveryValidator.revalidate(stage, key, state.candidate)
                            publish(stage, live)
                        }
                        state.candidate
                    }
                    else -> {
                        if (rollback.exists()) reinstate(key, old)
                        old
                    }
                }
            }
        }
        RecoveryValidator.revalidate(live, key, expected)
        boundary(Boundary.BEFORE_READ)
        readLive()
        boundary(Boundary.REPROVED)
        currentCoroutineContext().ensureActive()
        check(RecoveryValidator.closedDigest(live) == expected)
        for (file in listOf(stage, pending) + sidecars.map { File(rollback.path + it) } + rollback) {
            if (file.exists()) check(file.delete())
        }
        syncDirectory()
        boundary(Boundary.ROLLBACK_REMOVED)
        check(RecoveryValidator.closedDigest(live) == expected)
        currentCoroutineContext().ensureActive()
        check(marker.delete())
        syncDirectory()
        boundary(Boundary.CLEARED)
    }
}
