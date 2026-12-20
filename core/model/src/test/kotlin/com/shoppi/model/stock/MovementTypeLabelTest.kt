package com.shoppi.model.stock

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Hoisted from feature:catalog MovementTimeline.kt:44-48 (shipped):
 * sale -> Shipped; purchase/return/invoice_reversal -> Received; else Adjusted.
 */
class MovementTypeLabelTest {

    @Test fun labelTable() {
        assertThat(movementTypeLabel("sale")).isEqualTo("Shipped")
        assertThat(movementTypeLabel("purchase")).isEqualTo("Received")
        assertThat(movementTypeLabel("return")).isEqualTo("Received")
        assertThat(movementTypeLabel("invoice_reversal")).isEqualTo("Received")
        assertThat(movementTypeLabel("opening")).isEqualTo("Adjusted")
        assertThat(movementTypeLabel("adjustment")).isEqualTo("Adjusted")
        assertThat(movementTypeLabel("something_else")).isEqualTo("Adjusted")
        assertThat(movementTypeLabel("")).isEqualTo("Adjusted")
    }
}
