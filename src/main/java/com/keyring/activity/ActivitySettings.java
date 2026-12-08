package com.keyring.activity;

import com.keyring.util.Durable;
import com.keyring.util.JsonIn;
import com.keyring.util.JsonOut;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The employee's explicit choice to enable work-activity monitoring (idle time and input activity level;
 * later increments add application and domain usage under their own feature names). OFF until the file
 * says otherwise; unreadable means off; consent is valid only for the exact disclosure version it was
 * given for, so a changed disclosure asks again.
 */
public final class ActivitySettings {
    public static final String DISCLOSURE_VERSION = "work-activity/2";
    public static final String FEATURE_IDLE = "idle";
    public static final String FEATURE_APPS = "apps";
    public static final String FEATURE_DOMAINS = "domains";
    public static final String FEATURE_SCREENSHOTS = "screenshots";
    public static final String FEATURE_LIVE = "live";
    public static final String LIVE_VERSION = "live-events/1";
    public static final String FEATURE_LIVE_EVIDENCE = "live-evidence";
    public static final String LIVE_EVIDENCE_VERSION = "live-evidence/1";
    public static final String FEATURE_LIVE_SHOTS = "live-screenshots";
    public static final String LIVE_SHOTS_VERSION = "live-screenshots/1";

    public record State(boolean enabled, long enabledAtMs, Set<String> features, String disclosure) {
        public static State off() {
            return new State(false, 0, Set.of(), null);
        }

    }

    private final Path file;
    private final String feature;
    private final String version;

    /** Consent for idle time and input recency (separate from app usage). */
    public static ActivitySettings idle(Path home) {
        return new ActivitySettings(home.resolve("activity.json"), FEATURE_IDLE, DISCLOSURE_VERSION + osSuffix());
    }

    /** Consent for foreground application usage (separate from idle time). */
    public static ActivitySettings apps(Path home, String mode, Set<String> approved) {
        return new ActivitySettings(home.resolve("apps.json"), FEATURE_APPS, appsVersion(mode, approved));
    }

    /**
     * The disclosure version for the CURRENT naming configuration. Consent is valid only for exactly this
     * version, so switching to {@code named}, or changing the approved list, asks again with the matching text.
     */
    public static String appsVersion(String mode, Set<String> approved) {
        return version("app-usage/2", mode, approved);
    }

    /**
     * Consent for screenshots; changing the interval, the redaction setting or the DISCLOSURE (the version number) asks again.
     * Version 3 states who can read the uploaded images (the earlier wording said "only you"). An opt-in recorded under
     * {@code screenshots/2} or earlier is NOT honoured: capture stays off until the person acknowledges this text.
     */
    public static ActivitySettings screenshots(Path home, int intervalSec, int blurPx) {
        return screenshots(home, intervalSec, blurPx, false);
    }

    /**
     * Version 4 (this text): the display is either chosen by the person ({@code display=chosen}) or detected automatically ({@code display=auto}: the PRIMARY display, one, re-detected at every
     * capture), and the text states that the web viewer is available to permitted readers. A change of mode, interval, redaction or text asks again.
     */
    public static ActivitySettings screenshots(Path home, int intervalSec, int blurPx, boolean autoDisplay) {
        return new ActivitySettings(home.resolve("screenshots.json"), FEATURE_SCREENSHOTS,
                "screenshots/4:interval=" + intervalSec + ":blur=" + blurPx + ":display=" + (autoDisplay ? "auto" : "chosen") + osSuffix());
    }

    /**
     * Consent for LIVE UPDATES: sending the start, break, resume and finish of a session while it runs (not after clock-out). Separate from every other
     * feature, off until the person enables it, and it applies from the NEXT clock-in. A changed text asks again (version {@value #LIVE_VERSION}).
     */
    public static ActivitySettings live(Path home) {
        return new ActivitySettings(home.resolve("live.json"), FEATURE_LIVE, LIVE_VERSION);
    }

