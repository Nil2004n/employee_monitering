# Web portal: installation


Static ES modules, no build step, Node 22+. `web/supabase.public.js` holds the project URL and the **publishable** key only (never a secret or service-role key).
```
npm run dev            # frontend at http://127.0.0.1:8787/ talking to the hosted project
```
Restart it after pulling changes. All times are shown in **IST (UTC+05:30)** and labelled; stored times are UTC; the workspace timezone only decides which day or week a timesheet total belongs to.

Owners and Admins with monitoring access get Sessions & timesheets, a Live tab, minute batches, and the private screenshot viewer. Access is enforced by the database, not the page.
