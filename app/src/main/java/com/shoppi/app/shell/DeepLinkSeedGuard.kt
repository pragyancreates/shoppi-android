package com.shoppi.app.shell

import android.os.Bundle
import com.shoppi.feature.settings.SettingsTab

/**
 * C9: launch-intent deep-link seeds are one-shot. MainActivity parses
 * them in onCreate; rotation and lock/unlock recreation call onCreate
 * again with the SAME intent, which would replay the seed (open twice,
 * or re-open a consumed detail).
 *
 * Two arms keep the replay suppressed:
 * - the Activity saved-state flag arm (below) covers a new Activity
 *   instance (rotation, Activity.recreate(), lock/unlock recreation);
 * - [DeepLinkSeedHolder] covers disposal of the shell *within* the same
 *   Activity instance (plain lock -> unlock without recreate): the
 *   holder is taken once when the shell is first composed and is empty
 *   for every later shell composition.
 *
 * A cold start with a fresh intent has null saved state and delivers
 * again, which is the intended behaviour.
 */
internal object DeepLinkSeedGuard {
    const val KEY_DEEP_LINKS_CONSUMED = "com.shoppi.app.deepLinksConsumed"

    fun shouldDeliverSeeds(savedInstanceState: Bundle?): Boolean =
        savedInstanceState?.getBoolean(KEY_DEEP_LINKS_CONSUMED, false) != true

    fun markConsumed(outState: Bundle) {
        outState.putBoolean(KEY_DEEP_LINKS_CONSUMED, true)
    }
}

/** All launch-intent seeds parsed from one intent. */
internal data class LaunchDeepLinkSeeds(
    val settingsTab: SettingsTab? = null,
    val catalogRequest: CatalogOpenRequest? = null,
    val suppliersRequest: SuppliersOpenRequest? = null,
    val invoicesRequest: InvoiceOpenRequest? = null,
    val receiptsRequest: ReceiptsOpenRequest? = null,
    val ledgersRequest: LedgersOpenRequest? = null,
    val purchaseOrdersRequest: PurchaseOrdersOpenRequest? = null,
)

/**
 * Activity-scoped one-shot holder. The shell takes the seeds when it is
 * first composed; a lock that only swaps Home -> Login disposes the
 * shell but keeps this holder, so the later unlock composition gets an
 * empty holder instead of re-initialising from the captured intent.
 */
internal class DeepLinkSeedHolder(var seeds: LaunchDeepLinkSeeds?) {
    fun takeOnce(): LaunchDeepLinkSeeds? = seeds.also { seeds = null }
}
