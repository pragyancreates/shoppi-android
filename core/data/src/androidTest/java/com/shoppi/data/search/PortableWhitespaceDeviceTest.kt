package com.shoppi.data.search

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.model.search.ItemCodeMatchKind
import com.shoppi.model.search.SearchableItem
import com.shoppi.model.search.ServiceDraftField
import com.shoppi.model.search.ServiceDraftLine
import com.shoppi.model.search.commitServiceLine
import com.shoppi.model.search.findItemsByModel
import com.shoppi.model.search.findItemsByName
import com.shoppi.model.search.matchItemByCode
import org.junit.Test
import org.junit.runner.RunWith

/**
 * First-call proof on device (Android ICU regex) that ItemMatch and
 * ServiceLine no longer construct Regex("(?U)\\s+"), which ICU rejects
 * (device-verified in M10). :core:model is pure JVM, so this first-call
 * test lives in a dependent module's androidTest source set, with
 * minimal fakes mirroring the existing JVM tests. Calling any entry
 * point in those files initializes their file-level WHITESPACE regex.
 */
@RunWith(AndroidJUnit4::class)
class PortableWhitespaceDeviceTest {

    private data class TestItem(
        override val id: String,
        override val name: String,
        override val modelNo: String? = null,
        override val sku: String? = null,
        override val barcode: String? = null,
        override val isArchived: Boolean = false,
    ) : SearchableItem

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

    @Test fun itemNameAndModelMatchUnicodeWhitespaceOnDevice() {
        val fridge = TestItem(
            id = "item-1",
            name = "Samsung\u00A0253L Fridge",
            modelNo = "RT28\u3000T3458",
            barcode = "CODE-1",
        )

        assertThat(findItemsByName(listOf(fridge), "samsung 253l fridge"))
            .containsExactly(fridge)
        assertThat(findItemsByModel(listOf(fridge), "rt28 t3458"))
            .containsExactly(fridge)
    }

    @Test fun matchItemByCodeResolvesOnDevice() {
        val item = TestItem(id = "item-1", name = "Fridge", barcode = "CODE-1")

        val result = matchItemByCode(listOf(item), "code-1")

        assertThat(result.kind).isEqualTo(ItemCodeMatchKind.MATCH)
        assertThat(result.items).containsExactly(item)
    }

    @Test fun commitServiceLineParsesUnicodeWhitespaceOnDevice() {
        val line = TestLine(description = "Service\u3000-\u3000Installation")

        val committed = commitServiceLine(line, ServiceDraftField.DESCRIPTION)

        assertThat(committed.isService).isTrue()
        assertThat(committed.description).isEqualTo("Service")
        assertThat(committed.serviceNote).isEqualTo("Installation")
    }
}
