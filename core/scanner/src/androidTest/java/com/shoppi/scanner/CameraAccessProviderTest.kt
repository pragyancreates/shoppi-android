package com.shoppi.scanner

import android.view.ContextThemeWrapper
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device pins for S9: Compose sheets provide a themed context
 * (ContextThemeWrapper), not the Activity itself. findActivity() must
 * unwrap that chain so shouldShowRequestPermissionRationale reads the
 * real Activity and a first denial is not promoted to DENIED_PERMANENT.
 */
@RunWith(AndroidJUnit4::class)
class CameraAccessProviderTest {

    @Test
    fun findActivity_returnsActivityItself() {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertThat(activity.findActivity()).isSameInstanceAs(activity)
            }
        }
    }

    @Test
    fun findActivity_unwrapsContextThemeWrapperChain() {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val themed = ContextThemeWrapper(activity, android.R.style.Theme)
                val doubleThemed = ContextThemeWrapper(themed, android.R.style.Theme_Material)
                assertThat(themed.findActivity()).isSameInstanceAs(activity)
                assertThat(doubleThemed.findActivity()).isSameInstanceAs(activity)
            }
        }
    }

    @Test
    fun findActivity_returnsNullForApplicationContext() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertThat(appContext.findActivity()).isNull()
        assertThat(ContextThemeWrapper(appContext, android.R.style.Theme).findActivity()).isNull()
    }
}
