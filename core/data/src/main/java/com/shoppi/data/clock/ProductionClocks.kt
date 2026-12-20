package com.shoppi.data.clock

import android.os.SystemClock

/** Wall-clock time in epoch millis, for persisted timestamps. */
object WallClock : Clock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}

/** Monotonic elapsed-realtime millis, for durations and deadlines. */
object ElapsedRealtimeClock : Clock {
    override fun nowMillis(): Long = SystemClock.elapsedRealtime()
}
