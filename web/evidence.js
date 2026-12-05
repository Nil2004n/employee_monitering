// Phase 3b increments D, E, F: private screenshot timeline and viewer, log findings, app/domain activity and the app-category rating.
// Read-only. Each section loads on its own and reports its own loading, empty, denied and error states. The database decides who may read what.
import { config } from "./config.js";
import { mon, fetchEvidenceImage } from "./api.js";
import { h, explain, problem, note, loading, fmtTime, fmtClock, fmtDur } from "./ui.js";

const SEV = { info: "info", notice: "info", warning: "warn" };
const QUALITY = { sufficient: ["Sufficient evidence", ""], limited: ["Limited evidence", "info"], insufficient: ["Insufficient evidence", "warn"] };
const pct = (v) => v == null ? "n/a" : (Number(v) * 100).toFixed(1) + "%";
const kb = (n) => n >= 1048576 ? (n / 1048576).toFixed(1) + " MB" : Math.max(1, Math.round(n / 1024)) + " KB";
const table = (testid, heads, rows) => h("div", { class: "scroll" }, h("table", { "data-testid": testid }, h("thead", {}, h("tr", {}, heads.map((x) => h("th", { scope: "col", text: x })))), h("tbody", {}, rows)));
const badge = (t, c, id) => h("span", { class: "badge " + (c || ""), "data-testid": id || null, text: t });
const section = (label, testid, fill) => { const box = h("section", { "aria-label": label, "data-testid": testid }, h("h2", { text: label }), loading(label.toLowerCase())); fill(box).catch((e) => box.replaceChildren(h("h2", { text: label }), problem(explain(e)))); return box; };

// ------------------------------------------------------------------------------------------------ screenshots
export function screenshotSection(sid, tz) {
  return section("Screenshots", "screenshots", async (box) => {
    if (!config.features || !config.features.screenshots) { box.replaceChildren(h("h2", { text: "Screenshots" }), h("p", { "data-testid": "shots-disabled", text: "The screenshot viewer is disabled in this configuration. Private evidence is never shown here until it is separately approved." })); return; }
    let items = [], more = false, excluded = 0, own = false; const grid = h("div"), viewer = h("div", { "data-testid": "viewer", "aria-live": "polite" }), status = h("div");
    const load = async (before) => { const r = await mon.screenshots(sid, { limit: 24, before }); items = items.concat(r.items); more = r.more; excluded = r.excluded_unattributed; own = r.is_own; draw(); };
    const open = async (it) => {
      viewer.replaceChildren(loading("image"));
      try {
        const ref = await mon.screenshotRef(it.id);
        if (ref.object_present === false) { viewer.replaceChildren(h("p", { class: "problem soft", "data-testid": "viewer-missing", text: `The record of this screenshot (captured ${fmtTime(ref.at)}) exists, but its image was never stored, so there is nothing to show. This is a failed or incomplete upload, not a permission problem.` })); return; }
        const url = await fetchEvidenceImage(ref.object_path);
        viewer.replaceChildren(h("figure", { class: "card", "data-testid": "viewer-figure" }, h("img", { src: url, alt: `Screenshot captured at ${fmtClock(ref.at)} (${ref.width_px} by ${ref.height_px} pixels)`, "data-testid": "viewer-image", width: ref.width_px, height: ref.height_px }),
          h("figcaption", { class: "hint", "data-testid": "viewer-times", text: `Captured ${fmtTime(ref.at)}; received by the server ${ref.received_at ? fmtTime(ref.received_at) : "(time not recorded)"}. Private evidence: fetched with your own sign-in for this view; closing removes it from the page.` }),
          h("button", { type: "button", "data-testid": "viewer-close", text: "Close image", onclick: () => viewer.replaceChildren() })));
        viewer.querySelector("img").focus?.();
      } catch (e) { viewer.replaceChildren(h("p", { class: "problem", role: "alert", "data-testid": e && (e.status === 401 || e.status === 403) ? "viewer-denied" : "viewer-error", text: e && (e.status === 401 || e.status === 403) ? "You do not have permission to view this image (it may belong to someone whose monitoring you no longer have access to)." : e && e.status === 404 ? "The image file could not be found on the server, although its record exists." : explain(e) })); }
    };
    const draw = () => {
      grid.replaceChildren(...[
        items.length ? h("ul", { class: "shots", "data-testid": "timeline" }, items.map((it) => h("li", { class: "card", "data-testid": "shot", "data-id": it.id },
          h("strong", { "data-testid": "shot-captured", text: `Captured ${fmtClock(it.at)}` }), h("span", { class: "small", "data-testid": "shot-received", text: ` · received ${it.received_at ? fmtClock(it.received_at) : "unknown"} · ${it.width_px}×${it.height_px}, ${kb(it.bytes)}${it.upload_state !== "done" ? ", upload " + it.upload_state : ""}` }), " ",
          h("button", { type: "button", class: "link", "data-testid": "view-shot", text: "View image", onclick: () => open(it) }))))
          : h("p", { "data-testid": "shots-empty", text: "No screenshots were uploaded for this session. That is expected when screenshots were off, when the session ended before the first capture was due (the first screenshot is taken one capture interval after clock-in), or when images are still waiting on the employee's computer to upload after clock-out. None of these is an upload error." }),
        more ? h("button", { type: "button", "data-testid": "shots-older", text: "Load older screenshots", onclick: async (ev) => { ev.target.disabled = true; try { await load(items[items.length - 1].at); } catch (e) { status.replaceChildren(problem(explain(e))); } } }) : null,
        excluded ? h("p", { class: "problem soft", "data-testid": "shots-excluded", text: `${excluded} screenshot${excluded === 1 ? " was" : "s were"} not shown because the workspace or employee it was recorded for is missing or different from this session's. That is a limitation of the record, not a decision; nothing is shown when the attribution is unclear.` }) : null].filter(Boolean));
    };
    await load();
    box.replaceChildren(h("h2", { text: "Screenshots" }), note("Private evidence of one display, taken only while the session ran. Thumbnails are not generated: each image is requested on demand with your own sign-in and re-authorized every time. Images normally upload after clock-out; a person who also turned on live screenshots sends them during the session."), grid, viewer, status);
  });
}

