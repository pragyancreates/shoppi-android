package com.shoppi.model.search

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ServiceLineTest {
    private data class TestLine(
        override val description: String = "",
        override val modelNo: String = "",
        override val hsnCode: String = "",
        override val serviceNote: String = "",
        override val isService: Boolean = false,
        override val serialNos: List<String> = listOf("SN-1"),
        override val itemId: String? = "stock-1",
        override val isStockTracked: Boolean = true,
        override val presetKey: String? = "service",
        val id: String = "line-1",
    ) : ServiceDraftLine {
        override fun copyWith(
            description: String,
            modelNo: String,
            hsnCode: String,
            serviceNote: String,
            isService: Boolean,
            serialNos: List<String>,
            itemId: String?,
            isStockTracked: Boolean,
            presetKey: String?,
        ): ServiceDraftLine = copy(
            description = description,
            modelNo = modelNo,
            hsnCode = hsnCode,
            serviceNote = serviceNote,
            isService = isService,
            serialNos = serialNos,
            itemId = itemId,
            isStockTracked = isStockTracked,
            presetKey = presetKey,
        )
    }

    @Test fun `service constants are SAC 9987 and goods HSN 8528`() {
        assertThat(SERVICE_SAC).isEqualTo("9987")
        assertThat(GOODS_HSN_DEFAULT).isEqualTo("8528")
    }

    @Test fun `service detection covers separator and keyword forms`() {
        assertThat(isServiceLine("Service", "")).isTrue()
        assertThat(isServiceLine("Service - Installation", "")).isTrue()
        assertThat(isServiceLine("Service: Repair", "")).isTrue()
        assertThat(isServiceLine("Service/AMC", "")).isTrue()
        assertThat(isServiceLine("Service Installation", "")).isTrue()
        assertThat(isServiceLine("Service Manual", "")).isFalse()
        assertThat(isServiceLine("", "Service - Repair")).isTrue()
        assertThat(isServiceLine("TV", "")).isFalse()
        assertThat(isServiceLine("", "")).isFalse()
    }

    @Test fun `parse keeps detail casing and prefers description over model`() {
        assertThat(parseServiceValue("Service - Installation of 1.5T AC", ""))
            .isEqualTo(ServiceParse(isService = true, detail = "Installation of 1.5T AC"))
        assertThat(parseServiceValue("  SERVICE   -   Repair  ", ""))
            .isEqualTo(ServiceParse(isService = true, detail = "Repair"))
        assertThat(parseServiceValue("service installation", ""))
            .isEqualTo(ServiceParse(isService = true, detail = "installation"))
        assertThat(parseServiceValue("Service", ""))
            .isEqualTo(ServiceParse(isService = true, detail = ""))
        assertThat(parseServiceValue("Service - Repair", "Service - Installation"))
            .isEqualTo(ServiceParse(isService = true, detail = "Repair"))
        assertThat(parseServiceValue("", "Service - Repair"))
            .isEqualTo(ServiceParse(isService = true, detail = "Repair"))
        assertThat(parseServiceValue("TV", ""))
            .isEqualTo(ServiceParse(isService = false, detail = ""))
    }

    @Test fun `hsn transitions switch only blank and default codes`() {
        assertThat(nextHsnForService("8528")).isEqualTo("9987")
        assertThat(nextHsnForService("")).isEqualTo("9987")
        assertThat(nextHsnForService("8418")).isEqualTo("8418")
        assertThat(nextHsnForService("9987")).isEqualTo("9987")
        assertThat(nextHsnAfterService("9987")).isEqualTo("8528")
        assertThat(nextHsnAfterService("")).isEqualTo("8528")
        assertThat(nextHsnAfterService("9999")).isEqualTo("9999")
        assertThat(nextHsnAfterService("8528")).isEqualTo("8528")
    }

    @Test fun `typing a service phrase never commits until blur`() {
        val typedDescription = typeOneAtATime(ServiceDraftField.DESCRIPTION, "Service - Installation")
        assertThat(typedDescription.description).isEqualTo("Service - Installation")

        val typedModel = typeOneAtATime(ServiceDraftField.MODEL, "Service - Repair")
        assertThat(typedModel.modelNo).isEqualTo("Service - Repair")
        assertThat(typedModel.description).isEmpty()
    }

    private fun typeOneAtATime(field: ServiceDraftField, phrase: String): TestLine {
        var line = TestLine()
        for (index in 1..phrase.length) {
            val prefix = phrase.substring(0, index)
            line = setDraftField(line, field, prefix)
            assertThat(
                if (field == ServiceDraftField.DESCRIPTION) line.description else line.modelNo,
            ).isEqualTo(prefix)
            assertThat(line.isService).isFalse()
            assertThat(line.itemId).isEqualTo("stock-1")
            assertThat(line.serialNos).containsExactly("SN-1")
        }
        return line
    }

    @Test fun `blur commit canonicalizes a service line and clears goods state`() {
        val typed = typeOneAtATime(ServiceDraftField.DESCRIPTION, "Service - Installation")

        val committed = commitServiceLine(typed, ServiceDraftField.DESCRIPTION)

        assertThat(committed.id).isEqualTo("line-1")
        assertThat(committed.isService).isTrue()
        assertThat(committed.description).isEqualTo("Service")
        assertThat(committed.serviceNote).isEqualTo("Installation")
        assertThat(committed.hsnCode).isEqualTo("9987")
        assertThat(committed.modelNo).isEmpty()
        assertThat(committed.serialNos).isEmpty()
        assertThat(committed.itemId).isNull()
        assertThat(committed.isStockTracked).isFalse()
        assertThat(committed.presetKey).isNull()
        assertThat(typed.serviceNote).isEmpty()
        assertThat(typed.isService).isFalse()
    }

    @Test fun `blur commit from the model field canonicalizes service`() {
        val typed = typeOneAtATime(ServiceDraftField.MODEL, "Service - Repair")

        val committed = commitServiceLine(typed, ServiceDraftField.MODEL)

        assertThat(committed.isService).isTrue()
        assertThat(committed.description).isEqualTo("Service")
        assertThat(committed.modelNo).isEmpty()
        assertThat(committed.serviceNote).isEqualTo("Repair")
        assertThat(committed.hsnCode).isEqualTo("9987")
    }

    @Test fun `re-blurring a service line preserves the existing note`() {
        val committed = commitServiceLine(
            TestLine(description = "Service - Installation"),
            ServiceDraftField.DESCRIPTION,
        )

        val reblurred = commitServiceLine(
            committed.copy(description = "Service - Different"),
            ServiceDraftField.DESCRIPTION,
        )

        assertThat(reblurred.serviceNote).isEqualTo("Installation")
        assertThat(reblurred.description).isEqualTo("Service")
    }

    @Test fun `leaving service restores the goods HSN but preserves custom codes`() {
        val service = commitServiceLine(
            TestLine(description = "Service - Installation"),
            ServiceDraftField.DESCRIPTION,
        )

        val left = commitServiceLine(
            service.copy(description = "TV"),
            ServiceDraftField.DESCRIPTION,
        )
        assertThat(left.isService).isFalse()
        assertThat(left.hsnCode).isEqualTo("8528")

        val customLeft = commitServiceLine(
            service.copy(description = "TV", hsnCode = "9988"),
            ServiceDraftField.DESCRIPTION,
        )
        assertThat(customLeft.isService).isFalse()
        assertThat(customLeft.hsnCode).isEqualTo("9988")
    }

    @Test fun `entering service preserves a custom goods HSN`() {
        val committed = commitServiceLine(
            TestLine(description = "Service - Installation", hsnCode = "8418"),
            ServiceDraftField.DESCRIPTION,
        )

        assertThat(committed.isService).isTrue()
        assertThat(committed.hsnCode).isEqualTo("8418")
    }

    @Test fun `committing a plain goods line returns it unchanged`() {
        val line = TestLine(description = "TV", hsnCode = "8418")

        val committed = commitServiceLine(line, ServiceDraftField.DESCRIPTION)

        assertThat(committed).isSameInstanceAs(line)
    }

    @Test fun `unicode whitespace separates service phrases`() {
        assertThat(parseServiceValue("Service\u00A0Installation", ""))
            .isEqualTo(ServiceParse(isService = true, detail = "Installation"))
        assertThat(parseServiceValue("Service\u3000-\u3000Repair", ""))
            .isEqualTo(ServiceParse(isService = true, detail = "Repair"))
    }

    @Test fun `leading BOM is trimmed before service detection`() {
        assertThat(isServiceLine("\uFEFFService - Repair", "")).isTrue()
        assertThat(parseServiceValue("\uFEFFService - Repair", ""))
            .isEqualTo(ServiceParse(isService = true, detail = "Repair"))
    }
}
