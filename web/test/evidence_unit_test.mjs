// Pure rendering rules for evidence: unavailable is never zero or blank, network counters are readable and aggregated, receipt wording uses real receipt times, minute batches are filed
// by observed minute in IST.
import test from "node:test";
import assert from "node:assert/strict";
globalThis.window = { location: { origin: "http://127.0.0.1" }, dispatchEvent() {} }; globalThis.sessionStorage = { getItem() { return null; }, setItem() {}, removeItem() {} };
globalThis.document = { createElement: () => ({ setAttribute() {}, append() {}, replaceChildren() {} }), createTextNode: (t) => ({ t }) };
const { cpuList, networkSummary, receiptText } = await import("../telemetry.js");
const { minuteHeading, groupByDay, countsText } = await import("../minutes.js");
const { receivedText } = await import("../time.js");

test("blank process CPU values are 'unavailable', not blank and not zero", () => {
  assert.match(cpuList([null, null, null]), /unavailable/);
  assert.doesNotMatch(cpuList([null, null]), /0|,\s*,/);
  assert.equal(cpuList([3.2, 2.9]), "top CPU (% of one core): 3.2, 2.9");
  assert.match(cpuList([3.2, null, 0]), /3\.2, 0 \(1 more unavailable\)/);   // a real 0 stays 0; the missing one is counted as unavailable
  assert.equal(cpuList([]), "no process readings"); assert.equal(cpuList(undefined), "no process readings");
  assert.match(cpuList(["", ""]), /unavailable/);
});
test("network counters: one aggregate line, per-interface values kept behind a toggle, nothing new exposed", () => {
  const n = networkSummary([{ name: "eth0", rx_bytes_total: 3_000_000, tx_bytes_total: 2_900_000 }, { name: "docker0", rx_bytes_total: 0, tx_bytes_total: 0 }, { name: "veth1", rx_bytes_total: 1024, tx_bytes_total: 2048 }]);
  assert.match(n.line, /^3 interfaces: received 2\.9 MiB, sent 2\.8 MiB in total \(cumulative counters/);
  assert.equal(n.rows.length, 3); assert.ok(n.rows.every((r) => /received .*, sent /.test(r)));
  assert.match(networkSummary([{ name: "a", rx_bytes_total: null, tx_bytes_total: 5 }]).line, /received unavailable, sent unavailable/);
  assert.equal(networkSummary([]).line, "no interface counters");
});
test("telemetry receipt wording is from the samples' own arrival, with a range for batches and 'unknown' when absent", () => {
  assert.match(receiptText({ received_at: "2026-12-05T09:15:40Z", first_received_at: "2026-12-05T09:15:40Z" }), /^Received by the server 05 Dec, 14:45 IST\.$/);
  assert.match(receiptText({ received_at: "2026-12-05T09:15:40Z", first_received_at: "2026-12-05T09:13:03Z" }), /between 05 Dec, 14:43 IST and 05 Dec, 14:45 IST \(in batches\)/);
  assert.equal(receiptText({}), "Receipt time unknown for this record."); assert.equal(receiptText({ received_at: null }), "Receipt time unknown for this record.");
  assert.doesNotMatch(receiptText({ received_at: "2026-12-05T09:15:40Z" }), /after clock-out/, "the page no longer asserts a timing it did not measure");
});
test("the session row's receipt is labelled live only when it really arrived before the clock-out", () => {
  assert.match(receivedText({ received_at: "2026-12-05T09:12:13Z", clock_out_at: "2026-12-05T09:15:33Z" }), /14:42:13 IST \(while the session was running: a live update\)/);
  assert.match(receivedText({ received_at: "2026-12-05T09:15:38Z", clock_out_at: "2026-12-05T09:15:33Z" }), /after clock-out/);
  assert.match(receivedText({ received_at: "2026-12-05T09:12:13Z", clock_out_at: null }), /while the session was running/);
  assert.equal(receivedText({}), "not recorded");
});
test("minute headings are IST and a retry keeps its minute", () => {
  assert.equal(minuteHeading("2026-12-05T09:12:00Z"), "14:42 IST");
  const rows = [{ minute_start: "2026-12-05T18:29:00Z" }, { minute_start: "2026-12-05T18:30:00Z" }, { minute_start: "2026-12-05T18:31:00Z" }];
  const days = groupByDay(rows);
  assert.deepEqual(days.map((d) => [d.day, d.items.length]), [["2026-12-05", 1], ["2026-12-06", 2]], "the IST day changes at 18:30 UTC");
  assert.equal(countsText({ telemetry: 3, probes: 1, findings: 0 }), "3 CPU/RAM readings, 1 device probes"); assert.equal(countsText({}), "no records");
});
