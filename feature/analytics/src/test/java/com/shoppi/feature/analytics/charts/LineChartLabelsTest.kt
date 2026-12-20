package com.shoppi.feature.analytics.charts

import org.junit.Assert.assertEquals
import org.junit.Test

class LineChartLabelsTest {
    @Test
    fun keepsEndpointsAndDropsCollidingInteriorTicks() {
        assertEquals(
            listOf(20f, null, 60f, null, 100f),
            fitLineLabels(
                widths = listOf(20, 24, 20, 24, 20),
                centers = listOf(20f, 45f, 70f, 95f, 120f),
                start = 20f,
                end = 120f,
                gap = 6f,
            ),
        )
    }

    @Test
    fun centersAFittingSingleTickAndOmitsAnOversizedLabel() {
        assertEquals(listOf(40f), fitLineLabels(listOf(20), listOf(50f), 0f, 100f, 6f))
        assertEquals(listOf<Float?>(null), fitLineLabels(listOf(101), listOf(50f), 0f, 100f, 6f))
    }
}
