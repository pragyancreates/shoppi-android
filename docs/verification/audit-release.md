# Release verification

## QA03 · ticket 38 · printing and shared documents

2026-12-23. Android `c1080cf` → `f6b7bd8aab766ff50b1139406094f21992da3e00`;
web `2533a26c11167bf1182f448e7d65c46a3e982e55` (read-only
`CustomerStatementDialog.tsx` and `PrintBarcodeLabel.tsx`). Preserve the
customer-facing filename, label dimensions, page renderers, UI and motion.
Android's Print Framework supplies page ranges at write time, so each write
stages its selection on IO before opening the PDF for streaming. This avoids
re-parsing or rasterizing an all-pages PDF. The descriptor closes before
completion. Cancellation checks run between pages and 4 KiB chunks; native
PDF serialization can still finish before cancellation takes effect.

Each FileProvider grant has a unique directory. On the next export of the
same document type, remove up to 16 snapshot directories older than one day.
Cache eviction can shorten availability; no background timer guarantees
deletion at 24 hours. Print staging files are removed in `finally` during
normal execution; process death can leave cache entries.

Hosted [debug APK build](https://github.com/pragyancreates/shoppi-android/actions/runs/51285935297)
passed. Correctness checks only; no latency, heap, frame or hardware printer
claims. Device logs and artifacts are local under `.scratch/38/`.

Samsung SM-J810G (`5db0e007`), API 29, 720×1480, 280 dpi, font scale
1.1, fresh debug install with default compilation. SHA-256:

- App `49B11CDAF9439F1291AE509B6F187FCB20939B7B0723FC41E055F90F538E62DE`
- Instrumentation `2E0FD6B2FDE0DD734D4C623CB006237FED1E88E5957B69EF3135A3A7944C7666`

Serial `DocumentIsolationTest` checks passed: concurrent same-name statement
payloads read after both writes through distinct FileProvider URIs, 1/3/100
output pages from single/sparse/all selections, cancellation after pipe
output began, and a read-only destination failure. Each worker completion
checked a closed descriptor and one result. These use synthetic customer
markers and barcode labels. Samsung Save as PDF exported 1 and 100 pages
verified with `PdfRenderer`. First one-page verification failed on an empty
test copy; repeated after matching source and copy SHA-256. My Files also
left empty placeholders reusing the Downloads name; saving to internal
storage succeeded. Saved hashes:

- 1: `d8454b472ee8c874186783c02fd6b10a07b05bd4d6de06544daae8c87ea5b4b5`
- 100: `331033b5271763395866a8eb2aa473aea5e6446041f9e4516db2a7bd96c80446`
- Pages 1 and 3 selected in the system UI (`selection.xml`), 2 pages
  reopened: `fc9ee3ab9a597e1824c59e3e64f629f2b2d6e816f2364c268fc794fa0c3d2aa8`

The new duplicate-name assertion failed on the original statement helper
at [`48c3b54`](https://github.com/pragyancreates/shoppi-android/actions/runs/51285120985)
on the Samsung. The [branch JVM suite](https://github.com/pragyancreates/shoppi-android/actions/runs/51287004987)
passed on `f6b7bd8`. Both statement action and print adapter suites passed
on the Samsung (12 tests including the regression). Ledger test APK SHA-256:
`19C96FE8874AFD54640A4847779F5B25875DAB616687D035D7E8D7C8AEE321DB`
before and `AB9FAB8CEE4989AAE34198CCDDF0181527883DD7DCF7F4C5B64EECE3E8E01429`
after.

## QA04 · ticket 37 · renderer parity

2026-12-23. Android `26a2e20` → `5d9d47f0182169def2a0367b4f867adcfa23aadc`;
web `2533a26c11167bf1182f448e7d65c46a3e982e55` (reference only).
Samsung J810G `5db0e007`, API 29, 280 dpi, font scale 1.1, fresh debug
installs, default compilation. One serial AndroidJUnitRunner invocation per
suite; logs in `.scratch/37/`. Same fixtures and renderer tests as `ad58734`.

| [Renderer APKs, ec0c14c](https://github.com/pragyancreates/shoppi-android/actions/runs/51275126571) | Passed | APK SHA-256 |
|---|---:|---|
| Invoice | 7/7 | `27D4CF6D29C25490089C830774ED008461E5060341357B203046A1A6E47F7ACC` |
| Receipt | 4/4 | `F180840C7E8159ECB269B8CF2B6F89125E3FD3F29B3EEDFD9FAFA538B4288875` |
| Statement | 2/2 | `5DF008881D859115AE5393A70CD46C6B4DBCA06739AC08EB240C53E617E14A3D` |
| Daybook | 3/3 | `9572D041C6DAD7E9EA5DB87A39DC135B3E4EDB06B70DCAA9719CE4C261801D1C` |
| Purchase order | 3/3 | `0D00A176E270292C6D33D5489E72855326F8883D22321CB86F82E34EBD583C85` |

`DocumentRasterTest`, app / test APK SHA-256:

- [a44d958](https://github.com/pragyancreates/shoppi-android/actions/runs/51275434267)
  current 1/1, `ED398BED59EEC19B79AAE3DA75FE8B4300DA3FCA67811F9FD71943F628A204C3` /
  `4EA97BAEF605B65974595CC66E8D002AA51F867668AE1EAEE95F637E1F648533`.
  Legacy attempt stalled before first file and was aborted; runner verified idle.
- [b508028 harness on ad58734](https://github.com/pragyancreates/shoppi-android/actions/runs/51278098618)
  1/1 with `legacy=true`, reading eager nodes without scrolling,
  `0B1E3674ECD9E178DF479254499299004AD2D976E7C6B19F21CF1C346703DCF7` /
  `A1CA7469A318E43198582ED924D4E179640795D0CC86E5A0D85F81C5AC0BEA4D`.
- [5d9d47f](https://github.com/pragyancreates/shoppi-android/actions/runs/51280073663)
  1/1, `F5F5EEC1DBA629DA625DEF48AC7A83779627EA5B95CB44EDD3B23F2472F3B814` /
  `68A5CB6C0C1200E5D6BAE3787D43D17597E237B5BFDE6BF550C57D1F851674EA`.

[First comparison](https://github.com/pragyancreates/shoppi-android/actions/runs/51279842357):
receipt 1 page 2 grew from 1041 to 1042 layout pixels, moving two footer
labels down one pixel. At 1.75 px/dp, rounding two 595.28 dp sheets together
uses 2083 px; independently they use 2084. The lazy preview now preserves up
to one pixel of final-sheet constraint deficit, avoiding cumulative clipping
on long lists. No motion, typography, print or PDF changes.

[Final comparison](https://github.com/pragyancreates/shoppi-android/actions/runs/51281542724)
passed. [Raw captures and comparator](https://github.com/pragyancreates/shoppi-android/tree/c1c1591)
cover all ten ticket 35 cases and totals listed below. Both PDF export and
print adapter output matched all 19 archived PNGs byte-for-byte and every
Poppler word, box, page count and dimension (595×842 / 420×595 pt).
The archive lacked Compose bounds, so preview comparisons use the recaptured
ticket 35 UI: identical page sizes, text, node sizes and page-relative
positions rounded to screen pixels at fit width, light theme. This establishes
per-output regression parity. Compose semantics do not measure PDF glyph
boxes or subpixel positions. No physical printer, spooler, other density,
motion, performance or clipping-free certification.
[JVM on 5d9d47f](https://github.com/pragyancreates/shoppi-android/actions/runs/51280073754)
passed on retry after Maven returned HTTP 429 for Robolectric.

## QA05 / QA06 · ticket 41 · scanner

2026-12-23. Base `e7eb3de9786deb653b68f6467ef968a95a7fd819`; web
`d722949cc40852b50b463e843f49600ef3fd2cfd` (`SerialPhotoUpload.tsx`).
Android keeps the MIME rules and 10 MiB limit, counts provider bytes into
private cache and suppresses superseded work. All ML Kit formats retained.
CameraX keeps its binding while the preview is clipped behind confirmation;
analysis is limited to 1280 × 720 or smaller. No motion changes.

- `3f75411` [JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/51243725046);
  Samsung 13/14, manual Add failed (`.scratch/41-first/run.txt`). The test now
  scrolls to the enabled button and waits for idle. Intermediate `90dae21`
  [cancelled](https://github.com/pragyancreates/shoppi-android/actions/runs/51245539530).
- `e52b2a430749c151e32e74c288309b8cb7af7132` [hosted JVM passed on retry](https://github.com/pragyancreates/shoppi-android/actions/runs/51245809781)
  after Maven HTTP 429. Includes reverse completion and simulated front-only/busy binds.
  Attempt 1 debug scanner test APK SHA256 `9c2b1b731bab7e09a99ace4bcb56dbc309547d7982ce9cf39f1840b8596c8a79`,
  Samsung SM-J810G `5db0e007`, fresh install, 14/14 in 23.042 s,
  `core/scanner/build/device-test-logs/20261223-095623-379-22964-e9993d96.log`.
  Includes synthetic Code128, EXIF, byte cap, cleanup, fake permission and
  torch actions, and 30 seconds of Compose clock time during confirmation.
  Test APK reports camera, camera.any and autofocus optional.
- Outstanding: physical barcode and release scan, hardware busy/front-only/no-flash,
  torch feedback, release manifest and live preview frame timing. No measured
  performance comparison, physical decode claim or visual regression claim.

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

## QA04 / PF08 · ticket 36 · preview verification

Android base `b364459`, web `2533a26c11167bf1182f448e7d65c46a3e982e55`
(`statement-model.ts:128–130`). Android uses the existing open-invoice SQL
inside the statement snapshot. All receipt allocations remain available.
The daybook preview reads 256 rows per query in a Room transaction so a
concurrent edit cannot shift the range. Offset scans and transaction duration
can grow with history. The complete inputs and layout plans remain in memory.
The lazy list limits composed sheets; planning runs on Default and checks
cancellation between building and pagination.

Samsung J810G `5db0e007`, API 29, 720×1480, 60 Hz, font 1.1, fresh debug
installs, default compilation. AndroidJUnitRunner logs under `.scratch/36/`.

- [Before `20a7477`](https://github.com/pragyancreates/shoppi-android/actions/runs/51267671684)
  the open-only ledger assertions failed twice. [After `df9d8d9`](https://github.com/pragyancreates/shoppi-android/actions/runs/51270500076)
  `LedgerDetailHistoryTest` passed 5/5; `DaybookRepositoryTest` passed the
  257-row same-date batch boundary comparison with the full export.
  Data APK `24007dbdf6c7aef9125a23750e0eabca6afc2ea452957b060d929e7a3a0fff40`.
- [Before `3e140cc`](https://github.com/pragyancreates/shoppi-android/actions/runs/51267873352)
  the bounded test host failed first-page visibility at 20 and 100 sheets.
  The old production screen also had an outer scroll container, so these
  failures do not establish production latency. [First lazy build `4c8c85d`](https://github.com/pragyancreates/shoppi-android/actions/runs/51268728949)
  passed the raster check but lost last-page visibility after zoom and restore.
  [Offset fix `39d12ba`](https://github.com/pragyancreates/shoppi-android/actions/runs/51270890801)
  passed both long cases. `DocumentRasterTest` confirmed 595×842 A4 and
  420×595 receipt geometry for 10 PDFs. All 19 PNGs matched the `ad58734`
  archive by on-device SHA-256 (`raster-offset-sha.log`).

[Final APKs](https://github.com/pragyancreates/shoppi-android/actions/runs/51271116755)
and [JVM suite](https://github.com/pragyancreates/shoppi-android/actions/runs/51271644706)
passed on `325a045e07756a5692daef5a069a81c9d561d18c` (test-only change
after `39d12ba`). App/test SHA-256:
`0a7716f4e56546ebe292ba9416dc553609975933210bd610a5327b5bc7524971`,
`ec475b068846af36416029c7d253fdeaa54e8757fe8f6bbb50c5c3ba5e28af27`.
All four `DocumentWindowTest` methods passed, including end navigation,
zoom, horizontal pan, restoration, reset and activity rotation on page 10.
The invoice retry test covers cancellation of an outstanding read.

| Planned sheets | First displayed assertion (ms) | Java bytes | Native bytes | Paper nodes |
|---:|---:|---:|---:|---:|
| 1 | 3694 | 8217216 | 13264336 | 1 |
| 20 | 4515 | 9764200 | 13069400 | 2 |
| 100 | 4542 | 9780760 | 13200392 | 2 |

One invocation per size, repeated planned invoice page, light theme, default
motion, no warmups (`metrics.log`). Timing includes Compose test synchronization
from setContent and excludes database and planning work. Heap samples are
instantaneous, without forced GC. Paper counts are visible semantics nodes.
No retained-object, frame, SQL timing, speedup or cross-device conclusion.

## QA08 · ticket 56 · Android packaging

Base `cb58333785ad52045c624f1c17024dee671bb1ed`; read-only web reference
`2533a26c11167bf1182f448e7d65c46a3e982e55`. Signing and manifest policy have
no web equivalent. No UI, motion or business logic changed.

The former check matched command-line spelling. The new guard rejects missing
credentials while resolving APK and bundle producer dependencies. Recheck
producer names on AGP upgrades. Release safety uses a disposable CI keystore,
compares the APK signer to its certificate and verifies the AAB against the
same trusted alias. No artifact upload. Production identity remains unverified.

CameraX and bundled ML Kit decode locally. Network permissions serve M22
authentication/import and M23 two-way sync. Debug and benchmark have their
own profiling overlays. Physical fixture results follow below.

- `a4523f7`: initial workflow cancelled; no baseline verdict.
- `828a5230fc0d056af1106ead1eb7ab883e339559`:
  [JVM tests](https://github.com/pragyancreates/shoppi-android/actions/runs/51357884097) passed.
  [Release safety](https://github.com/pragyancreates/shoppi-android/actions/runs/51357858227)
  passed signing checks then failed on a missing local-only PowerShell script.
  Moved backup checks into the packaged manifest inspection.
- `a7733ab`: [inspection](https://github.com/pragyancreates/shoppi-android/actions/runs/51361113471)
  rejected apkanalyzer's `@ref/0x…` notation. Compare its ID to the compiled
  resource table. Observed permissions: ACCESS_NETWORK_STATE, CAMERA,
  FOREGROUND_SERVICE, INTERNET, RECEIVE_BOOT_COMPLETED, USE_BIOMETRIC,
  USE_FINGERPRINT, WAKE_LOCK and the app's dynamic receiver permission.
- `710b9a8`: [Release safety](https://github.com/pragyancreates/shoppi-android/actions/runs/51364142060)
  passed on retry after Kotlin plugin resolution failed. Six unsigned requests
  rejected, debug and benchmark built, direct and aggregate APK/AAB signatures
  verified, R8 mapping and barcode registrar present. Packaged APK checks
  passed for permissions, backup flags, five cache paths and absence of
  profiling/debugging. Both APK SHA-256 values:
  `698c67caedf04113f1c82c30210d06084281d3de028342f80fdef3cc4635e63e`.
- Merge `2167278570e47a8bd3ee9a992c2ddf76c98c7f2f`:
  [JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/51368380571)
  and [release safety](https://github.com/pragyancreates/shoppi-android/actions/runs/51368360372)
  passed. APK SHA-256 `17c21cda98862b0963a80ce9118f909a4e165161d0fdb23e3433534dc5462298`.

### QA08 physical follow-up · Samsung SM-J810G (5db0e007), API 29

[Hosted debug instrumentation build](https://github.com/pragyancreates/shoppi-android/actions/runs/51374768466)
`d42750c20cb51f7a35afd5844f2ff5802c24de58` (master `8ff7ab1` plus workflow
changes only). Fresh installs, serial `am instrument -w` runs, awake and idle
checks before each run and after completion. All three reported OK.

| Module / selection | Passed | Runner time | Test APK SHA-256 |
|---|---:|---:|---|
| Scanner: MlKitPhotoDecodeTest, CameraAccessProviderTest, ScannerSheetStateTest | 14 | 24.035 s | `e55f3807db75133adf6a5ffdf0263c3d008fe02507df0f517f32cd8cf475e252` |
| Cloud: CloudSignInScreenTest | 7 | 22.060 s | `bc24a51a05d36d843b688389d40bf414bf44b47b4a322e101b286bfc3547c6af` |
| Data: CloudSessionStoreTest, CloudImportRepositoryTest#happyPathImportsAllTablesReconcilesSyncStateAndWritesNoOutbox, CloudRelinkRoomTest | 8 | 39.231 s | `3a4e1559d77dd29efa467552d810b82be0b5f09135772f2abe896bd75106673c` |

Real bundled ML Kit decoded generated barcode photos. These fixture checks
do not cover a live camera feed, authenticated remote sync or a minified
release installation. Runner durations are not app performance measurements.
