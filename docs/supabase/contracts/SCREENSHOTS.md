# Screenshots: behaviour, states and retention (Phase 2B-1 F6)

## Consent and scope
Screenshots are **off until the employee runs `keyring screenshots on`** (or uses the window's own button), which shows
a disclosure naming the interval, the selected display and whether redaction is on. The consent records its exact
version (`screenshots/3:interval=<s>:blur=<px>`): changing the interval, the redaction setting or the disclosure text asks again.
**Renewed acknowledgment (version 3).** The earlier text (`screenshots/2` and before) said the uploaded images are readable by "only you". That is not what the hosted
storage policy allows (see "Who can read uploaded images"). Version 3 states the real rules, and **an opt-in recorded under any earlier version is not honoured**:
capture stays off, the stored file is not rewritten or deleted, and `keyring status`, `keyring screenshots status` and the window say that a renewed acknowledgment is
required. Nothing is captured until the person runs `keyring screenshots on` (or uses the window's button) and types `yes` to the new text. Any other answer, no terminal
without `--yes`, or a stale acknowledgment leaves screenshots off and changes no setting of any other collector. Already captured, not yet uploaded images are not deleted.
This is a change from earlier builds, which captured without a separate consent; after upgrading, screenshots stay
off until enabled. Capture happens only while a session is RUNNING, bound and not pending recovery; never during a
break or after clock-out; no back-fill (the shot clock restarts at resume).

## Selected display
- **X11 only** (AWT Robot). One display, chosen explicitly (`screenshot.display` or the window's Display field).
- The first successful capture after a selection **pins the display's signature** (`WxH@x,y[:primary]`) in the profile.
- If the selected index no longer exists, or now holds a display with a different signature, capture **PAUSES** and
  says why. It **never captures another display**. It resumes by itself when the pinned display is back, or after a
  new explicit selection (which clears the pin).
- Limit: the signature is size, origin and primary flag. Two displays that swap places with identical geometry cannot
  be told apart.

## States (shown by `keyring status`, `keyring screenshots status` and the window)
`OFF` (no consent), `IDLE` (nothing attempted yet), `OK`, `PAUSED` (selected display gone or changed), `UNSUPPORTED`
(headless, Wayland, unreachable display), `DENIED` (permission), `FAILED` (error, blank frame, invalid frame, store
full). Each carries a reason.

## Frames that never become evidence
A blank (single-colour) frame (locked or switched-off screen, or missing screen-recording permission); an empty or
non-JPEG image; zero dimensions; a checksum that does not match the bytes; a capture that finished after a break,
clock-out or collector stop; one that exceeds the local evidence cap.

## Redaction (optional)
`screenshot.blur-px=N` (1-64; 0 = off, the default) pixelates the capture **in memory before it is encoded**, so the
checksum, the local copy and the upload are all of the pixelated image. If redaction fails there is **no capture**:
no unredacted fallback is kept. Pixelation reduces the readability of text; layout, colours and large shapes remain.
It is **not** a promise that sensitive content is removed.

## Storage, checksums, upload
JPEG bytes are encrypted at rest on the device (AES-GCM with the OS key store), SHA-256 of the stored bytes is kept in
the metadata, objects upload to the private `evidence` bucket at `<auth uid>/<session>/<shot>.jpg` (no public URL; read access is described next), metadata rows follow, and the local copy is deleted only after the server confirmed the whole session.

## Who can read uploaded images (as enforced by the hosted storage policy)
Enforced in the database (`evidence owner read` and `evidence_workspace_read` on `storage.objects`, and `mon_can_read`), not by any web page:
- **You**, with your own account (your own folder).
- **The Owner and any Admin of the workspace the session was recorded in, if they have monitoring access** (the workspace Owner grants it; membership rows that predate the
  setting keep access for their existing Owners and Admins), and **only while you are a current member of that workspace**.
- **Nobody else**: not other members (Collaborators), not other workspaces, organisations or tenants, not anonymous visitors. Peers cannot read your image rows either.
- **Infrastructure:** people with administrator access to the project's database or Storage console (or its service credentials) can read everything; no policy limits them.
**Switching the web viewer off does not remove this access.** The hosted web app's screenshot viewer is ENABLED (`features.screenshots = true`, owner decision 2026-12-05). The viewer shows an image only if the database already allows that reader (same policy as the API); it adds no access. Turning
screenshots off on the device stops new captures; it does not delete images that were already uploaded.

## Retention: what is actually enforced
- **On the device:** a session's images are deleted after confirmed upload; unlisted or damaged files move to
  `quarantine/`; the local evidence cap (`collect.max-store-mb`, default 256) stops further captures with a visible error.
  Nothing deletes existing evidence in this task.
- **On the server: nothing.** There is no lifecycle rule, scheduled deletion or per-workspace retention period; images
  stay until someone deletes them. A per-workspace retention policy needs a server-side job and is **not implemented** (the Phase 3 role model now exists). Retention, consent and local-law review remain an unresolved prerequisite.

## Not implemented / not verified
Wayland capture through the desktop portal; macOS Screen Recording permission detection; Windows; multi-display capture
(only one explicitly selected display is ever captured); a real multi-monitor X11 layout (AWT could not start on two
X screens in the test environment); randomized capture intervals; any live upload of the new states.

## Viewer states and in-session upload (release candidate)
The viewer tells these apart and never presents them as one state: no screenshots (expected when capture was off, when the session ended before the first capture was due - the first capture is one interval after clock-in - or while images still wait to upload after clock-out); a record whose image was never stored (`object_present=false`: failed/incomplete upload, not a permission problem); permission refused (401/403, including access withdrawn since the list was loaded); object not found (404). Capture time and server receive time are shown separately. Thumbnails are not generated and images are fetched one at a time on demand with the viewer's own sign-in (bounded; nothing is prefetched).
**In-session upload is a separate consent** (`keyring live-screenshots on`, `live-screenshots/1`; also needs the screenshots consent and `live-evidence`). An opt-in for after-clock-out upload is not consent to this. It applies from the next clock-in and only to screenshots captured after it was given; it never changes the capture interval. Storage policy is unchanged: the employee reads their own folder; an Owner/Admin reads an object only through `mon_can_read_object` (monitoring access + attributed session); tested with ordinary roles for an Admin without monitoring access, a peer, another workspace, another organisation, a signed-out caller and access withdrawn before the next request.

## Display selection (version 4)
Default is **automatic**: exactly one display, the primary one, detected at every capture (never several; a second monitor is not captured; if the primary changes, the new primary is the one captured; if none is detected, capture pauses). `keyring screenshots display N` selects one display explicitly, and then the strict behaviour applies: capture pauses if that display disappears or changes and never switches to another. The consent version is `screenshots/4:interval=<s>:blur=<px>:display=auto|chosen`, so switching mode, interval, redaction or text asks for acknowledgment again. The text also states that the web viewer is on for permitted readers (it adds no access beyond the storage policy).