    /**
     * Consent for LIVE EVIDENCE: while a session runs, the evidence the person has ALREADY enabled (CPU/RAM, device probes, application/domain summaries, log findings) is sent
     * in one-minute batches instead of only after clock-out. Separate from live updates of start/break/finish and from every collector; off until enabled; applies from the NEXT clock-in.
     */
    public static ActivitySettings liveEvidence(Path home) {
        return new ActivitySettings(home.resolve("live-evidence.json"), FEATURE_LIVE_EVIDENCE, LIVE_EVIDENCE_VERSION);
    }

    /** A further, separate consent: screenshots may also be sent during the session (they become visible to permitted readers minutes after capture, not after clock-out). */
    public static ActivitySettings liveScreenshots(Path home) {
        return new ActivitySettings(home.resolve("live-screenshots.json"), FEATURE_LIVE_SHOTS, LIVE_SHOTS_VERSION);
    }

    public static String liveEvidenceDisclosure() {
        return "Live evidence sends, WHILE your session runs, the monitoring evidence you have ALREADY turned on, in one-minute batches (about every 60 seconds when your\n"
                + "computer is online), instead of only after you clock out.\n\n"
                + "SENT live (only what a collector you enabled has actually recorded): CPU and memory readings; device probe summaries (process COUNTS and CPU values, network\n"
                + "byte counters, GPU status); application and browser-domain time summaries; log-analysis windows and their findings. Each record keeps the time it was\n"
                + "observed; each minute is stored as one batch with the time the server received it.\n"
                + "NOT sent live: the free-text reason of a break; screenshots (they have their own separate choice: keyring live-screenshots); anything from a collector you did\n"
                + "not enable; raw system logs; window titles, web addresses or page content. This does not turn anything on and does not capture more often.\n\n"
                + "WHO CAN SEE IT (the same people as for the finished session, enforced by the server): you; the Owner and any Admin of the workspace you clock in to, IF they have\n"
                + "monitoring access (the workspace Owner grants that), while you are a member of it; nobody else.\n\n"
                + "It starts with your NEXT clock-in. If the connection is lost, batches wait on this computer and are sent when it returns; clocking in, breaking and clocking out\n"
                + "never wait for the network. Everything is still sent after clock-out too (the same records, merged, never duplicated). A page that shows no newer batch does not\n"
                + "mean your session stopped. You can turn this off at any time: it stops further sends at once; it does not delete what was already received.\n";
    }

    public static String liveScreenshotsDisclosure() {
        return "Live screenshots are an ADDITIONAL choice on top of live evidence and of screenshots (keyring screenshots on).\n\n"
                + "A screenshot taken while your session runs is uploaded within about a minute, instead of after clock-out, so permitted readers can open it while you are still\n"
                + "working. Capture itself is unchanged: same interval, same display, same redaction setting. This does not capture more often.\n\n"
                + "WHO CAN SEE THEM: you; the Owner and any Admin of your workspace, IF they have monitoring access, while you are a member of it; nobody else. Each image is\n"
                + "fetched on demand with the reader's own sign-in and checked by the server every time. If you turn this off, screenshots go back to uploading after clock-out and\n"
                + "images already received are not removed.\n\n"
                + "It starts with your NEXT clock-in, and only for screenshots captured after you accept.\n";
    }

