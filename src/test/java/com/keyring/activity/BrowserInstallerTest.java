package com.keyring.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.keyring.auth.Json;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The registration names exactly one extension id and lives entirely in the user's profile. */
class BrowserInstallerTest {
    @TempDir
    Path dir;

    static final String ID = "ogjghiepggcibppmpjfoimgkfcflbepp";

    int run(ByteArrayOutputStream err, String... args) throws Exception {
        String[] a = new String[args.length + 1];
        a[0] = "browser";
        System.arraycopy(args, 0, a, 1, args.length);
        return BrowserInstaller.run(a, new PrintStream(new ByteArrayOutputStream()), new PrintStream(err));
    }

    @Test
    void installNeedsAnExplicitWellFormedExtensionIdAndWritesOnlyThatOrigin() throws Exception {
        String saved = System.getProperty("keyring.home");
        System.setProperty("keyring.home", dir.resolve("profile").toString());
        try {
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            Path manifests = dir.resolve("nmh");
            assertEquals(2, run(err, "install", "--manifest-dir", manifests.toString()), "no id: refused");
            assertEquals(2, run(err, "install", "--extension-id", "*", "--manifest-dir", manifests.toString()));
            assertEquals(2, run(err, "install", "--extension-id", "../../x", "--manifest-dir", manifests.toString()));
            assertFalse(Files.exists(manifests.resolve("com.keyring.domain.json")));
            assertEquals(0, run(err, "install", "--extension-id", ID, "--manifest-dir", manifests.toString()));
            Map<String, Object> m = Json.obj(Json.parse(Files.readString(manifests.resolve("com.keyring.domain.json"))), "m");
            assertEquals("com.keyring.domain", m.get("name"));
            assertEquals("stdio", m.get("type"));
            assertEquals(List.of("chrome-extension://" + ID + "/"), m.get("allowed_origins"), "exactly one origin, no wildcard");
            Path script = Path.of(String.valueOf(m.get("path")));
            assertTrue(Files.isExecutable(script));
            assertTrue(script.startsWith(dir.resolve("profile")), "the launcher lives in the user's profile");
            String body = Files.readString(script);
            assertTrue(body.contains("native-host"));
            assertEquals(0, run(err, "uninstall", "--manifest-dir", manifests.toString()));
            assertFalse(Files.exists(manifests.resolve("com.keyring.domain.json")));
        } finally {
            if (saved == null) {
                System.clearProperty("keyring.home");
            } else {
                System.setProperty("keyring.home", saved);
            }
        }
    }

    @Test
    void firefoxNamesExactlyOneExtensionAndRefusesWildcards() throws Exception {
        String saved = System.getProperty("keyring.home");
        System.setProperty("keyring.home", dir.resolve("profile").toString());
        try {
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            Path manifests = dir.resolve("ff");
            for (String bad : new String[] {"*", "../../x", "noatsign", "a@b c", "@x", ID}) {
                assertEquals(2, run(err, "install", "--browser", "firefox", "--extension-id", bad, "--manifest-dir", manifests.toString()), bad);
            }
            assertFalse(Files.exists(manifests.resolve("com.keyring.domain.json")));
            assertEquals(0, run(err, "install", "--browser", "firefox", "--manifest-dir", manifests.toString()), "the bundled id is the default");
            Map<String, Object> m = Json.obj(Json.parse(Files.readString(manifests.resolve("com.keyring.domain.json"))), "m");
            assertEquals(List.of("keyring-domain@keyring.local"), m.get("allowed_extensions"));
            assertFalse(m.containsKey("allowed_origins"), "Firefox uses allowed_extensions only");
            assertEquals("stdio", m.get("type"));
            assertTrue(Files.isExecutable(Path.of(String.valueOf(m.get("path")))));
            assertEquals(0, run(err, "uninstall", "--browser", "firefox", "--manifest-dir", manifests.toString()));
            assertFalse(Files.exists(manifests.resolve("com.keyring.domain.json")));
        } finally {
            if (saved == null) {
                System.clearProperty("keyring.home");
            } else {
                System.setProperty("keyring.home", saved);
            }
        }
    }
}
