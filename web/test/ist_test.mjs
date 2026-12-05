// Display-zone correctness: every instant stays UTC; it is converted once, by Intl, to IST for display; the workspace zone only decides which day a total belongs to.
import test from "node:test";
import assert from "node:assert/strict";
globalThis.window = { location: { origin: "http://127.0.0.1" }, dispatchEvent() {} }; globalThis.sessionStorage = { getItem() { return null; }, setItem() {}, removeItem() {} };
const ui = await import("../ui.js");
const { fmtTime, fmtClock, fmtDateTimeFull, viewDay, zoneNote, VIEW_TZ, VIEW_LABEL, localDay } = ui;

test("the display zone is IST", () => { assert.equal(VIEW_TZ, "Asia/Kolkata"); assert.equal(VIEW_LABEL, "IST"); });
test("18:31 UTC is 00:01 IST on the FOLLOWING date (midnight rollover)", () => {
  assert.equal(fmtClock("2026-12-05T18:31:00Z"), "00:01");
  assert.equal(fmtTime("2026-12-05T18:31:00Z"), "06 Dec, 00:01 IST");
  assert.equal(fmtDateTimeFull("2026-12-05T18:31:00Z"), "06 Dec 2026, 00:01:00 IST");
  assert.equal(viewDay("2026-12-05T18:31:00Z"), "2026-12-06");
  assert.equal(viewDay("2026-12-05T18:29:59Z"), "2026-12-05");
});
test("09:12:00 to 09:12:59 UTC is the 14:42 IST minute; 09:13:00 UTC is 14:43", () => {
  assert.equal(fmtClock("2026-12-05T09:12:00Z"), "14:42"); assert.equal(fmtClock("2026-12-05T09:12:59.999Z"), "14:42"); assert.equal(fmtClock("2026-12-05T09:13:00Z"), "14:43");
});
test("a converted value is never converted twice: the same instant formats identically from any representation", () => {
  const a = fmtDateTimeFull("2026-12-05T09:12:08Z"), b = fmtDateTimeFull("2026-12-05T14:42:08+05:30"), c = fmtDateTimeFull(new Date(Date.UTC(2026, 11, 5, 9, 12, 8)).toISOString());
  assert.equal(a, "05 Dec 2026, 14:42:08 IST"); assert.equal(b, a); assert.equal(c, a);
});
test("the half-hour offset and year boundaries", () => {
  assert.equal(fmtTime("2026-12-31T18:30:00Z"), "01 Jan, 00:00 IST"); assert.equal(fmtClock("2026-06-01T00:00:00Z"), "05:30");
});
test("legacy and missing values: absent is 'not recorded', never 1970 or 'Invalid Date'", () => {
  for (const v of [null, undefined, ""]) { assert.equal(fmtTime(v), "not recorded"); assert.equal(fmtClock(v), "not recorded"); assert.equal(fmtDateTimeFull(v), "not recorded"); }
  assert.equal(fmtDateTimeFull("2026-12-05T09:15:33+00:00"), "05 Dec 2026, 14:45:33 IST");   // a legacy row with an explicit offset
});
test("the workspace zone is separate: an explicit zone is honoured and labelled by its own name, days follow the workspace", () => {
  assert.match(fmtDateTimeFull("2026-12-05T18:31:00Z", "UTC"), /18:31:00 (UTC|GMT)/);
  assert.equal(localDay("2026-12-05T18:31:00Z", "UTC"), "2026-12-05");
  assert.equal(viewDay("2026-12-05T18:31:00Z"), "2026-12-06", "same instant, different DAY in the two zones: both are shown and labelled, neither is rewritten");
  assert.equal(localDay("2026-12-05T18:31:00Z", "Asia/Kolkata"), "2026-12-06");
});
test("both zones are named when they differ, and only IST when they are the same", () => {
  assert.match(zoneNote("UTC"), /IST/); assert.match(zoneNote("UTC"), /workspace timezone, UTC/);
  assert.doesNotMatch(zoneNote("Asia/Kolkata"), /workspace timezone/); assert.doesNotMatch(zoneNote(null), /workspace timezone/);
});
