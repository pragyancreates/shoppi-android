package com.shoppi.model.catalog

/**
 * Hand-rolled Code128B encoder, pure Kotlin (no ZXing dependency),
 * ported from the web encoders in
 * `src/components/catalog/BarcodeDisplay.tsx:9-62` and
 * `src/components/catalog/PrintBarcodeLabel.tsx:6-48` (identical
 * pattern tables and algorithm):
 *
 * - 6-width bar/space run patterns per symbol (11 modules each),
 * - Start B pattern, then each character as `charCode - 32`,
 * - checksum symbol = `((104 + sum(code_i * (i + 1))) % 103)`,
 * - stop pattern `[2, 3, 3, 1, 1, 1, 2]`.
 *
 * Recorded divergences from the web encoder (audit 04 \u00a75.6/\u00a79.3):
 * printable range is 0x20..0x7E (the T4 save-time validation), and
 * characters outside it are REJECTED with [IllegalArgumentException]
 * instead of being silently skipped by the web loop
 * (BarcodeDisplay.tsx:47) with the checksum positions shifted.
 *
 * Fix-round-1 deviation (controller ruling): the web start pattern
 * `[2, 1, 1, 4, 1, 2]` (BarcodeDisplay.tsx:39 START_B_PATTERN,
 * PrintBarcodeLabel.tsx:31) is the standard Start **A** width set
 * (symbol 103), while the web checksum seeds 104 (Start B;
 * BarcodeDisplay.tsx:43, PrintBarcodeLabel.tsx:36). Spec decoders
 * therefore expect checksum-1 and reject web-printed labels, and
 * lenient scanners mis-decode values >= 64 under subset A. Per
 * AGENTS.md (do not copy known web gaps) and physical scannability,
 * this encoder emits the spec-correct Start B `[2, 1, 1, 2, 1, 4]`
 * (PATTERNS[104]) and keeps the checksum seed at 104 — seeding 103
 * instead would mangle subset-B characters. Checksum codes are
 * unchanged from web; only the first six runs differ.
 */
object Code128B {

    /** Quiet-zone width in modules on each side of the symbol. */
    private const val QUIET_ZONE_MODULES = 10

    private const val START_B_VALUE = 104

    private val START_B_PATTERN = intArrayOf(2, 1, 1, 2, 1, 4)
    private val STOP_PATTERN = intArrayOf(2, 3, 3, 1, 1, 1, 2)

