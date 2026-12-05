// The Node renderer (used by npm run dev) must produce exactly what the reviewed Python renderer produces: CSP strings, config and every served file.
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, readdirSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { csp, build, FILES, REVIEWED_ORIGIN } from "../dev/render.mjs";
const KEY = "sb_publishable_ABCDEFGHIJKLMNOPQRSTUV";
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); };
const py = (code) => execFileSync("python3", ["-I", "-c", code], { cwd: path.resolve(import.meta.dirname, "../dev"), encoding: "utf8" });
for (const mode of ["demo", "hosted-test"]) {
  const a = JSON.parse(py(`import json, sys; sys.path.insert(0, '.'); import render; print(json.dumps([render.csp('${mode}'), render.csp('${mode}', header=True)]))`));
  check(`${mode}: meta and header CSP strings are identical`, a[0] === csp(mode) && a[1] === csp(mode, true), JSON.stringify(a));
  const dp = mkdtempSync(path.join(tmpdir(), "rp-")), dn = mkdtempSync(path.join(tmpdir(), "rn-"));
  try {
    execFileSync("python3", ["-I", "dev/render.py", "--mode", mode, "--out", dp], { cwd: path.resolve(import.meta.dirname, ".."), env: { ...process.env, HUB_PUBLISHABLE_KEY: KEY }, stdio: "pipe" });
    build(mode, dn, KEY);
    const names = readdirSync(dp).sort(); const same = JSON.stringify(names) === JSON.stringify(readdirSync(dn).sort());
    check(`${mode}: the two builds contain the same files`, same, JSON.stringify([names, readdirSync(dn).sort()]));
    check(`${mode}: every file is byte-identical`, names.every((n) => readFileSync(path.join(dp, n)).equals(readFileSync(path.join(dn, n)))), names.filter((n) => !readFileSync(path.join(dp, n)).equals(readFileSync(path.join(dn, n)))).join(","));
  } finally { rmSync(dp, { recursive: true, force: true }); rmSync(dn, { recursive: true, force: true }); }
}
const pyFiles = JSON.parse(py("import json, sys; sys.path.insert(0, '.'); import render; print(json.dumps(render.FILES))"));
check("the file lists are identical (a new web file must be added to both renderers)", JSON.stringify(pyFiles) === JSON.stringify(FILES), JSON.stringify(pyFiles));
check("the hosted-test origin is the one reviewed origin", csp("hosted-test").includes(REVIEWED_ORIGIN) && !csp("demo").includes("supabase"));
console.log(`\n${total - failed}/${total} renderer parity checks passed`); process.exit(failed ? 1 : 0);
