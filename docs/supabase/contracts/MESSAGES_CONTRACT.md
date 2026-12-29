# Direct messages: contract

Migration `20261221000000_messages.sql` (APPLIED to the hosted project 2026-12-23).
Decision taken (recommended in the plan, not yet confirmed by the owner): **messages stay inside one workspace.** Nothing crosses workspaces or organisations, so no cross-organisation policy is needed.
If cross-workspace direct messages are wanted later, that is a new policy decision (a person's workspaces can belong to different organisations), not a small change.

## Rules (all in the database)
* A conversation is between exactly **two** members of **one** workspace. One conversation per pair per workspace (`unique (workspace_id, pair_key)`).
* Only the two participants can read it. **No override for anyone, including the Owner.** The tables have no client privileges; every access is a function.
* Who may start one follows who a person can already see (the `hub_people` rule): Owner and Admins can write to any member; a Collaborator can write to the Owner and the Admins. Either side can then reply. Collaborators cannot write to each other.
* Reading and sending need the caller to be **still a member** of the workspace. Sending also needs the other person to still be a member.
* Deleted workspace: its conversations are invisible and refuse every call. Archived workspace: readable, but nobody can send or start one (SQLSTATE 55000). Restoring brings everything back.
* A message is 1 to 2000 characters of plain text (leading and trailing spaces and newlines trimmed; inner newlines kept), at most 30 per sender per minute (SQLSTATE 54000). The portal renders it as text with `white-space: pre-wrap`.
* Unread = messages from the other person after the caller's `last_read_seq`; sending a message marks everything up to it read for the sender.

## Functions (authenticated only)
`msg_start(workspace, with_employee)`, `msg_conversations()`, `msg_thread(conversation, limit, before_seq)`, `msg_send(conversation, body)`, `msg_mark_read(conversation)`, `msg_unread_count()`. `msg_participant` is internal and not executable by clients.

## Not built
Group or workspace-wide channels; editing or deleting a message; attachments; read receipts shown to the sender; push or email delivery (the portal polls every 10 s while the page is open and every 60 s for the sidebar badge); a retention rule; reporting or moderation.

## Verified (local only)
`supabase/tests/messages_isolation.sql`: 70 checks on a throwaway PostgreSQL 18; thirteen deliberate weakenings, twelve caught directly (the thirteenth, "unread counts the reader's own messages", is covered by a second layer: sending marks the sender's own messages read). Real Chromium: `web/test/e2e_messages.mjs` (15 checks).
