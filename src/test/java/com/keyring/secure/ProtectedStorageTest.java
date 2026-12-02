package com.keyring.secure;

import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthState;
import com.keyring.auth.AuthStore;
import com.keyring.collect.EvidenceStore;
import com.keyring.collect.ScreenshotProvider;
import com.keyring.collect.TelemetrySample;
import com.keyring.testkit.FakeVault;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ProtectedStorageTest {
    @TempDir
    Path dir;

    private final FakeVault vault = new FakeVault();

    private DataProtector protector() {
        return new DataProtector(vault, dir);
    }

    private static TelemetrySample sample(String sid) {
        return new TelemetrySample(UUID.randomUUID().toString(), sid, 5L, 0.5,
                100L, 40L, 60L, "SECRET-MARKER");
    }

    private static ScreenshotProvider.Capture capture() {
        byte[] jpg = "SECRET-PIXELS".getBytes(StandardCharsets.UTF_8);
        return new ScreenshotProvider.Capture(UUID.randomUUID().toString(), 6L, "display-0",
                4, 4, "image/jpeg", jpg, "sha", ScreenshotProvider.Outcome.OK, null);
    }

    private boolean anyFileContains(String needle) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(Files::isRegularFile).anyMatch(p -> {
                try {
                    return new String(Files.readAllBytes(p), StandardCharsets.ISO_8859_1)
                            .contains(needle);
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
            });
        }
    }

    @Test
    void evidenceIsEncryptedAndTheKeyIsNotInTheProfile() throws Exception {
        EvidenceStore store = new EvidenceStore(dir, protector());
        store.appendSample(sample("s1"));
        ScreenshotProvider.Capture shot = capture();
        store.storeCapture("s1", shot, "u/s1/x.jpg");
        assertFalse(anyFileContains("SECRET-MARKER"));
        assertFalse(anyFileContains("SECRET-PIXELS"));
        assertFalse(anyFileContains(vault.values.values().iterator().next()));

        EvidenceStore reopened = new EvidenceStore(dir, protector());
        assertEquals("SECRET-MARKER", reopened.pendingSamples("s1").get(0).error());
        assertArrayEquals(shot.imageBytes(), reopened.readShotBytes("s1", shot.id()));
    }

    @Test
    void recordsCannotBeMovedBetweenSessions() throws Exception {
        EvidenceStore store = new EvidenceStore(dir, protector());
        store.appendSample(sample("s1"));
        Files.createDirectories(dir.resolve("telemetry/s2"));
        Files.copy(dir.resolve("telemetry/s1/samples.jsonl"),
                dir.resolve("telemetry/s2/samples.jsonl"));
        assertTrue(store.pendingSamples("s2").isEmpty());
        assertEquals(1, store.damagedRecords("s2"));
    }

    @Test
    void lockedKeyringRefusesWithoutPlaintextAndRecovers() throws Exception {
        vault.locked = true;
        AtomicLong nanos = new AtomicLong();
        DataProtector protector = new DataProtector(vault, dir, nanos::get);
        EvidenceStore store = new EvidenceStore(dir, protector);
        KeyUnavailableException e = assertThrows(KeyUnavailableException.class,
                () -> store.appendSample(sample("s1")));
        assertTrue(e.getMessage().contains("Unlock"));
        assertFalse(anyFileContains("SECRET-MARKER"));
        int calls = vault.calls;
        for (int i = 0; i < 20; i++) {
            assertThrows(IOException.class, store::ensureWritable);
        }
        assertEquals(calls, vault.calls, "a locked keyring is not prompted on every tick");
        vault.locked = false;
        nanos.addAndGet(Duration.ofMinutes(2).toNanos());
        store.appendSample(sample("s1"));
        assertEquals(1, store.sampleCount("s1"));
    }

    @Test
    void missingOrReplacedKeyNeverCreatesANewOneOverEncryptedData() throws Exception {
        EvidenceStore first = new EvidenceStore(dir, protector());
        first.appendSample(sample("s1"));
        String name = vault.values.keySet().iterator().next();
        String original = vault.values.remove(name);

        EvidenceStore lost = new EvidenceStore(dir, protector());
        assertThrows(KeyUnavailableException.class, () -> lost.pendingSamples("s1"));
        assertThrows(KeyUnavailableException.class, () -> lost.appendSample(sample("s1")));
        assertTrue(vault.values.isEmpty(), "no replacement key");

        Files.delete(dir.resolve("keys/key.id")); // marker lost too: data still protects
        assertThrows(KeyUnavailableException.class, () -> protector().ensureReady());
        assertTrue(vault.values.isEmpty());

        Files.createDirectories(dir.resolve("keys"));
        vault.values.put(name, original);
        assertEquals(1, new EvidenceStore(dir, protector()).sampleCount("s1"));
        vault.values.put(name, java.util.Base64.getEncoder().encodeToString(new byte[32]));
        assertThrows(KeyUnavailableException.class, () -> protector().ensureReady());
        assertTrue(Files.size(dir.resolve("telemetry/s1/samples.jsonl")) > 0);
    }

    @Test
    void interruptedMigrationIsRepeatableAndKeepsEveryRecord() throws Exception {
        EvidenceStore plain = new EvidenceStore(dir);
        plain.appendSample(sample("s1"));
        plain.appendSample(sample("s2"));
        ScreenshotProvider.Capture shot = capture();
        plain.storeCapture("s1", shot, "u/s1/x.jpg");

        vault.locked = true;
        assertThrows(IOException.class,
                () -> new EvidenceStore(dir, protector()).encryptExisting());
        assertTrue(anyFileContains("SECRET-PIXELS"), "unavailable key: left untouched");
        vault.locked = false;

        // "Interrupted": only the first session was converted.
        DataProtector p = protector();
        Path done = dir.resolve("telemetry/s1/samples.jsonl");
        Files.writeString(done, p.sealLine(Files.readString(done).strip(), "telemetry/s1") + "\n");
        Files.writeString(dir.resolve("screenshots/s1/.leftover.tmp"), "partial");
        EvidenceStore migrating = new EvidenceStore(dir, p);
        assertEquals(1, migrating.sampleCount("s1"), "mixed state is readable");
        assertEquals(1, migrating.sampleCount("s2"));

        assertTrue(migrating.encryptExisting() > 0);
        assertEquals(0, migrating.encryptExisting(), "idempotent");
        assertFalse(anyFileContains("SECRET-MARKER"));
        assertFalse(anyFileContains("SECRET-PIXELS"));
        assertEquals(1, migrating.sampleCount("s2"));
        assertArrayEquals(shot.imageBytes(), migrating.readShotBytes("s1", shot.id()));
    }

    @Test
    void tornAppendLosesOnlyTheTornRecordAndKeepsItForDiagnosis() throws Exception {
        EvidenceStore store = new EvidenceStore(dir, protector());
        store.appendSample(sample("s1"));
        Files.writeString(dir.resolve("telemetry/s1/samples.jsonl"), "enc1:HALFWRIT",
                StandardOpenOption.APPEND);
        store.appendSample(sample("s1"));
        assertEquals(2, store.sampleCount("s1"));
        assertEquals(1, store.damagedRecords("s1"));
        // An image saved just before a crash, never listed.
        Files.createDirectories(dir.resolve("screenshots/s1"));
        Files.write(dir.resolve("screenshots/s1/orphan.jpg"), new byte[] {1});
        store.deleteSession("s1");
        assertTrue(Files.readString(dir.resolve("quarantine/s1/samples.jsonl"))
                .contains("HALFWRIT"));
        assertTrue(Files.exists(dir.resolve("quarantine/s1/orphan.jpg")));
        assertFalse(store.hasSession("s1"));
    }

    @Test
    void plaintextSignInMigratesToEncryptedAndLogoutKeepsTheKey() throws Exception {
        SessionStore store = new SessionStore(dir);
        new AuthStore(store, true).save(new AuthState("u", "e@x", "ACCESS-SECRET",
                "REFRESH-SECRET", 9_999_999_999_999L));
        vault.locked = true;
        AuthStore blocked = new AuthStore(store, true, protector());
        assertNull(blocked.current());
        assertTrue(blocked.problem().contains("locked"));
        assertTrue(Files.exists(dir.resolve("auth.json")), "nothing destroyed");
        assertThrows(IOException.class, () -> blocked.save(
                new AuthState("u", null, "t", "r", 9_999_999_999_999L)));

        vault.locked = false;
        AuthStore migrated = new AuthStore(store, true, protector());
        assertEquals("REFRESH-SECRET", migrated.current().refreshToken());
        assertFalse(Files.exists(dir.resolve("auth.json")));
        assertFalse(anyFileContains("REFRESH-SECRET"));
        assertEquals("u", new AuthStore(store, true, protector()).current().userId());

        migrated.clear();
        assertFalse(Files.exists(dir.resolve("auth.enc")));
        assertFalse(vault.values.isEmpty(), "pending evidence still needs the key");
    }

    @Test
    void memoryOnlySignInWritesNothing() throws Exception {
        AuthStore memory = new AuthStore(new SessionStore(dir), false, protector());
        memory.save(new AuthState("u", null, "t", "r", 9_999_999_999_999L));
        assertEquals("u", memory.current().userId());
        assertFalse(Files.exists(dir.resolve("auth.enc")));
        assertFalse(Files.exists(dir.resolve("auth.json")));
        assertEquals(0, vault.calls);
    }
}
