package com.shoppi.benchmark

import android.os.SystemClock
import android.util.Log
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import java.util.regex.Pattern
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Dashboard <-> Invoice bottom-tab journeys (navigation audit
 * `docs/audit/performance-2026-12-20/navigation.md` section 5, J2/J3 warm
 * returns) plus a cold-process contrast. Fills the P2-4 gap: no prior
 * journey measured a tab switch.
 *
 * Fixture: synthetic only, via [BenchAppDriver.prepare] (real onboarding,
 * Room, shipped planner). Select with the `benchmarkFixture`
 * instrumentation argument: `BASELINE` (default; 2,000 items / 50,000
 * movements / 500 orders, zero invoices, the audit-section-5 size),
 * `SMOKE` (8 items, zero invoices) for a cheap harness check, or
 * `POPULATED` (2,000 SKUs / 1,000 invoices, newest row
 * [BenchAppDriver.POPULATED_NEWEST_INVOICE]) via
 * [BenchAppDriver.Fixture.POPULATED].
 * `benchmarkAnchor` is consumed by the driver. [iterations] accepts 1
 * (diagnostic) or 5. Each journey logs its tier and counts verbatim
 * (`checkpoint=tab-navigation-start`) before seeding.
 *
 * Precondition: compact width (<600dp), where the shell shows the bottom
 * bar (`ShellDestinations.bottomBarDestinations`). The taps require the
 * exact bottom-bar labels (`Invoice`, `Dashboard`) in the lower screen
 * band and fail loudly otherwise; rail/sidebar labels are never
 * substituted, so a tablet-width run cannot pass as a bottom-tab cell.
 *
 * Warm vs cold: the warm round trip primes an untraced Dashboard -> Invoice
 * -> Dashboard visit in setup and kills nothing between prime and
 * measure, so each measured tap is a repeat visit in the same process.
 * Two direction-isolated series each discard that two-transition warmup,
 * verify endpoints, then trace one direction only. No fixed sleep is in a
 * measured block; collection ends after positive content readiness and
 * outgoing-label disappearance, not a guaranteed final animation frame.
 * These are endpoint-bounded samples, not a claim that every trailing
 * transition frame is included. The cold journey reuses
 * [measureScenario], which kills the process and logs in afresh in the
 * untraced setup of every iteration, making the measured Invoice tap
 * the first visit of that process; its return leg revisits Dashboard
 * in that same process and is therefore labelled a warm return
 * (`cold-invoice-to-dashboard-warm-return`), not a cold leg. Cold
 * POPULATED additionally passes a bounded 60s login-readiness timeout
 * into the untraced setup only: first launch after seeding 1,000
 * vouchers runs voucher backfill during bootstrap, which gates login
 * appearance past the driver's default 15s wait. It is a cap, not a
 * delay; no other journey's timeout changes. Distinct method and
 * checkpoint names keep the series separate.
 *
 * Primary metric is [FrameTimingMetric] (pooled frames; the only jank
 * evidence). Observer time-to-observed-content is captured per
 * direction as separate `ShoppiBenchmark` checkpoints
 * (`warm-dashboard-to-invoice`, `warm-invoice-to-dashboard-warm-return`,
 * cold equivalents) with itemised `tapToObservedContentMs`, `tapDispatchMs`,
 * `observedPollMs`, `outgoingGoneWaitMs`. These are observer times,
 * not precise latencies: the leg clock starts at tap dispatch (tab
 * lookup before it is untimed), no `waitForIdle` is used, but
 * UiAutomator `visibleBounds` access can itself wait up to 500ms
 * (`waitForIdleTimeout` in [BenchAppDriver.device]) on top of the
 * 100ms poll sleep, so every checkpoint discloses
 * `visibleBoundsWaitUpToMs=500` and `note=observer-time-not-precise-latency`
 * (audit P2-4); frames stay primary.
 *
 * First appearance vs settle: the content clock stops at the first
 * poll observing settled-state text, which can precede the
 * slide/spring settle (both screens are composed mid-transition).
 * The outgoing screen's disappearance is then awaited as a separate
 * logged component before any next tap, in prime and measured legs
 * alike, so no tap ever fires into a running transition and the two
 * moments are never conflated in one number.
 *
 * Content readiness (a leg stops only on positive settled-state
 * content seen together with its companions in one poll snapshot,
 * never on tab selection/indicator or spinner disappearance, and
 * never on a bare count): Dashboard = exact Total SKUs count +
 * "<pct>% of SKUs in stock" trend (Ready-only; Loading shows
 * skeletons), co-visible with greeting + "Total SKUs" label — the
 * snapshot requirement is what keeps a stray SMOKE "8" elsewhere on
 * screen from satisfying the leg. Invoices (SMOKE/BASELINE) =
 * "No invoices yet" (paging refresh settled at zero rows) with
 * title/"New invoice"/empty-state message companions. Invoices
 * (POPULATED) = the actual newest row, exact text
 * [BenchAppDriver.POPULATED_NEWEST_INVOICE], with title/"New invoice"
 * companions.
 *
 * Precise gap: whole-screen Dashboard readiness is NOT claimed. On
 * warm return `onResume` forces `poCounts` back to Loading while
 * retained metrics are already Ready, and PO counts / Needs Attention
 * sit below the fold on compact, so their stability is not observable
 * here without scrolling (which would contaminate the leg). No
 * production trace markers exist at host-gate exit, metrics/PO-count
 * publication, or paging-refresh completion, so first-usable-frame
 * time is unavailable; this journey reports observer-observed
 * settled-text time instead. Markers at those publish points (probe
 * build) are the follow-up that closes the gap.
 *
 * Nothing here changes animator scale or motion settings: taps drive
 * the real `navigateTo` slide+fade transitions, unchanged.
 */