    /** What the employee is shown before enabling live updates. */
    public static String liveDisclosure() {
        return "Live updates send the START, BREAK, RESUME and FINISH of your work session to your KeyRing project within about a\n"
                + "minute, WHILE the session runs, instead of after clock-out.\n\n"
                + "SENT live: the time and type of each of those four events, and the session itself (its workspace, when it began and,\n"
                + "once you clock out, when it ended). The free-text reason of a break is NOT sent live: it uploads after clock-out, as before.\n"
                + "NOT sent live: screenshots, application or website usage, idle time, log findings, CPU, memory or process readings. All of\n"
                + "that still uploads only after clock-out, and only if you enabled it.\n\n"
                + "WHO CAN SEE IT (the same people as for the finished session, enforced by the server): you; the Owner and any Admin of the\n"
                + "workspace you clock in to, IF they have monitoring access (the workspace Owner grants that), while you are a member of it;\n"
                + "nobody else. What changes is WHEN: they can see that you are working, on a break or finished within about a minute,\n"
                + "for example on a live status board, instead of after you clock out.\n\n"
                + "It starts with your NEXT clock-in. If the connection is lost, updates wait on this computer and are sent when it returns;\n"
                + "clocking in, breaking and clocking out never wait for the network. The board shows only what was reported: no newer\n"
                + "update does not mean your session stopped, and open time is never counted as work until you clock out.\n"
                + "You can turn this off at any time (it stops further live updates; it does not delete what was already sent).\n";
    }

    private static boolean autoDisplay(String label) {
        return "automatic".equals(label);
    }

    /** What the employee is shown before enabling screenshots. */
    public static String screenshotsDisclosure(int intervalSec, int blurPx, String displayLabel) {
        return "Screenshots capture an IMAGE OF YOUR SCREEN, ONLY while a work session is RUNNING: one every " + intervalSec
                + " seconds\nof running time, of ONE display" + (autoDisplay(displayLabel) ? ": the PRIMARY display, detected automatically at every capture (never more than one; a second monitor is\nnot captured)"
                : " that you selected (" + displayLabel + ")") + ". Nothing is captured before you\n"
                + "enable this, during breaks, after clock-out, or from any other display.\n\n"
                + "The image contains whatever is visible on that display, which can include private or sensitive\n"
                + "content. "
                + (blurPx > 0 ? "Pixelation is ON (blocks of " + blurPx + " px) and is applied before the image is saved or sent; no\n"
                + "unpixelated copy is kept. This reduces how readable text is; it does not promise that sensitive content\n"
                + "is removed." : "Redaction is OFF (screenshot.blur-px=0); the image is stored as captured.") + "\n\n"
                + (autoDisplay(displayLabel) ? "If your primary display changes, the new primary display is the one captured; if no display can be detected, capture PAUSES.\n"
                : "If the selected display disappears or changes, capture PAUSES; it never switches to another display.\n")
                + "A blank frame (screen locked or off) or an unreadable image is discarded. Each image is checksummed.\n\n"
                + "Images stay encrypted on this computer and upload after clock-out to your KeyRing project's private \"evidence\"\n"
                + "store. The local copy is deleted only after the server confirmed the upload.\n\n"
                + "WHO CAN READ THE UPLOADED IMAGES (this is enforced by the storage policy, not by any web page):\n"
                + "  - you, with your own account;\n"
                + "  - the Owner and any Admin of the workspace you clock in to, IF they have monitoring access for it (the\n"
                + "    workspace Owner grants that; a workspace set up before that setting existed gives it to its existing\n"
                + "    Admins), and only while you are a member of that workspace;\n"
                + "  - nobody else: not other members of the workspace, not other workspaces or organisations, not visitors;\n"
                + "  - people with administrator access to the project's database or storage console can also read stored\n"
                + "    images; no policy limits them.\n"
                + "The web app's screenshot viewer is ON: the people listed above can open your images there, one at a time, with their\n"
                + "own sign-in (the server checks every request). The viewer adds no access beyond the policy above: the same images can be\n"
                + "read through the project's API by anyone the policy allows.\n"
                + "Check who holds the Owner and Admin roles of your workspace before you enable this.\n\n"
                + "KeyRing does not yet delete images from the server on a schedule: no server-side retention period is enforced.\n"
                + "They are device-reported and editable by you; they are not tamper-proof. You can turn this off at any time\n"
                + "(that stops new captures; it does not delete images already uploaded).\n";
    }

