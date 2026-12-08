package com.keyring.secure;

import com.keyring.util.Durable;
import com.keyring.util.ProcessLock;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts queued evidence and persisted credentials with AES-256-GCM (JDK
 * provider). The random profile key lives only in the OS key store; the
 * profile holds just its fingerprint, so a lost or replaced key is detected
 * and never silently regenerated while encrypted data exists.
 *
 * <p>Sealed format: {@code "KRG1" | 12-byte nonce | ciphertext+tag}. The
 * caller's context string is authenticated, so a record cannot be moved to
 * another session.
 */
public final class DataProtector {
    private static final byte[] MAGIC = {'K', 'R', 'G', '1'};
    private static final int NONCE = 12;
    private static final int TAG_BITS = 128;
    private static final String LINE_PREFIX = "enc1:";

    private final KeyVault vault;
    private final Path home;
    private final SecureRandom random = new SecureRandom();
    private final LongSupplier nanoTime;

    private final ReentrantLock lookup = new ReentrantLock();
    private volatile SecretKeySpec key;
    private volatile KeyUnavailableException lastFailure;
    private long retryAtNanos;
    private Duration retryDelay = Duration.ofMinutes(1);

    public DataProtector(KeyVault vault, Path home) {
        this(vault, home, System::nanoTime);
    }

    DataProtector(KeyVault vault, Path home, LongSupplier nanoTime) {
        this.vault = vault;
        this.home = home;
        this.nanoTime = nanoTime;
    }

    public String backend() {
        return vault.describe();
    }

    /** Throws an actionable error unless the key can be used now. */
    public void ensureReady() throws KeyUnavailableException {
        key();
    }

    /** Last key problem, or null. Does not contact the key store. */
    public String problem() {
        KeyUnavailableException failure = lastFailure;
        return key != null || failure == null ? null : failure.getMessage();
    }

    /** Allows the next use to ask the key store again (explicit employee action). */
    public void retryNow() {
        lastFailure = null;
        retryDelay = Duration.ofMinutes(1);
    }