    // Symbol values 0..106 (106 = stop), web BarcodeDisplay.tsx:13-36.
    private val PATTERNS: List<IntArray> = listOf(
        intArrayOf(2, 1, 2, 2, 2, 2), intArrayOf(2, 2, 2, 1, 2, 2), intArrayOf(2, 2, 2, 2, 2, 1),
        intArrayOf(1, 2, 1, 2, 2, 3), intArrayOf(1, 2, 1, 3, 2, 2), intArrayOf(1, 3, 1, 2, 2, 2),
        intArrayOf(1, 2, 2, 2, 1, 3), intArrayOf(1, 2, 2, 3, 1, 2), intArrayOf(1, 3, 2, 2, 1, 2),
        intArrayOf(2, 2, 1, 2, 1, 3), intArrayOf(2, 2, 1, 3, 1, 2), intArrayOf(2, 3, 1, 2, 1, 2),
        intArrayOf(1, 1, 2, 2, 3, 2), intArrayOf(1, 2, 2, 1, 3, 2), intArrayOf(1, 2, 2, 2, 3, 1),
        intArrayOf(1, 1, 3, 2, 2, 2), intArrayOf(1, 2, 3, 1, 2, 2), intArrayOf(1, 2, 3, 2, 2, 1),
        intArrayOf(2, 2, 3, 2, 1, 1), intArrayOf(2, 2, 1, 1, 3, 2), intArrayOf(2, 2, 1, 2, 3, 1),
        intArrayOf(2, 1, 3, 2, 1, 2), intArrayOf(2, 2, 3, 1, 1, 2), intArrayOf(3, 1, 2, 1, 3, 1),
        intArrayOf(3, 1, 1, 2, 2, 2), intArrayOf(3, 2, 1, 1, 2, 2), intArrayOf(3, 2, 1, 2, 2, 1),
        intArrayOf(3, 1, 2, 2, 1, 2), intArrayOf(3, 2, 2, 1, 1, 2), intArrayOf(3, 2, 2, 2, 1, 1),
        intArrayOf(2, 1, 2, 1, 2, 3), intArrayOf(2, 1, 2, 3, 2, 1), intArrayOf(2, 3, 2, 1, 2, 1),
        intArrayOf(1, 1, 1, 3, 2, 3), intArrayOf(1, 3, 1, 1, 2, 3), intArrayOf(1, 3, 1, 3, 2, 1),
        intArrayOf(1, 1, 2, 3, 1, 3), intArrayOf(1, 3, 2, 1, 1, 3), intArrayOf(1, 3, 2, 3, 1, 1),
        intArrayOf(2, 1, 1, 3, 1, 3), intArrayOf(2, 3, 1, 1, 1, 3), intArrayOf(2, 3, 1, 3, 1, 1),
        intArrayOf(1, 1, 2, 1, 3, 3), intArrayOf(1, 1, 2, 3, 3, 1), intArrayOf(1, 3, 2, 1, 3, 1),
        intArrayOf(1, 1, 3, 1, 2, 3), intArrayOf(1, 1, 3, 3, 2, 1), intArrayOf(1, 3, 3, 1, 2, 1),
        intArrayOf(3, 1, 3, 1, 2, 1), intArrayOf(2, 1, 1, 3, 3, 1), intArrayOf(2, 3, 1, 1, 3, 1),
        intArrayOf(2, 1, 3, 1, 1, 3), intArrayOf(2, 1, 3, 3, 1, 1), intArrayOf(2, 1, 3, 1, 3, 1),
        intArrayOf(3, 1, 1, 1, 2, 3), intArrayOf(3, 1, 1, 3, 2, 1), intArrayOf(3, 3, 1, 1, 2, 1),
        intArrayOf(3, 1, 2, 1, 1, 3), intArrayOf(3, 1, 2, 3, 1, 1), intArrayOf(3, 3, 2, 1, 1, 1),
        intArrayOf(3, 1, 4, 1, 1, 1), intArrayOf(2, 2, 1, 4, 1, 1), intArrayOf(4, 3, 1, 1, 1, 1),
        intArrayOf(1, 1, 1, 2, 2, 4), intArrayOf(1, 1, 1, 4, 2, 2), intArrayOf(1, 2, 1, 1, 2, 4),
        intArrayOf(1, 2, 1, 4, 2, 1), intArrayOf(1, 4, 1, 1, 2, 2), intArrayOf(1, 4, 1, 2, 2, 1),
        intArrayOf(1, 1, 2, 2, 1, 4), intArrayOf(1, 1, 2, 4, 1, 2), intArrayOf(1, 2, 2, 1, 1, 4),
        intArrayOf(1, 2, 2, 4, 1, 1), intArrayOf(1, 4, 2, 1, 1, 2), intArrayOf(1, 4, 2, 2, 1, 1),
        intArrayOf(2, 4, 1, 2, 1, 1), intArrayOf(2, 2, 1, 1, 1, 4), intArrayOf(4, 1, 3, 1, 1, 1),
        intArrayOf(2, 4, 1, 1, 1, 2), intArrayOf(1, 3, 4, 1, 1, 1), intArrayOf(1, 1, 1, 2, 4, 2),
        intArrayOf(1, 2, 1, 1, 4, 2), intArrayOf(1, 2, 1, 2, 4, 1), intArrayOf(1, 1, 4, 2, 1, 2),
        intArrayOf(1, 2, 4, 1, 1, 2),
        intArrayOf(1, 2, 4, 2, 1, 1), intArrayOf(4, 1, 1, 2, 1, 2), intArrayOf(4, 2, 1, 1, 1, 2),
        intArrayOf(4, 2, 1, 2, 1, 1), intArrayOf(2, 1, 2, 1, 4, 1), intArrayOf(2, 1, 4, 1, 2, 1),
        intArrayOf(4, 1, 2, 1, 2, 1), intArrayOf(1, 1, 1, 1, 4, 3), intArrayOf(1, 1, 1, 3, 4, 1),
        intArrayOf(1, 3, 1, 1, 4, 1), intArrayOf(1, 1, 4, 1, 1, 3), intArrayOf(1, 1, 4, 3, 1, 1),
        intArrayOf(4, 1, 1, 1, 1, 3), intArrayOf(4, 1, 1, 3, 1, 1), intArrayOf(1, 1, 3, 1, 4, 1),
        intArrayOf(1, 1, 4, 1, 3, 1), intArrayOf(3, 1, 1, 1, 4, 1), intArrayOf(4, 1, 1, 1, 3, 1),
        intArrayOf(2, 1, 1, 4, 1, 2), intArrayOf(2, 1, 1, 2, 1, 4), intArrayOf(2, 1, 1, 2, 3, 2),
        intArrayOf(2, 3, 3, 1, 1, 1, 2),
    )

    /**
     * True when [value] is non-empty printable ASCII (0x20..0x7E) -
     * the same range Task 4 validates at save
     * (`ItemRepository.isPrintableAscii`). Empty values have nothing
     * to encode and return false.
     */
    fun isPrintableBarcode(value: String): Boolean =
        value.isNotEmpty() && value.all { it.code in 0x20..0x7E }

    /**
     * Encodes [value] to a module list, `true` = bar, `false` = space,
     * including 10-module quiet zones at both ends, Start B, the data
     * symbols, the mod-103 checksum symbol, and the stop pattern.
     *
     * @throws IllegalArgumentException when [value] is empty or holds a
     * character outside printable ASCII - never silently skipped.
     */
    fun encode(value: String): List<Boolean> {
        require(isPrintableBarcode(value)) {
            "Barcode must contain only printable ASCII characters."
        }
        val runs = mutableListOf<Int>()
        runs.addAll(START_B_PATTERN.toList())
        var checksum = START_B_VALUE
        value.forEachIndexed { index, char ->
            val code = char.code - 32
            runs.addAll(PATTERNS[code].toList())
            checksum += code * (index + 1)
        }
        runs.addAll(PATTERNS[checksum % 103].toList())
        runs.addAll(STOP_PATTERN.toList())

        val modules = ArrayList<Boolean>(2 * QUIET_ZONE_MODULES + runs.sum())
        repeat(QUIET_ZONE_MODULES) { modules.add(false) }
        var isBar = true
        for (width in runs) {
            repeat(width) { modules.add(isBar) }
            isBar = !isBar
        }
        repeat(QUIET_ZONE_MODULES) { modules.add(false) }
        return modules
    }
}
