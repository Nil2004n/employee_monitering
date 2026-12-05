package com.keyring.activity;

import com.keyring.daemon.AgentLauncher;
import com.keyring.util.Durable;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Registers or removes the native-messaging host for Chromium, Google Chrome or Firefox, for exactly one explicitly
 * named extension id. Everything stays in the user's own profile (no administrator rights). Linux only so far:
 * other systems are reported as not implemented.
 */
public final class BrowserInstaller {
    private BrowserInstaller() {}

    public static final String HOST = "com.keyring.domain";
    private static final Pattern EXTENSION_ID = Pattern.compile("[a-p]{32}");

    /** Where each browser looks for native-messaging manifests (relative to the user's home). */
    static final Map<String, String> BROWSERS = new LinkedHashMap<>();

    static {
        BROWSERS.put("chromium", ".config/chromium/NativeMessagingHosts");
        BROWSERS.put("google-chrome", ".config/google-chrome/NativeMessagingHosts");
        BROWSERS.put("firefox", ".mozilla/native-messaging-hosts");
    }

    /** The id the bundled Firefox build declares (extension/firefox/manifest.json). */
    public static final String FIREFOX_ID = "keyring-domain@keyring.local";
    private static final Pattern GECKO_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}@[A-Za-z0-9._-]{1,64}");

    public static int run(String[] args, PrintStream out, PrintStream err) throws IOException {
        String sub = args.length >= 2 ? args[1] : "";
        String id = null;
        String browser = "chromium";
        Path base = Paths.get(System.getProperty("user.home"));
        for (int i = 2; i + 1 < args.length; i++) {
            if (args[i].equals("--extension-id")) {
                id = args[i + 1];
            } else if (args[i].equals("--browser")) {
                browser = args[i + 1];
            } else if (args[i].equals("--manifest-dir")) {
                base = null;
                manifestDirOverride = Paths.get(args[i + 1]);
            }
        }
        if (!System.getProperty("os.name", "").toLowerCase().startsWith("linux")) {
            err.println("error: browser registration is only implemented for Linux so far.");
            return 2;
        }
        if (!BROWSERS.containsKey(browser)) {
            err.println("error: --browser must be one of " + BROWSERS.keySet() + " (other browsers are not supported).");
            return 2;
        }
        Path dir = manifestDirOverride != null ? manifestDirOverride : base.resolve(BROWSERS.get(browser));
        Path manifest = dir.resolve(HOST + ".json");
        switch (sub) {
            case "install": {
                boolean firefox = browser.equals("firefox");
                if (firefox && id == null) {
                    id = FIREFOX_ID;   // Firefox ids are chosen by the extension, not generated from a key
                }
                if (id == null || !(firefox ? GECKO_ID : EXTENSION_ID).matcher(id).matches()) {
                    err.println(firefox ? "error: --extension-id must be the extension's Firefox id (name@domain), "
                            + "by default " + FIREFOX_ID + ". Only that extension may connect."
                            : "error: --extension-id must be the 32-letter id shown on chrome://extensions after "
                            + "loading the KeyRing extension. Only that extension may connect.");
                    return 2;
                }
                Path script = writeLauncher(Paths.get(System.getProperty("keyring.home", defaultHome())));
                Files.createDirectories(dir);
                Durable.write(manifest, firefox ? firefoxManifestJson(script, id) : manifestJson(script, id));
                out.println("registered " + manifest + " for " + (firefox ? id : "chrome-extension://" + id + "/"));
                out.println("It does nothing until you also run: keyring domains on (and keyring apps on).");
                return 0;
            }
            case "uninstall": {
                boolean removed = Files.deleteIfExists(manifest);
                out.println(removed ? "removed " + manifest : "nothing to remove at " + manifest);
                out.println("Remove the extension itself in chrome://extensions. Disable collection with: keyring domains off");
                return 0;
            }
            default:
                err.println("usage: keyring browser install|uninstall [--extension-id ID] [--browser chromium|google-chrome|firefox]");
                return 2;
        }
    }

    private static Path manifestDirOverride;

    private static String defaultHome() {
        String env = System.getenv("KEYRING_HOME");
        return env != null && !env.isBlank() ? env : Paths.get(System.getProperty("user.home"), ".keyring-agent").toString();
    }

    static String manifestJson(Path script, String extensionId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", HOST);
        m.put("description", "KeyRing: reports only the registrable domain of the active tab to the local agent");
        m.put("path", script.toString());
        m.put("type", "stdio");
        m.put("allowed_origins", List.of("chrome-extension://" + extensionId + "/"));
        return com.keyring.util.JsonOut.write(m);
    }

    /** Firefox names the extension by its id in {@code allowed_extensions} (it has no origin list). */
    static String firefoxManifestJson(Path script, String geckoId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", HOST);
        m.put("description", "KeyRing: reports only the registrable domain of the active tab to the local agent");
        m.put("path", script.toString());
        m.put("type", "stdio");
        m.put("allowed_extensions", List.of(geckoId));
        return com.keyring.util.JsonOut.write(m);
    }

    /** A small launcher in the profile: runs this same runtime with the native-host command. */
    static Path writeLauncher(Path profile) throws IOException {
        List<String> cmd = new ArrayList<>(AgentLauncher.agentCommand());
        cmd.remove(cmd.size() - 1);
        cmd.remove(cmd.size() - 1);
        cmd.add("native-host");
        StringBuilder sb = new StringBuilder("#!/bin/sh\n");
        String keyringHome = System.getenv("KEYRING_HOME");
        if (keyringHome != null && !keyringHome.isBlank()) {
            sb.append("KEYRING_HOME=").append(quote(Paths.get(keyringHome).toAbsolutePath().toString())).append("\nexport KEYRING_HOME\n");
        }
        sb.append("exec");
        for (String c : cmd) {
            sb.append(' ').append(quote(c));
        }
        sb.append("\n");
        Path dir = profile.resolve("native-host");
        Files.createDirectories(dir);
        Path script = dir.resolve("keyring-native-host.sh");
        Durable.write(script, sb.toString());
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
        return script;
    }

    private static String quote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
