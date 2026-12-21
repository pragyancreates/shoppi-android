# Validation-branch checks (dashboard coalesce, PO, invoice paging, customer summary, autocomplete)

> **Historical archive — not execution guidance.** Verbatim extraction; source
> line numbers are historical archive coordinates, not an execution order.
> Step labels ("Step N", "above"/"below") are historical labels resolved in
> [audit-traceability.md](../Guidelines/audit-traceability.md); quote numbers with
> the conditions and caveats in [historical-results.md](../Guidelines/historical-results.md).
> [Index](README.md).
>
> **Outdated results:** validation only — no device run, no adoption, no gate
> closure. `bb21b29` integrated only PO refresh ordering and single-pass
> adjustment detection; invoice paging and legacy search were never integrated.

Dated update — isolated validation/dashboard-coalesce-5944018, failed
then JVM-only fix success, not integrated (2026-12-20, later than the
updates above, retained): isolated validation branch
`validation/dashboard-coalesce-5944018` at SHA
`733ff40a90a382d01eab1af026aa422193e7bfd4` — run **50594020325
failed** on an unsupported Truth assertion at
`DashboardViewModelTest.kt:1369`, with **zero Dashboard tests**
recorded. Then a one-line, unordered `containsExactly`, **test-only**
fix at `f1b90a30cedca88e134328db8b5fd23619ea7a32` —
[run 50594794825](https://github.com/pragyancreates/shoppi-android/actions/runs/50594794825)
**success, JVM 7m23s**, Dashboard compile+test tasks executed.
Static source count is **39 `@Test` including 15 new**, but there is
**no per-class XML on success, so no confirmed individual count** —
do not quote 39 (or 15) as executed/passed. Screenshots,
benchmark-apks and lint were **skipped** in that success, so it is
not a full CI gate. **No integration** of this validation branch is
recorded, and **matched latency/frames are still required** — this
evidence credits no dashboard latency/frame claim and satisfies no
Step 2/6/8 set.

Dated update — PO patch and invoice v5 isolated checks; migration
withheld, no adoption, no accepted performance improvement
(2026-12-20, later than the updates above, retained): **PO patch
5EED202E** — verified XML inspected offline here: **44 green
(0 failures)** with the patch, and on revert exactly **5 red**
(44 tests, 5 failures). Web parity reference: `NeedsAttention.tsx` /
`usePurchaseOrders.ts`. **Invoice v5 isolated 15727299:** JVM XML
**17 + 11 tests passed**; androidTest **compiled only** (compile
task success, not run). **SQL oracle: 2,352 checks reported as
simulation only** (not a device or database measurement).
**Unresolved:** overlapping/missing invoice IDs on a balanced
reorder remain open. **Migration withheld / no adoption:** an outer
SQLite `OR ABORT` can override a trigger's `INSERT OR IGNORE`, so
the migration is not adopted. **No accepted performance improvement**
is claimed from any of this (no matched latency/frames) and no
step or gate is credited.

Dated update — private Dashboard PO JVM success; invoice-paging
validation fix, device not run (2026-12-20, later than the updates
above, retained; recorded as supplied, no CI/phone/build action for
this update): **Private Dashboard PO** at
`0f2967d86cae6b62fde4a055dfa2ce892916aefb` —
[run 50609897809](https://github.com/pragyancreates/shoppi-android/actions/runs/50609897809)
**JVM success** (no per-class counts claimed here). Web parity
reference retained: `NeedsAttention.tsx` / `usePurchaseOrders.ts`.
**Invoice paging** on `validation/invoice-paging-5944018`: source
`4b50a4c6b5d2d59a7e06b1da7efba2cf1e72fa9f` plus validation-only
workflow `05233890e6552623a3cc6aeb899885d0a0890e0e` **failed**
(run 50610636599, wrong exact-end test); test-only fix
`0b666a2a9a34baad61db680d3740a7d1401c558a` —
[run 50611684545](https://github.com/pragyancreates/shoppi-android/actions/runs/50611684545)
**JVM and `:core:data` Android test compilation succeeded, device
not run**. Recorded design points: **immutable page token**, **actual
Pager simulated recovery**, **no migration**. Web parity references:
`useInvoices.ts` / `invoice-list-rows.ts` / `app.invoices.tsx`.
**Pending proof (not evidenced):** encrypted-DB behaviour, rollback,
overhead, and sync. **No adoption and no gate closure** from either
item; no Step 8/9 element or performance improvement is credited.

Dated update — customer-summary validation, JVM success, no phone
runs (2026-12-20, later than the updates above, retained; recorded
as supplied, no CI/phone/build action for this update):
`validation/customer-summary-0b666a2` at
`e7e47eb8d115faa40f5e9a67741310147a1ba8bd` (parent `0b666a2`) —
[run 50613896778](https://github.com/pragyancreates/shoppi-android/actions/runs/50613896778)
**JVM success** plus `:core:data:compileDebugAndroidTestKotlin`;
**no phone runs**. Recorded shape: **4N financial reads → 3 grouped
reads + a separate list per recalculation**; **static snapshots
only**. **Pending (not evidenced):** query-count proof and encrypted
agreement. Web divergences recorded against migrations **00030**
and **00056** and **`app.customers.tsx`**. Validation-branch evidence
only — **no adoption, no gate closure**, and no Step 10 element or
performance improvement is credited.

Dated update — invoice-autocomplete validation: initial failure,
corrected JVM pass, Android tests compiled not executed
(2026-12-20, later than the updates above, retained; recorded as
supplied, no CI/phone/build action for this update):
`validation/invoice-autocomplete-e7e47eb8` initial CI
**50615576625 failed** (missing `override`); corrected
`8a7b9143a354946e30518d1a82a15873ff8206a8` —
[run 50616047306](https://github.com/pragyancreates/shoppi-android/actions/runs/50616047306)
**JVM passed**, and `:core:data` plus `feature:invoices` Android
tests **compiled, not executed**. Recorded by inspection: a
**seven-field fresh suggestion path with one list query per search**,
a **latest-generation guard**, and **no debounce**, per web
`CreateInvoiceDialog.tsx` / `useCustomers.ts`; the directory path is
separate. Validation-branch evidence only — **no adoption, no gate
closure**, and no Step 9/11 element or performance improvement is
credited.

Dated update — corrected Android-test suite direct transcript 44/44
after freeze timeout and wrong exact-end premise; no XML, no gate
closure (2026-12-20;
[device.md](../../audit/performance-2026-12-20/device.md) addendum 13,
later than the update above, retained): isolated corrected commit
`8a7b9143a354946e30518d1a82a15873ff8206a8` with test blob
`6bbe87a8ae096f2a807aa92e83ac0926ef0261c3`; test APK
`d149dd37…2893`; direct transcript
`8378afec153c8f0b28264b01988614b6130357472627115f6227fe7d67c58e6a`
(verified offline here) — **OK (44 tests), Time: 42.875 s, no XML
relied upon**. Sequence stands: initial **freeze timeout
incomplete** at the 240 s bound (exemption then restored; transcripts
remain settings-free), then **43/44 on the wrong exact-end premise**,
then the corrected 44/44 above. Per-class counts: **11/4/19/10**
(`InvoiceListTokenTest` / `ProductionMergeWriterTokenTxTest` /
`InvoiceDeleteAndReadsTest` / `PartyInvoiceDebtTest`). Precise
in-memory counts (**#37 only**, party-only at 10 and 2,000 parties):
**blank lookup 1 SELECT vs directory refresh 4 SELECTs**, identical
at both scales. Correction by independent review: SQLCipher
differential/rollback for the specific scenarios is **not pending**
— #35 (`PartyInvoiceDebtTest.kt:92–105,924–933`) and #12–15
(`ProductionMergeWriterTokenTxTest.kt:57–70`) route via
`AppDatabaseProvider` → `ShoppiDatabaseFactory.kt:425–431` to a
SQLCipher file DB and passed, **including injected rollback and
suspended same-transaction cases**; only #37 uses a separate
in-memory DB. Broader gates retained: **no gate closure** and no
Step 9/10 element or performance improvement is credited.

