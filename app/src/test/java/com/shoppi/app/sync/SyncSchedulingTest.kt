package com.shoppi.app.sync

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** M23 T8 pure scheduling decisions (no WorkManager/Robolectric needed). */
class SyncSchedulingTest {
    @Test fun delayedValidationAndManualExpedition() {
        val edge = ValidationEdge()
        assertThat(edge.update(false)).isFalse()
        assertThat(edge.update(true)).isTrue()
        assertThat(edge.update(true)).isFalse()
        assertThat(edge.update(false)).isFalse()
        assertThat(edge.update(true)).isTrue()
        for (sdk in listOf(26, 30, 31, 35)) {
            for (trigger in com.shoppi.data.cloud.sync.SyncTrigger.values()) {
                assertThat(SyncScheduling.expedite(trigger, sdk))
                    .isEqualTo(sdk >= 31 && trigger.name == "MANUAL")
            }
        }
    }

    @Test fun `eligibility gate requires configured AND linked`() {
        assertThat(SyncScheduling.shouldEnqueue(configured = false, eligible = true)).isFalse()
        assertThat(SyncScheduling.shouldEnqueue(configured = true, eligible = false)).isFalse()
        assertThat(SyncScheduling.shouldEnqueue(configured = false, eligible = false)).isFalse()
        assertThat(SyncScheduling.shouldEnqueue(configured = true, eligible = true)).isTrue()
    }

    @Test fun `foreground throttle window is five minutes with first run exempt`() {
        val now = 10_000_000L
        assertThat(SyncScheduling.shouldThrottleForeground(now, null)).isFalse()
        assertThat(SyncScheduling.shouldThrottleForeground(now, now - 4 * 60_000L)).isTrue()
        assertThat(SyncScheduling.shouldThrottleForeground(now, now - 5 * 60_000L)).isFalse()
        assertThat(SyncScheduling.shouldThrottleForeground(now, now - 10 * 60_000L)).isFalse()
        assertThat(SyncScheduling.shouldThrottleForeground(now, now + 1_000L)).isTrue()
    }

    @Test fun `scheduling spec fields are pinned`() {
        assertThat(SyncScheduling.PERIODIC_INTERVAL_MINUTES).isEqualTo(15L)
        assertThat(SyncScheduling.UNIQUE_PERIODIC).isEqualTo("m23-sync-periodic")
        assertThat(SyncScheduling.UNIQUE_NOW).isEqualTo("m23-sync")
        assertThat(SyncScheduling.FOREGROUND_THROTTLE_MS).isEqualTo(300_000L)
        assertThat(SyncScheduling.KEY_TRIGGER).isEqualTo("m23_sync_trigger")
    }
}
