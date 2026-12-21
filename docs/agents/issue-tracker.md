# Issue tracker: Local Markdown

Publish by creating files under `.scratch/<feature-slug>/` as needed.
Keep specs in `spec.md` and each ticket in `issues/NN-<slug>.md`,
numbered from `01`. Fetch tickets by path or by number within a feature.

Put `Status:` near the top using `triage-labels.md`. Append discussion
under `## Comments`. Exclude credentials and live business data.

## Wayfinding

Keep notes, decisions and open questions in `map.md`. Give each child
ticket a `Type:` of `research`, `prototype`, `grilling` or `task`.
List dependencies as `Blocked by: 01, 02`.

Choose the lowest-numbered open, unclaimed child whose blockers are
all resolved. Save `Status: claimed` before starting. Append the result
under `## Answer`, set `Status: resolved`, then add a summary and link
under `## Decisions so far` in `map.md`.
