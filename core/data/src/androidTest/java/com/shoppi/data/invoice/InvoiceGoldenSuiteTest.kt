package com.shoppi.data.invoice

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.AppDatabaseProvider
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.model.Money
import com.shoppi.model.auth.Role
import com.shoppi.model.gst.numberToWordsInr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Golden invoice suite (plan 11.15, spec sections 8 and 9).
 *
 * Every expected paise value below is computed BY HAND from the
 * spec section 8 formulas (mirroring web `computeLineTax` in
 * `Shoppi v-1.01/src/lib/invoice-tax.ts` and Android
 * `core/model/.../gst/LineTax.kt`):
 *
 *   gross        = quantity * rateInclusive * (10000 - discountBps) / 10000
 *   taxableExact = gross * 100 / (100 + gstRatePercent)
 *   taxExact     = gross - taxableExact
 *   intra-state: cgst = sgst = roundHalfUp(taxExact / 2), igst = 0
 *   inter-state: igst = roundHalfUp(taxExact), cgst = sgst = 0
 *   taxable      = roundHalfUp(taxableExact)
 *   lineTotal    = taxable + cgst + sgst + igst   (sum of ROUNDED parts)
 *   rawGrand     = sum of the rounded parts over all lines
 *   grand        = roundHalfUp(rawGrand to a whole rupee)
 *   roundOff     = grand - rawGrand
 *
 * Cases are asserted end-to-end through [InvoiceRepository.saveInvoice]
 * and by reading the stored invoice/line rows back. Two cases are
 * borrowed verbatim from web test vectors and cited where they appear:
 * `tests/invoice-tax.test.mjs` (base, odd-paise and mixed-slab vectors).
 * Amount-in-words is JVM-pinned in core (`AmountInWordsTest`); here it
 * is spot-asserted only through the stored grand totals, via the
 * existing core helper [numberToWordsInr] (also used by the editor
 * ViewModel) - no new surface.
 */
@RunWith(AndroidJUnit4::class)
class InvoiceGoldenSuiteTest {

