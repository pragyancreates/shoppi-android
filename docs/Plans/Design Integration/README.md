# Design integration and D11

[Plans](../README.md) · [59 · D11 hardware acceptance](../../../.scratch/master-plan/issues/59-complete-d11-hardware-design-acceptance.md) · [60 · Integrated release](../../../.scratch/master-plan/issues/60-complete-integrated-release-verification.md)

Start with the [design findings and module matrix](../../audit/m0-m23/design.md) and the [static palette](#static-palette) below. Use native tablet-first Compose components and the web app’s business rules. Preserve the current business logic and cloud navigation. Evidence goes in `docs/verification/phase-22-audit-design.md`, identifying the actual post-M23 revision.

Use UI01–UI10 to trace design requirements. Ticket 59 requires actual device evidence after ticket 57 and owner resumption. Ticket 60 checks the full integrated result.

## UI01 · Reconcile three revisions

- [x] Inspect the current integration branch, `feat/m3-expressive-redesign` at `000312b` and `feat/login-redesign` at `a78ae32`. Find each merge base. Compare scoped diffs and test changes.
- [x] List each shared component, route, resource and baseline as keep, adapt or replace. Preserve M22/M23 sign-in, permissions, import, sync, back handling and selected company. Record old worktree changes separately.
- [ ] Verify the inventory covers app, design system, scanner and all 13 feature modules. Capture B04 and current screenshots before UI02.

## UI02 · Integrate static themes and typography

- [x] Inspect `core/designsystem` Color, Theme and Type, plus launch resources, launcher icons and system bars. Compare D1–D2 and D6 changes.
- [x] Apply every scheme role explicitly. Light uses green and white, dark uses black and greens. Use tonal neutrals, labels and icons for status including errors. Use Geist and Geist Mono for all 15 roles. Keep paper documents stable.
- [ ] Verify theme role tests, contrast, night launcher, API 26 icons and light/dark gallery. Scan for dynamic schemes, uncategorized raw colors, font families, font sizes and fontWeight overrides. Document justified print exceptions.

## UI03 · Unify motion and loading

- [x] Inspect Motion.kt, States.kt, MainActivity.kt, five nested hosts and catalog CSV. Recount direct progress calls on the integrated tree.
- [x] Use shared Expressive motion for navigation, content, selection, sheets and feedback. Observe animator scale live. Supply determinate and indeterminate loading with labels and semantics. Preserve real progress and allow instant completion.
- [ ] Verify normal → reduced → normal without restart, interrupted back, cancellation, retry and unknown → known progress. Check rapid typing and scrolling for input delay.

## UI04 · Consolidate components and shell

- [x] Inspect D4–D6, ShoppiShell, gallery, buttons, tabs, fields, cards, lists, date pickers and modal wrappers.
- [x] Port shared shapes and interaction states before callers. Handle rail/drawer changes, IME, edge-to-edge and three-button navigation centrally. Maintain existing destinations, focus and test tags.
- [ ] Verify touch bounds of at least 48 dp, keyboard traversal, drawer closure and restored state across 599/600 and 839/840 dp. Test loading, empty, offline, failure, success and disabled gallery states.

## UI05 · Integrate identity and cloud surfaces

- [x] Inspect login branch auth scaffold, D7, onboarding, MainActivity, ModeChoiceScreen, CloudSignInScreen, CloudImportScreens and Settings.
- [x] Reconcile login and account setup with shared fields and footer. Apply the same system to local unlock, biometric fallback, reset, import, relink, backup, progress and sync conflicts. Do not transplant pre-cloud route logic.
- [ ] Verify fresh local setup, existing login, keyboard footer, reset overlap, denied access, cancelled import, signed out, offline, retry, relink and conflict recovery in both themes.

## UI06 · Roll out inventory, dashboards and scanning

- [x] Inspect D8, catalog and item forms, parties, suppliers, dashboard, search, notifications, analytics, Insights and core/scanner.
- [x] Unify loading and action states, chart roles, readable labels, scan fallback, filter chips and adaptive panels. Keep list anchors, selection, search and dismissal state stable.
- [ ] Verify catalog filter continuity, customer detail resize, chart summaries without color, one error announcement, scanner permissions and photo fallback. Use every relevant row of the module matrix.

## UI07 · Roll out transactions and documents

- [x] Inspect D9, invoice editor, receipts, ledger, daybook, purchase orders and DocumentPreview.
- [x] Constrain wide payment forms, preserve invoice draft and focus, port readable fit-width previews, pinch/pan, double tap and reset. Keep totals and output geometry unchanged. Leave lazy rendering and print callbacks to PF08 and QA03.
- [ ] Verify all five document types with long values, trial zoom beyond both bounds, reset after resize, paper on dark surrounds, partial PO receipt and back to the original list position.

## UI08 · Close accessibility and state gaps

- [x] Inspect D10 semantics changes and the [previous handoff](../../verification/audit-handoff.md). Include the new cloud screens.
- [x] Ensure one announcement per error, meaningful icon and chart descriptions, non-color status, switch state and accessible actions. Check text links, noisy live lists, ledger emphasis and zoom overshoot. Remove duplicate semantics only after verifying focus behavior.
- [ ] Verify TalkBack order, hardware Tab, large text up to 200%, reduced motion, density-independent touch targets, rotation, failure and retry. Record remaining exceptions per screen.

## UI09 · Run D11 visual acceptance

- [x] Inspect the integrated source, existing Roborazzi suites and all changed goldens. Compare the UI02–UI08 acceptance checks.
- [x] Add repeatable checks for theme, typography, motion and component bypasses. Run design/app JVM tests, screenshot verification and app checks. Record only reviewed intentional baseline changes with before/after sheets.
- [ ] Verify phone and tablet including 1280×800 dp, light/dark, font scale 1.3, API 26 and current device, keyboard and system bars. Record missing hardware checks as pending.

## UI10 · Review integration and hand off

- [x] Inspect the whole diff from UI01, especially branch conflicts and M23 logic.
- [ ] Run T4 and repeat B04 on the integrated design. Separate introduced regressions from baseline issues. Preserve trace and screenshot paths.
- [ ] Verify all design findings D1–D7 have a disposition, each module has evidence, and the tested commit and remaining issues are handed to PF01.

**Exit** — accept the design only after the D11 review. A branch commit, source scan or fresh screenshot recording alone cannot establish visual acceptance.


## Static palette

Use these role values when reconciling Color.kt with the redesign branch. Check contrast on the actual surfaces.

```text
LIGHT:
primary=#006D3C onPrimary=#FFFFFF primaryContainer=#D3F2DF onPrimaryContainer=#00210F
secondary=#1D6A48 onSecondary=#FFFFFF secondaryContainer=#D9F2E4 onSecondaryContainer=#002014
tertiary=#35664A onTertiary=#FFFFFF tertiaryContainer=#D8F0E0 onTertiaryContainer=#04200F
error=#005A30 onError=#FFFFFF errorContainer=#D0EAD8 onErrorContainer=#001A0C
background=#FFFFFF onBackground=#0A1F14 surface=#FFFFFF onSurface=#0A1F14
surfaceVariant=#E7F3EC onSurfaceVariant=#2F4A39
inverseSurface=#0B1811 inverseOnSurface=#E8F4EC inversePrimary=#7BD8A3
outline=#5C7866 outlineVariant=#6D8A77 scrim=#000000 surfaceTint=#006D3C
surfaceBright=#FFFFFF surfaceDim=#E1EFE6 surfaceContainerLowest=#FFFFFF
surfaceContainerLow=#F4FAF6 surfaceContainer=#EDF7F0 surfaceContainerHigh=#E5F2E9
surfaceContainerHighest=#DCEEE2

DARK:
primary=#7AD9A3 onPrimary=#00391D primaryContainer=#00522C onPrimaryContainer=#A2F4C6
secondary=#8CCBA8 onSecondary=#003823 secondaryContainer=#0B4A30 onSecondaryContainer=#B8E6CE
tertiary=#9AD6B5 onTertiary=#003824 tertiaryContainer=#124C32 onTertiaryContainer=#B9EFD4
error=#8FD3A8 onError=#00210F errorContainer=#0F3D24 onErrorContainer=#B7ECC9
background=#000000 onBackground=#E8F4EC surface=#000000 onSurface=#E8F4EC
surfaceVariant=#102418 onSurfaceVariant=#B4CDC0
inverseSurface=#E8F4EC inverseOnSurface=#0B1811 inversePrimary=#006D3C
outline=#8FB8A0 outlineVariant=#4E7B60 scrim=#000000 surfaceTint=#7AD9A3
surfaceBright=#1B3524 surfaceDim=#000000 surfaceContainerLowest=#000000
surfaceContainerLow=#050B07 surfaceContainer=#0A140D surfaceContainerHigh=#101F15
surfaceContainerHighest=#162C1D

FIXED (same in both schemes):
primaryFixed=#CFF4DE primaryFixedDim=#9BE4BC onPrimaryFixed=#002110 onPrimaryFixedVariant=#00522C
secondaryFixed=#D7F2E4 secondaryFixedDim=#A5DCBF onSecondaryFixed=#002014 onSecondaryFixedVariant=#0A4E35
tertiaryFixed=#D8F0E0 tertiaryFixedDim=#A7D9BD onTertiaryFixed=#04200F onTertiaryFixedVariant=#1E4D34
```

Stock tokens (green-only, paired with icons/labels):
- Light: healthy text `#0B5D32`, low `#3D6B2A`, out `#0A1F14`; dark: healthy `#7AD9A3`, low `#B4D98E`, out `#E8F4EC` (all ≥4.5:1 on surface/background; low uses warning label + distinct icon).
- Chart palette: light `#006D3C,#1D6A48,#4E8C6B,#7FB89A,#B9DEC9`; dark `#7AD9A3,#5EB889,#3E8F67,#2B6B4C,#184D35`; negative/outlier charts use hatching/marker + text sign, never red/amber.
