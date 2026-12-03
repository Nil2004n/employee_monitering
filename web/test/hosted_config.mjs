// Hosted-mode configuration for the synthetic hosted browser harness: explicit mode, project pin, credentials file, redaction.
// Every check here FAILS CLOSED: any doubt raises Refusal and the harness stops before it sends a single request.
// Credentials are read only from a local file (mode exactly 0600, owned by the current user); never from argv, never printed.
import { openSync, closeSync, fstatSync, readFileSync, lstatSync, constants } from "node:fs";

export class Refusal extends Error {}

export const REVIEWED_REF = "peicgddznzeumuftieok";                       // the one reviewed project
export const REVIEWED_ORIGIN = `https://${REVIEWED_REF}.supabase.co`;
export const ROLES = ["M", "E1", "E2", "X", "O", "N"];                    // the synthetic identities of the packet
export const EMAIL_FOR = { M: "xyz-hub-m@example.com", E1: "xyz-hub-e1@example.com", E2: "xyz-hub-e2@example.com",
                           X: "xyz-hub-x@example.com", O: "xyz-hub-o@example.com", N: "xyz-hub-n@example.com" };
const ALLOWED_FLAGS = new Set(["--hosted", "--project", "--creds", "--mock-gateway"]);

/** Strict argument parser. Unknown flags (for example --password or --key) and positional arguments are refused and never echoed. */
export function parseArgs(argv) {
  const out = { hosted: false, project: null, creds: null, mock: null };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (!ALLOWED_FLAGS.has(a)) throw new Refusal(`unknown or unsupported argument (${/^--[a-z][a-z0-9-]{0,30}$/.test(a) ? a : "not echoed"}); credentials are never accepted on the command line`);
    if (a === "--hosted") { out.hosted = true; continue; }
    const v = argv[++i];
    if (v === undefined || v.startsWith("--")) throw new Refusal(`${a} needs a value`);
    if (a === "--project") out.project = v;
    if (a === "--creds") out.creds = v;
    if (a === "--mock-gateway") out.mock = v;
  }
  return out;
}

/** The harness has no default mode: hosted mode must be asked for, pinned to the reviewed project, with a credentials file. */
export function requireHosted(args) {
  if (!args.hosted) throw new Refusal("hosted mode must be requested explicitly with --hosted (the local demo test is web/test/e2e.mjs and stays the default)");
  if (args.project !== REVIEWED_REF) throw new Refusal(`--project must be exactly the reviewed project ref ${REVIEWED_REF}`);
  if (!args.creds) throw new Refusal("--creds <file> (a local file of mode 0600) is required");
  if (args.mock !== null && !/^http:\/\/127\.0\.0\.1:\d{2,5}$/.test(args.mock)) throw new Refusal("--mock-gateway must be a loopback address (http://127.0.0.1:PORT)");
  return { origin: REVIEWED_ORIGIN, mock: args.mock, credsPath: args.creds };
}

/** Reads the synthetic credentials. Rejects a missing file, a link, a non-regular file, any mode other than 0600, another owner,
 *  a size outside 2..4096 bytes, malformed JSON, missing or extra identities, a non-synthetic email, and weak or malformed passwords.
 *  Error messages name the rule and the identity only; they never contain a value from the file. */
export function loadCredentials(path) {
  let fd;
  try { fd = openSync(path, constants.O_RDONLY | constants.O_NOFOLLOW); }
  catch (e) { throw new Refusal(e.code === "ELOOP" ? "credentials file is a symbolic link" : e.code === "ENOENT" ? "credentials file is missing" : `credentials file cannot be opened (${e.code || "error"})`); }
  try {
    const st = fstatSync(fd);
    if (!st.isFile()) throw new Refusal("credentials path is not a regular file");
    if ((st.mode & 0o777) !== 0o600) throw new Refusal(`credentials file must have mode 0600 (found ${(st.mode & 0o777).toString(8).padStart(4, "0")})`);
    if (st.uid !== process.getuid()) throw new Refusal("credentials file must be owned by the current user");
    if (st.size < 2 || st.size > 4096) throw new Refusal("credentials file has an implausible size");
    let doc;
    try { doc = JSON.parse(readFileSync(fd, "utf8")); } catch { throw new Refusal("credentials file is not valid JSON"); }
    if (!doc || typeof doc !== "object" || Array.isArray(doc)) throw new Refusal("credentials file must be a JSON object");
    const keys = Object.keys(doc).sort().join(",");
    if (keys !== [...ROLES].sort().join(",")) throw new Refusal(`credentials file must contain exactly the identities ${ROLES.join(", ")}`);
    const out = {};
    for (const r of ROLES) {
      const c = doc[r];
      if (!c || typeof c.email !== "string" || typeof c.password !== "string" || Object.keys(c).sort().join() !== "email,password") throw new Refusal(`identity ${r} must have exactly email and password`);
      if (c.email !== EMAIL_FOR[r]) throw new Refusal(`identity ${r} must use the synthetic address ${EMAIL_FOR[r]}`);
      if (c.password.length < 20 || c.password.length > 200 || /[\s\u0000-\u001f]/.test(c.password)) throw new Refusal(`identity ${r} has a weak or malformed password`);
      out[r] = Object.freeze({ email: c.email, password: c.password });
    }
    return Object.freeze(out);
  } finally { closeSync(fd); }
}

/** Replaces every known secret and anything token-shaped in text that is about to be printed. */
export class Redactor {
  constructor(secrets = []) { this.secrets = [...secrets].filter((s) => typeof s === "string" && s.length >= 8); }
  add(s) { if (typeof s === "string" && s.length >= 8) this.secrets.push(s); }
  clean(text) {
    let t = String(text);
    for (const s of this.secrets) t = t.split(s).join("[redacted]");
    return t.replace(/eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]*/g, "[redacted-token]").replace(/sb_(publishable|secret)_[A-Za-z0-9_-]+/g, "[redacted-key]");
  }
}

/** Lstat helper for tests and for the harness's own preflight message (does not open the file). */
export function describeMode(path) { try { return (lstatSync(path).mode & 0o777).toString(8); } catch { return null; } }

/** The page's served configuration must be exactly the pinned origin and a publishable key, checked before any credential is typed. */
export function assertServedConfig(served, origin, key) {
  if (!served || served.apiUrl !== origin) throw new Refusal("the served configuration does not point at the pinned project origin");
  if (served.anonKey !== key || !String(served.anonKey).startsWith("sb_publishable_")) throw new Refusal("the served configuration does not carry the publishable key");
  return true;
}
