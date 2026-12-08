package com.keyring.platform;

import com.keyring.secure.KeyUnavailableException;
import com.keyring.secure.KeyVault;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Explicit deletion of this user's local KeyRing data (the profile directory contents and the profile key in
 * the OS key store). It is a separate, confirmed action: uninstalling never calls it.
 *
 * <ul>
 *   <li>Only KeyRing-recognised names inside the profile are removed. Anything else found there is left in
 *       place and reported, so pointing KEYRING_HOME at a shared folder cannot delete foreign files.</li>
 *   <li>Symbolic links are never followed and never removed.</li>
 *   <li>It refuses a root, the user's home directory itself, and any relative path.</li>
 *   <li>It does NOT delete anything on the server: records already uploaded stay there.</li>
 * </ul>
 */
public final class LocalData {
    private LocalData() {}

    /** Phrase the user must type (or pass) to confirm. */
    public static final String CONFIRMATION = "delete my local data";

    /** Top-level files and directories KeyRing creates in its profile. */
    static final Set<String> OWNED_NAMES = Set.of(
            "session.json", "recovery.json", "agent.lock", "daemon.lock", "collector.lock", "upload.lock",
            "key.lock", "agent.sock", "agent.log", "agent.log.1", "auth.enc", "membership.json", "device.json",
            "uploads.json", "collector.json", "collector.properties", "auth.json", "last-failure.json", "keyring.properties", "policy.json",
            "monitoring.json", "activity.json", "apps.json", "domains.json", "screenshots.json", "live.json",
            "live-evidence.json", "live-screenshots.json", "rating.json", "last-rating.json",
            "observations.jsonl", "samples.jsonl", "analysis.jsonl", "analysis-open.json", "activity.jsonl",
            "shots.jsonl", "shots-index.jsonl",
            "keys", "outbox", "pending", "uploaded", "quarantine", "live", "telemetry", "screenshots",
            "native-host", "device");

    /** What a deletion would do, computed without changing anything. */
    public record Plan(Path home, List<Path> owned, List<Path> foreign, boolean unsentEvidence) {}

    public static Plan plan(Path home) throws IOException {
        requireSafe(home);
        List<Path> owned = new ArrayList<>();
        List<Path> foreign = new ArrayList<>();
        if (Files.isDirectory(home, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(home)) {
                for (Path p : ds) {
                    String n = p.getFileName().toString();
                    boolean temp = n.startsWith(".") && n.endsWith(".tmp");
                    if (Files.isSymbolicLink(p)) {
                        foreign.add(p);
                    } else if (OWNED_NAMES.contains(n) || temp) {
                        owned.add(p);
                    } else {
                        foreign.add(p);
                    }
                }
            }
        }
        boolean unsent = false;
        for (String d : List.of("pending", "outbox")) {
            Path dir = home.resolve(d);
            if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                try (var s = Files.list(dir)) {
                    unsent |= s.findAny().isPresent();
                }
            }
        }
        return new Plan(home, owned, foreign, unsent);
    }

    /**
     * Deletes the planned items and the vault entry. The caller has already verified that no session is
     * running and the agent is stopped, and that the user typed the confirmation.
     *
     * @return what was removed and what was left, one line each
     */
    public static List<String> delete(Path home, KeyVault vault, String vaultKeyName) throws IOException {
        Plan plan = plan(home);
        List<String> notes = new ArrayList<>();
        for (Path p : plan.owned()) {
            deleteTree(p);
            notes.add("removed " + p);
        }
        try {
            vault.delete(vaultKeyName);
            notes.add("removed the profile key from " + vault.describe());
        } catch (KeyUnavailableException e) {
            notes.add("could not remove the profile key from the key store: " + e.getMessage());
        }
        for (Path p : plan.foreign()) {
            notes.add("left in place (not a KeyRing file): " + p);
        }
        try {
            Files.deleteIfExists(home); // only succeeds when nothing else remains
            notes.add("removed the empty profile folder " + home);
        } catch (IOException ignored) {
            // not empty: foreign files remain
        }
        notes.add("Records already uploaded to the server were NOT deleted by this action.");
        return notes;
    }

    private static void requireSafe(Path home) throws IOException {
        if (home == null || !home.isAbsolute()) {
            throw new IOException("refusing to delete: the profile path is not absolute");
        }
        Path n = home.normalize();
        if (n.getParent() == null || n.getNameCount() < 2) {
            throw new IOException("refusing to delete: " + n + " looks like a filesystem root");
        }
        String userHome = System.getProperty("user.home");
        if (userHome != null && n.equals(Path.of(userHome).toAbsolutePath().normalize())) {
            throw new IOException("refusing to delete: " + n + " is the user's home directory, not a KeyRing profile");
        }
        if (Files.isSymbolicLink(home)) {
            throw new IOException("refusing to delete: " + home + " is a symbolic link");
        }
    }

    private static void deleteTree(Path p) throws IOException {
        if (Files.isSymbolicLink(p) || !Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
            Files.deleteIfExists(p);
            return;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(p)) {
            for (Path c : ds) {
                if (Files.isSymbolicLink(c)) {
                    continue; // never followed, never removed
                }
                deleteTree(c);
            }
        }
        try {
            Files.deleteIfExists(p);
        } catch (java.nio.file.DirectoryNotEmptyException e) {
            // a symbolic link was left inside; the directory stays
        }
    }
}