    /**
     * Cached key, or one lookup. Failures are remembered with a growing delay
     * so a locked keyring is not prompted on every sample. Callers never queue
     * behind a lookup that is waiting on a locked keyring: they fail at once,
     * so status and clock-out stay responsive.
     */
    private SecretKeySpec key() throws KeyUnavailableException {
        SecretKeySpec cached = key;
        if (cached != null) {
            return cached;
        }
        boolean mine;
        try {
            mine = lookup.tryLock(250, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            mine = false;
        }
        if (!mine) {
            throw new KeyUnavailableException("waiting for " + vault.describe()
                    + " to answer (unlock it if it is asking)");
        }
        try {
            if (key != null) {
                return key;
            }
            KeyUnavailableException failure = lastFailure;
            if (failure != null && nanoTime.getAsLong() - retryAtNanos < 0) {
                throw failure;
            }
            try {
                key = loadOrCreate();
                lastFailure = null;
                return key;
            } catch (KeyUnavailableException e) {
                lastFailure = e;
                retryAtNanos = nanoTime.getAsLong() + retryDelay.toNanos();
                Duration doubled = retryDelay.multipliedBy(2);
                retryDelay = doubled.compareTo(Duration.ofMinutes(15)) > 0
                        ? Duration.ofMinutes(15) : doubled;
                throw e;
            }
        } finally {
            lookup.unlock();
        }
    }

    /** Distinct per profile, so profiles never share or overwrite a key. */
    /** The OS key store holding the profile key (used by the explicit local-data deletion). */
    public KeyVault vault() {
        return vault;
    }

    public String keyName() {
        return "data-key:" + fingerprint(home.toAbsolutePath().normalize().toString()
                .getBytes(StandardCharsets.UTF_8));
    }

    private Path marker() {
        return home.resolve("keys").resolve("key.id");
    }

    private SecretKeySpec loadOrCreate() throws KeyUnavailableException {
        try (ProcessLock lock = ProcessLock.acquire(home.resolve("key.lock"), 60_000)) {
            Optional<String> stored = vault.get(keyName());
            String expected = Files.isRegularFile(marker())
                    ? Files.readString(marker(), StandardCharsets.US_ASCII).strip() : null;
            if (stored.isPresent()) {
                byte[] raw = Base64.getDecoder().decode(stored.get());
                if (raw.length != 32) {
                    throw new KeyUnavailableException("the stored profile key is damaged");
                }
                if (expected != null && !expected.equals(fingerprint(raw))) {
                    throw new KeyUnavailableException("the key in " + vault.describe()
                            + " is not the one that encrypted this profile. Restore the original "
                            + "keyring, or see \"lost key\" in the README. Nothing was deleted.");
                }
                if (expected == null) {
                    Durable.write(marker(), fingerprint(raw));
                }
                return new SecretKeySpec(raw, "AES");
            }
            if (expected != null || encryptedDataExists()) {
                throw new KeyUnavailableException("the profile key is missing from "
                        + vault.describe() + " but encrypted records exist. Unlock or restore "
                        + "the keyring; a new key is not created. Nothing was deleted.");
            }
            byte[] raw = new byte[32];
            random.nextBytes(raw);
            vault.put(keyName(), Base64.getEncoder().encodeToString(raw));
            if (!vault.get(keyName()).map(v -> Arrays.equals(Base64.getDecoder().decode(v), raw))
                    .orElse(false)) {
                throw new KeyUnavailableException(vault.describe() + " did not keep the new key");
            }
            Durable.write(marker(), fingerprint(raw));
            return new SecretKeySpec(raw, "AES");
        } catch (KeyUnavailableException e) {
            throw e;
        } catch (IOException | IllegalArgumentException e) {
            throw new KeyUnavailableException("cannot use the profile key: " + e.getMessage());
        }
    }

    private boolean encryptedDataExists() throws IOException {
        if (Files.exists(home.resolve("auth.enc"))) {
            return true;
        }
        for (String dir : new String[] {"telemetry", "screenshots"}) {
            Path root = home.resolve(dir);
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(root)) {
                for (Path p : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                    if (startsEncrypted(p)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean startsEncrypted(Path p) throws IOException {
        try (var in = Files.newInputStream(p)) {
            byte[] head = in.readNBytes(LINE_PREFIX.length());
            return isSealed(head)
                    || new String(head, StandardCharsets.US_ASCII).equals(LINE_PREFIX);
        }
    }

    public static boolean isSealed(byte[] data) {
        return data.length >= MAGIC.length
                && Arrays.equals(data, 0, MAGIC.length, MAGIC, 0, MAGIC.length);
    }

    public static boolean isSealedLine(String line) {
        return line.startsWith(LINE_PREFIX);
    }

    public byte[] seal(byte[] plain, String context) throws KeyUnavailableException {
        SecretKeySpec k = key();
        byte[] nonce = new byte[NONCE];
        random.nextBytes(nonce);
        try {
            byte[] body = cipher(Cipher.ENCRYPT_MODE, k, nonce, context).doFinal(plain);
            return ByteBuffer.allocate(MAGIC.length + NONCE + body.length)
                    .put(MAGIC).put(nonce).put(body).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM unavailable", e);
        }
    }

    /** Throws plain {@link IOException} for a damaged record. */
    public byte[] open(byte[] sealed, String context) throws IOException {
        if (!isSealed(sealed) || sealed.length < MAGIC.length + NONCE + TAG_BITS / 8) {
            throw new DamagedRecordException("damaged encrypted record");
        }
        SecretKeySpec k = key();
        try {
            byte[] nonce = Arrays.copyOfRange(sealed, MAGIC.length, MAGIC.length + NONCE);
            return cipher(Cipher.DECRYPT_MODE, k, nonce, context)
                    .doFinal(sealed, MAGIC.length + NONCE, sealed.length - MAGIC.length - NONCE);
        } catch (GeneralSecurityException e) {
            throw new DamagedRecordException("damaged encrypted record (authentication failed)", e);
        }
    }

    public String sealLine(String plain, String context) throws KeyUnavailableException {
        return LINE_PREFIX + Base64.getEncoder().encodeToString(
                seal(plain.getBytes(StandardCharsets.UTF_8), context));
    }

    public String openLine(String line, String context) throws IOException {
        try {
            return new String(open(Base64.getDecoder()
                    .decode(line.substring(LINE_PREFIX.length())), context), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new IOException("damaged encrypted line", e);
        }
    }

    private static Cipher cipher(int mode, SecretKeySpec k, byte[] nonce, String context)
            throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, k, new GCMParameterSpec(TAG_BITS, nonce));
        c.updateAAD(context.getBytes(StandardCharsets.UTF_8));
        return c;
    }

    private static String fingerprint(byte[] data) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", d[i]));
            }
            return sb.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
