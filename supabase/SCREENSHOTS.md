# Screenshots: behaviour, states and retention (Phase 2B-1 F6)

## Consent and scope
Screenshots are **off until the employee runs `keyring screenshots on`** (or uses the window's own button), which shows
a disclosure naming the interval, the selected display and whether redaction is on. The consent records its exact
version (`screenshots/2:interval=<s>:blur=<px>`): changing the interval or the redaction setting asks again.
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
the metadata, objects upload to the private `evidence` bucket at `<auth uid>/<session>/<shot>.jpg` (owner-only policies,
no public URL), metadata rows follow, and the local copy is deleted only after the server confirmed the whole session.

## Retention: what is actually enforced
- **On the device:** a session's images are deleted after confirmed upload; unlisted or damaged files move to
  `quarantine/`; the local evidence cap (`collect.max-store-mb`, default 256) stops further captures with a visible error.
  Nothing deletes existing evidence in this task.
- **On the server: nothing.** There is no lifecycle rule, scheduled deletion or per-workspace retention period; images
  stay until someone deletes them. A per-workspace retention policy needs the Phase 3 role model and a server-side job
  and is **not implemented**. Retention, consent and local-law review remain an unresolved prerequisite.

## Not implemented / not verified
Wayland capture through the desktop portal; macOS Screen Recording permission detection; Windows; multi-display capture
(only one explicitly selected display is ever captured); a real multi-monitor X11 layout (AWT could not start on two
X screens in the test environment); randomized capture intervals; any live upload of the new states.
