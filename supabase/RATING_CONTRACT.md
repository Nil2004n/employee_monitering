# Activity-based rating (Phase 2B-1 F5)

Version `activity-rating/1`. Table `activity_ratings` is in the **prepared, unapplied** migration
`20261203000000_activity_windows.sql`. It exercises the contract with **versioned synthetic policies**; there is no
manager policy editor and no way for an employee to publish a rule to a workspace.

## What it is, and is not
A device-computed **activity-based rating**: how the observed, below-idle-threshold device time of a session was
categorized by a policy. It is **not output, not performance, not a ranking, and not a recommendation**; there is no
leaderboard and no comparison between people. It is **device-reported and owner-editable, not tamper-proof**. It is
kept apart from the log findings of `ANALYSIS_CONTRACT.md` and changes nothing about what they mean.

## Policy (local, synthetic in Phase 2B)
`policy.json` in the profile: `policyVersion`, `source` (for example `synthetic-local`), optional `workspace` (a
workspace code or `*`), `defaults` (`apps` and `domains` mapped to `productive|neutral|unproductive`) and `roles`
(overrides per role, same shape). **Everything not listed is uncategorized.** There is no built-in or universal list.
The role comes from `activity.role` (default `employee`). A role override beats the workspace default. An **explicit
domain rule beats the browser-app rule for the same interval**. The policy file is never uploaded; only its version and
source name travel with a result. In Phase 3 managers will own policies on the server (that design is open).

## Formula
```
rating = 100 x productive / (productive + neutral + unproductive)      (seconds)
```
Only **observed, categorized active time** counts: time with both signals read (idle source and foreground app) and
the idle counter below the threshold. **Not in the denominator:** idle time, unknown or unobserved time, breaks (they
are not running time at all), and uncategorized time. The value is stored unrounded; rounding is for display only.
Domain detail refines browser time: the seconds on a domain with an explicit rule move from the browser app's bucket to
the domain's bucket; no time is added.

## Sufficient data (MVP defaults, not validated performance thresholds)
- **Observation coverage** = time fully observed (both signals) / eligible running time (clock-in to clock-out minus
  breaks) must be >= 80 %.
- **Policy coverage** = categorized active time / observed active time must be >= 80 %.
- Otherwise, or with no denominator, the result is **`insufficient`**: `rating` is null, a `reason` says why, and the
  inputs are still stored. With no applicable policy no result is generated at all. A window without both signals
  enabled counts as not observed.

## Stored and uploaded (`activity_ratings`, one row per session; stable id)
`label` (always `activity-based rating`), `formula_version`, `policy_version`, `policy_source`, `role`, `status`
(`rated|insufficient`), `rating` (0-100, null unless rated), `reason`, `productive_ms`, `neutral_ms`,
`unproductive_ms`, `uncategorized_ms`, `idle_ms`, `uncovered_ms`, `eligible_running_ms`, `observed_ms`,
`observation_coverage`, `policy_coverage`, the two minimums used, `computed_at`, plus the session, tenant, workspace,
employee and device bindings. No application or domain name, no policy content. The database refuses a rated row
without a number, an insufficient row with one, a rating outside 0-100, a different label, and rows not bound to the
caller's own session (tested on a local database). It cannot check that the numbers match the windows.

## Display
`keyring rating` and the status line show the rating (or "insufficient data") **with** the durations, both coverage
values and minimums, the formula, policy and role, and the not-output disclaimer. Pending results are encrypted on the
device and upload after clock-out with the rest of the session.
