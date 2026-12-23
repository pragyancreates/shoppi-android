# DA02 · Live authority (ticket 08)

2026-12-21. Android base `81b601a`; web `d722949cc40852b50b463e843f49600ef3fd2cfd`
(`src/lib/roles.ts`, `src/hooks/usePermissions.tsx`, `src/routes/app.settings.tsx`,
read-only). Settings remains admin-only. Android locks on an inactive, missing or
changed account, including promotion, to discard role-bound routes and drafts.
This requires a fresh unlock and avoids carrying privileged state across roles.
No visual or motion changes. The pre-onboarding import exception is rechecked.

The [regression](https://github.com/pragyancreates/shoppi-android/actions/runs/50791564572)
at `3e90d1f` reproduced installation after demotion. Hosted JVM tests passed at
[`b1b3518`](https://github.com/pragyancreates/shoppi-android/actions/runs/50792357160)
and [`3b69048`](https://github.com/pragyancreates/shoppi-android/actions/runs/50793238851).
They cover role observation, discard confirmation, restore, export and picker
release after re-entry. The first [emulator attempt](https://github.com/pragyancreates/shoppi-android/actions/runs/50791997673)
at `cf8b077` failed resolving the Kotlin plugin before tests.

[Encrypted recovery](https://github.com/pragyancreates/shoppi-android/actions/runs/50793238714)
passed at `3b69048` (hosted API 35 x86_64 debug emulator, proxy — non-gate).
After candidate proof, sync demotion, local deactivation and logout each left
the live database open with its sentinel item intact and no restart. A fresh
authorized install replaced the sentinel and restarted once. APK SHA-256:

    data-debug-androidTest 4ebffcdd088522f7aa699e5a7292eebc83427deda7ffc4c66a6a5ac4483d9099
    app-debug-androidTest  1ba254745c5fe27c9668c21cb3dda7ff5d4f6df685b6513726c97efacd992ff2
    app-debug              c1ec52b33d572b9d865536f2dead6fd5d9b204741a6c2fdc34bc6d60508aa3ed

Scope: the final live database read runs inside restore ownership before close.
It cannot revoke a swap already committed or recall bytes already written to a
document provider. Sync coverage uses the production Room merge writer with
synthetic data; no live cloud account. Physical checks **deferred — pending
device availability**. No performance or screenshot measurements.

# DA01 · Encrypted recovery validation (ticket 04)

2026-12-21. Android base `a2ff9e6`; web reference `d722949cc40852b50b463e843f49600ef3fd2cfd`
(read-only). SQLCipher files, Android Keystore, Room checkpoints and WorkManager
are local Android concerns. The provider refuses an uncertain recovery even
when this delays startup: the local file may contain unsynced invoices. No
changes to web logic, screens, motion, permissions or outbox semantics.

## Decisions and limits

Earlier isolated spikes, including the unexpected busy=0 and the main-file
mutation with unknown timing, remain inconclusive. No historical spike,
publisher or simulated lock result contributes to the evidence below.

| State | Provider decision |
| --- | --- |
| No marker, no store | Only initialize with a new key and no rollback or sidecars. Existing key means the file is missing. |
| No marker, existing main | Require nonempty file and existing key. Ordinary Room opening and migration remain separate from recovery proof. |
| Marker, missing main | Require a validated rollback, stage and sync the copy, compare its digest, rename, and compare again. |
| Legacy marker, main smaller than a SQLite page | Only replace a nonempty truncated main if there are no live sidecars and rollback passes proof. |
| Marker, empty main, nonempty WAL or journal, bad key, failed read or mismatched digest | Stop without creating a store. The caller can retry. |
| Candidate after migration | Require the verified company and onboarding state. Truncate WAL, close, hash, revalidate and bind the published file to that digest. |
| Reproof | Compare SHA-256 before opening an expendable encrypted copy, check integrity and live company, close, compare both digests again. Only clean up after a live Room read. Delete rollback before marker and sync the directory after each. |

The digest comparison detects changes relative to the closed candidate; it
does not authenticate a hostile replacement of both marker and file. Legacy
empty markers have no historical identity. Proof needs temporary disk space
for a full encrypted copy. Nonempty recovery logs require separate handling;
this validator will not replay them on the only copy.

The app graph opens via the provider and both production worker engine
registrations check provider availability. This is source inspection only.
The selected test boundaries were provider and restore. Ticket 05 retains
two-process exclusion, in-flight work, interruption at every publication
boundary, durable phase/identity and explicit recovery UX. In particular,
interrupting rollback publication while a candidate digest remains in the
marker can require manual recovery. No Step 3 or physical release sign-off.

## Hosted verification

GitHub Actions, Ubuntu 24.04, Android 15/API 35 x86_64 emulator, debug
instrumentation, synthetic stores only. **Proxy — non-gate** for physical
release testing. Correctness only; no pacing, heap, thermal or SQL-count
measurements. No designer or physical-device comparisons.

- `8016607` [setup failure](https://github.com/pragyancreates/shoppi-android/actions/runs/50757293623):
  AVD discovery failed before tests. No measured baseline failure.
- `c81c221` [emulator](https://github.com/pragyancreates/shoppi-android/actions/runs/50758322395)
  failed adb readiness; [JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/50758338985)
  failed compilation on `O_DIRECTORY`. Started SDK adb explicitly and opened
  the directory read-only for `fsync`.
- `9909064` [JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50759477532).
  [Instrumentation failed](https://github.com/pragyancreates/shoppi-android/actions/runs/50759463713):
  13 provider tests passed; 10 restore tests failed creating the snapshot
  because ATTACH inherited the no-create flag. Explicitly create only the
  disposable export destination. APK SHA-256:
  `729443b1c582733fd0e5415659eef4c401839119f324046c506fcc615a47398c`.

### Passing revision

`27c0118badedc20ad024874cc77865b571316071`:
[JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/50760696474)
and [24 instrumented tests](https://github.com/pragyancreates/shoppi-android/actions/runs/50760680492)
passed. The latter run's “Record results and APK hashes” step contains the
case names and debug test APK SHA-256
`3d7c2407f148485fafbe525438e62d332853d668ed0b1c8c22c013123499b4d5`.

- A reader retained a one-row snapshot through a second committed insert.
  Main bytes were unchanged with outstanding WAL frames. Closing for restore
  returned busy=1. After release the checkpoint returned `(0,0,0)`, main
  bytes changed, WAL length was zero and the second row survived two opens.
- Separately, changing a closed candidate without a WAL caused rejection
  **before open** on both attempts. Live, marker and rollback bytes remained
  unchanged from the point of injection. The successful restore path checked
  the closed digest before and after proof.
- A temporary key read failure left the marked original intact. Two later
  opens returned the seeded company, invoice and pending outbox entry. Other
  cases exercised missing, empty, truncated, wrong-key and cancelled recovery,
  rollback validation, backup migration and explicit fresh-device restore.

## Ticket 05 · Interruption and access control

2026-12-21. Ticket 04 `35575c8` and the reconciled remediation tree
`bf57bbc` are the comparison bases. Web HEAD
`d722949cc40852b50b463e843f49600ef3fd2cfd` was inspected read-only.
Room, encrypted files, process ownership and WorkManager have no web
equivalent. Preventing a second opener and retaining unsynced rows takes
priority over availability when a store cannot be proved. No changes to
roles, passwords, company rules, financial mutations, or existing motion.
The failure path uses the shared confirm dialog to retry or close.

### Recovery decisions

| Last durable state | Restart action |
| --- | --- |
| Candidate staged, no published marker | Leave the live store in place. Never initialize over an orphan stage or pending decision. |
| Prepared, original still live, no rollback | Require the original digest. A missing or changed original blocks access. |
| Prepared, original moved, candidate absent or already published | Reprove the original rollback; copy, flush and verify it before renaming. Repeat the undo if interrupted. |
| Prepared, explicit import without an original | Prove the staged or published import. No empty fallback. |
| Committed | Prove the candidate digest. An unexpected live file preserves the recovery evidence. |
| Cleanup interrupted after rollback deletion | Use the decision's selected digest even with no rollback. Verify again before deleting the marker and syncing the directory. |
| Legacy empty or digest-only marker | Preserve Ticket 04 checks. Persist a versioned undo before publishing a legacy rollback. Legacy records cannot prove historical identity beyond the bytes recorded. |

Digests bind all rows to the checkpointed files, including the company
validated by backup inspection. They do not authenticate malicious replacement
of both files and journal. Space for a staged copy and disposable validation
copy is required. A separate record of prior use protects against simultaneous
loss of main file and key preferences. Loss of **all** app data is
indistinguishable from a fresh install. Only foreground setup may initialize a
pristine store; recovery has no destructive reset. Retry cannot repair a
permanently missing key or supply an absent backup.

The provider retains the file lock while Room is cached and through the swap.
The sync transition cancels and drains active engine work before taking the
provider mutex. A worker or scheduling callback still using a lease prevents
closure. A failed checkpoint does not invalidate the engine generation.

### Verification scope

Hosted GitHub Actions, Ubuntu 24.04, debug builds, API 35 x86_64 emulator,
synthetic files and cloud configuration, **proxy — non-gate**. The fixture
has one ₹300 invoice and one pending outbox row. Fault injection interrupts
the production file operations in process; a separate Android process probes
lock contention. Simulated ENOSPC does not exhaust the runner disk. There is
no hardware power-cut test, physical release evidence, performance measurement,
or appearance comparison. Physical checks: **deferred — pending device availability**.
No historical DA01 spike is credited.

- `01c98793de2aa4c6bf55e99255c324003b309c43`:
  [JVM](https://github.com/pragyancreates/shoppi-android/actions/runs/50782973768)
  and [provider/backup instrumentation](https://github.com/pragyancreates/shoppi-android/actions/runs/50782973880)
  passed, including a separate PID probing the production lock. Debug test APK
  `501ddbeb5c53fd85dd5eb08b5d6b367fbc97aff2949fb38f75c38318f1da2cdd`.
  This revision predates the full app worker and scheduling checks.
- `24fde98a79f9f345c4a8df0e6888070af9f4b54f`:
  [JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50783883674).
  [Emulator failed](https://github.com/pragyancreates/shoppi-android/actions/runs/50783883636)
  after the provider and backup checks passed, in the app instrumentation step.
- `e05d6d674e044d5cbdfc3abbc9130bdb020697e2`:
  [JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50784290118).
  [Emulator failed](https://github.com/pragyancreates/shoppi-android/actions/runs/50784290119)
  after 30 provider/backup checks passed. Neither failed app run printed its
  XML report. Split report collection into an unconditional step.
- `ab70996`: [JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50786175906);
  [emulator failed](https://github.com/pragyancreates/shoppi-android/actions/runs/50786175815).
  The recovery gate passed. The unique-work test saw the same ID twice.
  Isolate the worker from process graph initialization, require both enqueues
  to return an operation and await completion before comparing IDs.

### Ticket 05 passing revision

`d41bb1b6972a882e9bacd5845e6ad43d65393e27`, including remediation through
`4d37ace`: [JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50788851711)
and [hosted emulator passed](https://github.com/pragyancreates/shoppi-android/actions/runs/50788851699).
30 provider/restore and 9 graph/worker cases passed. The interruption matrix
reopened twice per boundary, checking the invoice, pending operation and
presence of the candidate-only company. Partial copies and injected ENOSPC
left the original recoverable. The second PID failed to acquire ownership
until close. An unresolved marker blocked graph reuse, engine access and
foreground stamping. WorkManager replacement produced a new ID.

SHA-256 from the emulator job:

- Data test APK: `7c13b7987f4b282c376eaf22c212de8a68dff25dd4b26132f088d571cc025d87`
- App test APK: `d02865a89230a18f960b3a72acb6e5cc49e1d2559815f3532540235d4db82332`
- Debug app APK: `f2b3101f51ab022b34610babe4ac5d546a7b38f9d4bc508dfcd079f5c5bfa579`

# DA03 · Background lock deadline (ticket 09)

2026-12-21 · Base `bb505ab`. The [regression run](https://github.com/pragyancreates/shoppi-android/actions/runs/50782612818)
at `f44c9ef` failed in SessionManagerTest: delayed authentication published an
unlocked user while stopped. Hosted `:core:model:test testDebugUnitTest` passed
on [6cd4c5a](https://github.com/pragyancreates/shoppi-android/actions/runs/50782898735)
and on the [remediation merge 80a6e45](https://github.com/pragyancreates/shoppi-android/actions/runs/50784144666).

Synthetic JVM and Robolectric cases cover a repeated stop during recreation,
return at 299,999 ms (allowed), 300,000 and 300,001 ms (locked), backwards
elapsed time (locked), cancelled biometrics, stale password and biometric
callbacks after expiry, fresh login and rejection of cached Home. The first
stop governs until foreground. Explicit lock and timeout invalidate pending results.

Web reference `d722949cc40852b50b463e843f49600ef3fd2cfd` (`src/routes/login.tsx`).
Android retains its native five-minute elapsed-realtime policy so changes to
wall time cannot extend a session. No unlock layout or motion edits. Lifecycle
tests simulate callbacks; full rotation, system prompt and visual checks on
hardware are **deferred — pending device availability**. No APK or timing claims.

# DA04 · Restored device identity (ticket 10)

2026-12-21. Android base `06df489556f624a9e54d4e640f4171ecffce5684`.
Web `d722949cc40852b50b463e843f49600ef3fd2cfd` (`src/hooks/useRoleSession.ts`,
password sign-in, read-only). Android handles encrypted local backup installation
and biometric prompts locally. The owner approved clearing `last_user_id` on
every incoming backup, including a same-device restore. The backup passphrase
does not authenticate an account. Require account and password on the destination.
Opt-in means explicitly choosing the existing biometric action and successfully
authenticating after that login. No separate enrollment preference is stored.

Candidate preparation clears the ID before checkpoint and digest calculation.
The live store and rollback retain their own settings. A prompt requires the same
eligible account at both ends. Shell role resolution uses the same active-account
rule. Cloud import authenticates a signer on the destination and retains its
existing flow; it does not install a backup's remembered account. No layout,
motion, reset, relink or conflict-recovery edits. Availability still reflects the
device: tapping biometrics without an eligible account skips the prompt.

The [test-first build](https://github.com/pragyancreates/shoppi-android/actions/runs/50796891990)
at `27dd47fb5b7feb9d3df6c0417747aa05485c67d0` failed compilation on the missing
`DeviceIdentity` reference. Physical sensor and visual checks are **deferred —
pending device availability**. No performance measurements.

At `6f61bd5a4971db392e1c8dc2cd895a32dd9043fc`, hosted
[JVM/Robolectric](https://github.com/pragyancreates/shoppi-android/actions/runs/50797980595)
passed (inactive, deleted, missing and malformed accounts, password before
biometrics, same-device unlock and account changes during a prompt).
[Encrypted recovery](https://github.com/pragyancreates/shoppi-android/actions/runs/50797980441)
passed on a hosted API 35 x86_64 debug emulator (proxy, non-gate).
`secondInstallOpensWithNewDeviceKeyAndPassphraseFails` checked the restored
store had no remembered ID while the source retained it. Graph and worker
tests used synthetic configuration. APK SHA-256:

    data-debug-androidTest 43b7c8150ee6f51ae8c866cab56f31ffca60c0c7e3993eba1f016923a70a6bb0
    app-debug-androidTest  95d7ba82c7c9cccdc5639d9fe455cb6cfe7c247cf055578c9f362cec2f735c0f
    app-debug              5e3958eff37b4f75190a703b701f3a201dd9208130ea26bdb54287288093a584

## DA05 · Retry startup (ticket 11)

Android base `1be7bfe`; web `d722949cc40852b50b463e843f49600ef3fd2cfd`
(`src/routes/onboarding.tsx`, `src/routes/login.tsx`, read-only). Android
must validate its encrypted local store before routing or publishing sync
providers. One live-company read supplies both routing flags. The Activity
keeps its loading surface, restore dialog, session checks and motion; retry
resumes the same coroutine so a stale tap cannot start a second collector.
The graph owns readiness after validation; cancelling an Activity then
does not revoke the store from headless workers.

At `4160b63`, [JVM compilation](https://github.com/pragyancreates/shoppi-android/actions/runs/50801933880)
failed on suspending periodic scheduling; [recovery](https://github.com/pragyancreates/shoppi-android/actions/runs/50801933669)
was cancelled. Scheduling now follows publication outside failure cleanup.
At `f542418005dcf4d94f71d7e034f576cbedaab2c4`, the [hosted JVM suite](https://github.com/pragyancreates/shoppi-android/actions/runs/50803701683)
passed, including injected build, repair and read failures, repeated taps,
queued retry cancellation and cancellation before publication.

The [API 35 x86_64 debug emulator](https://github.com/pragyancreates/shoppi-android/actions/runs/50803701820)
also passed at `f542418`: fresh Activity and recreation, failed bootstrap
with providers withheld, successful retry, restore and worker checks, and
1,000 legacy invoices repaired twice with exactly 1,000 vouchers and 2,000
outbox rows after each pass. Synthetic configuration; emulator proxy only.
APK SHA-256:

    data-debug-androidTest 1b0b415ac57d26e567450ab5612c46d038508a322e6274b60d2964d20e951e8d
    app-debug-androidTest  3da15862917e74f0fc866cbb170065b9de6698e34215fba0f0df17c8478e5ec1
    app-debug              94dd728035385e1490f5729b064bd4d6cd83d1d85b072b8c125cb0239ba223b2

The [expanded emulator run](https://github.com/pragyancreates/shoppi-android/actions/runs/50805590151)
passed at `272051482eaa53fd295452bd64981f9d3863e41e`. A worker with
no provider or fallback context did no work after failure. A fresh graph
over the reopened encrypted database recovered completed onboarding without
unlocking. This simulates process recreation without killing the OS process.
APK SHA-256:

    data-debug-androidTest b81c32a22751990b7fa1858067c9cde2f97c69bd17be4153cd070f33ee30b744
    app-debug-androidTest  c6c771e8697729f8e0cf5428bba6a2965a80fcdb956b3da6011f9589156d6a3a
    app-debug              b6217c31809c9e56f0e00c554a02081e7ddd896376a87ec95ec9ac628f06a12a

Limits: no performance, screenshot or motion measurements. No batching change.
Physical checks **deferred — pending device availability**.

## DA08 · Financial statement snapshot (ticket 43)

2026-12-23. Android base `586eb3c`; read-only web `2533a26c11167bf1182f448e7d65c46a3e982e55`
(`src/lib/statement-model.ts`). Keep the authoritative debt and legitimate adjustment
rules. Room serializes writes during eager financial reads; grouping, layout and
output follow transaction release. No UI or motion changes.

Hosted JVM/Robolectric, API 36, in-memory Room: [regression failed at 50a1ad6](https://github.com/pragyancreates/shoppi-android/actions/runs/51262974804).
The final test signals at writer transaction entry. [Branch d82dcb5 passed](https://github.com/pragyancreates/shoppi-android/actions/runs/51264024110).
[Merged e3861d44a3eb5d77f0538e5fdcd1ce6b9209652a passed on retry](https://github.com/pragyancreates/shoppi-android/actions/runs/51265169782/attempts/2);
attempt 1 failed resolving the Kotlin Android plugin before tests.
`StatementSnapshotTest` injects ₹40 during a ₹100 export, awaits commit before
layout, and checks ₹100 captured, ₹60 fresh, correct receipt allocation and
zero adjustment on both. No APK, PDF rendering, device or performance claims.
Ticket 60 owns the separate sale-to-reversal device sequence.

## DA06 · Ticket 44 · Concurrent item edits

Base `091e1240ea99107c5a98e85cd9feebb881d4d32d`. Web `2533a26c11167bf1182f448e7d65c46a3e982e55`:
`preset-item-form.ts` emits stock and cost even when unchanged; `item-update.ts`
accepts omission but cannot distinguish stale values from deliberate edits.
Android compares the opening draft and checks touched fields against the current
Room row in the transaction. Conflicts require reopening. Untracked stock still
clamps to zero. No layout or motion changes.

The [initial JVM run](https://github.com/pragyancreates/shoppi-android/actions/runs/51291193779)
at `2d7a784` failed resolving Kotlin before tests. Samsung J810G `5db0e007`,
fresh debug instrumentation: [6581024 APK](https://github.com/pragyancreates/shoppi-android/actions/runs/51291468386)
SHA256 `34A44F334D0F9F593F616FCD1BB93BEF8EF27A5A33F6CB5B3994269075F0B43D`
reproduced stale edit success instead of rejection. At `be1d17c9bd113bdc28e895ca84fddd40fd1b7a9f`
[JVM passed](https://github.com/pragyancreates/shoppi-android/actions/runs/51293926142);
[APK](https://github.com/pragyancreates/shoppi-android/actions/runs/51292835981)
SHA256 `2F24C1AD412D6A06B55CF8BB03A0EAD39E48058EB14B1CEF3A715C908CA9E6C4`
passed all 53 ItemRepositoryTest cases once (`%TEMP%/opencode/t44-green/result.txt`).
Form and repository tested separately. Repository patches simulate sale 10→8,
receipt, sync and adjustment states; renames preserve latest values with one
item outbox entry and no movement. Conflicts write nothing. Final deliberate
9→12 adjustment: +3, four total movements and 13 outbox entries.
No end-to-end sale, PO or sync transport, visual or performance measurements.

## DA07 · Invoice identity after renumbering (ticket 45)

2026-12-23. Android base `4287ec7`, tested `b757491f400e2c60e9226ca2b9aa2d213e5f5d3b`.
Web `2533a26c11167bf1182f448e7d65c46a3e982e55`: `src/lib/statement-model.ts`
matches by invoice ID first; `docs/migrations/00031_receipt_and_debt_rpcs.sql`
applies a receipt separately. Android's offline sale can be renumbered before
upload. Its linked app sales voucher changes in the same transaction.
Receipt and stock history display current labels by company and invoice ID;
stored allocation and movement snapshots, custom notes and previously built
documents retain their original values. Retry uses the current number with
the sale-time payment and requeues updates rejected with the same create.
No schema, layout or motion changes.

Samsung J810G `5db0e007`, fresh hosted debug APKs, one run each:

- [285efb3](https://github.com/pragyancreates/shoppi-android/actions/runs/51303584846)
  SHA256 `3C0FBDF559C037145664DD72E0E57361E50BFD4D3837E64087F1B893AE92E776`:
  Daybook search for the new number returned no sale after a partial receipt.
- [b757491 data](https://github.com/pragyancreates/shoppi-android/actions/runs/51306096271)
  SHA256 `322496615ED546B9A60BA6D50C93FB9126F2E5E59D84627CF403E3EC7EFCB96F`:
  InvoiceRepositoryTest 26/26, LedgerRepositoryTest 10/10, ReceiptRepositoryTest
  20/20. A 10,000-paise credit sale with a 4,000-paise receipt retained
  6,000 due through rename and 10,000 after reversal; stock stayed at four.
  Covered Daybook search and target ID, movement preview/history, receipt
  detail, statement data, grouped conflicts and synced-invoice rejection.
- [0803806 Daybook](https://github.com/pragyancreates/shoppi-android/actions/runs/51304749270)
  SHA256 `F7A5D3AA5C846873AF845DF0581F97A4D29C1F0239CE702BCEF61323E9893807`:
  `rowTapsFireInvoiceAndReceiptCallbacks` passed separately with its own fixture.
  Logs under `%TEMP%/opencode/t45-{red,green,ui}`.

[Post-merge JVM/Robolectric](https://github.com/pragyancreates/shoppi-android/actions/runs/51308432957)
passed at `b757491`. FinancialPushTest exercised rejection, retry and a second
push with a scripted gateway. StatementSnapshotTest replayed two Room upserts
with an independent invoice using the old number, checked unchanged server
fixture, payment labels, totals and print pagination. These separate checks
do not exercise live cloud transport, physical printing or a single continuous
UI journey. No performance or visual measurements.

## DA09 — Financial value limits (ticket 46)

Android `ba7c83b` → `9fc645aeb76c52a3559e61de48f078bbd29cd602`.
Read-only web `2533a26c11167bf1182f448e7d65c46a3e982e55`: `src/lib/purchase-order-form.ts`
checks finite inputs; `supabase/schema.sql` and `docs/migrations/00043*`,
`00045*` define numeric(15,2) money, numeric(15,3) PO quantities and
numeric(12,2) catalog stock. Evidence is from checked-in SQL; no live
server was queried. Android keeps integer paise, whole invoice quantities,
milli-unit stock and PO quantities, and the existing Dv7 sum of individually
rounded lines. The catalog guard enforces stock magnitude; native thousandths
can still lose precision in a two-decimal server column.

- [Regression](https://github.com/pragyancreates/shoppi-android/actions/runs/51312312017)
  `05c0bb3`: original invoice calculation accepted a product over the limit.
- [Initial implementation](https://github.com/pragyancreates/shoppi-android/actions/runs/51313255252)
  `a2f7a0a`: hosted JVM and `:app:check` passed. Fresh debug data APK SHA256
  `0693293839359E50341C16738227A26B17E51ED6DA25C31A8287EC2DE4DFBB1B`;
  Samsung J810G `5db0e007`, 3/3 catalog, invoice and PO rejection tests
  passed (`%TEMP%/opencode/t46-branch/targeted.log`). Fixtures include a
  cost one paise over the limit and two valid lines of 500 trillion paise
  each. Checked persisted rows and pending outbox entries.
- [Final branch](https://github.com/pragyancreates/shoppi-android/actions/runs/51315141505)
  `9fc645a`: JVM/Robolectric passed including draft protection and extreme
  exponents. No layout, palette or motion changes; invalid PO totals are
  blank. No visual or performance measurements.
- [Post-merge T4](phase-46.md): hosted checks passed and 741/741 instrumented
  tests passed on the Samsung at the same `9fc645a` revision.

## Ticket 54 — background stock updates (2026-12-23)

Hosted JVM/Robolectric, Android API 34, in-memory Room, fake gateway,
production delta pull and merge writer. `StockDeltaTest` seeds 500 items,
opens both stock pipelines, then changes only brand/version on all 500 in
ten 50-row transactions. Counts exclude initial state and a final visible
stock edit that must reach both collectors. One run per revision:

| Revision / JVM result | Dashboard raw → delivered | Analytics raw → delivered |
| --- | ---: | ---: |
| [c77e15e baseline passed](https://github.com/pragyancreates/shoppi-android/actions/runs/51380231049) | 9 → 9 | 10 → 10 |
| [26c3227 passed](https://github.com/pragyancreates/shoppi-android/actions/runs/51381494218) | 8 → 0 | 8 → 0 |

Raw counts are DAO emissions, sensitive to Room scheduling. SQL counts and
speedup were not measured. Equality suppresses identical projections after
the read; changed values still propagate. The tests check upstream work
leaves the collecting thread. Repository `flowOn(Default)` covers stock,
category, preset, brand and ledger transforms; party flows use the injected
merge dispatcher (Default). Catalog paging already builds on Default.
Cold stock flows retain one prior projection per active collector for
equality, with a rendezvous handoff. No `stateIn`/`WhileSubscribed`: the two
queries return different projections, and replay would retain full lists
after collectors leave. Reopening requires a fresh query.

Web `2533a26c11167bf1182f448e7d65c46a3e982e55`: compared DemandForecastChart,
customer-search, reorder-engine and anomaly-engine. Preserve Android signed
shipments and existing elapsed 90-day cutoff (web `subDays` can differ near
DST); no cutoff behavior change. Historical demand now buckets in one scan.
Zoned endpoints are reused within a scan, preserving local gap/overlap rules.
Customer ranking retains up to 4,096 raw and normalized text tuples per
repository until the next populated search or disposal, never balances or
result rows. Regression tests cover changed fields, midnight, future
movements and DST. No appearance or motion changes.

Samsung Dashboard-open background sync Perfetto trace **deferred — pending
device availability** by owner request. No APK, frame, heap, GC or physical
device measurements. Ticket 14's separate heap check remains open.
