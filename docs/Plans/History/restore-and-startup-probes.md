# Isolated restore (DA01) and startup (DA05) probes

> **Historical archive — not execution guidance.** Verbatim extraction; source
> line numbers are historical archive coordinates, not an execution order.
> Step labels ("Step N", "above"/"below") are historical labels resolved in
> [audit-traceability.md](../Guidelines/audit-traceability.md); quote numbers with
> the conditions and caveats in [historical-results.md](../Guidelines/historical-results.md).
> [Index](README.md).
>
> **Outdated results:** filtered transcripts and JVM successes are isolated /
> unwired; historical failures and strict reproof gates stand, and no Step
> acceptance was credited. Ticket 01 verification and `bb21b29` do not credit
> these probes.

Dated update — isolated DA01 spike transcript, failures stand
(2026-12-20): in the isolated `da01-spike2` tree (`d959cac…` + probes;
direct runner transcript
`core/data/build/device-test-logs/20261220-115413-057-25320-34aaa023.log`
under that isolated tree, not this worktree), the self-instrumenting
`:core:data` test APK (SHA-256
`1454474338506B71FD07BA537C01825CEC32A4DDDFE0151C980A68E71FE7B0C0`,
installed-identical verified, `NoDeviceSettings` mode) ran
`RestoreProtocolSpikeTest`: **9 run, 2 failures, 6.684s, exit 1**, no
JUnit XML relied upon. Failures: `rawProbeValidWalStandaloneStorePreservesMain`
— preserved-main hash expected `2d3497cd…30cf` but was `d265a5d6…9c10`
(`assertPreserved`, line 341); and
`walCheckpointTruncateBusyWithActiveReaderThenSucceeds` — expected 1
but was 0 (line 293). The other seven probes passed (including
zero-byte store never initialises, missing store not created,
corrupt/wrong-key stores preserve bytes, same-dir atomic move,
checkpoint-in-transaction lock, truncate-commits-then-reopen).
Readings: the **byte-mutation failure needs pre-open classification**
before any DA01 conclusion (when the main-file bytes changed relative
to open/WAL recovery is not established by this transcript), and
**busy behaviour is unproven** (expected busy indication 1, observed
0). This is isolated spike evidence only — **no green gate**, and no
Step 3 acceptance element is credited from it.

Dated update — DA01 v4 recovery transcript, one pass / one failure
before checkpoint (2026-12-20, later than the spike update above,
which is retained): in the same isolated tree (self-instrumenting
`:core:data`, `NoDeviceSettings`, test APK SHA-256
`33973a09e1269e5ae2ba0c0cdc8b585f07ed06c165a0e85284de693728f0ab03`,
installed-identical verified), the direct runner transcript
`temp opencode/da01-spike2/repo/core/data/build/device-test-logs/20261220-121948-198-25288-c20e4de8.log`
ran `RestoreProtocolFollowupTest`: **Tests run: 2, Failures: 1, Time:
3.56s, exit 1**, no XML relied upon. Pass:
`validWalProbePreservesLogicalContentsVsDisposableCopy`. Failure,
before the checkpoint/truncate-busy outcome could be reached:
`walReadSnapshotPinnedAcrossCommittedWriteThenTruncateBusy` —
`SQLiteException: Cannot execute this statement because it might
modify the database but the connection is read-only`
(`RestoreProtocolFollowupTest.queryString`, line 493, from line 242).
So the pinned-snapshot/truncate-busy checkpoint behaviour remains
**unproven** (not reached in this transcript) and the earlier
**pre-open byte-mutation classification gate remains open**; the one
pass credits no Step 3 acceptance element. **No green gate** from this
v4 transcript either.

Dated update — DA01 v5 isolated transcript, filtered 2-test pass
(2026-12-20, later than the v4 update above, which is retained):
isolated `d959cac+6FE28ECC…9C02E` tree (`da01-spike2`, probes;
self-instrumenting `:core:data`, `NoDeviceSettings`); direct runner
transcript
`temp opencode/da01-spike2/repo/core/data/build/device-test-logs/20261220-122750-266-1156-1c9323eb.log`
(inspected here), test APK SHA-256
`95b2d2173bf83ef2bb2afdaecadd1aff35a1377cd02c12f37c29de21af748871`,
installed-identical verified. **Direct evidence in that transcript:**
filtered `RestoreProtocolFollowupTest` only — both tests pass
(`walReadSnapshotPinnedAcrossCommittedWriteThenTruncateBusy`,
`validWalProbePreservesLogicalContentsVsDisposableCopy`),
**OK (2 tests), Time: 4.18s, Device tests passed: 2**, no XML relied
upon. **Separate device-agent evidence (fresh filtered `SPIKE_DIAG`,
not lines in the transcript file itself):** pinned
busy/log/checkpointed **1/1/0, WAL 4152**; released **0/0/0, WAL 0**;
valid **8192 unchanged**. Readings, kept separate: v5 supersedes the
v4 before-checkpoint failure **for this filtered follow-up test in
this isolated tree only**; the historical failures stand unaltered —
original spike byte mutation (pre-open classification still required)
and busy expected 1 got 0, and v4's read-only failure before
checkpoint. A filtered 2-test direct transcript with no XML is
**direct isolated-spike evidence only, not a full gate**: no Step 3
acceptance element is credited, Step 3 remains Open, and there is
**no extrapolation to production** (not the production restore path,
store, or full suite).

