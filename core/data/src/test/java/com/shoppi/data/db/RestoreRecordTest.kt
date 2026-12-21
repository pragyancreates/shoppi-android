package com.shoppi.data.db

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RestoreRecordTest {
    @Test fun roundTripPreservesDecisionAndBothIdentities() {
        for (commit in listOf(false, true)) {
            for (old in listOf(null, "a".repeat(64))) {
                val record = RestoreRecord(commit, "b".repeat(64), old)
                assertThat(RestoreRecord.decode(record.encode())).isEqualTo(record)
            }
        }
    }

    @Test fun malformedAndPartialDecisionsNeverBecomeFreshImports() {
        val encoded = RestoreRecord(false, "a".repeat(64), "b".repeat(64)).encode()
        val invalid = encoded.indices.map { encoded.take(it) } + listOf(
            encoded.replace("v1", "v2"), encoded.replace("prepare", "unknown"),
            encoded + "\n", encoded.dropLast(1) + "g",
        )
        invalid.forEach { check(runCatching { RestoreRecord.decode(it) }.isFailure) }
    }
}