// ------------------------------------------------------------------------------------------------ log findings
function findingCard(f, tz) {
  const [q, qc] = QUALITY[f.evidence_quality] || [f.evidence_quality, "warn"];
  return h("li", { class: "card", "data-testid": "finding", "data-rule": f.rule_id },
    h("strong", { text: f.rule_id }), " ", badge(f.severity, SEV[f.severity] || "", "sev"), " ", badge(q, qc, "quality"), f.identifier ? h("span", { class: "small", text: ` application: ${f.identifier}` }) : null,
    h("p", { text: f.explanation }),
    Object.keys(f.evidence || {}).length ? h("p", { class: "small", "data-testid": "evidence", text: "Supporting counts: " + Object.entries(f.evidence).map(([k, v]) => `${k.replace(/_/g, " ")} ${typeof v === "object" ? JSON.stringify(v) : v}`).join("; ") }) : null,
    h("p", { class: "small", text: `Observed ${fmtTime(f.window_start)} to ${fmtClock(f.window_end)}; input coverage ${pct(f.coverage && f.coverage.ratio)}; received by the server ${fmtTime(f.received_at)}.` }),
    h("p", { class: "small", text: "Limitations: " + f.limitations }));
}
export function findingsSection(sid, tz) {
  return section("Log findings", "findings", async (box) => {
    const d = await mon.findings(sid, 50); const head = [h("h2", { text: "Log findings" }), note("Findings describe the device (crashes, restarts, pressure, outages), not the employee's work. Device-reported and editable by the employee; not tamper-proof and not proof. They upload after clock-out.")];
    if (d.state === "no_records") { box.replaceChildren(...head, h("p", { "data-testid": "findings-none-recorded", text: "No log analysis was uploaded for this session (log monitoring is off by default, or nothing was uploaded). That is different from \"no findings\": nothing was analysed." })); return; }
    const w = d.windows, src = Object.entries(w.sources || {}).map(([k, st]) => `${k}: ` + Object.entries(st).map(([s, c]) => `${s.toLowerCase()} in ${c} window${c === 1 ? "" : "s"}`).join(", "));
    const summary = h("div", { class: "card", "data-testid": "findings-summary" }, h("p", { text: `${w.window_count} analysed window${w.window_count === 1 ? "" : "s"} (${fmtDur(w.window_ms)} of log time; ${fmtDur(w.observed_ms)} observed). Average input coverage ${pct(w.coverage_avg)}, lowest ${pct(w.coverage_min)}; ${w.complete_windows} window${w.complete_windows === 1 ? "" : "s"} complete.` }),
      h("p", { class: "small", "data-testid": "sources", text: "Source availability: " + (src.join("; ") || "not reported") }));
    const by = (pred) => d.findings.filter(pred);
    const groups = [["Observed (counted facts)", "g-observed", by((f) => f.kind === "observation" && f.dimension !== "monitoring_quality" && f.dimension !== "output")],
      ["Inferred (worded as coincidence, never as cause)", "g-inferred", by((f) => f.kind === "interpretation" && f.dimension !== "output")],
      ["Monitoring quality (what was not observed)", "g-quality", by((f) => f.dimension === "monitoring_quality")],
      ["Output", "g-output", by((f) => f.dimension === "output")]];
    const body = [...head, summary];
    if (d.state === "no_findings") body.push(h("p", { "data-testid": "findings-none", text: "Log analysis ran and produced no findings. That is a result about the device, shown with its coverage above; it is not a statement about the employee's work." }));
    for (const [title, id, list] of groups) if (list.length) body.push(h("h3", { text: title }), h("ul", { class: "findings", "data-testid": id }, list.map((f) => findingCard(f, tz))));
    if (d.findings.some((f) => f.dimension === "output")) body.push(note("Logs cannot establish what was delivered. Reviewed submissions do; see the tasks area.", "output-note"));
    if (d.excluded_windows || d.excluded_findings) body.push(h("p", { class: "problem soft", "data-testid": "findings-excluded", text: `${d.excluded_windows} window(s) and ${d.excluded_findings} finding(s) were not shown because their workspace or employee binding is missing or different from this session's.` }));
    box.replaceChildren(...body);
  });
}