Dated update — DA01 isolated v2/v3 and DA05 prototype, all pending
(2026-12-20): DA01 **isolated v2 is pending CI** (no CI result
recorded here) and **stricter v3 is pending**; v3 reproof must require
a **proven-closed digest, exact before and after reproof, rollback
first with marker last (directory fsync), and no graph/worker
bypass** — none of that is evidenced by the v4/v5 filtered transcripts
above, and no Step 3 acceptance element is credited from v2/v3.
**DA05 startup prototype is unverified** (Step 5 remains Open; no
DA05 acceptance is credited).

Dated update — DA01 validation/da01-decision-5944018 decision v2 CI
failed (compile, zero tests), v3 reviewed offline, v4 pending; DA05
v1 rejected (2026-12-20, later than the pending note above, which is
retained as chronology and superseded on v2 status): decision **v2**
on `validation/da01-decision-5944018` at SHA
`845ea11e485f5c741aca1868a34b57ee722e4537` —
[run 50595170895](https://github.com/pragyancreates/shoppi-android/actions/runs/50595170895)
**failed** at `:core:data:compileDebugUnitTestKotlin` —
`RestoreDecisionTest.kt:47:31`: `operationId` default self-reference.
**0 restore decision tests executed** (compile failure, so no
executed count is claimed); screenshots and benchmark APKs were
**skipped**. Decision **v3 is reviewed offline only** (no CI/device
result recorded here) and **v4 hardening and fixture correction are
pending**; the stricter reproof requirements above (proven-closed
digest exact before and after reproof, rollback first marker last
with directory fsync, no graph/worker bypass) remain **pending
gates, not evidenced as met**. These decision v2/v3/v4 items are
distinct from the `da01-spike2` transcript v4/v5 entries above.
**DA05 v1 is rejected** on retry/cancellation defects; **DA05 v2 is
pending re-review**. **No acceptance**: no Step 3 or Step 5 element
is credited from decision v2/v3/v4 or DA05 v1/v2, and Steps 3 and 5
remain Open.

Dated update — DA01 checkpoint-factory isolated proof, direct OK 2;
DA01 v4 / DA05 v3 CI initiated (2026-12-20, later than the update
above, retained): isolated **`5944018+6F7B19DC…0D0E`** tree
(`da01-ckpt-factory-5944018`; self-instrumenting `:core:data`,
`NoDeviceSettings`); direct runner transcript
`temp opencode/da01-ckpt-factory-5944018/core/data/build/device-test-logs/20261220-125351-798-19732-df7ab803.log`
(inspected here), test APK SHA-256
`56a172270217b29ace9fbcb5b7df6d32d53220820f09eeb8f34f88381d40921a`,
installed-identical verified. **Direct evidence in that transcript:**
filtered `RestoreCheckpointFactoryProofTest` only —
`factoryOpenProofCloseTwicePreservesAnchoredStandaloneBytes` and
`pinnedReaderReleaseThenPreciseZeroCheckpointAndStandaloneClose` both
pass, **OK (2 tests), Time: 4.824s, Device tests passed: 2, exit 0**,
no XML relied upon. **Separate device-agent evidence (filtered
logcat, not lines in the transcript file):** factory **3 opens
including seed and two proofs, anchored 450560 unchanged, 0 changed
bytes**; pinned **1/1/0, WAL 4152**; release **0/0/0, WAL 0**;
standalone **8192, changed 0**. Readings, kept separate: this is
isolated checkpoint-factory proof evidence only — **no general
production or crash-safety conclusion** is drawn (no production
restore path, and no kill/crash/power-loss evidence in these two
tests); historical failures stand (original spike byte mutation,
spike-transcript v4 before-checkpoint failure, decision-v2 compile
failure). It credits no Step 3 acceptance element and Step 3 remains
Open. **DA01 v4 CI and DA05 v3 CI have been initiated** — initiated
only, no run result recorded here, so no v4/v3 outcome or acceptance
is claimed from either. DA05 v2 pending re-review (above) is likewise
superseded only as to initiation, not as to evidence.

Dated update — DA01 decision v4 validation success (unit-test task
only); DA05 v3 validation failed, correction pending (2026-12-20,
later than the initiated-only note above, retained): **DA01 v4** on
`validation/da01-decision-5944018` at SHA
`83fa5a6d78affe5ba74bbaa8fdee4fe1743e2632` —
[run 50596155543](https://github.com/pragyancreates/shoppi-android/actions/runs/50596155543)
**success**, `:core:data:testDebugUnitTest` executed, build 5m54s,
**no per-class XML** (so no confirmed individual executed/passed
count is claimed). **DA05 v3** on `validation/da05-startup-5944018`
at SHA `3437dcb9c2b2c897c29ebef3c4cc81460bb08b21` —
[run 50596174327](https://github.com/pragyancreates/shoppi-android/actions/runs/50596174327)
**failed**: XML reports **2,081 tests, 14 failures, all in the new
coordinator (7/21 passed)**; `backgroundScope` scheduler is
**suspected** (not established) and **correction is pending**.
Screenshots and benchmark-apks were **skipped in both runs**. **No
production acceptance** from either: the DA01 v4 validation success
credits no Step 3 acceptance element (and does not by itself evidence
the stricter reproof gates above), DA05 v3 credits no Step 5 element,
and Steps 3 and 5 remain Open.

Dated update — DA05 test-only runCurrent fix success; DA01 v4 +
marker codec v2 success; both isolated/unwired (2026-12-20, later
than the update above, retained): **DA05** successor is a
**test-only `runCurrent` fix, assertions unchanged**, at SHA
`b07c932f9c4c03808014f33456f7927ab79ae84d` —
[run 50597246150](https://github.com/pragyancreates/shoppi-android/actions/runs/50597246150)
**success**, `:app:testDebugUnitTest`, 6m19s. **DA01 v4 + marker
codec v2** at SHA `2cc0a17e76acf68dc8b04481cc0b0c4bc37f7b2e` —
[run 50597398503](https://github.com/pragyancreates/shoppi-android/actions/runs/50597398503)
**success**, `:core:data:testDebugUnitTest`, 4m55s. **No individual
XML counts** for either run (no confirmed per-class executed/passed
count claimed), and screenshots/benchmark-apks were **skipped in
both**. **Both remain isolated/unwired; shared validator extraction
is required before integration and the worker gate is still
required.** Historical failures stand (DA05 v3 coordinator 7/21 with
14 failures, DA01 decision-v2 compile failure, earlier spike/v4
transcript failures). No Step 3 or Step 5 acceptance element is
credited from either successor; Steps 3 and 5 remain Open and there
is no production acceptance.

Dated update — DA01 publisher, validation-branch test job passed,
unwired fake-FS only (2026-12-20, later than the updates above,
retained): **DA01 publisher** at
`0f5c784a8c1506ffb31361479aa563665f71108f` on
`validation/da01-decision-5944018` —
[run 50599550131](https://github.com/pragyancreates/shoppi-android/actions/runs/50599550131)
**test job passed** (`:core:data:testDebugUnitTest`); screenshots and
benchmark-apks **skipped**. **33 authored, no per-class counts** — no
per-class executed/passed count is claimed from this run. It remains
**unwired, fake FS only**; historical DA01 failures stand. **No
production acceptance** and no Step 3 element is credited from it;
Step 3 remains Open.

Dated update — isolated synthetic lock v2, direct 1-test transcript
OK; validation CI test success, other jobs skipped (2026-12-20,
later than the update above, retained): isolated
`da01-two-process-build-5944018-v2` tree (self-instrumenting
`:core:data`, `NoDeviceSettings`); direct runner transcript
`temp opencode/da01-two-process-build-5944018-v2/core/data/build/device-test-logs/20261220-140118-218-23736-9582594a.log`
(inspected offline), test APK SHA-256
`d6429f1ce2700e94b9dc1a5f236d0dff9e7d27c938c31815db607327868651c8`,
installed-identical verified. **Direct evidence in that transcript:**
filtered `TwoProcessExclusionProofTest` only —
`remoteFirstLocalContentionHandoffAndReacquire` passes,
**OK (1 test), Time: 0.502s, Device tests passed: 1**, no XML relied
upon. Readings/limits: an isolated synthetic two-process lock proof
only (filtered 1-test direct transcript, no XML) — **no production
or crash-safety conclusion, no gate credit**, historical DA01
failures stand, and no Step 3 element is credited. Separately,
commit `b6002db3f2863d5b08bfa19211692e96bb4a822e` —
[run 50600666507](https://github.com/pragyancreates/shoppi-android/actions/runs/50600666507)
**test job success, other jobs skipped** (recorded as supplied; no
CI query was made for this update). Step 3 remains Open.