@RunWith(AndroidJUnit4::class)
class TabNavigationBenchmark {
    @get:Rule val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun warmDashboardInvoiceRoundTrip() {
        val device = BenchAppDriver.device()
        val fixture = requestedFixture()
        logJourneyStart(fixture, journey = "warm")
        BenchAppDriver.prepare(device, fixture)
        benchmarkRule.measureRepeated(
            packageName = BenchAppDriver.PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.None(),
            iterations = iterations(),
            setupBlock = {
                pressHome()
                startActivityAndWait()
                ensureLoggedInOnDashboard(device, fixture)
                // Untraced prime: visit both tabs once so the measured
                // round trip below is a warm return, not a first visit.
                primeWarmVisit(device, fixture)
            },
        ) {
            dashboardInvoiceRoundTrip(
                device,
                fixture,
                firstCheckpoint = "warm-dashboard-to-invoice",
                secondCheckpoint = "warm-invoice-to-dashboard-warm-return",
            )
        }
    }

    @Test
    fun coldProcessDashboardInvoiceRoundTrip() {
        val device = BenchAppDriver.device()
        val fixture = requestedFixture()
        // First cold POPULATED launch runs voucher backfill during
        // bootstrap, gating login appearance; bound only that untraced
        // setup wait at 60s (a cap, not a delay). Other tiers unchanged.
        val loginTimeoutMs =
            if (fixture == BenchAppDriver.Fixture.POPULATED) {
                COLD_POPULATED_LOGIN_TIMEOUT_MS
            } else {
                BenchAppDriver.WAIT_MS
            }
        logJourneyStart(fixture, journey = "cold-process", loginTimeoutMs = loginTimeoutMs)
        // measureScenario kills the process and logs in to Dashboard in
        // the untraced setup of every iteration; awaitDashboardReady
        // waits for settled metric content before the trace starts.
        // Only the first measured leg is cold; the return leg revisits
        // Dashboard in the same process (warm return, see checkpoint).
        benchmarkRule.measureScenario(
            device,
            fixture,
            listOf(FrameTimingMetric()),
            loginTimeoutMs = loginTimeoutMs,
            setup = { awaitDashboardReady(device, fixture) },
        ) {
            dashboardInvoiceRoundTrip(
                device,
                fixture,
                firstCheckpoint = "cold-dashboard-to-invoice-first-visit",
                secondCheckpoint = "cold-invoice-to-dashboard-warm-return",
            )
        }
    }

