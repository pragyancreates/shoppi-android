# Release verification

## QA01 · ticket 40 · streaming catalog CSV

2026-12-23. Base `ae466681326b84b9433aa5acfca050691c922fc0`; web
`d722949cc40852b50b463e843f49600ef3fd2cfd` (`CSVImportSheet.tsx`).
Android scans logical records twice to preserve row count and manual remapping
from one bounded byte snapshot. Preview retains mapped validation results and
the snapshot, no raw row table. It still displays 20 rows and numbers valid
imports sequentially. No appearance or motion changes.

Hosted Ubuntu 24.04, Temurin 21, catalog debug JVM test `fiveMiBClassPreviewHeap`:
20,000 rows, 5,200,022 UTF-8 bytes including a 250-character ignored column.
One post-GC used-heap delta per revision, fixture allocated before sampling:

- [Baseline](https://github.com/pragyancreates/shoppi-android/actions/runs/51238746941)
  `728493a2f7b6b2e26aaf5cdf39eb48499e888522`: 18,090,984 bytes. Measurement
  passed; full run failed as expected on the missing `CsvEngine.rows` API.
- [Streaming](https://github.com/pragyancreates/shoppi-android/actions/runs/51239883346)
  `d082ed969e673a66f0d0bdf9e90b4cddcf47ec28`: 15,742,616 bytes (13% lower).
  Full JVM suite passed, including limit ±1, cancellation between reads,
  multiline records, remapping, duplicate SKUs, preview cap, ordered progress,
  reason numbering and writer compatibility. See `CSV_HEAP` in CSV measurement logs.
- [Merged master](https://github.com/pragyancreates/shoppi-android/actions/runs/51241238967)
  `e5763092cef79f6f37a33afe184fcd95b4488051`: full JVM suite passed after
  removal of temporary workflow steps.

Samsung J810G `5db0e007`, API 29, fresh hosted streaming revision catalog
debug instrumentation APK SHA-256 `717C2E264D414F91ABF312CFB633BAFCC65A7EAEA9F2EC6EC479E51FE2943941`.
AndroidJUnitRunner `CatalogCsvTest` and `CatalogCsvImportProgressTest`:
`OK (5 tests)` serially, covering repository imports, invalid rows, export,
round trip and progress. No picker or rotation run. JVM figures are diagnostic;
GC timing, peak heap, Android heap and frame times were not measured.
Memory still scales with validated row count and largest logical record.

## QA04 · ticket 35 · physical document baseline

Measured 2026-12-22. Use [the archived set](qa04/) for tickets 36/37.
Production base `f49570cfe2bf54ea438da3d094370b5d8ef8fc68`; test harness
`0e293d8a4467387a746adf999d2d5afe56683809`; raw capture commit
`b631a1ce0a6d0ca218628d55ed48cf011b86c9ed`. Web HEAD
`d722949cc40852b50b463e843f49600ef3fd2cfd` (reference only).
No product logic, preview, appearance or motion changes.

Samsung SM-J810G `5db0e007`, API 29, font scale 1.1, fresh debug installs,
default compilation, Asia/Kolkata fixture timezone. One direct AndroidJUnitRunner
run of `com.shoppi.app.documents.DocumentRasterTest`, exit 0,
[OK (1 test)](qa04/device.log), runner idle afterward.
[Hosted APKs](https://github.com/pragyancreates/shoppi-android/actions/runs/51132173884/attempts/2)
passed on retry after Kotlin plugin resolution failed.
[JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/51132562495)
passed on the harness SHA.

SHA-256:

- app `da3c403132295241baf41ea4e2c24c069f862837eb41ad41c6302fdd30c925e7`
- androidTest `7ad448f39fc1c89dc0cebaced4f9ccb1426588a075d088ae9c594af305739062`

Each pair below is fixture 0 (small) / 1 (long and crossing page boundaries).
Totals are INR read from the generated PDFs. PNG suffixes start at page 1.

| Prefix | Pages | Totals | Stress case |
|---|---|---|---|
| invoice | 1 / 5 | 9,439.50 / 94,399.50 | 30 multiline rows, long address |
| receipt | 1 / 2 | 1,000.00 / 340.00 | 34 allocations, long customer, blank contact fields |
| statement | 1 / 3 | 1,250.00 / 54,700.00 | opening only / 60 invoices including 64-character number |
| purchase | 1 / 2 | 118.00 / 1,00,04,602.00 | 40 rows, long SKU and names |
| daybook | 1 / 2 | debit 1,180.00 / 1,00,09,922.50; credit 0.00 / 19,005.00 | 44 vouchers, long particulars |

Android PdfRenderer display mode, white background, two pixels per point.
Receipt 420 × 595 pt; others 595 × 842 pt.
[Hosted extraction](https://github.com/pragyancreates/shoppi-android/actions/runs/51134389793)
verified dimensions, text presence and nonblank raster coverage. [Bounds](qa04/bounds/)
contain Poppler word boxes in points from top left and SHA256SUMS for the
original PDFs and PNGs. Some currency glyphs extract as `?`; use PNGs for glyph
appearance. Compare new captures separately against the pinned images, page
sequence, totals and boxes. Preserve these originals even for known defects.
PDF metadata may vary across captures.

This records current output on one phone. It does not certify clipping-free
layout, preview parity, print spooler behavior or performance. No timing,
memory or frame comparison. Robolectric intercepted requests and closed-document
errors contribute no evidence to this set.

## QA02 · Ticket 39 · CSV exports · 2026-12-23

Android `2b175e0468ed71d11ecaed8f29f214ae70734f73` → `cac4de9106da5e6b24dd9213036ac70971bff2e9`;
web `d722949cc40852b50b463e843f49600ef3fd2cfd` (`src/lib/csv.ts`).
Catalog and Suppliers retain their BOM; Analytics and Daybook omit it.
Suppliers still exports the unfiltered list. Daybook captures the query used
for its filename. No styling or motion changes.

Android stages UTF-8 rows on IO in private cache before SAF, trading temporary
disk space and a second copy for a stable snapshot. Only the UUID survives in
saved state. Cancellation, write failure and success remove the file; the next
export prunes abandoned snapshots older than one day. Eviction requires retry.
The source queries still return domain lists. A killed process during copying
or a failing provider can leave a partial destination. No automatic replay.

- [Hosted JVM, 092b2cd](https://github.com/pragyancreates/shoppi-android/actions/runs/51139905655)
  and [final branch JVM, cac4de9](https://github.com/pragyancreates/shoppi-android/actions/runs/51142292958):
  passed. Byte comparisons cover columns, BOM, quotes, Unicode, formulas, line
  breaks and paise. Saved-state reconstruction, duplicate attempts, cancellation,
  cache loss, injected ENOSPC and retry are model tests.
- [Debug APKs, f0869582275db1054cf3c3c15438ee91eacb154f](https://github.com/pragyancreates/shoppi-android/actions/runs/51140192831):
  fresh install on Samsung J810G `5db0e007`, API 29. App SHA-256
  `2992019B590EB30F61EE7155173C340584A6DDF48BFCF04997A30AA874588679`,
  test `9FD6250527AF4009ADBEF189E4772A685A73877E5FE9735AABF81A0D45BF7D7F`.
  `CsvExportRecreationTest` passed 1/1, 100,000 synthetic rows, activity
  recreation, one launch and exact output. Log: `%TEMP%/opencode/qa02-51140192831/rotation.txt`.
  This used a test registry and file URI, before the final Analytics guard.
  No live provider, OS process kill, physical disk exhaustion, frame, SQL,
  heap or GC measurements. No performance claim.