    /** Consent for browser domains (separate from applications and idle time). */
    public static ActivitySettings domains(Path home, String mode, Set<String> approved) {
        return new ActivitySettings(home.resolve("domains.json"), FEATURE_DOMAINS,
                version("domain-usage/1", mode, approved));
    }

    /** Consent is per operating system: a Windows opt-in never counts as a Linux one or the other way round. Empty on Linux (existing consents stay valid). */
    public static String osSuffix() {
        return com.keyring.platform.HostOs.current() == com.keyring.platform.HostOs.WINDOWS ? "+windows-1" : "";
    }

    private static String version(String prefix, String mode, Set<String> approved) {
        if (!"allowlist".equals(mode)) {
            return prefix + ":named" + osSuffix();
        }
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(String.join(",", new TreeSet<>(approved)).getBytes(StandardCharsets.UTF_8));
        return prefix + ":allowlist:" + Long.toHexString(crc.getValue()) + osSuffix();
    }

    public ActivitySettings(Path file, String feature, String version) {
        this.file = file;
        this.feature = feature;
        this.version = version;
    }

    public String version() {
        return version;
    }

    /** True only when enabled for this feature under the current disclosure text. */
    public boolean allowed() {
        State s = load();
        return s.enabled() && s.features().contains(feature) && version.equals(s.disclosure());
    }

    /**
     * True when an earlier opt-in for this feature exists but was given for a DIFFERENT disclosure text or settings: it is not honoured
     * ({@link #allowed()} is false), and the person has to read the current text and acknowledge it again. Reading this changes nothing.
     */
    public boolean renewalRequired() {
        State s = load();
        return s.enabled() && s.features().contains(feature) && !version.equals(s.disclosure());
    }

    public synchronized State load() {
        try {
            if (!Files.isRegularFile(file)) {
                return State.off();
            }
            JsonIn r = JsonIn.parse(Files.readString(file, StandardCharsets.UTF_8));
            Set<String> features = new LinkedHashSet<>();
            if (r.get("features") instanceof List<?> l) {
                l.forEach(o -> features.add(String.valueOf(o)));
            }
            Long at = r.optLong("enabledAt");
            return new State(Boolean.TRUE.equals(r.get("enabled")), at == null ? 0 : at, features, r.str("disclosure"));
        } catch (IOException | RuntimeException e) {
            return State.off();
        }
    }

    public synchronized void enable(long nowMs) throws IOException {
        write(true, nowMs, Set.of(feature));
    }

    public synchronized void disable() throws IOException {
        State s = load();
        write(false, s.enabledAtMs(), s.features());
    }

