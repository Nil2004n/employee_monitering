package com.keyring.platform;

import com.keyring.testkit.FakeVault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class LocalDataTest {
    private static Path profile(Path root) throws IOException {
        Path home = root.resolve(".keyring-agent");
        Files.createDirectories(home.resolve("pending"));
        Files.createDirectories(home.resolve("keys"));
        Files.writeString(home.resolve("session.json"), "{}");
        Files.writeString(home.resolve("pending/p1.json"), "{}");
        Files.writeString(home.resolve("keys/key.id"), "x");
        Files.writeString(home.resolve(".session.json123.tmp"), "t");
        return home;
    }

    @Test
    void removesOnlyKeyRingItemsAndTheKeyStoreEntryAndLeavesForeignFiles(@TempDir Path root) throws Exception {
        Path home = profile(root);
        Files.writeString(home.resolve("my-notes.txt"), "mine");
        Path outside = root.resolve("outside.txt");
        Files.writeString(outside, "keep");
        Files.createSymbolicLink(home.resolve("keys/link"), outside);
        FakeVault vault = new FakeVault();
        vault.values.put("data-key:abc", "secret");

        LocalData.Plan plan = LocalData.plan(home);
        assertTrue(plan.unsentEvidence());
        assertEquals(1, plan.foreign().size());

        var notes = LocalData.delete(home, vault, "data-key:abc");
        assertFalse(Files.exists(home.resolve("session.json")));
        assertFalse(Files.exists(home.resolve("pending")));
        assertFalse(Files.exists(home.resolve(".session.json123.tmp")));
        assertTrue(Files.exists(home.resolve("my-notes.txt")), "foreign file untouched");
        assertEquals("keep", Files.readString(outside), "a symlink is never followed");
        assertFalse(vault.values.containsKey("data-key:abc"));
        assertTrue(notes.stream().anyMatch(n -> n.contains("NOT deleted")), "says the server is untouched");
        assertTrue(notes.stream().anyMatch(n -> n.contains("my-notes.txt")));
    }

    @Test
    void removesTheEmptyProfileFolderToo(@TempDir Path root) throws Exception {
        Path home = profile(root);
        LocalData.delete(home, new FakeVault(), "k");
        assertFalse(Files.exists(home));
    }

    @Test
    void refusesUnsafePaths(@TempDir Path root) throws Exception {
        assertThrows(IOException.class, () -> LocalData.plan(Path.of("relative")));
        assertThrows(IOException.class, () -> LocalData.plan(Path.of("/")));
        assertThrows(IOException.class, () -> LocalData.plan(Path.of(System.getProperty("user.home"))));
        Path real = Files.createDirectories(root.resolve("real"));
        Path link = Files.createSymbolicLink(root.resolve("link"), real);
        assertThrows(IOException.class, () -> LocalData.plan(link));
    }

    @Test
    void aLockedKeyStoreDoesNotStopFileDeletionButIsReported(@TempDir Path root) throws Exception {
        Path home = profile(root);
        FakeVault vault = new FakeVault();
        vault.locked = true;
        var notes = LocalData.delete(home, vault, "k");
        assertFalse(Files.exists(home.resolve("session.json")));
        assertTrue(notes.stream().anyMatch(n -> n.startsWith("could not remove the profile key")));
    }

    @Test
    void everyFileNameTheAgentCreatesInItsProfileIsRecognisedAsOwned(@org.junit.jupiter.api.io.TempDir java.nio.file.Path base) throws Exception {
        java.nio.file.Path home = java.nio.file.Files.createDirectories(base.resolve("p"));
        // names seen in a real profile (collector.properties was missing from the list once)
        for (String n : new String[] {"collector.properties", "auth.json", "last-rating.json", "shots-index.jsonl", "agent.sock"}) {
            java.nio.file.Files.writeString(home.resolve(n), "x");
        }
        LocalData.Plan plan = LocalData.plan(home);
        assertEquals(5, plan.owned().size(), plan.foreign().toString());
        assertTrue(plan.foreign().isEmpty());
    }
}