    @Test
    fun warmDashboardToInvoiceFrames() = warmSingleDirection(
        direction = "dashboard-to-invoice",
        startOnInvoice = false,
    )

    @Test
    fun warmInvoiceToDashboardFrames() = warmSingleDirection(
        direction = "invoice-to-dashboard",
        startOnInvoice = true,
    )

    /**
     * Direction-isolated frame series. Every iteration discards a complete
     * Dashboard→Invoice→Dashboard warmup round trip (two transitions), verifies
     * the final Dashboard endpoint, then establishes and verifies the requested
     * starting endpoint before tracing exactly one direction.
     */
    private fun warmSingleDirection(direction: String, startOnInvoice: Boolean) {
        val device = BenchAppDriver.device()
        val fixture = requestedFixture()
        logJourneyStart(fixture, journey = "warm-direction-$direction")
        BenchAppDriver.prepare(device, fixture)
        benchmarkRule.measureRepeated(
            packageName = BenchAppDriver.PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.None(),
            iterations = iterations(),
            setupBlock = {
                pressHome()
                startActivityAndWait()
                ensureLoggedInOnDashboard(device, fixture)
                // Both transitions are discarded and content-verified.
                primeWarmVisit(device, fixture)
                check(device.textVisibleOrNull(BenchAppDriver.DASHBOARD) == true) {
                    "Warmup did not finish on Dashboard"
                }
                if (startOnInvoice) {
                    tapBottomTab(device, INVOICE_TAB_LABEL)
                    awaitInvoiceListReady(device, fixture)
                    awaitTextGone(device, BenchAppDriver.DASHBOARD, BenchAppDriver.WAIT_MS)
                }
            },
        ) {
            if (startOnInvoice) {
                measureTapToContent(
                    device, DASHBOARD_TAB_LABEL, "warm-invoice-to-dashboard",
                    invoiceDefinitiveLabel(fixture),
                ) { awaitDashboardReady(device, fixture) }
            } else {
                measureTapToContent(
                    device, INVOICE_TAB_LABEL, "warm-dashboard-to-invoice",
                    BenchAppDriver.DASHBOARD,
                ) { awaitInvoiceListReady(device, fixture) }
            }
        }
    }

    private fun dashboardInvoiceRoundTrip(
        device: UiDevice,
        fixture: BenchAppDriver.Fixture,
        firstCheckpoint: String,
        secondCheckpoint: String,
    ) {
        measureTapToContent(
            device,
            INVOICE_TAB_LABEL,
            checkpoint = firstCheckpoint,
            outgoingLabel = BenchAppDriver.DASHBOARD,
        ) { awaitInvoiceListReady(device, fixture) }
        measureTapToContent(
            device,
            DASHBOARD_TAB_LABEL,
            checkpoint = secondCheckpoint,
            outgoingLabel = invoiceDefinitiveLabel(fixture),
        ) { awaitDashboardReady(device, fixture) }
    }

