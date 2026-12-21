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
import androidx.test.uiautomator.Searchable
import androidx.test.uiautomator.SearchCondition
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
  * bounded UiAutomator condition polling, so every checkpoint discloses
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
 * The benchmark-only Dashboard marker requires metrics, Needs Attention
 * and PO counts to be Ready. Check again after the outgoing screen leaves
 * because resume can invalidate retained counts during a transition.
 *
 * Nothing here changes animator scale or motion settings: taps drive
 * the real `navigateTo` slide+fade transitions, unchanged.
 */
@RunWith(AndroidJUnit4::class)
class TabNavigationBenchmark {
    @get:Rule val benchmarkRule = MacrobenchmarkRule()

    // API 29 resets ART profiles by reinstalling the target before setupBlock.
    private var seeded = false

    private fun androidx.benchmark.macro.MacrobenchmarkScope.seedOnce(
        device: UiDevice, fixture: BenchAppDriver.Fixture,
    ) {
        if (seeded) return
        BenchAppDriver.prepare(device, fixture)
        killProcess()
        seeded = true
    }

    @Test
    fun warmDashboardInvoiceRoundTrip() {
        val device = BenchAppDriver.device()
        val fixture = requestedFixture()
        logJourneyStart(fixture, journey = "warm")
        benchmarkRule.measureRepeated(
            packageName = BenchAppDriver.PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.None(),
            iterations = iterations(),
            setupBlock = {
                seedOnce(device, fixture)
                pressHome()
                startActivityAndWait()
                ensureLoggedInOnDashboard(device, fixture)
                // Untraced prime: visit both tabs once so the measured
                // round trip below is a warm return, not a first visit.
                repeat(2) { primeWarmVisit(device, fixture) }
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
        direction = "J3-warm-return-to-invoices",
        startOnInvoice = false,
    )

    @Test
    fun warmInvoiceToDashboardFrames() = warmSingleDirection(
        direction = "J2-warm-return-to-dashboard",
        startOnInvoice = true,
    )

    @Test
    fun coldDashboardReadyFrames() {
        val device = BenchAppDriver.device()
        val fixture = requestedFixture()
        logJourneyStart(fixture, journey = "J1-cold-dashboard-ready", warmups = 2)
        benchmarkRule.measureRepeated(
            packageName = BenchAppDriver.PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.None(),
            iterations = iterations(),
            setupBlock = {
                seedOnce(device, fixture)
                pressHome()
                repeat(2) {
                    killProcess()
                    startActivityAndWait()
                    ensureLoggedInOnDashboard(device, fixture)
                }
                killProcess()
            },
        ) {
            val launch = SystemClock.elapsedRealtime()
            startActivityAndWait()
            ensureLoggedInOnDashboard(device, fixture)
            Log.i("ShoppiBenchmark", "checkpoint=J1-endpoint automationInclusiveMs=${SystemClock.elapsedRealtime() - launch} marker=metrics+attention+poCounts")
        }
    }

    @Test
    fun dashboardInvoicePingPongFrames() {
        val device = BenchAppDriver.device()
        val fixture = requestedFixture()
        logJourneyStart(fixture, journey = "J4-ping-pong-x10", warmups = 2)
        benchmarkRule.measureRepeated(
            packageName = BenchAppDriver.PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.None(),
            iterations = iterations(),
            setupBlock = {
                seedOnce(device, fixture)
                pressHome()
                startActivityAndWait()
                ensureLoggedInOnDashboard(device, fixture)
                repeat(2) { primeWarmVisit(device, fixture) }
            },
        ) {
            repeat(10) { cycle ->
                val label = "J4-cycle-${cycle + 1}"
                android.os.Trace.beginSection(label)
                try {
                    dashboardInvoiceRoundTrip(device, fixture, "$label-invoice", "$label-dashboard")
                } finally {
                    android.os.Trace.endSection()
                }
                sampleHeapAfterFixedSettle(device, cycle + 1)
            }
            awaitDashboardReady(device, fixture)
            Log.i("ShoppiBenchmark", "checkpoint=J4-complete cycles=10 finalIdleMs=$J4_HEAP_SETTLE_MS")
        }
    }

    private fun sampleHeapAfterFixedSettle(device: UiDevice, cycle: Int) {
        SystemClock.sleep(J4_HEAP_SETTLE_MS)
        val output = device.executeShellCommand("dumpsys -t 5 meminfo ${BenchAppDriver.PACKAGE}")
        val pss = TOTAL_PSS.find(output)?.groupValues?.get(1)
            ?: error("Missing TOTAL PSS in meminfo output at J4 cycle $cycle")
        val javaHeap = JAVA_HEAP.find(output)?.groupValues?.get(1)
            ?: error("Missing Java Heap in meminfo output at J4 cycle $cycle")
        Log.i("ShoppiBenchmark", "checkpoint=J4-heap cycle=$cycle settleMs=$J4_HEAP_SETTLE_MS pssKiB=$pss javaHeapKiB=$javaHeap")
    }

    @Test fun invoiceKeyboardFrames() = listJourney("keyboard")
    @Test fun invoiceSearchFrames() = listJourney("search")
    @Test fun invoiceFlingFrames() = listJourney("fling")
    @Test fun supplierReferenceFrames() = listJourney("suppliers")

    private fun listJourney(stage: String) {
        val device = BenchAppDriver.device()
        val fixture = requestedFixture()
        require(if (stage == "suppliers") fixture == BenchAppDriver.Fixture.BASELINE else isPopulated(fixture))
        logJourneyStart(fixture, "fresh-process-$stage")
        val actions = ListActions(device)
        var primed = false
        benchmarkRule.measureRepeated(
            packageName = BenchAppDriver.PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.None(),
            iterations = iterations(),
            setupBlock = {
                seedOnce(device, fixture)
                // A fresh process also resets filters, scroll and IME after each action.
                repeat(if (primed) 1 else 3) { index ->
                    killProcess()
                    startActivityAndWait()
                    ensureLoggedInOnDashboard(device, fixture)
                    if (stage != "suppliers") {
                        tapBottomTab(device, INVOICE_TAB_LABEL)
                        awaitInvoiceListReady(device, fixture)
                        awaitTextGone(device, BenchAppDriver.DASHBOARD, BenchAppDriver.WAIT_MS)
                        if (stage == "search") actions.openKeyboard()
                    }
                    if (!primed && index < 2) actions.run(stage, "discard")
                }
                primed = true
            },
        ) { actions.run(stage, "sample") }
    }

    private fun warmSingleDirection(direction: String, startOnInvoice: Boolean) {
        val device = BenchAppDriver.device()
        val fixture = requestedFixture()
        var previousTap = 0L
        fun recordWindow() {
            if (previousTap == 0L) return
            // gfxinfo uses CLOCK_MONOTONIC. Read after the endpoint, before AndroidX resets it.
            val remaining = 700_000_000L - (System.nanoTime() - previousTap)
            if (remaining > 0) SystemClock.sleep(remaining / 1_000_000L + 1)
            val dump = device.executeShellCommand("dumpsys gfxinfo ${BenchAppDriver.PACKAGE} framestats")
            val header = dump.lineSequence().firstOrNull { it.startsWith("Flags,") }?.split(',') ?: return
            val start = header.indexOf("IntendedVsync")
            val end = header.indexOf("FrameCompleted")
            if (start < 0 || end < 0) return
            val rows = dump.lineSequence().map { it.trim() }.filter { it.startsWith("0,") }.map { it.split(',') }
                .filter { it.size > maxOf(start, end) && it[start].toLong() - previousTap in 0L until 600_000_000L }
                .map { it[end].toLong() - it[start].toLong() }
                .filter { it in 1L..5_000_000_000L }.sorted().toList()
            Log.i("ShoppiBenchmark", "window600=$direction frames=${rows.size} " +
                "over16ms=${rows.count { it > 16_666_667L }} durationsNs=${rows.joinToString(",")}")
        }
        logJourneyStart(fixture, journey = "warm-direction-$direction")
        benchmarkRule.measureRepeated(
            packageName = BenchAppDriver.PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.None(),
            iterations = iterations(),
            setupBlock = {
                seedOnce(device, fixture)
                pressHome()
                startActivityAndWait()
                ensureLoggedInOnDashboard(device, fixture)
                // Both transitions are discarded and content-verified.
                repeat(2) { primeWarmVisit(device, fixture) }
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
                    onTap = { previousTap = it },
                ) { awaitDashboardReady(device, fixture) }
            } else {
                measureTapToContent(
                    device, INVOICE_TAB_LABEL, "warm-dashboard-to-invoice",
                    BenchAppDriver.DASHBOARD,
                    onTap = { previousTap = it },
                ) { awaitInvoiceListReady(device, fixture) }
            }
            recordWindow()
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
        onTap: (Long) -> Unit = {},
        awaitReady: () -> Unit,
    ) {
        val (tapX, tapY) = bottomTabTapPoint(device, bottomBarLabel)
        val tapStart = SystemClock.elapsedRealtime()
        onTap(System.nanoTime())
        check(device.click(tapX, tapY)) {
            "Bottom tab tap not dispatched: $bottomBarLabel"
        }
        val dispatchedAt = SystemClock.elapsedRealtime()
        awaitReady()
        val readyAt = SystemClock.elapsedRealtime()
        awaitTextGone(device, outgoingLabel, BenchAppDriver.WAIT_MS)
        if (bottomBarLabel == DASHBOARD_TAB_LABEL) awaitReady()
        val goneAt = SystemClock.elapsedRealtime()
        Log.i(
            "ShoppiBenchmark",
            "checkpoint=$checkpoint tapToObservedContentMs=${readyAt - tapStart} " +
                "tapDispatchMs=${dispatchedAt - tapStart} " +
                "observedPollMs=${readyAt - dispatchedAt} " +
                "outgoingGoneWaitMs=${goneAt - readyAt} " +
                "outgoingLabel=\"$outgoingLabel\" " +
            "setupPollIntervalMs=$POLL_INTERVAL_MS visibleBoundsWaitUpToMs=$BOUNDS_WAIT_UP_TO_MS " +
                "overhead=\"UiAutomator click dispatch + bounded SearchCondition polling " +
                "(up-to-500ms visibleBounds waits); no explicit sleep or waitForIdle\" " +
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
        val point = device.wait(
            object : SearchCondition<Pair<Int, Int>>() {
                override fun apply(searchable: Searchable): Pair<Int, Int>? =
                    try {
                        val node = findBottomTab(device, bottomBarLabel) ?: return null
                        val bounds = (node.parent ?: node).visibleBounds
                        if (bounds.isEmpty) null else bounds.centerX() to bounds.centerY()
                    } catch (_: StaleObjectException) {
                        null
                    }
            },
            BenchAppDriver.WAIT_MS,
        )
        return point ?: error(
            "Bottom tab '$bottomBarLabel' tap point not resolvable within ${BenchAppDriver.WAIT_MS}ms",
        )
    }

    private fun primeWarmVisit(device: UiDevice, fixture: BenchAppDriver.Fixture) {
        tapBottomTab(device, INVOICE_TAB_LABEL)
        awaitInvoiceListReady(device, fixture)
        awaitTextGone(device, BenchAppDriver.DASHBOARD, BenchAppDriver.WAIT_MS)
        tapBottomTab(device, DASHBOARD_TAB_LABEL)
        awaitDashboardReady(device, fixture)
        awaitTextGone(device, invoiceDefinitiveLabel(fixture), BenchAppDriver.WAIT_MS)
        awaitDashboardReady(device, fixture)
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
            if (device.textVisibleOrNull(invoiceDefinitiveLabel(fixture)) == true) {
                tapBottomTab(device, DASHBOARD_TAB_LABEL)
                awaitTextGone(device, invoiceDefinitiveLabel(fixture), BenchAppDriver.WAIT_MS)
                break
            }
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
     * SMOKE "8" elsewhere on screen satisfying the leg. The marker
     * also checks below-fold sections. Stale nodes retry locally.
     */
    private fun awaitDashboardReady(device: UiDevice, fixture: BenchAppDriver.Fixture) {
        awaitSelectorsVisible(
            device,
            dashboardReadySelectors(fixture) + By.res(
                if (fixture == BenchAppDriver.Fixture.ANALYTICS_OFF) "benchmarkDashboardDenied"
                else "benchmarkDashboardReady",
            ).pkg(BenchAppDriver.PACKAGE),
            timeoutMs = 45_000,
            description = "dashboard settled content (count+trend+greeting+label+metrics/attention/PO ready)",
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
     * Waits through UiAutomator's bounded SearchCondition polling until every
     * selector is visible in one evaluation. No explicit sleep or failure-only
     * hierarchy scan is performed in the measured path.
     */
    private fun awaitSelectorsVisible(
        device: UiDevice,
        selectors: List<BySelector>,
        timeoutMs: Long,
        description: String,
    ) {
        val ready = device.wait(
            object : SearchCondition<Boolean>() {
                override fun apply(searchable: Searchable): Boolean =
                    try {
                        selectors.all { selector ->
                            searchable.findObjects(selector).any { !it.visibleBounds.isEmpty }
                        }
                    } catch (_: StaleObjectException) {
                        false
                    }
            },
            timeoutMs,
        )
        check(ready == true) {
            "Missing $description within ${timeoutMs}ms (window=${device.currentPackageName})"
        }
    }

    /** Canonical endpoint selectors shared with the pre-timing diagnostic. */
    internal fun dashboardReadySelectors(fixture: BenchAppDriver.Fixture): List<BySelector> =
        listOf(
            BenchAppDriver.text(expectedSkuCount(fixture)),
            By.text(Pattern.compile("\\d+% of SKUs in stock")).pkg(BenchAppDriver.PACKAGE),
            BenchAppDriver.text(BenchAppDriver.DASHBOARD),
            BenchAppDriver.text("Total SKUs"),
        )

    /**
     * Polls until the label is positively not visible (absent or
     * empty bounds). A stale read counts as not-gone, so disappearance
     * is never declared on a transient tree churn mid-transition.
     */
    private fun awaitTextGone(device: UiDevice, label: String, timeoutMs: Long) {
        val gone = device.wait(
            object : SearchCondition<Boolean>() {
                override fun apply(searchable: Searchable): Boolean =
                    try {
                        searchable.findObjects(BenchAppDriver.text(label))
                            .none { !it.visibleBounds.isEmpty }
                    } catch (_: StaleObjectException) {
                        false
                    }
            },
            timeoutMs,
        )
        check(gone == true) {
            "Outgoing '$label' still visible after ${timeoutMs}ms (window=${device.currentPackageName})"
        }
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

    private fun findBottomTab(device: UiDevice, bottomBarLabel: String): UiObject2? =
        device.findObjects(BenchAppDriver.text(bottomBarLabel))
            .filter { node ->
                !node.visibleBounds.isEmpty &&
                    node.visibleBounds.top >= device.displayHeight * 3 / 4
            }
            .maxByOrNull { it.visibleBounds.top }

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
        warmups: Int = 2,
    ) {
        Log.i(
            "ShoppiBenchmark",
            "checkpoint=tab-navigation-start journey=$journey fixture=${fixture.name} " +
                "counts=\"${fixture.counts}\" expectedSkus=${expectedSkuCount(fixture)} " +
                "invoiceReadiness=\"${invoiceDefinitiveLabel(fixture)}\" " +
                "loginTimeoutMs=$loginTimeoutMs warmups=$warmups samples=${iterations()} " +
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
        const val J4_HEAP_SETTLE_MS = 5_000L
        val TOTAL_PSS = Regex("""(?m)^\s*TOTAL(?: PSS)?:\s*(\d+)""")
        val JAVA_HEAP = Regex("Java Heap:\\s*(\\d+)")
    }
}
