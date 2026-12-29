# Fix record: a new session inherited the previous session's events (found 2026-12-03, fixed locally in `b9a9ea3`)

**Scope:** local code, test and documentation only. No remote call was made, no remote record was read, edited or
repaired. This fix is a separate commit and is **not part of any workspace/Phase 3 change set**.

## Defect
`AgentService.clockIn` built the new session's event list with `withEvent(previousSession, CLOCK_IN)`. A second session
on the same profile therefore started with the first session's events. Found by the first dry run of the packaged agent
(two sessions, one profile, local mock). Effects, observed in the captured payloads:
- the second session's `session_events` upload contained the **first session's event ids under the second session's
  id**; with an upsert by id on a real database that would re-point (or be refused for) the first session's events;
- the second session's `eligible_running_ms` was 243,705 ms for an 81 s session, because the first session's running time
  was counted again, so its rating status and coverages were computed from the wrong denominator.
The defect dates from Phase 1 (`1bc1948`), not from the activity or rating work.

## Fix
A new session's event list is exactly `[CLOCK_IN]` (its own id). The previous closed session, its stored record and its
queued outbox snapshot are not touched by the next clock-in.

## Regression test
`ConsecutiveSessionsTest` (two consecutive sessions on one profile, each with CLOCK_IN, break, resume, CLOCK_OUT):
event ids disjoint (4 + 4); each uploaded event row carries its original session id; session 2's running time equals its
own two running segments (break excluded) and is not the sum with session 1; the queued snapshot of session 1 is
byte-identical after session 2 starts; replaying session 2 leaves every event row and the session 1 row unchanged and
adds nothing (8 events, 2 sessions). **It fails against the old code** (session 1's event list had 8 entries).

## Results after the fix (commit `b9a9ea3`)
Maven **281 tests, 0 failures** (280 + the regression test); Node 5/5; local PostgreSQL 18.4 SQL suite **202 PASS,
13 EDIT, 5 LIMIT** (unchanged; no SQL changed). Package rebuilt from `b9a9ea3`.

## Repeated two-session dry run (packaged agent, local mock, private UTS namespace, private keyring, screenshots off)
Setup: private user+UTS namespace with `hostname synthetic-f`; **private session bus and private gnome-keyring** (own
control and data directories, `GNOME_KEYRING_CONTROL` unset), synthetic Xvfb desktop with `xfwm4`, scripted idle source,
three windows (`notepad`, `chatapp`, `hiddenapp` with secret-looking titles), synthetic policy (`notepad` productive,
`chatapp` neutral, `hiddenapp` unlisted), mock server on 127.0.0.1.
| | Session 1 (controlled: notepad 12 s / chatapp 4 s cycles, a 10 s break in the middle) | Session 2 (notepad 6 s / unlisted app 14 s cycles) |
|---|---|---|
| events uploaded | 4 (CLOCK_IN, BREAK_START, RESUME, CLOCK_OUT), all session 1 | 2 (CLOCK_IN, CLOCK_OUT), all session 2 |
| event ids | 6 distinct ids across both sessions; each referenced by exactly one session | |
| `eligible_running_ms` | 98,828 (equals running time derived from its own events, break excluded) | 81,637 (equals its own) |
| productive / neutral / uncategorized (ms) | 62,533 / 24,140 / 10,088 | 34,204 / 0 / 46,266 |
| coverages | observation 0.9791, policy 0.8957 | observation 0.9857, policy 0.4251 |
| status, rating | **rated**, 72.14818917079137 (independent recompute from the uploaded windows: 72.1482) | **insufficient**, null, reason "less than 80% of observed active time is categorized by the policy" |
Device payload: exactly one device insert, `hostname=synthetic-f`; both device lookups used `synthetic-f`. The word `kali`
appears once, in the `os` field (`Linux 6.19.14+kali-amd64`, the kernel release string sent in every device row by
design), never as a hostname. No `SECRET`, `bank`, `private-chat`, `hiddenapp`, `http`, `://` or `/home` anywhere in the
payloads; the unlisted window appears only inside `OTHER`. Integer decisions agree with the stored statuses.
Note: the 10 s of session 1 uncategorized time is the time before the first scripted click (an unlisted foreground app).

## Evidence of impact on earlier uploads (local only; **not verified remotely**)
- The earlier live sessions inventoried in `docs/supabase/records/FIXTURES.md` each came from a fresh profile or test run; their event id lists
  are disjoint (no id appears under two sessions in the inventory), and no local outbox snapshot on this machine shares
  an event id with another session. This is **consistent with no impact but is not proof**: the bug needs a second
  session on one profile after a closed one, and no live record was read.
- Not in this approval (remote read-only, for a later one): list `session_events` whose `at` lies outside
  `[clock_in_at, clock_out_at]` of their session, and ids whose `session_id` differs from the session that contains the
  timestamp. Any finding would be reported; **no remote record is to be edited or repaired by this work.**

## Housekeeping
- The first dry run (before the private keyring was used) added **one** `KeyRing agent (data-key:…)` entry to the real
  login keyring (7 `keyring-agent` entries now); it is not identifiable with certainty and was **not deleted**, as
  instructed. The repeated run used a private keyring, which was discarded with its data directory.
- A first attempt at the private keyring discovered the real keyring daemon through an inherited
  `GNOME_KEYRING_CONTROL`; no agent had started, and the real keyring file's modification time was unchanged by it.
  `GNOME_KEYRING_CONTROL` is now unset in the harness.
- A very long profile path breaks the agent's Unix socket (the agent says so): the harness uses a short temporary
  directory, removed afterwards. All processes this run started were stopped; the user's own `xfwm4` and keyring daemon
  were untouched.
