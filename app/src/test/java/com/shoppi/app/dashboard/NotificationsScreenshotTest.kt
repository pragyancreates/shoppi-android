package com.shoppi.app.dashboard

import android.os.Looper
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.data.clock.Clock
import androidx.paging.PagingData
import com.shoppi.data.notification.NotificationTab
import com.shoppi.data.notification.NotificationRepository
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.dashboard.notifications.NotificationsHost
import com.shoppi.feature.dashboard.notifications.NotificationsScreen
import com.shoppi.feature.dashboard.notifications.NotificationsUiState
import com.shoppi.model.dashboard.Notification
import com.shoppi.model.dashboard.NotificationPrefs
import com.shoppi.model.dashboard.NotificationReferenceType
import com.shoppi.model.dashboard.NotificationType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Notification center Roborazzi baselines (M18 Task 6): the
 * stateless NotificationsScreen over a ready fixture state on
 * phone, light plus a dark spot-check, a tablet-width screen
 * capture, and a tablet NotificationsHost capture exercising the
 * >=600dp end-aligned 400dp panel branch (fix round 1).
 * Baselines live in :app with every other screenshot suite because
 * only :app applies the Roborazzi plugin.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class NotificationsScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Test fun notificationsPhoneLight() = capture(darkTheme = false, file = "notifications-phone-light.png")

    @Test fun notificationsPhoneDark() = capture(darkTheme = true, file = "notifications-phone-dark.png")

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun notificationsTabletLight() = capture(darkTheme = false, file = "notifications-tablet-light.png")

    /**
     * Host panel branch pin: at 1280dp the host must render the
     * center as a 400dp end-aligned panel (NotificationsScreen.kt
     * >=600dp branch), not full-width. The fake repository emits
     * the fixture rows after the VM's no-op generation run.
     */
    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun notificationsTabletHostPanelLight() {
        compose.setContent {
            ShoppiTheme(darkTheme = false) {
                NotificationsHost(
                    notificationRepository = FixtureNotificationRepository(fixtureState().notifications),
                    companyId = "company-1",
                    userId = "user-1",
                    todayKeyProvider = { "2026-01-15" },
                    clock = object : Clock {
                        override fun nowMillis(): Long = NOW
                    },
                    onNavigate = { _, _ -> },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        settle()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("notification-row-n-low").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("notification-row-n-low").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/notifications-tablet-host-light.png")
    }

    private class FixtureNotificationRepository(
        private val rows: List<Notification>,
    ) : NotificationRepository {
        override fun pages(companyId: String, tab: NotificationTab): Flow<PagingData<Notification>> = flowOf(PagingData.from(rows))
        override fun observeUnreadCount(companyId: String): Flow<Int> = flowOf(rows.count { !it.isRead })
        override suspend fun markRead(id: String) = Unit
        override suspend fun markAllRead(companyId: String) = Unit
        override suspend fun dismiss(id: String) = Unit
        override suspend fun loadPrefs(): NotificationPrefs = NotificationPrefs.FACTORY
        override suspend fun savePrefs(prefs: NotificationPrefs) = Unit
        override suspend fun generateAlerts(companyId: String, userId: String, todayKey: String, nowMillis: Long): Int = 0
    }

    private fun capture(darkTheme: Boolean, file: String) {
        compose.setContent {
            ShoppiTheme(darkTheme = darkTheme) {
                NotificationsScreen(
                    state = fixtureState(),
                    onTabSelected = {},
                    onMarkAllRead = {},
                    onDismiss = {},
                    onNotificationTap = {},
                    onOpenPreferences = {},
                    nowMillis = NOW,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        settle()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("notification-row-n-low").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("notification-row-n-low").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/" + file)
    }

    private fun settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun fixtureState(): NotificationsUiState = NotificationsUiState(
        tab = NotificationTab.ALL,
        isLoading = false,
        notifications = listOf(
            Notification(
                id = "n-low", type = NotificationType.LOW_STOCK, title = "Low Stock: Ceiling Fan",
                message = "Ceiling Fan (FAN-1200) stock is at 5 units, below reorder point of 10.",
                isRead = false, referenceType = NotificationReferenceType.ITEM,
                referenceId = "item-1", createdAtMillis = NOW - 5 * 60_000L,
            ),
            Notification(
                id = "n-zero", type = NotificationType.ZERO_STOCK, title = "Out of Stock: LED Bulb 9W",
                message = "LED Bulb 9W (BULB-9W) has reached zero stock. Reorder immediately.",
                isRead = true, referenceType = NotificationReferenceType.ITEM,
                referenceId = "item-2", createdAtMillis = NOW - 2 * 3_600_000L,
            ),
            Notification(
                id = "n-po-rem", type = NotificationType.PO_REMINDER, title = "PO Arriving Soon: PO/204",
                message = "Purchase order PO/204 is expected to arrive in 2 days.",
                isRead = false, referenceType = NotificationReferenceType.PURCHASE_ORDER,
                referenceId = "po-2", createdAtMillis = NOW - DAY,
            ),
            Notification(
                id = "n-po-over", type = NotificationType.PO_OVERDUE, title = "PO Overdue: PO/198",
                message = "Purchase order PO/198 was expected 3 days ago and has not been received yet.",
                isRead = false, referenceType = NotificationReferenceType.PURCHASE_ORDER,
                referenceId = "po-9", createdAtMillis = NOW - 3 * DAY,
            ),
            Notification(
                id = "n-system", type = NotificationType.SYSTEM, title = "System notice",
                message = "Scheduled maintenance tonight.",
                isRead = false, referenceType = NotificationReferenceType.NONE,
                referenceId = null, createdAtMillis = NOW - 30_000L,
            ),
        ),
        unreadCount = 4,
        prefs = NotificationPrefs.FACTORY,
    )

    private companion object {
        const val NOW = 1_767_000_000_000L
        const val DAY = 86_400_000L
    }
}