    private void write(boolean enabled, long at, Set<String> features) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", enabled);
        m.put("enabledAt", at);
        m.put("features", new TreeSet<>(features));
        m.put("disclosure", version);
        Durable.write(file, JsonOut.write(m));
    }

    /** What the employee is shown before enabling idle monitoring; lists exactly what is and is not collected. */
    public static String disclosure(int idleThresholdSec, String idleSourceName) {
        return "Activity monitoring measures, ONLY while a work session is RUNNING, how recently you used the\n"
                + "keyboard or pointer. It is not active before you enable it, during breaks, or after clock-out,\n"
                + "and nothing is back-filled. A break is never counted as idle time.\n\n"
                + "Collected, per minute: seconds BELOW the idle threshold (less than " + idleThresholdSec + " seconds since the\n"
                + "last input), seconds IDLE (" + idleThresholdSec + " seconds or more since the last input) and seconds UNKNOWN (the\n"
                + "idle-time source could not be read, or no reading was taken). The only input signal read is\n"
                + "\"time since the last input\" from " + idleSourceName + ".\n\n"
                + "The result is input recency: the share of observed time below the idle threshold. Time below the\n"
                + "threshold means some input happened within the last " + idleThresholdSec + " seconds; it does not say how much\n"
                + "input there was. It is not a count of inputs and not a measure of work. NOT collected: which keys, what you typed, clipboard,\n"
                + "passwords, pointer positions or paths, application or window names, web addresses, page or screen\n"
                + "contents. No input events are counted or logged.\n\n"
                + "Unsupported, denied or failed sources are reported as unknown, never as idleness. Idle time is not\n"
                + "deducted from your timesheet and never clocks you out. Results stay encrypted on this computer and\n"
                + "upload after clock-out. They are device-reported and editable by you; they are not tamper-proof.\n"
                + "You can turn this off at any time.\n";
    }

    /** What the employee is shown before enabling browser domain usage. */
    public static String domainsDisclosure(String mode, Set<String> approved, Set<String> browsers) {
        boolean list = "allowlist".equals(mode);
        return "Browser domain usage records, ONLY while a work session is RUNNING and application monitoring is also\n"
                + "on, which web site (registrable domain only, for example \"example.com\") was open in the active tab of\n"
                + "the foreground browser, per minute, in seconds. It is not active before you enable it, during breaks,\n"
                + "or after clock-out, and nothing is back-filled.\n\n"
                + "How: a Chromium extension that YOU install and register (keyring browser install) reduces the address of\n"
                + "the active tab to its domain inside the browser and sends only that domain to this computer's KeyRing\n"
                + "agent. Browsers watched: " + String.join(", ", new TreeSet<>(browsers)) + ". Private (incognito) windows and\n"
                + "non-web pages are never reported.\n"
                + (list ? "Domains are named ONLY if you listed them in activity.approved-domains ("
                + (approved.isEmpty() ? "none listed, so every domain is recorded as OTHER" : String.join(", ", new TreeSet<>(approved)))
                + "); all others are recorded as OTHER before anything is stored or sent.\n"
                : "EVERY domain you visit while a browser is in the foreground is named (activity.domain-names=named).\n"
                + "To name only chosen domains, use activity.domain-names=allowlist (the default).\n")
                + "NOT collected or sent: full addresses, page titles, paths, query strings, page contents, history,\n"
                + "cookies, form data, or anything from other browsers or other tabs.\n\n"
                + "A domain only refines the browser's application time; it never adds time. If the extension is missing,\n"
                + "stale, or the browser is not in the foreground, the domain is reported as unavailable and application\n"
                + "monitoring continues unchanged. Results stay encrypted on this computer and upload after clock-out. They\n"
                + "are device-reported and editable by you; they are not tamper-proof. You can turn this off at any time.\n";
    }

    /** What the employee is shown before enabling application usage. */
    public static String appsDisclosure(String appSourceName, String mode, Set<String> approved) {
        boolean list = "allowlist".equals(mode);
        return "Application usage records, ONLY while a work session is RUNNING, which application was in the\n"
                + "foreground, per minute, in seconds. It is not active before you enable it, during breaks, or after\n"
                + "clock-out, and nothing is back-filled.\n\n"
                + "Collected: a normalized application id (for example \"firefox\") read from " + appSourceName + ",\n"
                + (list ? "but ONLY for applications you listed in activity.approved-apps ("
                + (approved.isEmpty() ? "none listed, so every application is recorded as OTHER" : String.join(", ", new TreeSet<>(approved)))
                + "); every other application is recorded as OTHER before anything is stored or sent.\n"
                : "for EVERY application that is in the foreground (activity.app-names=named). This names each\n"
                + "application you use, including personal ones. To record only applications you choose, set\n"
                + "activity.app-names=allowlist (the default) and list them in activity.approved-apps.\n")
                + "NOT collected: window titles, file names, document names, command-line arguments, paths, web\n"
                + "addresses, page or screen contents, keystrokes, clipboard, passwords.\n\n"
                + "If the foreground application cannot be read, that time is reported as unknown. Results stay\n"
                + "encrypted on this computer and upload after clock-out. They are device-reported and editable by\n"
                + "you; they are not tamper-proof. Nothing here is used to rate you unless a workspace policy is later\n"
                + "applied on this computer and you are shown the result. You can turn this off at any time.\n";
    }
}
