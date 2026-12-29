# Database: applying migrations (for the project owner)


Migrations are in `supabase/migrations/` and are applied only by a person, never by the agent or the web app. Applied to the hosted project so far include `20261214000000_live_evidence.sql` and `20261213000000_live_board.sql` (2026-12-05, owner-approved). A newer agent against an older schema reports "does not support minute batches" and keeps using the after-clock-out path. Rollout order, checksums and the synthetic pilot: `docs/supabase/records/HOSTED_RELEASE_PACKET_LIVE_EVIDENCE.md`. Data contract: `docs/supabase/contracts/LIVE_EVIDENCE_CONTRACT.md`.
