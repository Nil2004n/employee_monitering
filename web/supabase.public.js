// PUBLIC Supabase configuration for the browser: the ONE checked-in source of truth for the hosted project the web app talks to.
// Everything in this file is public by design (it is shipped to every browser). NEVER put a secret key, a service-role key, a database password or a connection string here:
// the dev server and the renderer refuse them (web/dev/public_config.mjs).
//
//   SUPABASE_URL              pinned to the reviewed project; any other value is refused.
//   SUPABASE_PUBLISHABLE_KEY  the project's PUBLISHABLE key (starts with "sb_publishable_"):
//                             Supabase dashboard -> Project Settings -> API Keys -> "Publishable key".
//
// >>> SETUP STEP: replace the placeholder value of SUPABASE_PUBLISHABLE_KEY below with the real publishable key, then run `npm run dev`. <<<
export const SUPABASE_URL = "https://peicgddznzeumuftieok.supabase.co";
export const SUPABASE_PUBLISHABLE_KEY = "sb_publishable_REPLACE_WITH_PROJECT_PUBLISHABLE_KEY";
