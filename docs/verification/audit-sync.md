# Sync correctness ledger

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
