# Sync correctness ledger

## 51 · SY09 · Synthetic convergence

Android `e964bdf` → `288a2d026dcb741f2807e18909e7a12ae8a2f1c3`;
web `2533a26c11167bf1182f448e7d65c46a3e982e55` read-only. Owner approved
testing with 50's budget comparison still open and restricted 51 to synthetic
data. No product, appearance, motion or server changes.

[First integrated run](https://github.com/pragyancreates/shoppi-android/actions/runs/51379703450)
built both debug instrumentation APKs but failed resolving Robolectric
`nativeruntime-dist-compat:1.0.20` (Maven 429).
[Same-SHA retry](https://github.com/pragyancreates/shoppi-android/actions/runs/51381737865)
passed JVM and `:app:check`. The JVM suite exercises receipt reversal,
transport retry and suspended/archived push suppression. It does not read
the Samsung database or independently measure its stock or pending count.

Samsung J810G `5db0e007`, first build APK SHA256:
data `42B2A5EA5DD34CB524BD0326F734F5AFC8F6B7B6BF316A2EB0895FA960F7FBD0`,
database `B68F04F59C8E1555771595052E38C56AB076D75F19B99249AE0AFD4AFCBD5469`.
Fresh uninstall/install and AndroidJUnitRunner, one module at a time.
First data attempt aborted: host timeout at 600 s, last captured test 76/671;
logcat showed the runner continuing in BackupInspectTest before targeted stop.
Second data attempt: 90-minute host capture ended at 645/671 (wrapper exit 1).
Device PID 12363 continued through `run finished: 671 tests, 0 failed, 0 ignored`
at 23:41:50 IST (`tail.log`). The logcat reader exited 1 on closing the pipe.
Excluded from T4 because the instrumentation exit and `OK` line were lost.
Third data attempt aborted at owner request during test 43/671 (`data.log`).
Targeted force-stop produced `Process crashed`, wrapper exit 1. Verified
device instrumentation and host runner idle. T4 incomplete.
Database exit 0, `OK (74 tests)` in `database.log` (138.128 s).
Local logs under `%TEMP%\opencode\51379703450`. Correctness only; no performance samples.

The device suite covers admin-only import and rejection of a non-admin
signer, edits with intervening inventory changes, receipt restamping and
allocation replacement, PO creation and receiving, invoice renumbering
after partial payment, interrupted relink rollback and same-company push
recovery. These are separate fixtures. Only the sale below carries all
checkpoints across a Room restart.

`Wave5ConvergenceRoomTest` compares persisted Room state to scripted gateway
responses. Before: paid invoice `inv1` 10,000 paise, local sales voucher,
9,000 milli stock, three pending ops. Expected after each pass, immediately
after Room reopen and after another pass: `srv-v1` for 10,000 paise,
one deterministic movement −1,000 milli, stock 8,000 milli, cursor 12,
zero pending and conflicts, one create RPC. Reopen reconstructs the database
and engine within the same process. The fixture supplies a stock snapshot;
it does not implement server-side accounting.

**Receipt deviation (M23 Dv4):** a payment can update `amount_paid` on a
synced invoice and cause a first-push edit conflict. Historical recovery
was Discard upload then Sync now. A successful sales voucher assertion
does not demonstrate receipt recovery or resolve this deviation.

**Skipped:** live admin/inventor sessions, server authorization, independent
server reads, actual web edits/deletes, network interruption, process kill
and configured/unconfigured release smokes. Synthetic role checks and
scripted retries do not establish these M23 legs.

## 50 · SY08 · 2026-12-23 — partial

Owner authorized measurement and conflict batching before 02/03 close.
Keep full staging: download failures precede all writes, the snapshot applies
in dependency order in one transaction, and there is no adopted heap limit.
Web reference `2533a26c11167bf1182f448e7d65c46a3e982e55` (read-only);
Android local Room guards only. No appearance, motion or web changes.

Samsung J810G `5db0e007`, API 29, MemTotal 3626844 KiB, font 1.1,
fresh debug test APKs, one run each. `CloudImportRepositoryTest#stagedImportAndRepair20k`
uses plain Room WAL, synthetic headers without lines, one party, no network.
Import includes DTO creation, mapping and write; repair generates 1,000-row
pages over the populated database with the first 100 invoice IDs conflicted.
Expected 20,000 final invoices, 19,900 updated and 100 deferred.
Managed heap (`totalMemory - freeMemory`) and WAL file length sampled every
20 ms plus exit, bytes; SQL counts are Room callback events including
transaction events, excluding SQLite internals. These are process samples,
not retained heap or encrypted production peaks. No frame/GC trace, UI
journey, thermal control, or distribution. Budget comparison pending 02/03.

Initial [APK](https://github.com/pragyancreates/shoppi-android/actions/runs/51366785448)
`aba5a98` built; device fixture failed on a purchase receipt missing its voucher.
Excluded; both subsequent builds omit purchase and stock fixtures.

- [Before](https://github.com/pragyancreates/shoppi-android/actions/runs/51368351705)
  `9fc1b56` APK build passed, SHA256 `90C1EF4DF10FE20B75DDCD193CAC230A5367A2B144818AFDF2E909F14D16AD70`.
- [After](https://github.com/pragyancreates/shoppi-android/actions/runs/51368416421)
  `c6c1586` integrated gate passed, SHA256 `D3F942D4452A10CFD2671D2C44766BA775215867BB6359BB94AA38FF67F7A6D8`.

| Stage | Heap bytes before → after | SQL events before → after | WAL bytes before → after |
|---|---:|---:|---:|
| Import | 40,320,136 → 42,768,352 | 80,115 → 80,116 | 9,047,552 → 9,047,552 |
| Repair | 38,044,120 → 36,838,616 | 219,262 → 119,488 | 8,825,072 → 8,825,072 |

Baseline scale test passed (441.081 s). After: CloudImportRepositoryTest,
SnapshotRepairRoomTest and ProductionMergeWriterRoomTest passed (38 tests,
289.293 s including rollback and truncation). Different suite sizes; no
timing comparison. Local raw logs `%TEMP%/opencode/sy08{before,after}/metrics.txt`
and `sy08after/tests.txt`. Repair SQL events fell 45.5%; single heap samples
cannot establish a memory improvement. Room still stages full snapshots,
retains dirty keys proportional to distinct outstanding entities and reads
other table types and live parent links individually. Delta uses live checks.

## 06 · SY01 · 2026-12-21

Base `e776c5c2bb3c7b988b16f8c7cedd8b4c13fb5c1b`; tested
`057a7c6d45962b3382512eb6eb3d2b2570daba95`.
[Hosted JVM run 50757949076](https://github.com/pragyancreates/shoppi-android/actions/runs/50757949076)
passed `:core:model:test testDebugUnitTest`, including `:core:data:testDebugUnitTest`.

**Measured, JVM fakes:** `SyncEngineMasterTest` held a category upload at the
gateway while periodic, foreground and manual passes used separate engines.
One upsert occurred, an unrelated outbox insert completed and survived, and a
conflict retry waited. A link transition cancelled the active upload and queued
discard. Removing or replacing the link before a successful reply left the
operation pending without a push stamp. Advancing the restore generation
rejected an old engine. After a coverage fault the fresh engine acknowledged
one operation, then zero on the next pass.

**Code inspection:** Android has one active local store. A process-wide coroutine
mutex coordinates workers and Settings without holding a Room transaction over
network I/O. Each trigger keeps its pull policy. Auth and import transitions
cancel and drain sync before replacement; restore retires existing engines.
The read-only web reference at `d722949cc40852b50b463e843f49600ef3fd2cfd`,
`docs/migrations/00058_two_way_sync_contract.sql`, retains the same version
and idempotency contract. No presentation, motion or conflict choices changed.

**Limits:** One hosted correctness run. No physical device, real Room contention,
WorkManager scheduling, live Supabase, APK, screenshots or performance measurements.
The tests cover local serialization and retry before confirmed success. If a
server commits and its reply is lost, replay still depends on server-side
idempotency and version checks. Pull-versus-edit reconciliation belongs to SY02.

## 07 · SY02 · 2026-12-21

**Measured — hosted JVM correctness.** Base `795cba5`, barrier tests `ce60fbb`,
tested `407fee29f46cf8a1e44ccb088689d443ba8fbff7`.
[Run 50779619172](https://github.com/pragyancreates/shoppi-android/actions/runs/50779619172)
passed `:core:model:test testDebugUnitTest`. Only `AGENTS.md` changed between
that revision and `3d87c04`. Integration verification is pending approval.

`SyncEngineMasterTest.deltaRechecksEditsBeforeApply` and
`repairRechecksEditsBeforeUpsertAndAbsenceDelete` use a fake gateway, writer
and DAOs. At transaction entry a separate coroutine edits two categories,
changes an invoice line's parent and inserts three operations. Both the first
pull and a retry defer all three, retain the local names, parent and pending
operations, and keep cursor 7. Repair leaves verification unset. After simulated
acknowledgement, replay updates one category, removes the other and the line,
and advances to 10. The earlier pre-rebase test-only run
[50762244311](https://github.com/pragyancreates/shoppi-android/actions/runs/50762244311)
failed both regressions; it used a synchronous transaction-entry hook.

**Code inspection.** Android rechecks incoming and live parents, receipt and
voucher keys, invoice allocation dependencies and profile identity inside Room.
This adds local reads to keep ordinary editing available during network I/O.
Web reference `d722949cc40852b50b463e843f49600ef3fd2cfd`:
`src/components/settings/CategoryManager.tsx` uses category mutations.
The Android outbox and replay guard are local to the device. No change to
conflict actions, appearance, motion or the server contract.

**Limits.** One hosted suite run on the rebased implementation. Real Room
contention, live Supabase, lint, APK builds, screenshots and performance metrics
were not exercised. Physical checks: deferred — pending device availability.

## Ticket 48 · SY05/SY06 · 2026-12-23

Base `d808b29`; branch `ticket-48-conflict-relink`; merge `f887ce6`.
Web `2533a26c11167bf1182f448e7d65c46a3e982e55`: `src/hooks/useRoleSession.ts`
validates the profile and company; `src/components/invoices/ReceiptForm.tsx`
applies allocations to paid totals. Android records ownership in local outbox
payloads so a receipt can push before comparing its own paid update. These
fields stay local. Existing untagged shared stock and payment effects remain
queued when ownership cannot be proved. Earlier post-push conflicts still
require review; there is no automatic purge.

The owner approved same-company relink for active admins and inventors.
Initial import requires an admin. Android checks the matching live local user
and role, then heals null company stamps and publishes status and company ID
in one Room transaction. A missing user or role mismatch prevents relink.

**Hosted evidence** (synthetic fixtures, debug JVM/Robolectric):

- [ad33dac](https://github.com/pragyancreates/shoppi-android/actions/runs/51342307228)
  failed the later-price regression on the original implementation.
- [9fb7d01](https://github.com/pragyancreates/shoppi-android/actions/runs/51343296566)
  passed the first implementation. [849d2f7](https://github.com/pragyancreates/shoppi-android/actions/runs/51344252639)
  built instrumentation APKs only.
- [88ddf2f](https://github.com/pragyancreates/shoppi-android/actions/runs/51345270728)
  passed the full suite. SyncEngine checks scoped discard, two deliveries on
  one order, receipt transport failure and retry, fresh snapshot bypass,
  offline/missing rows, concurrent edits, coalesced refusal, confirmed deletion
  and repeat attempts. CloudAuthRepository checks inactive and invalid roles,
  matching and mismatched companies, interrupted healing and reopened state.
- [f887ce6 post-merge gate](https://github.com/pragyancreates/shoppi-android/actions/runs/51346498328)
  passed `:core:model:test testDebugUnitTest :app:check` and built the data and
  database debug instrumentation APKs. This run predates ticket 53.

**Limits.** An empty read alone keeps the conflict. Deletion requires a matching
latest tombstone in a complete change-log page after the cursor. A missing or
full page, newer pending edit or unsupported entity keeps the upload retryable.
Settings uses the existing dialog with updated wording; layout and motion are
unchanged. No screenshots, performance measurements or live Supabase runs.

**Samsung J810G `5db0e007`, 2026-12-23:** after owner release, freshly installed
the `f887ce6` integrated gate's `data-debug-androidTest.apk` (SHA-256
`5C3976EE0E96E6082C098197107FA5A7806965A48929597D1B684F09A6E7D92B`).
Checked connection, wakefulness and idle state before each sequential run.
Real Room with synthetic data and fake cloud gateways: `CloudRelinkRoomTest`
3/3 passed (1.733 s), including interrupted transaction rollback;
`Wave5ConvergenceRoomTest` 3/3 passed (14.304 s), including invoice discard
and subsequent stock pull; `FinancialPushRoomTest` 7/7 passed (3.142 s).
Runner idle afterward. Local logs: `.scratch/t48-phone-f887ce6/<class>.log`.

## 47 · SY03/SY04 · 2026-12-23

Base `d808b29`; web `2533a26c11167bf1182f448e7d65c46a3e982e55`
(`00058_two_way_sync_contract.sql`: company-scoped global sequences and
delete tombstones). Android stores the captured head and bootstrap marker in
the import transaction and tracks applied sequences in Room. The strict
gateway lower bound is `max(0, cursor - 500)`. A dirty late sequence pins
advancement. Outbox reads use insertion order through the initial maximum
rowid; movement coverage includes backoff and conflict rows for the link.

Hosted attempts:

- [d6020e5](https://github.com/pragyancreates/shoppi-android/actions/runs/51341930758)
  reproduced the missed late tombstone. [41071e0](https://github.com/pragyancreates/shoppi-android/actions/runs/51342996837)
  built APKs only.
- [c331409](https://github.com/pragyancreates/shoppi-android/actions/runs/51344279011)
  failed only the old exact-head legacy expectation. Its [APK](https://github.com/pragyancreates/shoppi-android/actions/runs/51345689893)
  passed 53/54 on Samsung J810G API 29: the restart fixture left the
  provider lock held. `0707646` releases ownership before reopening.
- [785d17a](https://github.com/pragyancreates/shoppi-android/actions/runs/51347181310)
  passed the JVM suites, including the revised legacy overlap assertion.
  Fake RPC payloads start at 508 units, sell 501 units, leave 7 and
  acknowledge 1,003 operations. A foreign movement stays inert. Another
  fixture reaches a due retry behind 500 vouchers and preserves a delayed one.
- [9fb50df](https://github.com/pragyancreates/shoppi-android/actions/runs/51348801308)
  passed `:core:model:test testDebugUnitTest :app:check` and built the test APKs
  after integrating tickets 48 and 53. Fresh data APK SHA-256
  `190cf4df3205dbd9f25801f6e80c57471aaed9043e50f31af1f73f0b8d5e50b5`
  on Samsung J810G `5db0e007` API 29: **60/60 passed** in one serial run
  (CloudImportRepository, PullMergeRoom, FinancialPushRoom, SnapshotRepairRoom,
  CloudRelinkRoom and Wave5ConvergenceRoom). Includes encrypted Room reopen
  at zero without a callback, profile deletion and 500 tied inert rows.
  Local transcript: `%TEMP%\opencode\t47-51348801308\samsung.log`.
- Merge `a6c25ea3e7f030f2ab7648a05aa23643bf8bf5ce`: both [initial attempts](https://github.com/pragyancreates/shoppi-android/actions/runs/51352211665)
  hit Maven Central HTTP 429 downloading Robolectric. The [integrated run](https://github.com/pragyancreates/shoppi-android/actions/runs/51354310234)
  passed JVM suites, `:app:check` and both instrumentation APK builds on the same revision.

Limits: synthetic fixtures only. Final stock is reconstructed from outgoing
RPC quantities; no live Supabase company was used. Page size bounds SQL
reads; full due groups and dependency lists remain in memory, and applied
sequence history can grow behind a pinned cursor. No speed, heap or UI
claims. No presentation or motion changes.

## 49 · SY07 · 2026-12-23

Base `cb58333`, Android `ba3e8be29899961ca24838d602281e5e0c11fb48`,
read-only web `2533a26c11167bf1182f448e7d65c46a3e982e55`. Android uses
WorkManager and Room for offline retries and persisted completion. Regular
connected work on API 26–30 avoids the foreground-service requirement.
Only manual work can expedite on 31+. Periodic work requires battery not low.
The five-minute foreground throttle already used Room; now only successful
enqueue operations stamp it. Settings waits up to 150 s for manual work or
retry, separately displays last attempt and completed success, and reuses
the existing rows and motion. Legacy push/pull times cannot prove success.

Hosted Linux JVM, debug, synthetic, one observation per revision, `System.nanoTime`
around 500 distinct category uploads, no network latency or disk:
[dc11501](https://github.com/pragyancreates/shoppi-android/actions/runs/51358184182)
21,527,836 ns and [ba3e8be](https://github.com/pragyancreates/shoppi-android/actions/runs/51360112671)
33,769,545 ns, both passed, 500 acknowledgements, 500 sequential RPCs, one
movement coverage scan each. Both are post-change runs. The latter asserts
ten cursor writes for 500 tombstones, delayed Settings failure on first tap,
failed push plus successful pull, validation edges and API 26/30/31/35 policy.
No pre-change speed comparison, SQL trace, frame, heap, battery or live-server
measurement. API 31+ checked by policy test only. Dashboard restore parity
was not remeasured. New edits wait for the next pass; 120 s cooperative
timeout, 50-group Room batches and jitter of 80–100% of the retry cap.

Payload audit: `MasterPush` reads deleted-user identity; `FinancialPush`
reads movement facts, paid amounts and source markers for stock, delivery
and receipt ownership. Retained all payloads. The full report and explicit
conflict resolution still load conflict rows; count and pull gates use SQL
COUNT/EXISTS. Memory behind a deferred cursor remains a SY08 concern.

[Hosted debug APKs](https://github.com/pragyancreates/shoppi-android/actions/runs/51360112745)
passed. SHA-256 app `d87a996aa3d6a83f46ce36edb80d4be74c3deb707d096978c13401dfd13e83f9`,
test `2a39dd42160a7443257469c253bd6f3555241389ff3f9e62f4deb704269f2509`.

Merged `ab299924216116c7a42744d71b24ace5e1b2ba79` on master.
[Post-merge integrated gate](https://github.com/pragyancreates/shoppi-android/actions/runs/51362177155)
passed (JVM suites, app check, data/database instrumentation builds).
Same synthetic drain fixture: 62,143,861 ns, 500 calls, one coverage scan.

Samsung J810G `5db0e007`, API 29, fresh hosted debug installs after competing
instrumentation finished, serial AndroidJUnitRunner:

- `ba3e8be`: SyncWorkerTest 6/6 (6.736 s), including actual manual request
  `expedited=false`, CONNECTED, periodic battery constraint and KEEP coalescing.
  AppGraphSyncWiringTest 4/4 (28.038 s); configured-only paths can early-return.
- `ab29992`: data APK SHA-256 `9429b8ece7381ffe91bb9e84c81df578ea6105c9630c6d924da662c45b58c49b`.
  PullMergeRoomTest 12/12 (4.325 s), then `com.shoppi.data.cloud.sync` 53/53
  (25.731 s, includes those 12). Synthetic gateways, no live cloud.

These results cover the ticket 49 merge. A separate ticket 53 merge advanced
master during verification. No results above are attributed to that later SHA.
