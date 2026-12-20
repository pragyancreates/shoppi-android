package com.shoppi.model.idempotency

import com.google.common.truth.Truth.assertThat
import java.math.BigDecimal
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

class FingerprintTest {
    @Test fun `object key order is ignored`() {
        val first = JsonObject(
            mapOf(
                "b" to JsonPrimitive(2),
                "a" to JsonObject(
                    mapOf(
                        "y" to JsonPrimitive("two"),
                        "x" to JsonPrimitive(1),
                    ),
                ),
            ),
        )
        val second = JsonObject(
            mapOf(
                "a" to JsonObject(
                    mapOf(
                        "x" to JsonPrimitive(1),
                        "y" to JsonPrimitive("two"),
                    ),
                ),
                "b" to JsonPrimitive(2),
            ),
        )

        assertThat(fingerprintInvoicePayload(first))
            .isEqualTo(fingerprintInvoicePayload(second))
    }

    @Test fun `array order is significant`() {
        val first = JsonObject(
            mapOf(
                "items" to JsonArray(
                    listOf(JsonPrimitive("a"), JsonPrimitive("b")),
                ),
            ),
        )
        val second = JsonObject(
            mapOf(
                "items" to JsonArray(
                    listOf(JsonPrimitive("b"), JsonPrimitive("a")),
                ),
            ),
        )

        assertThat(fingerprintInvoicePayload(first))
            .isNotEqualTo(fingerprintInvoicePayload(second))
    }

