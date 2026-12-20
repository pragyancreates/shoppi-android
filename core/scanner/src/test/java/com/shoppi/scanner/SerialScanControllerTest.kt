package com.shoppi.scanner

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Serial-session controller pins (Task 3, brief Step 1): confirm-card
 * state, decideSerialCapture-backed serial adds, model outcomes, cap
 * behavior. The host is simulated by recording [onSerialsChange]
 * callbacks and syncing the written-back list through [sync], exactly
 * as the sheet does per recomposition.
 */
class SerialScanControllerTest {

    private class Harness(
        var modelResult: SerialModelResult = SerialModelResult(SerialModelKind.NO_MATCH),
    ) {
        val serialWrites = mutableListOf<List<String>>()
        val modelUses = mutableListOf<String>()
        var held: List<String> = emptyList()
        var quantityText: String = "2"

        val controller = SerialScanController(
            onSerialsChange = { serials ->
                serialWrites += serials
                held = serials
            },
            onUseModel = { value ->
                modelUses += value
                modelResult
            },
        )

        fun sync() = controller.sync(held, quantityText)
    }

    @Test
    fun `detection sets confirm state with normalized value`() {
        val h = Harness().apply { sync() }

        h.controller.onDetection("  AB  12 ")

        assertThat(h.controller.detectedValue).isEqualTo("AB 12")
        assertThat(h.controller.message).isNull()
    }

    @Test
    fun `scan again clears confirm state and message`() {
        val h = Harness().apply { sync() }
        h.controller.onDetection("AB-1")
        h.controller.useAsSerial() // leaves a state to clear below via a fresh detection

        h.sync()
        h.controller.onDetection("CD-2")
        h.controller.scanAgain()

        assertThat(h.controller.detectedValue).isNull()
        assertThat(h.controller.message).isNull()
        assertThat(h.controller.modelOutcome).isNull()
    }

    @Test
    fun `use as serial allowed appends via callback and clears detected`() {
        val h = Harness().apply { sync() }
        h.controller.onDetection("SN-1")

        val used = h.controller.useAsSerial()

        assertThat(used).isTrue()
        assertThat(h.serialWrites).containsExactly(listOf("SN-1")).inOrder()
        assertThat(h.controller.detectedValue).isNull()
        assertThat(h.controller.message).isNull()
    }

    @Test
    fun `duplicate serial shows duplicate copy with no callback`() {
        val h = Harness().apply {
            held = listOf("SN-1")
            sync()
        }
        h.controller.onDetection("sn-1")

        val used = h.controller.useAsSerial()

        assertThat(used).isFalse()
        assertThat(h.serialWrites).isEmpty()
        assertThat(h.controller.message).isEqualTo(ScannerCopy.duplicate)
        // Confirm card stays up so the user can scan again.
        assertThat(h.controller.detectedValue).isEqualTo("sn-1")
    }

    @Test
    fun `overflow at quantity one shows overflow copy with no callback`() {
        val h = Harness().apply {
            held = listOf("SN-1")
            quantityText = "1"
            sync()
        }
        // Detection is ignored at cap; drive the add through the manual
        // path, which shares the Use-as-serial decide path.
        val added = h.controller.addManual("SN-2")

        assertThat(added).isFalse()
        assertThat(h.serialWrites).isEmpty()
        assertThat(h.controller.message).isEqualTo(ScannerCopy.overflow)
    }

    @Test
    fun `quantity too low shows overflow copy`() {
        val h = Harness().apply {
            held = listOf("SN-1", "SN-2", "SN-3")
            quantityText = "2"
            sync()
        }

        val added = h.controller.addManual("SN-4")

        assertThat(added).isFalse()
        assertThat(h.serialWrites).isEmpty()
        assertThat(h.controller.message).isEqualTo(ScannerCopy.overflow)
    }

