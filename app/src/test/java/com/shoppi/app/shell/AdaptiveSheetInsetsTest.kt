package com.shoppi.app.shell

import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.theme.ShoppiTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * M21 T4 DS sheet inset pins: content pinned to the bottom of a
 * ShoppiAdaptiveSheet (the save-row position in form sheets such as
 * the PO form) must lift above insets dispatched to the sheet
 * dialog window. Medium side-panel: IME lift (product fix in
 * Dialogs.kt). Compact bottom-sheet: IME and navigation-bar lifts
 * (M3 ModalBottomSheet handles both; pinned as verified-ok). The
 * medium panel navigation-bar case is not pinned here: Robolectric
 * dialog dispatch drops navigationBars insets (root insets report
 * bottom=0), so the harness cannot demonstrate it — deferred in
 * phase-21. Robolectric dialog shadows expose the sheet window
 * decor view, so the dispatch technique mirrors the main-window
 * device pin in InvoiceEditorScreenTest.stickyTotalsBarLiftsAboveImeInset.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w1280dp-h800dp")
class AdaptiveSheetInsetsTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun mediumPanelBottomContentLiftsAboveImeInset() =
        assertBottomContentLifts(inset = InsetKind.IME, heightDp = 300)

    @Test
    @Config(sdk = [36], qualifiers = "w390dp-h844dp")
    fun compactSheetBottomContentLiftsAboveImeInset() =
        assertBottomContentLifts(inset = InsetKind.IME, heightDp = 300)

    @Test
    @Config(sdk = [36], qualifiers = "w390dp-h844dp")
    fun compactSheetBottomContentLiftsAboveNavigationBarInset() =
        assertBottomContentLifts(inset = InsetKind.NAVIGATION_BARS, heightDp = 48)

    private enum class InsetKind { IME, NAVIGATION_BARS }

    private fun assertBottomContentLifts(inset: InsetKind, heightDp: Int) {
        compose.setContent {
            ShoppiTheme {
                ShoppiAdaptiveSheet(onDismiss = {}) {
                    Column {
                        Text("Sheet probe")
                        Spacer(modifier = Modifier.weight(1f))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("sheetBottomProbe"),
                        )
                    }
                }
            }
        }
        settle()
        val before = compose.onNodeWithTag("sheetBottomProbe")
            .fetchSemanticsNode().boundsInRoot.bottom

        val insetPx = with(compose.density) { heightDp.dp.roundToPx() }
        val dialog = ShadowDialog.getLatestDialog()
        assertTrue("expected a presented sheet dialog", dialog != null && dialog.isShowing)
        val decor = dialog!!.window!!.decorView
        val builder = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 0, 0, 0))
        when (inset) {
            InsetKind.IME -> builder
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, insetPx))
                .setVisible(WindowInsetsCompat.Type.ime(), true)
            InsetKind.NAVIGATION_BARS -> builder
                // Robolectric's compat->platform WindowInsets
                // conversion drops a navigationBars-only slot, so
                // carry the bar inset on the systemBars mask (its
                // navigationBars component is the same bottom inset
                // on a real device window).
                .setInsets(
                    WindowInsetsCompat.Type.systemBars(),
                    Insets.of(0, 0, 0, insetPx),
                )
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        ViewCompat.dispatchApplyWindowInsets(decor, builder.build())
        settle()

        val after = compose.onNodeWithTag("sheetBottomProbe")
            .fetchSemanticsNode().boundsInRoot.bottom
        assertTrue(
            "sheet bottom content must lift by the $inset inset height " +
                "(before=$before after=$after insetPx=$insetPx)",
            after <= before - insetPx + 4f,
        )
    }

    private fun settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }
}