    @Test fun `volatile keys are ignored at any depth`() {
        val base = JsonObject(
            mapOf(
                "invoice_no" to JsonPrimitive("INV/1"),
                "items" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "description" to JsonPrimitive("Widget"),
                                "quantity" to JsonPrimitive(1),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val withVolatile = JsonObject(
            mapOf(
                "invoice_no" to JsonPrimitive("INV/1"),
                "idempotency_key" to JsonPrimitive("key-1"),
                "created_at" to JsonPrimitive("2026-01-01T00:00:00Z"),
                "updated_at" to JsonPrimitive("2026-01-02T00:00:00Z"),
                "timestamp" to JsonPrimitive(1700000000),
                "request_id" to JsonPrimitive("req-1"),
                "items" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "description" to JsonPrimitive("Widget"),
                                "quantity" to JsonPrimitive(1),
                                "updatedAt" to JsonPrimitive("2026-01-03T00:00:00Z"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        assertThat(fingerprintInvoicePayload(withVolatile))
            .isEqualTo(fingerprintInvoicePayload(base))
    }

    @Test fun `canonical encoding sorts keys and encodes primitives`() {
        val payload = JsonObject(
            mapOf(
                "b" to JsonPrimitive(2),
                "a" to JsonPrimitive("x"),
                "c" to JsonPrimitive(true),
                "d" to JsonNull,
            ),
        )

        assertThat(fingerprintInvoicePayload(payload))
            .isEqualTo("{\"a\":\"x\",\"b\":2,\"c\":true,\"d\":null}")
    }

    @Test fun `duplicate decision server true is match`() {
        assertThat(duplicateDecision("current", "stored", true))
            .isEqualTo(DuplicateDecision.MATCH)
        assertThat(duplicateDecision(null, null, true))
            .isEqualTo(DuplicateDecision.MATCH)
    }

    @Test fun `duplicate decision server false is conflict`() {
        assertThat(duplicateDecision("same", "same", false))
            .isEqualTo(DuplicateDecision.CONFLICT)
    }

    @Test fun `duplicate decision null server with equal local fingerprints is match`() {
        assertThat(duplicateDecision("same", "same", null))
            .isEqualTo(DuplicateDecision.MATCH)
    }

    @Test fun `duplicate decision null server with different local fingerprints is conflict`() {
        assertThat(duplicateDecision("current", "stored", null))
            .isEqualTo(DuplicateDecision.CONFLICT)
    }

    @Test fun `duplicate decision missing either local fingerprint is unknown`() {
        assertThat(duplicateDecision(null, "stored", null))
            .isEqualTo(DuplicateDecision.UNKNOWN)
        assertThat(duplicateDecision("current", null, null))
            .isEqualTo(DuplicateDecision.UNKNOWN)
        assertThat(duplicateDecision(null, null, null))
            .isEqualTo(DuplicateDecision.UNKNOWN)
    }

    @Test fun `duplicate decision empty local fingerprint is unknown`() {
        assertThat(duplicateDecision("", "stored", null))
            .isEqualTo(DuplicateDecision.UNKNOWN)
        assertThat(duplicateDecision("current", "", null))
            .isEqualTo(DuplicateDecision.UNKNOWN)
        assertThat(duplicateDecision("", "", null))
            .isEqualTo(DuplicateDecision.UNKNOWN)
        assertThat(duplicateDecision(" ", "stored", null))
            .isEqualTo(DuplicateDecision.UNKNOWN)
        assertThat(duplicateDecision("current", " ", null))
            .isEqualTo(DuplicateDecision.UNKNOWN)
    }

    @Test fun `all twelve website volatile keys are ignored at top level nested and in arrays`() {
        val volatileKeys = listOf(
            "idempotency_key",
            "idempotencyKey",
            "created_at",
            "createdAt",
            "updated_at",
            "updatedAt",
            "timestamp",
            "_timestamp",
            "saved_at",
            "savedAt",
            "request_id",
            "requestId",
        )
        for (key in volatileKeys) {
            val volatileValue = JsonPrimitive("volatile-value")

            val baseTop = JsonObject(mapOf("invoice_no" to JsonPrimitive("INV/1")))
            val withTop = JsonObject(
                mapOf("invoice_no" to JsonPrimitive("INV/1"), key to volatileValue),
            )
            assertThat(fingerprintInvoicePayload(withTop))
                .isEqualTo(fingerprintInvoicePayload(baseTop))

            val baseNested = JsonObject(
                mapOf(
                    "meta" to JsonObject(mapOf("note" to JsonPrimitive("x"))),
                ),
            )
            val withNested = JsonObject(
                mapOf(
                    "meta" to JsonObject(
                        mapOf("note" to JsonPrimitive("x"), key to volatileValue),
                    ),
                ),
            )
            assertThat(fingerprintInvoicePayload(withNested))
                .isEqualTo(fingerprintInvoicePayload(baseNested))

            val baseArray = JsonObject(
                mapOf(
                    "items" to JsonArray(
                        listOf(
                            JsonObject(mapOf("description" to JsonPrimitive("Widget"))),
                        ),
                    ),
                ),
            )
            val withArray = JsonObject(
                mapOf(
                    "items" to JsonArray(
                        listOf(
                            JsonObject(
                                mapOf(
                                    "description" to JsonPrimitive("Widget"),
                                    key to volatileValue,
                                ),
                            ),
                        ),
                    ),
                ),
            )
            assertThat(fingerprintInvoicePayload(withArray))
                .isEqualTo(fingerprintInvoicePayload(baseArray))
        }
    }

    @Test fun `equivalent numeric spellings fingerprint equally`() {
        fun payload(value: String) = JsonObject(
            mapOf("a" to JsonPrimitive(BigDecimal(value))),
        )

        val one = fingerprintInvoicePayload(payload("1"))
        assertThat(fingerprintInvoicePayload(payload("1.0"))).isEqualTo(one)
        assertThat(fingerprintInvoicePayload(payload("1.00"))).isEqualTo(one)
        assertThat(fingerprintInvoicePayload(payload("1e2")))
            .isEqualTo(fingerprintInvoicePayload(payload("100")))
    }

    @Test fun `number 1 differs from string 1`() {
        val number = JsonObject(mapOf("a" to JsonPrimitive(1)))
        val string = JsonObject(mapOf("a" to JsonPrimitive("1")))

        assertThat(fingerprintInvoicePayload(number))
            .isNotEqualTo(fingerprintInvoicePayload(string))
        assertThat(fingerprintInvoicePayload(number)).isEqualTo("{\"a\":1}")
        assertThat(fingerprintInvoicePayload(string)).isEqualTo("{\"a\":\"1\"}")
    }

    @Test fun `empty object and empty array fingerprint canonically`() {
        assertThat(fingerprintInvoicePayload(JsonObject(emptyMap()))).isEqualTo("{}")
        assertThat(fingerprintInvoicePayload(JsonArray(emptyList()))).isEqualTo("[]")
    }

    @Test fun `strings are escaped canonically`() {
        val payload = JsonObject(mapOf("a" to JsonPrimitive("x\"y\nz")))

        assertThat(fingerprintInvoicePayload(payload))
            .isEqualTo("{\"a\":\"x\\\"y\\nz\"}")
    }

    @Test fun `volatile key with object or array value is ignored`() {
        val base = JsonObject(mapOf("invoice_no" to JsonPrimitive("INV/1")))
        val withVolatileObject = JsonObject(
            mapOf(
                "invoice_no" to JsonPrimitive("INV/1"),
                "created_at" to JsonObject(mapOf("nested" to JsonPrimitive(1))),
            ),
        )
        val withVolatileArray = JsonObject(
            mapOf(
                "invoice_no" to JsonPrimitive("INV/1"),
                "requestId" to JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))),
            ),
        )

        assertThat(fingerprintInvoicePayload(withVolatileObject))
            .isEqualTo(fingerprintInvoicePayload(base))
        assertThat(fingerprintInvoicePayload(withVolatileArray))
            .isEqualTo(fingerprintInvoicePayload(base))
    }
}