    @Test
    fun `blank quantity refuses serial add but model use still calls onUseModel`() {
        val h = Harness().apply {
            quantityText = ""
            sync()
        }
        h.controller.onDetection("WD28-X")

        val usedSerial = h.controller.useAsSerial()

        assertThat(usedSerial).isFalse()
        assertThat(h.serialWrites).isEmpty()
        assertThat(h.controller.message).isEqualTo(ScannerCopy.noQuantity)

        // Model path is unaffected by the missing quantity.
        val usedModel = h.controller.useAsModel()

        assertThat(usedModel).isTrue()
        assertThat(h.modelUses).containsExactly("WD28-X").inOrder()
    }

    @Test
    fun `over-length value shows barcode copy for serial and model copy for model`() {
        val h = Harness().apply { sync() }
        val tooLong = "X".repeat(121)
        h.controller.onDetection(tooLong)

        assertThat(h.controller.useAsSerial()).isFalse()
        assertThat(h.controller.message).isEqualTo(ScannerCopy.barcodeLength)
        assertThat(h.serialWrites).isEmpty()

        assertThat(h.controller.useAsModel()).isFalse()
        assertThat(h.controller.message).isEqualTo(ScannerCopy.modelLength)
        assertThat(h.modelUses).isEmpty()
    }

    @Test
    fun `detections at cap are ignored and cap flag is set`() {
        val h = Harness().apply {
            held = listOf("SN-1")
            quantityText = "1"
            sync()
        }

        assertThat(h.controller.atCap).isTrue()
        h.controller.onDetection("SN-2")

        assertThat(h.controller.detectedValue).isNull()
        assertThat(h.controller.atCap).isTrue()
    }

    @Test
    fun `reaching cap via use as serial sets cap flag`() {
        val h = Harness().apply {
            quantityText = "1"
            sync()
        }
        h.controller.onDetection("SN-1")

        assertThat(h.controller.useAsSerial()).isTrue()
        h.sync()

        assertThat(h.controller.atCap).isTrue()
    }

    @Test
    fun `remove below cap clears cap flag and writes back`() {
        val h = Harness().apply {
            held = listOf("SN-1")
            quantityText = "1"
            sync()
        }
        assertThat(h.controller.atCap).isTrue()

        h.controller.remove("SN-1")

        assertThat(h.serialWrites).containsExactly(emptyList<String>()).inOrder()
        assertThat(h.controller.atCap).isFalse()
    }

    @Test
    fun `use as model clears detected and surfaces outcome kind with item name`() {
        val h = Harness(
            modelResult = SerialModelResult(SerialModelKind.FILLED, itemName = "Widget"),
        ).apply { sync() }
        h.controller.onDetection("WD28-X")

        val used = h.controller.useAsModel()

        assertThat(used).isTrue()
        assertThat(h.modelUses).containsExactly("WD28-X").inOrder()
        assertThat(h.controller.detectedValue).isNull()
        assertThat(h.controller.modelOutcome?.kind).isEqualTo(SerialModelKind.FILLED)
        assertThat(h.controller.modelOutcomeText).contains("Widget")
        // Preview resumes: a fresh detection is accepted again.
        h.controller.onDetection("SN-9")
        assertThat(h.controller.detectedValue).isEqualTo("SN-9")
    }

    @Test
    fun `manual add mirrors use as serial including duplicate refusal`() {
        val h = Harness().apply {
            held = listOf("SN-1")
            sync()
        }

        assertThat(h.controller.addManual("SN-1")).isFalse()
        assertThat(h.controller.message).isEqualTo(ScannerCopy.duplicate)
        assertThat(h.serialWrites).isEmpty()

        assertThat(h.controller.addManual(" SN-2 ")).isTrue()
        assertThat(h.serialWrites).containsExactly(listOf("SN-1", "SN-2")).inOrder()
    }

    @Test
    fun `blank detections are ignored`() {
        val h = Harness().apply { sync() }

        h.controller.onDetection("   ")

        assertThat(h.controller.detectedValue).isNull()
    }
}
