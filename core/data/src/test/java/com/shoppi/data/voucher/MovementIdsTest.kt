package com.shoppi.data.voucher

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.UUID

/** Wave #5 Dv9: deterministic local movement ids match PostgreSQL md5(text)::uuid exactly. */
class MovementIdsTest {

    @Test
    fun `sale movement id is raw md5 uuid of sale invoice line seed`() {
        val id = MovementIds.saleMovementId("inv-1", "line-1")
        assertThat(id).isEqualTo("bdcfd9c5-89fa-023e-10ff-4da917ebb195")
        assertThat(UUID.fromString(id).toString()).isEqualTo(id)
        assertThat(MovementIds.saleMovementId("inv-1", "line-1")).isEqualTo(id)
    }

    @Test
    fun `receive movement id is raw md5 uuid of receive receipt line seed`() {
        val id = MovementIds.receiveMovementId("rcpt-1", "rline-1")
        assertThat(id).isEqualTo("4d71fdd0-67db-9157-d9d8-b55c52cc16db")
        assertThat(UUID.fromString(id).toString()).isEqualTo(id)
        assertThat(MovementIds.receiveMovementId("rcpt-1", "rline-1")).isEqualTo(id)
    }
}
