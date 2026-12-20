package com.shoppi.app

import android.os.Bundle
import com.google.common.truth.Truth.assertThat
import com.shoppi.app.shell.DeepLinkSeedGuard
import com.shoppi.app.shell.DeepLinkSeedHolder
import com.shoppi.app.shell.LaunchDeepLinkSeeds
import com.shoppi.feature.catalog.form.ItemFormMode
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * C9 contracts (2) and (3) at their testable seams:
 * - launch-intent deep-link seeds are delivered once; rotation and
 *   lock/unlock recreation re-run onCreate with the same intent, so a
 *   saved-state guard must suppress the replay.
 * - the ItemForm ViewModel key must include a per-open session id so
 *   a second open of the same mode gets a fresh ViewModel instead of
 *   reusing stale savedItemId/callback state (C8 consumes the marker;
 *   C9 makes the VM itself per-open).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class C9StateHardeningTest {

    @Test
    fun deepLinkSeedsDeliveredOnlyOnFirstCreation() {
        // Cold launch: no saved state, seeds are delivered.
        assertThat(DeepLinkSeedGuard.shouldDeliverSeeds(null)).isTrue()

        // MainActivity marks the delivery in onSaveInstanceState.
        val savedState = Bundle()
        DeepLinkSeedGuard.markConsumed(savedState)

        // Rotation and lock/unlock recreation both re-run onCreate with
        // the same launch intent but a non-null saved-state bundle.
        assertThat(DeepLinkSeedGuard.shouldDeliverSeeds(savedState)).isFalse()
        val recreatedState = Bundle(savedState)
        assertThat(DeepLinkSeedGuard.shouldDeliverSeeds(recreatedState)).isFalse()
    }

    @Test
    fun itemFormViewModelKeyIsUniquePerOpenSession() {
        val firstOpen = itemFormViewModelKey(ItemFormMode.Create(), openSessionId = 1L)
        val sameOpen = itemFormViewModelKey(ItemFormMode.Create(), openSessionId = 1L)
        val secondOpen = itemFormViewModelKey(ItemFormMode.Create(), openSessionId = 2L)

        // Stable within one open (rotation must not change the key),
        // unique across opens (no stale VM state on the second open).
        assertThat(firstOpen).isEqualTo(sameOpen)
        assertThat(firstOpen).isNotEqualTo(secondOpen)
        assertThat(itemFormViewModelKey(ItemFormMode.Edit("item-1"), openSessionId = 2L))
            .isNotEqualTo(secondOpen)
    }

    @Test
    fun activityScopedSeedHolderIsTakenOnlyOnceAcrossShellDisposal() {
        // The holder lives in MainActivity, so a plain lock -> unlock
        // (which only disposes/recomposes HomeShell) keeps the SAME
        // holder: the first shell composition takes the seeds, the
        // second one sees an empty holder and cannot replay them.
        val holder = DeepLinkSeedHolder(LaunchDeepLinkSeeds())
        assertThat(holder.takeOnce()).isNotNull()
        assertThat(holder.takeOnce()).isNull()

        // A fresh cold-launch holder has a fresh seed again.
        val coldHolder = DeepLinkSeedHolder(LaunchDeepLinkSeeds())
        assertThat(coldHolder.takeOnce()).isNotNull()
    }

    @Test
    fun onlySupersededFormViewModelIsClosed() {
        val first = itemFormViewModelKey(ItemFormMode.Create(), 1L)
        val second = itemFormViewModelKey(ItemFormMode.Create(), 2L)

        // Rotation: saved session id stable -> same key -> do not close
        // the rotation-retained current VM.
        assertThat(shouldCloseSupersededFormVm(first, first)).isFalse()
        // New open supersedes the previous open -> close it once.
        assertThat(shouldCloseSupersededFormVm(first, second)).isTrue()
        // Already dismissed/closed -> nothing left to close.
        assertThat(shouldCloseSupersededFormVm(null, second)).isFalse()
    }
}
