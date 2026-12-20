package com.shoppi.designsystem.components

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * D5 DS-primitive pins. These are source-level checks on the four public
 * primitives (three wrappers + the sheet) because Compose shape/motion
 * arguments are not exposed through the semantics tree. Everything that
 * *is* observable (live region, label, 48dp buttons, callback paths, inset
 * lift) is pinned behaviorally in :app's DialogBehaviorTest and
 * AdaptiveSheetInsetsTest.
 *
 * RED is a test failure (not a compile break): the wrapper declarations are
 * resolved as text, mirroring ComponentShapeTokensTest's reflective pattern.
 */
class DialogPrimitivesWiringTest {

    @Test
    fun wrappers_areDeclaredWithDsShapesAndLiveRegion() {
        val dialogs = dialogSource().readText()
        assertThat(dialogs).contains("fun ShoppiAlertDialog(")
        assertThat(dialogs).contains("fun ShoppiDatePickerDialog(")
        assertThat(dialogs).contains("fun ShoppiConfirmDialog(")

        // The large default lives in the parameter list, so check the whole
        // declaration text (not just the body) for the shape role.
        val alertSignature = declaration(dialogs, "fun ShoppiAlertDialog(")
        assertThat(alertSignature).contains("ShoppiShapes.large")
        val alert = functionBody(dialogs, "fun ShoppiAlertDialog(")
        assertThat(alert).contains("liveRegion = LiveRegionMode.Polite")
        assertThat(alert).contains("MinimumButtonBox(")
        assertThat(functionBody(dialogs, "fun MinimumButtonBox(")).contains("defaultMinSize")

        val datePicker = functionBody(dialogs, "fun ShoppiDatePickerDialog(")
        assertThat(datePicker).contains("ShoppiShapes.extraLarge")
        assertThat(datePicker).contains("liveRegion = LiveRegionMode.Polite")
    }

    @Test
    fun confirmDialog_delegatesToAlertWrapper_notRawMaterialDialog() {
        val dialogs = dialogSource().readText()
        val confirm = functionBody(dialogs, "fun ShoppiConfirmDialog(")
        assertThat(confirm).contains("ShoppiAlertDialog(")
        assertThat(Regex("""(?<!\w)AlertDialog\(""").containsMatchIn(confirm)).isFalse()
    }

    @Test
    fun adaptiveSheet_usesSheetShapeInsetsAndLabeledScrim() {
        val sheet = functionBody(dialogSource().readText(), "fun ShoppiAdaptiveSheet(")
        assertThat(sheet).contains("ShoppiSheetShape")
        assertThat(sheet).contains("shoppiScreenInsets()")
        assertThat(sheet).contains("contentDescription = \"Dismiss sheet\"")
    }

    @Test
    fun insetsPrimitives_coverStatusBarsNavigationBarsAndIme() {
        val insets = insetsSource().readText()
        assertThat(insets).contains("fun Modifier.shoppiScreenInsets()")
        assertThat(insets).contains("fun Modifier.shoppiListImePadding()")
        assertThat(insets).contains("WindowInsets.statusBars")
        assertThat(insets).contains("navigationBarsPadding()")
        assertThat(insets).contains("imePadding()")
    }

    @Test
    fun noRawDialogOrDropdownOutsidetheSingleWrapperInDesignSystem() {
        val dialogs = dialogSource().readText()
        // The only raw M3 dialog call in DS is inside ShoppiAlertDialog /
        // ShoppiDatePickerDialog (the sanctioned wrappers). Feature-module
        // call sites are D7-D9 rollout scope, not this task.
        assertThat(rawCalls(dialogs, "AlertDialog(")).isEqualTo(1)
        assertThat(rawCalls(dialogs, "DatePickerDialog(")).isEqualTo(1)

        val allMainSources = designSystemMainSources()
        // D10: the one raw M3 call is inside the sanctioned ShoppiDropdownMenu
        // wrapper (which adds ShoppiShapes, scheme colors and 48dp items).
        val rawDropdownFiles = allMainSources.filter { file ->
            Regex("""(?<!Exposed)(?<!Shoppi)\bDropdownMenu\(""").containsMatchIn(file.readText())
        }
        assertThat(rawDropdownFiles.map { it.name }).containsExactly("Selection.kt")
    }

    /** Word-boundary guard excludes `ShoppiAlertDialog(` / `ShoppiDatePickerDialog(`. */
    private fun rawCalls(source: String, call: String): Int =
        Regex("""(?<!\w)${Regex.escape(call)}""").findAll(source).count()

    /** Declaration text: from the signature through its matching closing brace. */
    private fun declaration(source: String, signature: String): String {
        val start = source.indexOf(signature)
        check(start >= 0) { "Missing declaration: $signature" }
        val open = source.indexOf('{', start + signature.length)
        check(open >= 0) { "No body for: $signature" }
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(start, i + 1)
                }
            }
        }
        error("Unbalanced body for: $signature")
    }

    /** Body text from the function's first brace to its matching close. */
    private fun functionBody(source: String, signature: String): String {
        val start = source.indexOf(signature)
        check(start >= 0) { "Missing declaration: $signature" }
        val open = source.indexOf('{', start + signature.length)
        check(open >= 0) { "No body for: $signature" }
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(open, i + 1)
                }
            }
        }
        error("Unbalanced body for: $signature")
    }

    private fun dialogSource(): File = locate("components/Dialogs.kt")

    private fun insetsSource(): File = locate("components/Insets.kt")

    private fun designSystemMainSources(): List<File> {
        val root = dialogSource().parentFile
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    private fun locate(relative: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        for (i in 0 until 8) {
            val current = dir ?: break
            val base = File(current, "core/designsystem/src/main/java/com/shoppi/designsystem")
            val candidate = File(base, relative)
            if (candidate.isFile) return candidate
            val direct = File(current, "src/main/java/com/shoppi/designsystem/$relative")
            if (direct.isFile) return direct
            dir = current.parentFile
        }
        error("Cannot locate $relative from ${System.getProperty("user.dir") ?: "."}")
    }
}
