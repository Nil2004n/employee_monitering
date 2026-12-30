# Activity-based rating (Phase 2B-1 F5)

Version `activity-rating/1`. Table `activity_ratings` is in the migration
`20261203105755_activity_windows.sql` (**applied to the hosted project 2026-12-03**; formerly `20261203000000`). It exercises the contract with **versioned synthetic policies**; there is no
manager policy editor and no way for an employee to publish a rule to a workspace.

## What it is, and is not
A device-computed **activity-based rating**: how the observed, below-idle-threshold device time of a session was
categorized by a policy. It is **not output, not performance, not a ranking, and not a recommendation**; there is no
leaderboard and no comparison between people. It is **device-reported and owner-editable, not tamper-proof**. It is
kept apart from the log findings of `docs/supabase/contracts/ANALYSIS_CONTRACT.md` and changes nothing about what they mean.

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

## When and how the threshold decision is made
The agent decides at clock-out, on **exact integer milliseconds**, never on rounded coverage values: observation is
sufficient when `observed_ms * 5 >= eligible_running_ms * 4` (80 % exactly passes), policy coverage is sufficient when
`(productive+neutral+unproductive) * 5 >= (productive+neutral+unproductive+uncategorized) * 4`, and the denominator is
positive. The stored `observation_coverage` and `policy_coverage` are **rounded display values** (4 decimals) derived
from the same integers; a value that rounds to 0.8000 can still be below the floor (for example 79,999 of 100,000).
The **database repeats the identical integer decision**: a row is `rated` if and only if all three conditions hold, so a
client cannot mark a below-floor row `rated`, cannot hide a qualifying one as `insufficient`, and cannot lower the floors
(`min_*` must equal 0.8 for `activity-rating/1`).

## Sufficient data (MVP defaults, not validated performance thresholds)
- **Observation coverage** = time fully observed (both signals) / eligible running time (clock-in to clock-out minus
  breaks) must be >= 80 %.
- **Policy coverage** = categorized active time / observed active time must be >= 80 %.
- Otherwise, or with no denominator, the result is **`insufficient`**: `rating` is null, a `reason` says why, and the
  inputs are still stored. With no applicable policy no result is generated at all. A window without both signals
  enabled counts as not observed.

## Stored and uploaded (`activity_ratings`: **one rating per session per formula version**; stable id)
`label` (always `activity-based rating`), `formula_version`, `policy_version`, `policy_source`, `role`, `status`
(`rated|insufficient`), `rating` (0-100, null unless rated), `reason`, `productive_ms`, `neutral_ms`,
`unproductive_ms`, `uncategorized_ms`, `idle_ms`, `uncovered_ms`, `eligible_running_ms`, `observed_ms`,
`observation_coverage`, `policy_coverage`, the two minimums used, `computed_at`, plus the session, tenant, workspace,
employee and device bindings. No application or domain name, no policy content.

**Database enforcement (tested on local PostgreSQL 18.4, not yet on the project):** the ownership bindings; uniqueness
of (`session_id`, `formula_version`) (an exact replay with the same id still upserts; a second id for the same session
and formula is rejected); `status`/`rating` consistency; the rating equals `100 x productive / denominator` to the
stored rounding; both coverages agree with the integers; `uncovered_ms = max(0, eligible - observed)`; the threshold
decision above; the minimums fixed at 0.8; the reason is one or more of three fixed phrases and only on `insufficient`
rows; `policy_source` is `synthetic-local` (the only supported value); `policy_version` matches
`[A-Za-z0-9][A-Za-z0-9._-]{0,59}`; `role` matches `[a-z0-9._-]{1,40}`; a fixed label and formula version.

**Still agent-side or unprovable by the database:** that `productive_ms` etc. are the true categorized durations (the
database only checks internal consistency, so an owner can move time between buckets and edit the rating consistently);
that `eligible_running_ms` and `observed_ms` match the session and its windows; that the policy applied was real or
who issued it (`policy_source` and `policy_version` do **not** prove a manager issued a policy); the domain-over-app
attribution; the categorization itself. A rating is device-reported and owner-editable, not tamper-proof.

## Display
`keyring rating` and the status line show the rating (or "insufficient data") **with** the durations, both coverage
values and minimums, the formula, policy and role, and the not-output disclaimer. Pending results are encrypted on the
device and upload after clock-out with the rest of the session.
