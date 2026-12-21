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