    /**
     * One measured leg. Starts the clock at tap dispatch (tab lookup
     * and bounds extraction before it are untimed automation), clicks
     * once, then polls only for settled-state destination content:
     * [readyAt] is first observed appearance. The outgoing screen's
     * disappearance is awaited afterwards as its own component, so
     * the next tap never fires into a running transition and settle
     * time is never folded into the appearance time. No idle wait is
     * used anywhere. The checkpoint labels every observer overhead,
     * including the up-to-500ms `visibleBounds` wait, so the numbers
     * cannot be mistaken for precise app latencies.
     */
    private fun measureTapToContent(
        device: UiDevice,
        bottomBarLabel: String,
        checkpoint: String,
        outgoingLabel: String,
        awaitReady: () -> Unit,
    ) {
        val (tapX, tapY) = bottomTabTapPoint(device, bottomBarLabel)
        val tapStart = SystemClock.elapsedRealtime()
        check(device.click(tapX, tapY)) {
            "Bottom tab tap not dispatched: $bottomBarLabel"
        }
        val dispatchedAt = SystemClock.elapsedRealtime()
        awaitReady()
        val readyAt = SystemClock.elapsedRealtime()
        awaitTextGone(device, outgoingLabel, BenchAppDriver.WAIT_MS)
        val goneAt = SystemClock.elapsedRealtime()
        Log.i(
            "ShoppiBenchmark",
            "checkpoint=$checkpoint tapToObservedContentMs=${readyAt - tapStart} " +
                "tapDispatchMs=${dispatchedAt - tapStart} " +
                "observedPollMs=${readyAt - dispatchedAt} " +
                "outgoingGoneWaitMs=${goneAt - readyAt} " +
                "outgoingLabel=\"$outgoingLabel\" " +
                "pollIntervalMs=$POLL_INTERVAL_MS visibleBoundsWaitUpToMs=$BOUNDS_WAIT_UP_TO_MS " +
                "overhead=\"UiAutomator click dispatch + findObjects polling " +
                "(100ms + up-to-500ms visibleBounds waits); no waitForIdle\" " +
                "note=observer-time-not-precise-latency-first-appearance-not-slide-settled-frame-timing-primary",
        )
    }

    /** Untraced prime tap: same click, no clock, no idle wait (asserts poll). */
    private fun tapBottomTab(device: UiDevice, bottomBarLabel: String) {
        val (tapX, tapY) = bottomTabTapPoint(device, bottomBarLabel)
        check(device.click(tapX, tapY)) {
            "Bottom tab tap not dispatched: $bottomBarLabel"
        }
    }

    /**
     * Resolves the tap point (item-row centre, mirroring
     * [BenchAppDriver.navigate]'s compact branch), retrying on stale
     * nodes so a mid-transition tree change cannot crash the leg.
     */
    private fun bottomTabTapPoint(device: UiDevice, bottomBarLabel: String): Pair<Int, Int> {
        val deadline = SystemClock.uptimeMillis() + BenchAppDriver.WAIT_MS
        do {
            try {
                val node = requireBottomTab(device, bottomBarLabel)
                val row = node.parent ?: node
                val bounds = row.visibleBounds
                if (!bounds.isEmpty) return bounds.centerX() to bounds.centerY()
            } catch (_: StaleObjectException) {
                // Tree changed between lookup and bounds read; re-resolve.
            }
            SystemClock.sleep(POLL_INTERVAL_MS.toLong())
        } while (SystemClock.uptimeMillis() < deadline)
        error("Bottom tab '$bottomBarLabel' tap point not resolvable within ${BenchAppDriver.WAIT_MS}ms")
    }

    private fun primeWarmVisit(device: UiDevice, fixture: BenchAppDriver.Fixture) {
        tapBottomTab(device, INVOICE_TAB_LABEL)
        awaitInvoiceListReady(device, fixture)
        awaitTextGone(device, BenchAppDriver.DASHBOARD, BenchAppDriver.WAIT_MS)
        tapBottomTab(device, DASHBOARD_TAB_LABEL)
        awaitDashboardReady(device, fixture)
        awaitTextGone(device, invoiceDefinitiveLabel(fixture), BenchAppDriver.WAIT_MS)
    }

    /**
     * Brings the warm setup to a settled Dashboard whether this
     * iteration's process is fresh (login screen) or already logged in
     * (retained process resumed on Dashboard from the last iteration).
     */
    private fun ensureLoggedInOnDashboard(device: UiDevice, fixture: BenchAppDriver.Fixture) {
        val deadline = SystemClock.uptimeMillis() + 45_000
        do {
            // Stale (null) counts as not-yet: keep polling, never crash setup.
            if (device.textVisibleOrNull(BenchAppDriver.LOGIN) == true) {
                BenchAppDriver.login(device)
                break
            }
            if (device.textVisibleOrNull(BenchAppDriver.DASHBOARD) == true) break
            SystemClock.sleep(POLL_INTERVAL_MS.toLong())
        } while (SystemClock.uptimeMillis() < deadline)
        awaitDashboardReady(device, fixture)
    }