// ------------------------------------------------------------------------------------------------ app/domain activity and rating
const timeRows = (t) => [["Below the idle threshold (some input within the last " + fmtDur(t.idle_threshold_ms) + "; not an amount of input)", t.below_threshold_ms], ["Idle (no input for the threshold or longer)", t.idle_ms],
  ["Unknown (the idle source was unsupported, denied or failed; never counted as idle)", t.unknown_ms], ["Unobserved (no reading at all)", t.unobserved_ms]];
export function activitySection(sid, tz) {
  return section("Application and domain activity", "activity", async (box) => {
    const [a, r] = await Promise.all([mon.activity(sid), mon.rating(sid)]);
    const out = [h("h2", { text: "Application and domain activity" }), note("Device-reported and editable by the employee; not tamper-proof. Application, idle and domain monitoring are separate consents and off by default. No window titles or web addresses are recorded.")];
    if (a.state === "no_records") out.push(h("p", { "data-testid": "activity-none", text: "No application or idle activity was uploaded for this session. That is a gap in monitoring, not zero activity." }));
    else {
      const t = a.totals;
      out.push(h("p", { "data-testid": "activity-obs", text: `${t.windows} one-minute windows; observed with every enabled signal for ${fmtDur(t.fully_observed_ms)}. Sources: ${t.sources.map((s) => `idle ${s.idle}, application ${s.app}`).join("; ")}.` }),
        table("time-classes", ["Class of observed time", "Duration"], timeRows(t).map(([k, v]) => h("tr", { "data-testid": "time-class" }, h("td", { text: k }), h("td", { text: fmtDur(v) })))));
      const names = (list, what) => table(what, [what === "apps" ? "Application" : "Domain", "Below threshold", "Idle", "Unclassified"], list.map((x) => h("tr", { "data-testid": what === "apps" ? "app-row" : "domain-row" }, h("th", { scope: "row", text: x.name === "OTHER" ? "OTHER (not on the approved list)" : x.name }), h("td", { text: fmtDur(x.below_threshold_ms) }), h("td", { text: fmtDur(x.idle_ms) }), h("td", { text: fmtDur(x.unclassified_ms) }))));
      out.push(h("h3", { text: "Applications (top 20 by observed time)" }), a.apps.length ? names(a.apps, "apps") : h("p", { text: "No application time was recorded." }));
      out.push(h("h3", { text: "Domains" }), a.domains.length ? names(a.domains, "domains") : h("p", { "data-testid": "domains-none", text: t.domains_enabled ? "Domain monitoring was on, but no domain time was recorded." : "Domain monitoring was off for this session." }),
        note("Domain detail refines the browser's application time and never adds time. Chromium domain uploads have not been verified on the hosted project (Phase A did not exercise them); treat this table as locally verified only.", "domain-limit"));
      if (t.browser_domain_unavailable_ms > 0) out.push(note(`Browser in the foreground with no usable domain: ${fmtDur(t.browser_domain_unavailable_ms)}.`));
      if (a.excluded_windows) out.push(h("p", { class: "problem soft", text: `${a.excluded_windows} activity window(s) were not shown because their workspace or employee binding is missing or different from this session's.` }));
    }
    out.push(h("h2", { text: "App-category rating" }));
    if (r.state === "no_rating") out.push(h("p", { "data-testid": "rating-none", text: "No rating was uploaded for this session. A missing rating is not zero: it means none was computed, for example because no category policy applied on the device." }));
    else {
      const cov = (label, v, min, id) => h("li", { "data-testid": id }, `${label}: ${pct(v)} (minimum ${pct(min)}) `, badge(Number(v) >= Number(min) ? "meets the minimum" : "below the minimum", Number(v) >= Number(min) ? "" : "warn"));
      out.push(r.state === "rated" ? h("p", { class: "rating", "data-testid": "rating-value", text: `App-category rating: ${Number(r.rating).toFixed(1)} / 100` }) : h("p", { class: "rating", "data-testid": "rating-insufficient", text: `Insufficient data: no rating. ${r.reason}.` }),
        h("ul", { class: "chips" }, cov("Observation coverage (time read with both signals, of eligible running time)", r.observation_coverage, r.min_observation_coverage, "cov-obs"), cov("Policy coverage (observed active time that a category policy covers)", r.policy_coverage, r.min_policy_coverage, "cov-policy")),
        table("rating-parts", ["Category", "Duration"], [["Productive", r.productive_ms], ["Neutral", r.neutral_ms], ["Unproductive", r.unproductive_ms], ["Uncategorized (no policy rule; not in the rating)", r.uncategorized_ms], ["Idle (not in the rating)", r.idle_ms], ["Eligible running time not observed with both signals", r.uncovered_ms]].map(([k, v]) => h("tr", { "data-testid": "rating-part" }, h("td", { text: k }), h("td", { text: fmtDur(v) })))),
        h("p", { class: "small", "data-testid": "rating-meta", text: `Formula ${r.formula_version}; policy ${r.policy_version} (source: ${r.policy_source}); role ${r.role}; computed ${fmtTime(r.computed_at)} on the device, received ${fmtTime(r.received_at)}.` }),
        note("This is an app-category rating: the share of observed, categorized active time that a policy puts in the productive category. It is not performance and not output. The policy is a synthetic local file in this version (managers do not edit or deliver policies yet). Device-reported and editable by the employee; not tamper-proof. No ranking and no recommendation is made from it.", "rating-limits"));
    }
    box.replaceChildren(...out);
  });
}
