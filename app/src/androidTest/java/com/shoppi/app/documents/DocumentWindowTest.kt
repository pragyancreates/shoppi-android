package com.shoppi.app.documents

import android.os.Debug
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.activity.compose.setContent
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.shoppi.designsystem.components.*
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.invoices.document.*
import org.junit.Rule
import org.junit.Test

class DocumentWindowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun single() = measure(1)
    @Test fun twenty() = measure(20)
    @Test fun hundred() = measure(100)

    @Test fun rotateOnMiddlePage() {
        val document = buildInvoiceDocument(InvoiceFixtures().intraDetail())
        val base = planInvoicePages(document)
        val plan = base.copy(pages = List(20) {
            base.pages.single().copy(pageNumber = it + 1, pageCount = 20)
        })
        val scenario = compose.activityRule.scenario
        lateinit var zoom: ShoppiDocumentZoomState
        fun render() {
            scenario.onActivity { activity ->
                activity.setContent {
                    ShoppiTheme(darkTheme = false) {
                        zoom = rememberShoppiDocumentZoomState()
                        InvoiceDocumentSheet(document, plan, zoomState = zoom)
                    }
                }
            }
            compose.waitForIdle()
        }
        render()
        compose.runOnIdle { zoom.applyZoom(2f) }
        compose.onNodeWithTag(DocumentPreviewTestTag).performScrollToIndex(9)
        compose.onNodeWithTag("documentPage-10").assertIsDisplayed()
        val original = compose.activity
        val portrait = original.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        scenario.onActivity {
            it.requestedOrientation = if (portrait) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        compose.waitUntil(15_000) { original.isDestroyed }
        render()
        check((compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) != portrait)
        compose.onNodeWithTag("documentPage-10").assertIsDisplayed()
        compose.runOnIdle { check(zoom.zoom == 2f) }
    }

    // Repeat a real planned sheet to isolate composition from pagination and I/O.
    private fun measure(count: Int) {
        val document = buildInvoiceDocument(InvoiceFixtures().intraDetail())
        val base = planInvoicePages(document)
        val plan = base.copy(pages = List(count) {
            base.pages.single().copy(pageNumber = it + 1, pageCount = count)
        })
        lateinit var zoom: ShoppiDocumentZoomState
        val restoration = StateRestorationTester(compose)
        val start = SystemClock.elapsedRealtime()
        restoration.setContent {
            ShoppiTheme(darkTheme = false) {
                zoom = rememberShoppiDocumentZoomState()
                InvoiceDocumentSheet(document, plan, zoomState = zoom)
            }
        }
        compose.onNodeWithTag("documentPage-1").assertIsDisplayed()
        val elapsed = SystemClock.elapsedRealtime() - start
        val heap = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        val native = Debug.getNativeHeapAllocatedSize()
        val papers = compose.onAllNodesWithTag(DocumentPreviewPaperTestTag).fetchSemanticsNodes().size
        android.util.Log.i("PF08", "pages=$count firstMs=$elapsed heap=$heap native=$native papers=$papers")
        val viewport = compose.onNodeWithTag(DocumentPreviewTestTag).fetchSemanticsNode().size
        val visible = kotlin.math.ceil(viewport.height / (viewport.width * 1.414)).toInt()
        check(papers in 1..(visible + 1)) { "Expected viewport plus lookahead, found $papers sheets" }
        if (count == 1) return
        compose.onNodeWithTag("documentPage-$count").assertDoesNotExist()
        compose.onNodeWithTag(DocumentPreviewTestTag).performScrollToIndex(count - 1)
        compose.onNodeWithTag("documentPage-$count").assertIsDisplayed()
        compose.onNodeWithTag("documentPage-1").assertDoesNotExist()
        compose.runOnIdle { zoom.applyZoom(2f) }
        compose.onNodeWithTag("documentPage-$count").assertIsDisplayed()
        compose.onNodeWithTag(DocumentPreviewTestTag).performTouchInput { swipeLeft() }
        compose.runOnIdle { check(zoom.pan.x < 0f) }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { check(zoom.zoom == 2f && zoom.pan.x < 0f) }
        compose.onNodeWithTag("documentPage-$count").assertIsDisplayed()
        compose.onNodeWithTag(DocumentPreviewResetTag).performClick()
        compose.runOnIdle { check(zoom.zoom == 1f && zoom.pan == androidx.compose.ui.geometry.Offset.Zero) }
    }
}