    /**
     * Dashboard settled content as one poll snapshot: exact Total SKUs
     * count + in-stock trend (rendered only in metrics Ready —
     * Loading shows skeletons, Error shows an em dash) co-visible
     * with greeting + "Total SKUs" label companions. Requiring the
     * companions in the same snapshot is what prevents a stray
     * SMOKE "8" elsewhere on screen satisfying the leg. PO-count
     * stability is below the fold and deliberately not claimed here
     * (see class KDoc). Stale nodes retry locally.
     */
    private fun awaitDashboardReady(device: UiDevice, fixture: BenchAppDriver.Fixture) {
        awaitSelectorsVisible(
            device,
            listOf(
                BenchAppDriver.text(expectedSkuCount(fixture)),
                By.text(Pattern.compile("\\d+% of SKUs in stock")).pkg(BenchAppDriver.PACKAGE),
                BenchAppDriver.text(BenchAppDriver.DASHBOARD),
                BenchAppDriver.text("Total SKUs"),
            ),
            timeoutMs = 45_000,
            description = "dashboard settled content (count+trend+greeting+label)",
        )
    }

    /**
     * Invoice-list settled content as one poll snapshot. Empty tiers:
     * the zero-rows empty state, rendered only after the paging
     * refresh settles, with title/button/empty-message companions.
     * POPULATED: the actual newest row (exact
     * [BenchAppDriver.POPULATED_NEWEST_INVOICE]) with title/button
     * companions — the empty state never renders there.
     * Stale nodes retry locally.
     */
    private fun awaitInvoiceListReady(device: UiDevice, fixture: BenchAppDriver.Fixture) {
        val selectors = buildList {
            add(BenchAppDriver.text(invoiceDefinitiveLabel(fixture)))
            add(BenchAppDriver.text("Invoices"))
            add(BenchAppDriver.text("New invoice"))
            if (!isPopulated(fixture)) add(BenchAppDriver.text("Invoices you create will appear here."))
        }
        awaitSelectorsVisible(
            device,
            selectors,
            timeoutMs = 45_000,
            description = "invoice settled content (${invoiceDefinitiveLabel(fixture)})",
        )
    }

