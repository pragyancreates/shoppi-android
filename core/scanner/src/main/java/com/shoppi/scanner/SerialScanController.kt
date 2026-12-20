package com.shoppi.scanner

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.shoppi.model.search.MAX_SERIAL_LENGTH
import com.shoppi.model.search.SerialCaptureBlockReason
import com.shoppi.model.search.decideSerialCapture
import com.shoppi.model.search.normalizeSerial

/** Outcome of applying a scanned value as the line model (host-reported). */
enum class SerialModelKind { FILLED, NO_MATCH, MULTIPLE }

/**
 * Result the host returns from its model-apply path: [kind] names what
 * happened, [itemName] carries the filled item's name when known.
 * Web parity note: the web dialog sets the model text only; naming the
 * outcome inline is the Android builder-check B2 addition (spec §5.2).
 */
data class SerialModelResult(
    val kind: SerialModelKind,
    val itemName: String? = null,
)

/**
 * Serial-session state machine behind `SerialScanSheet` (spec §5.2,
 * builder checks B2/B3/B5). Serials themselves stay host-owned: the
 * sheet mirrors them in through [sync] per recomposition and this
 * controller emits candidate lists through [onSerialsChange] for the
 * host to write back. Decisions run through the pure
 * `decideSerialCapture` port; the host VM's normalize+cap on write
 * remains the authority behind this decide-then-write path.
 *
 * Effective cap (B3): the line quantity text parsed with
 * [String.toIntOrNull]; a parsed value >= 1 is the cap, anything else
 * is null-cap mode where serial adds are refused with
 * [ScannerCopy.noQuantity] and the model path is unaffected. There is
 * no 50-scan cap.
 */
class SerialScanController(
    private val onSerialsChange: (List<String>) -> Unit,
    private val onUseModel: (String) -> SerialModelResult,
) {
    /** Paused confirm-card value (normalized), or null while live. */
    var detectedValue: String? by mutableStateOf(null)
        private set

    /** Latest inline error message (web toast copy, sheet-inline). */
    var message: String? by mutableStateOf(null)
        private set

    /** Last model-apply outcome, surfaced until the next action. */
    var modelOutcome: SerialModelResult? by mutableStateOf(null)
        private set

    /** Inline sentence naming [modelOutcome]; null when none pending. */
    var modelOutcomeText: String? by mutableStateOf(null)
        private set

    /** Parsed quantity cap; null in null-cap mode (blank/invalid qty). */
    var cap: Int? by mutableStateOf(null)
        private set

    /** True once held serials reach [cap] (B5: detection stops). */
    var atCap: Boolean by mutableStateOf(false)
        private set

    private var currentSerials: List<String> = emptyList()

    /** Mirror host-owned serials + quantity text in (per recomposition). */
    fun sync(currentSerials: List<String>, quantityText: String) {
        this.currentSerials = currentSerials
        cap = quantityText.toIntOrNull()?.takeIf { it >= 1 }
        atCap = cap != null && currentSerials.size >= cap!!
    }

    /**
     * A live detection arrived. Pauses into the confirm card unless one
     * is already showing; ignored entirely at cap (B5) and when blank.
     */
    fun onDetection(rawValue: String) {
        if (atCap) return
        val value = normalizeSerial(rawValue)
        if (value.isEmpty()) return
        if (detectedValue != null) return
        detectedValue = value
        message = null
        modelOutcome = null
        modelOutcomeText = null
    }

    /** Scan again: back to live preview, all inline state cleared. */
    fun scanAgain() {
        detectedValue = null
        message = null
        modelOutcome = null
        modelOutcomeText = null
    }

    /** Show an externally produced inline message (photo decode). */
    fun showMessage(text: String?) {
        message = text
        if (text != null) {
            modelOutcome = null
            modelOutcomeText = null
        }
    }

    /** Confirm-card "Use as serial" for the paused detection. */
    fun useAsSerial(): Boolean {
        val detected = detectedValue ?: return false
        return addSerialValue(detected, clearDetectionOnSuccess = true)
    }

    /** Confirm-card "Use as model" for the paused detection. */
    fun useAsModel(): Boolean {
        val detected = detectedValue ?: return false
        val value = normalizeSerial(detected)
        if (value.isEmpty() || value.length > MAX_SERIAL_LENGTH) {
            message = ScannerCopy.modelLength
            return false
        }
        val result = onUseModel(value)
        modelOutcome = result
        modelOutcomeText = modelOutcomeMessage(result)
        message = null
        detectedValue = null
        return true
    }

    /** Manual/photo-field Add: identical decide path as Use-as-serial. */
    fun addManual(rawValue: String): Boolean =
        addSerialValue(normalizeSerial(rawValue), clearDetectionOnSuccess = false)

    /** Chip remove: write back without the chip; below cap resumes. */
    fun remove(serial: String) {
        val next = currentSerials.filterNot { it == serial }
        onSerialsChange(next)
        currentSerials = next
        atCap = cap != null && next.size >= cap!!
        if (!atCap && message == ScannerCopy.capReached) {
            message = null
        }
    }

    private fun addSerialValue(value: String, clearDetectionOnSuccess: Boolean): Boolean {
        if (value.isEmpty()) return false
        if (value.length > MAX_SERIAL_LENGTH) {
            message = ScannerCopy.barcodeLength
            return false
        }
        val limit = cap
        if (limit == null) {
            message = ScannerCopy.noQuantity
            return false
        }
        val decision = decideSerialCapture(currentSerials, listOf(listOf(value)), limit)
        if (!decision.allowed) {
            message = when (decision.reason) {
                SerialCaptureBlockReason.OVERFLOW,
                SerialCaptureBlockReason.QUANTITY_TOO_LOW,
                -> ScannerCopy.overflow
                SerialCaptureBlockReason.INVALID_QUANTITY -> ScannerCopy.noQuantity
                SerialCaptureBlockReason.OK -> ScannerCopy.overflow
            }
            return false
        }
        if (decision.duplicates.isNotEmpty()) {
            message = ScannerCopy.duplicate
            return false
        }
        onSerialsChange(decision.serials)
        currentSerials = decision.serials
        atCap = decision.serials.size >= limit
        message = null
        modelOutcome = null
        modelOutcomeText = null
        if (clearDetectionOnSuccess) {
            detectedValue = null
        }
        return true
    }

    private fun modelOutcomeMessage(result: SerialModelResult): String = when (result.kind) {
        SerialModelKind.FILLED -> result.itemName?.let { name ->
            "Model applied. Filled item \"$name\"."
        } ?: "Model applied. Filled from a matching item."
        SerialModelKind.NO_MATCH -> "Model set. No matching item found."
        SerialModelKind.MULTIPLE -> "Model set. Multiple matching items found."
    }
}