    private lateinit var context: Context
    private lateinit var dataStoreFile: File
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var databaseName: String
    private lateinit var keyManager: com.shoppi.database.security.DatabaseKeyManager
    private lateinit var dbProvider: AppDatabaseProvider
    private lateinit var db: ShoppiDatabase
    private lateinit var clock: TestClock

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        dataStoreFile = File(context.cacheDir, "shoppi_invoice_golden_" + suffix + ".preferences_pb")
        databaseName = "shoppi_invoice_golden_" + suffix + ".db"
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dataStoreFile })
        keyManager = com.shoppi.database.security.DatabaseKeyManager(dataStore)
        dbProvider = AppDatabaseProvider(context, keyManager, databaseName)
        clock = TestClock(now = NOW)
        db = runBlocking { dbProvider.database() }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) {
            db.close()
        }
        try {
            runBlocking { keyManager.clearForTests() }
        } catch (_: Exception) {
        }
        if (::dataStoreScope.isInitialized) {
            dataStoreScope.cancel()
            runBlocking { dataStoreScope.coroutineContext[Job]?.join() }
        }
        context.deleteDatabase(databaseName)
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath).delete()
        File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete()
        File(dbPath + "-shm").delete()
        if (::dataStoreFile.isInitialized) {
            dataStoreFile.delete()
        }
    }

    // ------------------------------------------------------------------
    // Intra-state base case. Web vector (tests/invoice-tax.test.mjs,
    // `base`): rateInclusive 11800 rupees, 18%, qty 1 -> amount 10000,
    // cgst 900, sgst 900 (rupees).
    // Hand (paise): gross=1_180_000; taxable=1_180_000*100/118=1_000_000;
    // taxExact=180_000, half=90_000 each; lineTotal=1_180_000;
    // rawGrand=1_180_000, grand=1_180_000, roundOff=0.
    // ------------------------------------------------------------------
    @Test
    fun intraStateWebVector18Percent(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())

        val success = repository().saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "g-intra-base", amountPaidPaise = 1_180_000L,
                buyer = buyer(name = ""),
                lines = listOf(line(rateInclusivePaise = 1_180_000L, gstRatePercent = 18)),
            ),
        ).expectSuccess()

        assertThat(success.paymentStatus).isEqualTo(PaymentStatus.PAID)
        assertThat(success.balanceDuePaise).isEqualTo(0L)
        assertThat(success.duplicate).isFalse()

        val stored = storedInvoice(success.invoiceId)
        assertThat(stored.taxableSubtotalPaise).isEqualTo(1_000_000L)
        assertThat(stored.cgstTotalPaise).isEqualTo(90_000L)
        assertThat(stored.sgstTotalPaise).isEqualTo(90_000L)
        assertThat(stored.igstTotalPaise).isEqualTo(0L)
        assertThat(stored.grandTotalPaise).isEqualTo(1_180_000L)
        assertThat(stored.roundOffPaise).isEqualTo(0L)

        val lines = storedLines(success.invoiceId)
        assertThat(lines).hasSize(1)
        assertThat(lines[0].taxableAmountPaise).isEqualTo(1_000_000L)
        assertThat(lines[0].cgstAmountPaise).isEqualTo(90_000L)
        assertThat(lines[0].sgstAmountPaise).isEqualTo(90_000L)
        assertThat(lines[0].igstAmountPaise).isEqualTo(0L)
        assertThat(lines[0].lineTotalPaise).isEqualTo(1_180_000L)

        // Words spot check through the stored grand total.
        assertThat(numberToWordsInr(Money(stored.grandTotalPaise)))
            .isEqualTo("INR Eleven Thousand Eight Hundred Only")
    }

    // ------------------------------------------------------------------
    // Inter-state split of the same basket. Web vector
    // (tests/invoice-tax.test.mjs, `interLine`): igst 1800 rupees,
    // cgst/sgst 0. Hand: same gross/taxable as above; igst =
    // round(180_000) = 180_000; lineTotal and grand unchanged.
    // Seller is West Bengal (19) in the seed company; the buyer is
    // Karnataka (29), so the place of supply follows the buyer.
    // ------------------------------------------------------------------
    @Test
    fun interStateSameBasketChargesIgstOnly(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())

        val success = repository().saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "g-inter-base", amountPaidPaise = 1_180_000L,
                buyer = buyer(name = "Meera Nair", stateName = "Karnataka", stateCode = "29"),
                lines = listOf(line(rateInclusivePaise = 1_180_000L, gstRatePercent = 18)),
            ),
        ).expectSuccess()

        val stored = storedInvoice(success.invoiceId)
        assertThat(stored.taxableSubtotalPaise).isEqualTo(1_000_000L)
        assertThat(stored.cgstTotalPaise).isEqualTo(0L)
        assertThat(stored.sgstTotalPaise).isEqualTo(0L)
        assertThat(stored.igstTotalPaise).isEqualTo(180_000L)
        assertThat(stored.grandTotalPaise).isEqualTo(1_180_000L)
        assertThat(stored.roundOffPaise).isEqualTo(0L)
        assertThat(stored.placeOfSupply).isEqualTo("Karnataka")
        assertThat(stored.placeOfSupplyCode).isEqualTo("29")
        assertThat(stored.buyerStateCode).isEqualTo("29")

        val lines = storedLines(success.invoiceId)
        assertThat(lines[0].igstAmountPaise).isEqualTo(180_000L)
        assertThat(lines[0].lineTotalPaise).isEqualTo(1_180_000L)
    }

    // ------------------------------------------------------------------
    // Odd-paise web vector (tests/invoice-tax.test.mjs, `odd`):
    // rateInclusive 999.99 rupees at 18% intra -> taxable 847.45,
    // cgst 76.27, sgst 76.27, grandTotal 1000, roundOff 0.01 (rupees).
    // Hand (paise): gross=99_999;
    // taxableExact = 99_999*100/118 = 84_744.9152... -> 84_745;
    // taxExact = 15_254.0847..., half = 7_627.0423... -> 7_627 each;
    // lineTotal = 84_745 + 7_627 + 7_627 = 99_999 (= gross here);
    // rawGrand = 99_999 -> grand = 100_000, roundOff = +1.
    // ------------------------------------------------------------------
    @Test
    fun oddPaiseWebVector99999At18Percent(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())

        val success = repository().saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "g-web-odd", amountPaidPaise = 100_000L,
                buyer = buyer(name = ""),
                lines = listOf(line(rateInclusivePaise = 99_999L, gstRatePercent = 18)),
            ),
        ).expectSuccess()

        val stored = storedInvoice(success.invoiceId)
        assertThat(stored.taxableSubtotalPaise).isEqualTo(84_745L)
        assertThat(stored.cgstTotalPaise).isEqualTo(7_627L)
        assertThat(stored.sgstTotalPaise).isEqualTo(7_627L)
        assertThat(stored.igstTotalPaise).isEqualTo(0L)
        assertThat(stored.grandTotalPaise).isEqualTo(100_000L)
        assertThat(stored.roundOffPaise).isEqualTo(1L)

        val lines = storedLines(success.invoiceId)
        assertThat(lines[0].lineTotalPaise).isEqualTo(99_999L)

        assertThat(numberToWordsInr(Money(stored.grandTotalPaise)))
            .isEqualTo("INR One Thousand Only")
    }

    // ------------------------------------------------------------------
    // Odd-paise intra quirk, discriminating case (hand-found):
    // rate 5_959 paise (Rs 59.59) at 18%, qty 1, no discount, intra.
    // gross = 5_959. taxableExact = 5_959*100/118 = 5_050 EXACTLY
    // (5_050 * 118 = 595_900). taxExact = 909. halfExact = 454.5 ->
    // HALF_UP 455 for EACH of CGST/SGST (web: halfTax =
    // round2(totalGst/2); Android LineTax.kt roundToPaise HALF_UP).
    // lineTotal (rounded parts) = 5_050 + 455 + 455 = 5_960, which is
    // round2(gross) + 1 paise (5_959). rawGrand 5_960 -> grand 6_000,
    // roundOff +40.
    // Inter-state contrast on the identical line: igst = 909 exactly,
    // lineTotal = 5_959 = gross (diff 0), rawGrand 5_959 -> grand
    // 6_000, roundOff +41. The 1-paise quirk is intra-only (2 x
    // round(half)) and propagates into rawGrand/roundOff.
    // ------------------------------------------------------------------
    @Test
    fun oddPaiseIntraQuirkLineTotalDiffersFromGrossByOnePaise(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val intra = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "g-quirk-intra", amountPaidPaise = 6_000L,
                buyer = buyer(name = ""),
                lines = listOf(line(rateInclusivePaise = 5_959L, gstRatePercent = 18)),
            ),
        ).expectSuccess()

        val intraLine = storedLines(intra.invoiceId).single()
        assertThat(intraLine.taxableAmountPaise).isEqualTo(5_050L)
        assertThat(intraLine.cgstAmountPaise).isEqualTo(455L)
        assertThat(intraLine.sgstAmountPaise).isEqualTo(455L)
        assertThat(intraLine.igstAmountPaise).isEqualTo(0L)
        assertThat(intraLine.lineTotalPaise).isEqualTo(5_960L)
        assertThat(intraLine.lineTotalPaise - 5_959L).isEqualTo(1L)

        val intraStored = storedInvoice(intra.invoiceId)
        assertThat(intraStored.taxableSubtotalPaise).isEqualTo(5_050L)
        assertThat(intraStored.cgstTotalPaise).isEqualTo(455L)
        assertThat(intraStored.sgstTotalPaise).isEqualTo(455L)
        assertThat(intraStored.grandTotalPaise).isEqualTo(6_000L)
        assertThat(intraStored.roundOffPaise).isEqualTo(40L)

        val inter = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "g-quirk-inter", amountPaidPaise = 6_000L,
                buyer = buyer(name = "Meera Nair", stateName = "Karnataka", stateCode = "29"),
                lines = listOf(line(rateInclusivePaise = 5_959L, gstRatePercent = 18)),
            ),
        ).expectSuccess()

        val interLine = storedLines(inter.invoiceId).single()
        assertThat(interLine.taxableAmountPaise).isEqualTo(5_050L)
        assertThat(interLine.cgstAmountPaise).isEqualTo(0L)
        assertThat(interLine.sgstAmountPaise).isEqualTo(0L)
        assertThat(interLine.igstAmountPaise).isEqualTo(909L)
        assertThat(interLine.lineTotalPaise).isEqualTo(5_959L)

        val interStored = storedInvoice(inter.invoiceId)
        assertThat(interStored.grandTotalPaise).isEqualTo(6_000L)
        assertThat(interStored.roundOffPaise).isEqualTo(41L)
    }

    // ------------------------------------------------------------------
    // Slab matrix on one basket: 0/5/12/18/28, qty 1 each, intra.
    // Every line is built so its taxable amount is exactly
    // 1_000_000 paise (Rs 10,000): 0% -> gross 1_000_000;
    // 5% -> 1_050_000; 12% -> 1_120_000; 18% -> 1_180_000;
    // 28% -> 1_280_000. Tax per line = 0 / 50_000 / 120_000 /
    // 180_000 / 280_000, split evenly intra (half each).
    // Web cross-check: tests/invoice-tax.test.mjs `mixed` uses the
    // four taxed lines above -> taxable 40_000 rupees, cgst 3_150,
    // sgst 3_150, rates [5, 12, 18, 28]; this suite adds the 0% line.
    // Header: taxable 5_000_000; cgst = sgst =
    // 0+25_000+60_000+90_000+140_000 = 315_000; igst 0;
    // rawGrand = grand = 5_630_000; roundOff 0.
    // ------------------------------------------------------------------
    @Test
    fun slabMatrixOneBasketAllFiveSlabsIntra(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())

        val basket = listOf(
            line(description = "Slab 0", rateInclusivePaise = 1_000_000L, gstRatePercent = 0),
            line(description = "Slab 5", rateInclusivePaise = 1_050_000L, gstRatePercent = 5),
            line(description = "Slab 12", rateInclusivePaise = 1_120_000L, gstRatePercent = 12),
            line(description = "Slab 18", rateInclusivePaise = 1_180_000L, gstRatePercent = 18),
            line(description = "Slab 28", rateInclusivePaise = 1_280_000L, gstRatePercent = 28),
        )
        val success = repository().saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "g-slab-matrix", amountPaidPaise = 5_630_000L,
                buyer = buyer(name = ""),
                lines = basket,
            ),
        ).expectSuccess()

        val lines = storedLines(success.invoiceId)
        assertThat(lines.map { it.position }).containsExactly(1, 2, 3, 4, 5).inOrder()
        assertThat(lines.map { it.gstRatePercent }).containsExactly(0, 5, 12, 18, 28).inOrder()
        assertThat(lines.map { it.taxableAmountPaise })
            .containsExactly(1_000_000L, 1_000_000L, 1_000_000L, 1_000_000L, 1_000_000L).inOrder()
        assertThat(lines.map { it.cgstAmountPaise })
            .containsExactly(0L, 25_000L, 60_000L, 90_000L, 140_000L).inOrder()
        assertThat(lines.map { it.sgstAmountPaise })
            .containsExactly(0L, 25_000L, 60_000L, 90_000L, 140_000L).inOrder()
        assertThat(lines.map { it.igstAmountPaise })
            .containsExactly(0L, 0L, 0L, 0L, 0L).inOrder()
        assertThat(lines.map { it.lineTotalPaise })
            .containsExactly(1_000_000L, 1_050_000L, 1_120_000L, 1_180_000L, 1_280_000L).inOrder()

        val stored = storedInvoice(success.invoiceId)
        assertThat(stored.taxableSubtotalPaise).isEqualTo(5_000_000L)
        assertThat(stored.cgstTotalPaise).isEqualTo(315_000L)
        assertThat(stored.sgstTotalPaise).isEqualTo(315_000L)
        assertThat(stored.igstTotalPaise).isEqualTo(0L)
        assertThat(stored.grandTotalPaise).isEqualTo(5_630_000L)
        assertThat(stored.roundOffPaise).isEqualTo(0L)

        assertThat(numberToWordsInr(Money(stored.grandTotalPaise)))
            .isEqualTo("INR Fifty Six Thousand Three Hundred Only")
    }

    // ------------------------------------------------------------------
    // 7.5% line discount = 750 bps. Rate 1_180_000 paise, qty 1, 18%.
    // gross = 1_180_000 * (10000-750)/10000 = 1_180_000 * 0.925
    //       = 1_091_500 exactly.
    // taxableExact = 1_091_500*100/118 = 925_000 (925_000*118 =
    // 109_150_000). taxExact = 166_500, half = 83_250 each.
    // lineTotal = 925_000 + 83_250 + 83_250 = 1_091_500;
    // grand = 1_091_500 (already whole rupees), roundOff = 0.
    // ------------------------------------------------------------------
    @Test
    fun discount750BpsLineDiscount(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())

        val success = repository().saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "g-discount-750", amountPaidPaise = 1_091_500L,
                buyer = buyer(name = ""),
                lines = listOf(
                    line(rateInclusivePaise = 1_180_000L, gstRatePercent = 18, discountBps = 750),
                ),
            ),
        ).expectSuccess()

        val line = storedLines(success.invoiceId).single()
        assertThat(line.discountBps).isEqualTo(750)
        assertThat(line.taxableAmountPaise).isEqualTo(925_000L)
        assertThat(line.cgstAmountPaise).isEqualTo(83_250L)
        assertThat(line.sgstAmountPaise).isEqualTo(83_250L)
        assertThat(line.igstAmountPaise).isEqualTo(0L)
        assertThat(line.lineTotalPaise).isEqualTo(1_091_500L)

        val stored = storedInvoice(success.invoiceId)
        assertThat(stored.taxableSubtotalPaise).isEqualTo(925_000L)
        assertThat(stored.cgstTotalPaise).isEqualTo(83_250L)
        assertThat(stored.sgstTotalPaise).isEqualTo(83_250L)
        assertThat(stored.grandTotalPaise).isEqualTo(1_091_500L)
        assertThat(stored.roundOffPaise).isEqualTo(0L)
    }

    // ------------------------------------------------------------------
    // Round-off +50 edge. 0% line, rate 10_050 paise (Rs 100.50):
    // taxable = lineTotal = rawGrand = 10_050. Grand rounds HALF_UP
    // to a whole rupee: Rs 100.50 -> Rs 101 = 10_100 (Android
    // Money.roundToRupee; web sumProcessedTax uses Math.round).
    // roundOff = 10_100 - 10_050 = +50, the maximum positive value
    // the engine can emit (the |round_off| <= 51 paise bound in
    // InvoiceTotals is the RPC validation tolerance, not an output).
    // ------------------------------------------------------------------
    @Test
    fun roundOffPlus50Edge(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())

        val success = repository().saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "g-roundoff-plus50", amountPaidPaise = 10_100L,
                buyer = buyer(name = ""),
                lines = listOf(line(rateInclusivePaise = 10_050L, gstRatePercent = 0)),
            ),
        ).expectSuccess()

        val stored = storedInvoice(success.invoiceId)
        assertThat(stored.taxableSubtotalPaise).isEqualTo(10_050L)
        assertThat(stored.grandTotalPaise).isEqualTo(10_100L)
        assertThat(stored.roundOffPaise).isEqualTo(50L)
        assertThat(storedLines(success.invoiceId).single().lineTotalPaise).isEqualTo(10_050L)
    }

    // ------------------------------------------------------------------
    // Round-off negative edge. 0% line, rate 10_049 paise (Rs 100.49):
    // rawGrand = 10_049 -> grand 10_000, roundOff = -49.
    // A -50 round-off is UNATTAINABLE under HALF_UP whole-rupee
    // rounding: an exact .50 remainder rounds UP (+50 case above),
    // so the attainable range is [-49, +50] paise. -49 is pinned as
    // the maximum negative magnitude; |roundOff| <= 51 still holds.
    // ------------------------------------------------------------------
    @Test
    fun roundOffMinus49IsMaximumNegativeMagnitude(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())

        val success = repository().saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "g-roundoff-minus49", amountPaidPaise = 10_000L,
                buyer = buyer(name = ""),
                lines = listOf(line(rateInclusivePaise = 10_049L, gstRatePercent = 0)),
            ),
        ).expectSuccess()

        val stored = storedInvoice(success.invoiceId)
        assertThat(stored.taxableSubtotalPaise).isEqualTo(10_049L)
        assertThat(stored.grandTotalPaise).isEqualTo(10_000L)
        assertThat(stored.roundOffPaise).isEqualTo(-49L)
        assertThat(stored.roundOffPaise in -51L..51L).isTrue()
        assertThat(storedLines(success.invoiceId).single().lineTotalPaise).isEqualTo(10_049L)
    }

    // ------------------------------------------------------------------
    // Numbering across dates (spec sections 8/9 step 6): the auto
    // sequence is keyed (company, prefix, yyyymmdd(invoice_date)) -
    // the date segment comes from the strictly parsed saved invoice
    // date, so each date has its own counter and revisiting a date
    // resumes its sequence. Simple Rs 100.00 at 0% lines throughout.
    // ------------------------------------------------------------------
    @Test
    fun numberingSequenceKeyedByInvoiceDateSegment(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        suspend fun autoSave(key: String, date: String): InvoiceResult.Success {
            return repository.saveInvoice(
                SEED_ID, Role.ADMIN,
                saveInput(
                    key = key, date = date, amountPaidPaise = 10_000L,
                    buyer = buyer(name = ""),
                    lines = listOf(line(rateInclusivePaise = 10_000L, gstRatePercent = 0)),
                ),
            ).expectSuccess()
        }

        val issued = listOf(
            autoSave("g-num-1", "2026-01-15").invoiceNo,
            autoSave("g-num-2", "2026-01-15").invoiceNo,
            autoSave("g-num-3", "2026-01-16").invoiceNo,
            autoSave("g-num-4", "2025-12-31").invoiceNo,
            autoSave("g-num-5", "2026-01-15").invoiceNo,
        )
        assertThat(issued).containsExactly(
            "INV/20260115/001",
            "INV/20260115/002",
            "INV/20260116/001",
            "INV/20251231/001",
            "INV/20260115/003",
        ).inOrder()

        val resumed = autoSave("g-num-6", "2026-01-15")
        assertThat(resumed.invoiceNo).isEqualTo("INV/20260115/004")
        val stored = storedInvoice(resumed.invoiceId)
        assertThat(stored.invoiceNo).isEqualTo("INV/20260115/004")
        assertThat(stored.invoiceDate).isEqualTo("2026-01-15")
        assertThat(countRows("invoices")).isEqualTo(6)
    }

    // ------------------------------------------------------------------
    // Fingerprint MATCH on a party-resolution-only change: spec
    // section 8 excludes party_id from the fingerprint (mirroring web
    // mig 00043), and the repository fingerprint payload has no
    // selected-party input at all. First save is a walk-in with no
    // selected party; the retry selects a live customer and must
    // still MATCH the stored invoice (no second row, stored party
    // link unchanged).
    // ------------------------------------------------------------------
    @Test
    fun fingerprintPartyResolutionOnlyChangeMatches(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        db.partyDao().insert(party(id = "cust-x", name = "Someone Else"))
        val repository = repository()

        val firstInput = saveInput(
            key = "g-fp-party", amountPaidPaise = 10_000L,
            buyer = buyer(name = ""),
            lines = listOf(line(rateInclusivePaise = 10_000L, gstRatePercent = 0)),
        )
        val first = repository.saveInvoice(SEED_ID, Role.ADMIN, firstInput).expectSuccess()
        assertThat(first.duplicate).isFalse()

        val retry = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            firstInput.copy(selectedPartyId = "cust-x"),
        ).expectSuccess()

        assertThat(retry.duplicate).isTrue()
        assertThat(retry.invoiceId).isEqualTo(first.invoiceId)
        assertThat(retry.invoiceNo).isEqualTo(first.invoiceNo)
        assertThat(countRows("invoices")).isEqualTo(1)
        assertThat(storedInvoice(first.invoiceId).partyId).isNull()
    }

    // ------------------------------------------------------------------
    // Fingerprint CONFLICT on an amount change: amount_paid_paise is
    // part of the fingerprint payload, so the same idempotency key
    // with a different amount paid diverges -> CONFLICT, no writes.
    // ------------------------------------------------------------------
    @Test
    fun fingerprintAmountChangeConflicts(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val firstInput = saveInput(
            key = "g-fp-amount", amountPaidPaise = 10_000L,
            buyer = buyer(name = "Jiban Das"),
            lines = listOf(line(rateInclusivePaise = 10_000L, gstRatePercent = 0)),
        )
        repository.saveInvoice(SEED_ID, Role.ADMIN, firstInput).expectSuccess()
        val outboxBefore = db.syncOutboxDao().pending(limit = 50).size

        val error = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            firstInput.copy(amountPaidPaise = 5_000L),
        ).expectError(InvoiceErrorCode.CONFLICT)
        assertThat(error.message)
            .isEqualTo("An invoice with this idempotency key already exists with different details.")

        assertThat(countRows("invoices")).isEqualTo(1)
        assertThat(countRows("parties")).isEqualTo(1)
        assertThat(db.syncOutboxDao().pending(limit = 50)).hasSize(outboxBefore)
    }

    // ------------------------------------------------------------------
    // Fingerprint serial-REORDER conflict (brief amendment): the
    // fingerprint payload lists the normalized serials in prepared
    // (input) order - buildFingerprintPayload iterates prep.serials
    // as-is, with no sorting - so reordering the same serials changes
    // the fingerprint -> CONFLICT. An exact retry still MATCHES.
    // Line: qty 2 x Rs 100.00 at 0% -> gross/grand 20_000 paise.
    // ------------------------------------------------------------------
    @Test
    fun fingerprintSerialReorderConflictsAndExactRetryMatches(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        fun serialInput(serials: List<String>) = saveInput(
            key = "g-fp-serial", amountPaidPaise = 20_000L,
            buyer = buyer(name = ""),
            lines = listOf(
                line(quantity = 2, rateInclusivePaise = 10_000L, gstRatePercent = 0, serials = serials),
            ),
        )

        val first = repository.saveInvoice(
            SEED_ID, Role.ADMIN, serialInput(listOf("SN-A", "SN-B")),
        ).expectSuccess()

        val storedSerials = db.invoiceSerialDao().listForInvoice(SEED_ID, first.invoiceId)
        assertThat(storedSerials.map { it.serialNormalized })
            .containsExactly("SN-A", "SN-B").inOrder()
        assertThat(storedLines(first.invoiceId).single().serialNo).isEqualTo("SN-A, SN-B")

        val reordered = repository.saveInvoice(
            SEED_ID, Role.ADMIN, serialInput(listOf("SN-B", "SN-A")),
        ).expectError(InvoiceErrorCode.CONFLICT)
        assertThat(reordered.code).isEqualTo(InvoiceErrorCode.CONFLICT)
        assertThat(countRows("invoices")).isEqualTo(1)

        val exactRetry = repository.saveInvoice(
            SEED_ID, Role.ADMIN, serialInput(listOf("SN-A", "SN-B")),
        ).expectSuccess()
        assertThat(exactRetry.duplicate).isTrue()
        assertThat(exactRetry.invoiceId).isEqualTo(first.invoiceId)
        assertThat(countRows("invoices")).isEqualTo(1)
    }

    // ------------------------------------------------------------------
    // B2C buyer -> intra by seller state. Core GstContext: a blank
    // buyer GSTIN and the literal "B2C" scheme label both count as an
    // absent GSTIN, and with no buyer/place state the supply state
    // falls back to the seller (West Bengal 19 in the seed) -> INTRA.
    // Hand (both saves): the Rs 11,800-at-18% line from case 1, so
    // cgst = sgst = 90_000, igst = 0. Stored buyer state/place fall
    // back to the seller snapshot values in the repository.
    // ------------------------------------------------------------------
    @Test
    fun b2cBuyerNoGstinIntraBySellerState(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()
        val b2cLine = line(rateInclusivePaise = 1_180_000L, gstRatePercent = 18)

        // (a) Named buyer, blank GSTIN, no buyer state at all.
        val blankGstin = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "g-b2c-blank", amountPaidPaise = 1_180_000L,
                buyer = buyer(name = "Consumer Buyer", gstin = ""),
                lines = listOf(b2cLine),
            ),
        ).expectSuccess()
        val blankStored = storedInvoice(blankGstin.invoiceId)
        assertThat(blankStored.cgstTotalPaise).isEqualTo(90_000L)
        assertThat(blankStored.sgstTotalPaise).isEqualTo(90_000L)
        assertThat(blankStored.igstTotalPaise).isEqualTo(0L)
        assertThat(blankStored.buyerState).isEqualTo("West Bengal")
        assertThat(blankStored.buyerStateCode).isEqualTo("19")
        assertThat(blankStored.placeOfSupply).isEqualTo("West Bengal")
        assertThat(blankStored.placeOfSupplyCode).isEqualTo("19")

        // (b) Walk-in buyer carrying the literal "B2C" GSTIN label.
        val b2cLabel = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "g-b2c-label", amountPaidPaise = 1_180_000L,
                buyer = buyer(name = "", gstin = "B2C"),
                lines = listOf(b2cLine),
            ),
        ).expectSuccess()
        val labelStored = storedInvoice(b2cLabel.invoiceId)
        assertThat(labelStored.cgstTotalPaise).isEqualTo(90_000L)
        assertThat(labelStored.sgstTotalPaise).isEqualTo(90_000L)
        assertThat(labelStored.igstTotalPaise).isEqualTo(0L)
        assertThat(labelStored.buyerGstin).isEqualTo("B2C")
        assertThat(labelStored.buyerStateCode).isEqualTo("19")
        assertThat(labelStored.placeOfSupplyCode).isEqualTo("19")
    }

    // ------------------------------------------------------------------
    // Unresolved non-B2C GSTIN as the SOLE state source -> blocked.
    // Core: buyerGstinBlocksSave is true when the GSTIN is present
    // and unresolved and neither buyer nor place-of-supply state
    // resolves independently (cf. GstContextTest: seller 18 +
    // buyerGstin "not-a-gstin" -> BLOCKED). The repository maps
    // BLOCKED to a VALIDATION error before any write.
    // Contrast: the same malformed GSTIN with an independently
    // resolved buyer state (West Bengal 19) does NOT block and the
    // sale is intra-state.
    // ------------------------------------------------------------------
    @Test
    fun unresolvedNonB2cGstinAsSoleStateSourceBlocked(): Unit = runBlocking {
        db.companyDao().insert(seedCompany())
        val repository = repository()

        val blocked = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "g-gstin-blocked", amountPaidPaise = 10_000L,
                buyer = buyer(name = "Jiban Das", gstin = "not-a-gstin"),
                lines = listOf(line(rateInclusivePaise = 10_000L, gstRatePercent = 0)),
            ),
        ).expectError(InvoiceErrorCode.VALIDATION)
        assertThat(blocked.message).isEqualTo("Buyer state is invalid.")
        assertThat(countRows("invoices")).isEqualTo(0)
        assertThat(countRows("parties")).isEqualTo(0)
        assertThat(db.syncOutboxDao().pending(limit = 10)).isEmpty()

        val contrast = repository.saveInvoice(
            SEED_ID, Role.ADMIN,
            saveInput(
                key = "g-gstin-contrast", amountPaidPaise = 1_180_000L,
                buyer = buyer(
                    name = "", gstin = "not-a-gstin",
                    stateName = "West Bengal", stateCode = "19",
                ),
                lines = listOf(line(rateInclusivePaise = 1_180_000L, gstRatePercent = 18)),
            ),
        ).expectSuccess()

        val stored = storedInvoice(contrast.invoiceId)
        assertThat(stored.cgstTotalPaise).isEqualTo(90_000L)
        assertThat(stored.sgstTotalPaise).isEqualTo(90_000L)
        assertThat(stored.igstTotalPaise).isEqualTo(0L)
        assertThat(countRows("invoices")).isEqualTo(1)
    }

    // ------------------------------------------------------------------
    // Scaffolding (copied from InvoiceRepositoryTest, trimmed to the
    // golden-suite needs: manual untracked lines, no catalog seed).
    // ------------------------------------------------------------------

    private fun InvoiceResult.expectSuccess(): InvoiceResult.Success {
        assertThat(this).isInstanceOf(InvoiceResult.Success::class.java)
        return this as InvoiceResult.Success
    }

    private fun InvoiceResult.expectError(code: InvoiceErrorCode): InvoiceResult.Error {
        assertThat(this).isInstanceOf(InvoiceResult.Error::class.java)
        val error = this as InvoiceResult.Error
        assertThat(error.code).isEqualTo(code)
        return error
    }

    private suspend fun storedInvoice(invoiceId: String) =
        db.invoiceDao().getById(SEED_ID, invoiceId)!!

    private suspend fun storedLines(invoiceId: String) =
        db.invoiceLineDao().listForInvoice(SEED_ID, invoiceId)

    private fun repository(): InvoiceRepository = InvoiceRepository(
        transactionRunner = TransactionRunner(dbProvider),
        invoiceDao = db.invoiceDao(),
        invoiceLineDao = db.invoiceLineDao(),
        invoiceSerialDao = db.invoiceSerialDao(),
        invoiceDraftDao = db.invoiceDraftDao(),
        partyDao = db.partyDao(),
        outboxWriter = OutboxWriter({ db.syncOutboxDao() }, clock),
        clock = clock,
        permissionAllows = RolePermissions::allows,
    )

    private fun buyer(
        name: String,
        phone: String = "",
        address: String = "",
        gstin: String = "",
        stateName: String = "",
        stateCode: String = "",
        placeOfSupplyName: String = "",
        placeOfSupplyCode: String = "",
    ): InvoiceBuyerInput = InvoiceBuyerInput(
        name = name, phone = phone, address = address, gstin = gstin,
        stateName = stateName, stateCode = stateCode,
        placeOfSupplyName = placeOfSupplyName, placeOfSupplyCode = placeOfSupplyCode,
    )

    private fun line(
        description: String = "Widget",
        quantity: Int = 1,
        rateInclusivePaise: Long = 10_000L,
        gstRatePercent: Int = 0,
        discountBps: Int = 0,
        serials: List<String> = emptyList(),
    ): InvoiceLineInput = InvoiceLineInput(
        itemId = null, description = description, modelNo = null, hsnSac = "8528",
        quantity = quantity, unit = "Nos", rateInclusivePaise = rateInclusivePaise,
        gstRatePercent = gstRatePercent, discountBps = discountBps, serials = serials,
        isStockTracked = false, isService = false, serviceNote = null,
    )

    private fun saveInput(
        key: String = "key-1",
        date: String = "2026-01-15",
        amountPaidPaise: Long,
        buyer: InvoiceBuyerInput,
        selectedPartyId: String? = null,
        lines: List<InvoiceLineInput>,
    ): InvoiceSaveInput = InvoiceSaveInput(
        draftId = null, idempotencyKey = key, invoiceDateIso = date,
        manualInvoiceNo = null, paymentTerms = "Cash / UPI",
        amountPaidPaise = amountPaidPaise, buyer = buyer,
        selectedPartyId = selectedPartyId, lines = lines,
    )

    private fun seedCompany(): CompanyEntity = CompanyEntity(
        id = SEED_ID,
        name = "Seed Traders",
        gstin = "19AAAAA0000A1Z5",
        phone = "9000000000",
        email = null,
        addressLine1 = "1 MG Road",
        addressLine2 = null,
        city = "Kolkata",
        state = "West Bengal",
        stateCode = "19",
        pincode = "700001",
        invoicePrefix = "INV",
        bankName = "HDFC Bank",
        bankAccountHolder = "Seed Traders",
        bankAccountNumber = "123456789",
        bankBranch = "Park Street",
        bankIfsc = "HDFC0000001",
        shopType = "grocery",
        onboardingCompletedAt = 555L,
        cloudCompanyId = null,
        createdAt = 1L,
        updatedAt = 1L,
        rowVersion = 1L,
        deletedAt = null,
    )

    private fun party(id: String, name: String): PartyEntity = PartyEntity(
        id = id, companyId = SEED_ID, name = name,
        nameKey = name.trim().lowercase(),
        partyType = "customer", parentGroup = "Sundry Debtors", balanceType = "Dr",
        phone = null, phoneNormalized = null,
        email = null, address = null, city = null, state = null, stateCode = null, gstin = null,
        openingBalancePaise = 0L, openingBalanceDate = null, openingBalanceNote = null,
        currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
        paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )

    private fun countRows(table: String): Int {
        db.query("SELECT COUNT(*) FROM " + table, null).use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            return cursor.getInt(0)
        }
    }

    private class TestClock(var now: Long) : Clock {
        override fun nowMillis(): Long = now
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val SEED_ID = "seed-company"
    }
}