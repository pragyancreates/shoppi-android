package com.shoppi.app

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.ContextThemeWrapper
import androidx.core.content.res.ResourcesCompat
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Resolves MainActivity's manifest theme before Compose and edge-to-edge setup. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LaunchThemeTest {
    @Test
    @Config(sdk = [33], qualifiers = "notnight")
    fun dayLaunchUsesWhiteWindowAndDarkSystemBarIcons() {
        assertLaunchTheme(background = Color.WHITE, navigationBar = Color.WHITE, darkIcons = true)
    }

    @Test
    @Config(sdk = [33], qualifiers = "night")
    fun nightLaunchUsesBlackWindowAndLightSystemBarIcons() {
        assertLaunchTheme(background = Color.BLACK, navigationBar = Color.BLACK, darkIcons = false)
    }

    @Test
    @Config(sdk = [26], qualifiers = "notnight")
    fun api26DayLaunchKeepsNavigationBarBlackForLightIcons() {
        assertLaunchTheme(background = Color.WHITE, navigationBar = Color.BLACK, darkIcons = true)
    }

    @Test
    @Config(sdk = [26], qualifiers = "night")
    fun api26NightLauncherUsesBlackAdaptiveIconBackground() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val icon = ResourcesCompat.getDrawable(app.resources, app.applicationInfo.icon, app.theme)
        assertThat(icon).isInstanceOf(AdaptiveIconDrawable::class.java)
        val background = (icon as AdaptiveIconDrawable).background
        assertThat(background).isInstanceOf(ColorDrawable::class.java)
        assertThat((background as ColorDrawable).color).isEqualTo(Color.BLACK)
    }

    private fun assertLaunchTheme(background: Int, navigationBar: Int, darkIcons: Boolean) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val activity = ComponentName(app, MainActivity::class.java)
        val activityInfo = app.packageManager.getActivityInfo(activity, 0)
        val attrs = ContextThemeWrapper(app, activityInfo.themeResource).obtainStyledAttributes(
            intArrayOf(
                android.R.attr.windowBackground,
                android.R.attr.statusBarColor,
                android.R.attr.navigationBarColor,
                android.R.attr.windowLightStatusBar,
                android.R.attr.windowLightNavigationBar,
            ),
        )
        try {
            assertThat(attrs.getColor(0, Color.TRANSPARENT)).isEqualTo(background)
            assertThat(attrs.getColor(1, Color.TRANSPARENT)).isEqualTo(background)
            assertThat(attrs.getColor(2, Color.TRANSPARENT)).isEqualTo(navigationBar)
            assertThat(attrs.getBoolean(3, !darkIcons)).isEqualTo(darkIcons)
            if (Build.VERSION.SDK_INT >= 27) {
                assertThat(attrs.getBoolean(4, !darkIcons)).isEqualTo(darkIcons)
            }
        } finally {
            attrs.recycle()
        }
    }
}