    /**
     * Polls until every selector is visible in the same snapshot.
     * Each `visibleBounds` access can wait up to 500ms inside
     * UiAutomator (see class KDoc); a [StaleObjectException] counts
     * as not-yet and retries, never propagates.
     */
    private fun awaitSelectorsVisible(
        device: UiDevice,
        selectors: List<BySelector>,
        timeoutMs: Long,
        description: String,
    ) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        do {
            if (selectors.all { device.selectorVisibleOrNull(it) == true }) return
            SystemClock.sleep(POLL_INTERVAL_MS.toLong())
        } while (SystemClock.uptimeMillis() < deadline)
        error("Missing $description within ${timeoutMs}ms (window=${device.currentPackageName})")
    }

    /**
     * Polls until the label is positively not visible (absent or
     * empty bounds). A stale read counts as not-gone, so disappearance
     * is never declared on a transient tree churn mid-transition.
     */
    private fun awaitTextGone(device: UiDevice, label: String, timeoutMs: Long) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        do {
            if (device.textVisibleOrNull(label) == false) return
            SystemClock.sleep(POLL_INTERVAL_MS.toLong())
        } while (SystemClock.uptimeMillis() < deadline)
        error("Outgoing '$label' still visible after ${timeoutMs}ms (window=${device.currentPackageName})")
    }

    private fun UiDevice.textVisibleOrNull(label: String): Boolean? = selectorVisibleOrNull(
        BenchAppDriver.text(label),
    )

    private fun UiDevice.selectorVisibleOrNull(selector: BySelector): Boolean? =
        try {
            findObjects(selector).any { !it.visibleBounds.isEmpty }
        } catch (_: StaleObjectException) {
            null
        }

    /**
     * Finds a bottom-bar item by its exact label. The lower-band filter
     * keeps the top-bar title (also "Dashboard") and any rail label out
     * of the match; callers tap the item row's centre, mirroring
     * [BenchAppDriver.navigate]'s compact branch.
     */
    private fun requireBottomTab(device: UiDevice, bottomBarLabel: String): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + BenchAppDriver.WAIT_MS
        do {
            try {
                val candidates = device.findObjects(BenchAppDriver.text(bottomBarLabel))
                    .filter { node ->
                        !node.visibleBounds.isEmpty &&
                            node.visibleBounds.top >= device.displayHeight * 3 / 4
                    }
                candidates.maxByOrNull { it.visibleBounds.top }?.let { return it }
            } catch (_: StaleObjectException) {
                // Node tree changed underfoot during the transition; poll again.
            }
            SystemClock.sleep(POLL_INTERVAL_MS.toLong())
        } while (SystemClock.uptimeMillis() < deadline)
        error(
            "Bottom-bar tab '$bottomBarLabel' not visible in the lower screen band " +
                "within ${BenchAppDriver.WAIT_MS}ms. This journey requires the compact " +
                "(<600dp) bottom-bar layout; currentPackage=${device.currentPackageName}",
        )
    }

    private fun isPopulated(fixture: BenchAppDriver.Fixture): Boolean =
        fixture == BenchAppDriver.Fixture.POPULATED

    // Tier counts are "<n> items | ..."; the metric card shows <n>
    // (POPULATED: 2000). Verbatim counts are logged at journey start.
    private fun expectedSkuCount(fixture: BenchAppDriver.Fixture): String =
        fixture.counts.substringBefore(" ")

    private fun invoiceDefinitiveLabel(fixture: BenchAppDriver.Fixture): String =
        if (isPopulated(fixture)) {
            BenchAppDriver.POPULATED_NEWEST_INVOICE
        } else {
            EMPTY_INVOICES_LABEL
        }

    private fun logJourneyStart(
        fixture: BenchAppDriver.Fixture,
        journey: String,
        loginTimeoutMs: Long = BenchAppDriver.WAIT_MS,
    ) {
        Log.i(
            "ShoppiBenchmark",
            "checkpoint=tab-navigation-start journey=$journey fixture=${fixture.name} " +
                "counts=\"${fixture.counts}\" expectedSkus=${expectedSkuCount(fixture)} " +
                "invoiceReadiness=\"${invoiceDefinitiveLabel(fixture)}\" " +
                "loginTimeoutMs=$loginTimeoutMs " +
                "pollIntervalMs=$POLL_INTERVAL_MS visibleBoundsWaitUpToMs=$BOUNDS_WAIT_UP_TO_MS",
        )
    }

    private fun requestedFixture(): BenchAppDriver.Fixture = BenchAppDriver.Fixture.valueOf(
        InstrumentationRegistry.getArguments().getString("benchmarkFixture", "BASELINE"),
    )

    private companion object {
        // ShellDestinations bottomBarLabel values: Dashboard.label and
        // CreateInvoice.bottomBarLabel.
        const val DASHBOARD_TAB_LABEL = "Dashboard"
        const val INVOICE_TAB_LABEL = "Invoice"

        const val EMPTY_INVOICES_LABEL = "No invoices yet"

        // Cold POPULATED first-setup cap for login appearance while
        // bootstrap voucher backfill runs (untraced setup only).
        const val COLD_POPULATED_LOGIN_TIMEOUT_MS = 60_000L

        // Mirrors the 100ms poll sleep hardcoded in
        // BenchAppDriver.requireVisible; labelled in every checkpoint
        // so poll quantisation is visible in the reported latency.
        const val POLL_INTERVAL_MS = 100

        // BenchAppDriver.device() sets UiAutomator waitForIdleTimeout=500;
        // visibleBounds access can block up to this long per poll.
        const val BOUNDS_WAIT_UP_TO_MS = 500
    }
}
