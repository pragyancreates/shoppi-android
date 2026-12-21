# Shoppi Android — agent rules

## Start here · project handoff

M0–M23 are merged on GitHub `master`. The [audit](docs/audit/m0-m23/README.md) is complete. Remediation is open. Check `git status -sb` and compare the working revision with `origin/master` before switching branches. Preserve uncommitted work.

## Workflow
The base project is alrreay made but we are working on optimisations, improvving performance and fixing bugs. We follow a ticket driven development. Every feature/branch has been listed as a ticket in `.scratch/master-plan/issues`. Also a ticket mapping is available at `.scratch/master-plan/map.md`. You will do the work yourself. Also while working on each ticket, you will work on a seperate branch. 

## Agent skills

### Issue tracker

Track issues and specs in local Markdown under `.scratch/`. See `docs/agents/issue-tracker.md`.

### Triage labels

Use the five default triage labels in `Status:`. See `docs/agents/triage-labels.md`.

### Domain docs

Use a single-context layout with `GLOSSARY.md` and `docs/adr/`. See `docs/agents/domain.md`.

## Testing and device policy

**Physical phone tests resumed on 2026-12-21.** Run applicable device checks, including previously deferred checks, on the Samsung J810G (`5db0e007`). Before each run, verify the device is connected, awake and free of competing instrumentation or installs. Run one device test at a time and record its actual outcome. If the phone becomes unavailable, mark unfinished checks **deferred — pending device availability**.

All tests run on a PC must run exclusively on hosted GitHub Actions. This includes JVM and Robolectric tests, Python and PowerShell tests, lint, and simulated-device/emulator suites. Route APK builds through GitHub Actions as well; do not build APKs locally. Local static inspection, editing and physical Samsung test orchestration are allowed subject to the device safeguards below.

The secondary Samsung J810G, device ID `5db0e007`, is explicitly authorized for testing-only reboots and battery-optimization changes. You can also uninstall the app as an when required. Also the data inside the app is fabricated and not sensitive, so you can modify anything inside. 

You may stop a running test without asking the owner again. Before stopping one, verify the target test and capture evidence of its current state; stop only that relevant test, record it as aborted (never as a pass), and verify the device/test runner is idle afterward. A reboot of any other phone requires explicit owner permission beforehand, including when a test appears stuck. Do not reboot another phone without that permission.

## Web parity (standing rule, all milestones)

The web app at `C:\Users\Pragyanjeet\Documents\Shoppi v-1.01` is the logic source of truth and is **read-only** for Android work. Mirror web logic (validation, calculations, flow order, terminology, field semantics) — code differs by language, behavior should match so humans can compare and fix issues across both. 

Android-specific deviations are allowed only where native platform logic is genuinely better (local-first transactions vs Supabase, biometric prompt, dual clocks, Android-only admin-account step). Such deviations must be deliberate: brainstorm the tradeoff and document it in the plan/report — never accidental drift. Do not copy known web gaps (see spec anti-goals).

## Testing workflow

Use hosted GitHub Actions for every PC test and APK build. Push the authorized working branch with the relevant workflow present; a local commit alone does not trigger CI. Each branch push replaces any older run on that branch. 

For JVM/Robolectric verification, use `.github/workflows/jvm-tests.yml` when applicable. Check the pushed SHA with `gh run list --commit <sha> --workflow jvm-tests.yml` (use `gh run list --commit <sha>` before the workflow lands on master). Inspect the run with `gh run view <id>` and failures with `gh run view <id> --log-failed`. Bound all waits. Record the SHA, run URL and conclusion. Pending, cancelled or missing runs do not count as passes.

CI runs `:core:model:test testDebugUnitTest` across modules. Ensure any other required checks (including lint, Python/PowerShell tests, simulated-device suites, and APK builds) are covered by hosted workflows; the JVM workflow alone does not cover them. Never upload local.properties, signing keys or live credentials.

Follow `docs/verification/test-workflow.md` for applicable evidence and reporting conventions (tiers T0–T4, exit codes 0–4, gates always install fresh), but its direct-runner/default language does not authorize PC-local tests or builds: all PC execution must go through hosted GitHub Actions. Physical-device test orchestration remains allowed. No unbounded shell/device waits — every command gets an explicit timeout; on a stall capture evidence and bisect. Never `gradlew --stop`.

## Native UI direction (owner rule, 2026-12-11)

Support Android 8.0 (API 26) and newer across manufacturers, screen sizes and hardware capabilities. Keep phone layouts usable alongside tablet layouts. Guard newer APIs and provide compatible fallbacks. Treat Samsung measurements as device-specific evidence; keep model-specific assumptions out of product behavior.

Android UI is native Material 3 / Compose, tablet-first, — light+dark both designed, one consistent icon family, purposeful subtle motion, reusable design-system components (no per-screen variants). Follow `docs/Plans/Design Integration/README.md` for Material 3 Expressive, static green/white and black/green palettes, and reduced motion. This changes presentation only — business-logic parity above still applies in full.
