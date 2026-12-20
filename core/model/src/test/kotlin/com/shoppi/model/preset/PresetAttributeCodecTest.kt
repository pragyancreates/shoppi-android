
package com.shoppi.model.preset

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.Quantity
import org.junit.Assert.assertThrows
import org.junit.Test

class PresetAttributeCodecTest {

    @Test fun `round trip preserves text number and bool values`() {
        val attrs = mapOf<String, PresetAttributeValue>(
            "capacity_ton" to PresetAttributeValue.Number(Quantity(1500)),
            "type" to PresetAttributeValue.Text("Split"),
            "warranty" to PresetAttributeValue.Bool(false),
            "litres" to PresetAttributeValue.Number(Quantity(20000)),
        )

        assertThat(PresetAttributeCodec.decode(PresetAttributeCodec.encode(attrs))).isEqualTo(attrs)
    }

    @Test fun `encode renders numbers without trailing zeros`() {
        assertThat(
            PresetAttributeCodec.encode(
                mapOf("capacity" to PresetAttributeValue.Number(Quantity(5000))),
            ),
        ).isEqualTo("{\"capacity\":5}")
        assertThat(
            PresetAttributeCodec.encode(
                mapOf("dose" to PresetAttributeValue.Number(Quantity(1))),
            ),
        ).isEqualTo("{\"dose\":0.001}")
    }

    @Test fun `decode reads integer and decimal json numbers to milli`() {
        val decoded = PresetAttributeCodec.decode("{\"a\":5,\"b\":1.5,\"c\":0.001,\"d\":\"x\",\"e\":true}")

        assertThat(decoded["a"]).isEqualTo(PresetAttributeValue.Number(Quantity(5000)))
        assertThat(decoded["b"]).isEqualTo(PresetAttributeValue.Number(Quantity(1500)))
        assertThat(decoded["c"]).isEqualTo(PresetAttributeValue.Number(Quantity(1)))
        assertThat(decoded["d"]).isEqualTo(PresetAttributeValue.Text("x"))
        assertThat(decoded["e"]).isEqualTo(PresetAttributeValue.Bool(true))
    }

    @Test fun `empty map encodes to empty object and back`() {
        assertThat(PresetAttributeCodec.encode(emptyMap())).isEqualTo("{}")
        assertThat(PresetAttributeCodec.decode("{}")).isEmpty()
    }

    @Test fun `strict decode rejects malformed and invalid entries`() {
        val invalid = listOf(
            "{not json",
            "[1,2]",
            "{\"a\":{\"b\":1}}",
            "{\"a\":[1]}",
            "{\"a\":-1}",
            "{\"a\":1.2345}",
            "{\"a\":null}",
            "{\"\":1}",
        )
        for (json in invalid) {
            assertThrows(IllegalArgumentException::class.java) {
                PresetAttributeCodec.decode(json)
            }
        }
    }

    @Test fun `tolerant decode keeps valid entries and drops invalid ones`() {
        val decoded = PresetAttributeCodec.decodeTolerant(
            "{\"ok\":\"v\",\"neg\":-1,\"obj\":{},\"n\":2,\"scale\":1.2345}",
        )

        assertThat(decoded).containsExactlyEntriesIn(
            mapOf<String, PresetAttributeValue>(
                "ok" to PresetAttributeValue.Text("v"),
                "n" to PresetAttributeValue.Number(Quantity(2000)),
            ),
        )
    }

    @Test fun `tolerant decode returns empty for blank or malformed input`() {
        assertThat(PresetAttributeCodec.decodeTolerant(null)).isEmpty()
        assertThat(PresetAttributeCodec.decodeTolerant("")).isEmpty()
        assertThat(PresetAttributeCodec.decodeTolerant("{not json")).isEmpty()
        assertThat(PresetAttributeCodec.decodeTolerant("[1,2]")).isEmpty()
    }
}
