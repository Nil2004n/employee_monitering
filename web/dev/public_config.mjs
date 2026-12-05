// Loads and validates web/supabase.public.js (or the file named by KEYRING_PUBLIC_CONFIG, used by the automated tests with a dummy key).
// Frontend config may hold the pinned project URL and a PUBLISHABLE key only. Secret keys, service-role keys, legacy JWT keys, database passwords and connection strings are refused.
// Nothing here reads the environment for a key, contacts any server, or looks at a database.
import { pathToFileURL, fileURLToPath } from "node:url";
import path from "node:path";

export const PINNED_URL = "https://peicgddznzeumuftieok.supabase.co";
export const PLACEHOLDER_KEY = "sb_publishable_REPLACE_WITH_PROJECT_PUBLISHABLE_KEY";
export const DEFAULT_FILE = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../supabase.public.js");
export class SetupError extends Error {}
const rel = (file) => { const r = path.relative(process.cwd(), file); return r && !r.startsWith("..") ? r : file; };
const WHERE = (file) => `${rel(file)} (field SUPABASE_PUBLISHABLE_KEY)`;

export function validatePublicConfig(mod, file = DEFAULT_FILE) {
  const url = mod && mod.SUPABASE_URL, key = mod && mod.SUPABASE_PUBLISHABLE_KEY;
  if (typeof url !== "string" || url !== PINNED_URL) throw new SetupError(`SUPABASE_URL in ${rel(file)} must be exactly ${PINNED_URL} (got ${JSON.stringify(typeof url === "string" ? url.slice(0, 80) : url)}). Only the reviewed project is allowed.`);
  if (typeof key !== "string" || !key.trim()) throw new SetupError(`SUPABASE_PUBLISHABLE_KEY is missing. Set it in ${WHERE(file)} to the project's publishable key (Supabase dashboard, Project Settings, API Keys, "Publishable key").`);
  if (key !== key.trim()) throw new SetupError(`SUPABASE_PUBLISHABLE_KEY has leading or trailing whitespace (${WHERE(file)}).`);
  if (key === PLACEHOLDER_KEY || /REPLACE_WITH|PLACEHOLDER|YOUR_KEY/i.test(key)) throw new SetupError(`SUPABASE_PUBLISHABLE_KEY is still the placeholder. Replace it in ${WHERE(file)} with the project's publishable key (starts with sb_publishable_; Supabase dashboard, Project Settings, API Keys), then run npm run dev again.`);
  if (/^sb_secret_/.test(key)) throw new SetupError(`That is a SECRET key (sb_secret_...). Never put it in frontend config; it must not leave the server side. Use the sb_publishable_ key in ${WHERE(file)}.`);
  if (/^[a-z][a-z0-9+.-]*:\/\//i.test(key) || /postgres(ql)?:/i.test(key)) throw new SetupError(`That looks like a connection string. Frontend config takes the publishable key only (${WHERE(file)}); a database URL or password must never be used here.`);
  if (key.split(".").length === 3) {
    let role = "?"; try { role = JSON.parse(Buffer.from(key.split(".")[1], "base64url").toString("utf8")).role; } catch {}
    throw new SetupError(role === "service_role" ? `That is a service-role key. It bypasses all security and must never be in frontend config. Use the sb_publishable_ key in ${WHERE(file)}.`
                                                  : `Legacy JWT keys are not accepted. Use the project's sb_publishable_ key in ${WHERE(file)}.`);
  }
  if (!/^sb_publishable_[A-Za-z0-9_-]{16,}$/.test(key)) throw new SetupError(`SUPABASE_PUBLISHABLE_KEY is not an sb_publishable_ key (${WHERE(file)}). Expected sb_publishable_ followed by at least 16 letters, digits, _ or -.`);
  return { url, key };
}

export async function loadPublicConfig(file = process.env.KEYRING_PUBLIC_CONFIG || DEFAULT_FILE) {
  let mod; try { mod = await import(pathToFileURL(path.resolve(file)).href); } catch (e) { throw new SetupError(`cannot read the public config ${file}: ${e.message}`); }
  return validatePublicConfig(mod, path.resolve(file));
}
