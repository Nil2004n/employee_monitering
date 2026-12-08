package com.keyring.platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.Locale;

/**
 * Owner-only protection of the profile directory (queue, keys, settings, locks, sockets).
 * <ul>
 *   <li>POSIX (Linux, macOS): mode 0700 on the directory, exactly the behaviour the agent always had.</li>
 *   <li>Windows (NTFS): the directory ACL is replaced by one inheritable entry for the owner, and the
 *       result is read back. If the ACL cannot be applied or read back, this throws BEFORE any secret is
 *       written (fail closed). Files created inside inherit it.</li>
 * </ul>
 * Administrators and SYSTEM can always take ownership of a file on the machine; this protects against
 * other standard accounts, not against a privileged machine operator.
 *
 * <p>STATUS: the POSIX branch is verified on Linux. The NTFS branch is implemented and unit-tested with a
 * fake ACL view only; it has NOT been run on Windows (check F2).
 */
public final class ProfileAccess {
    private ProfileAccess() {}

    /** Result of {@link #verifyDirectory}. */
    public record Verdict(boolean ok, String detail) {}

    /** Protects the directory (creating it first). Throws when the protection cannot be established. */
    public static void secureDirectory(Path dir) throws IOException {
        secureDirectory(dir, HostOs.current());
    }

    static void secureDirectory(Path dir, HostOs os) throws IOException {
        if (os != HostOs.WINDOWS && !Files.exists(dir)) {
            try {
                // Created owner-only from the start: no permissive window followed by a repair.
                Files.createDirectories(dir, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                        EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)));
            } catch (UnsupportedOperationException noPosix) {
                Files.createDirectories(dir);
            }
        } else {
            Files.createDirectories(dir);
        }
        if (os == HostOs.WINDOWS) {
            AclFileAttributeView view = Files.getFileAttributeView(dir, AclFileAttributeView.class);
            secureWithAcl(dir, view, Files.getOwner(dir));
            return;
        }
        try {
            Files.setPosixFilePermissions(dir, EnumSet.of(PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));
        } catch (UnsupportedOperationException ignored) {
            // A filesystem without POSIX modes: unchanged from before this class existed.
        }
    }

    /**
     * Makes sure a log or other sensitive file is protected BEFORE anything is written to it. POSIX: created owner-only (0600) when absent;
     * an existing file is tightened and read back. Windows: the file inherits the owner-only ACL of its folder, which is read back instead.
     * Throws, so the caller must not open the file, when the protection cannot be established.
     */
    public static void secureFile(Path file) throws IOException {
        secureFile(file, HostOs.current());
    }

    static void secureFile(Path file, HostOs os) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        if (os == HostOs.WINDOWS) {
            Verdict v = verifyDirectory(parent, os);
            if (!v.ok()) {
                throw new IOException("refusing to use " + file.getFileName() + ": its folder is not protected (" + v.detail() + ")");
            }
            if (!Files.exists(file)) {
                Files.createFile(file);
            }
            return;
        }
        Set<PosixFilePermission> ownerOnly = EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        try {
            if (!Files.exists(file)) {
                Files.createFile(file, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(ownerOnly));
            } else {
                Files.setPosixFilePermissions(file, ownerOnly);
            }
            boolean others = Files.getPosixFilePermissions(file).stream()
                    .anyMatch(p -> p.name().startsWith("GROUP_") || p.name().startsWith("OTHERS_"));
            if (others) {
                throw new IOException("refusing to use " + file.getFileName() + ": group or other access could not be removed");
            }
        } catch (UnsupportedOperationException noPosix) {
            throw new IOException("refusing to use " + file.getFileName() + ": this filesystem exposes no permission model");
        }
    }

    /** NTFS branch, separated so a fake view can drive it in tests. */
    static void secureWithAcl(Path dir, AclFileAttributeView view, UserPrincipal owner) throws IOException {
        if (view == null) {
            throw new IOException("cannot protect " + dir + ": this filesystem offers no access-control list; "
                    + "refusing to store credentials or evidence there");
        }
        AclEntry ownerOnly = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                .build();
        view.setAcl(List.of(ownerOnly));
        Verdict v = verifyAcl(view, owner);
        if (!v.ok()) {
            throw new IOException("cannot protect " + dir + ": " + v.detail());
        }
    }

    /** Reads the protection back; used at start-up and shown by status. */
    public static Verdict verifyDirectory(Path dir) {
        return verifyDirectory(dir, HostOs.current());
    }

    static Verdict verifyDirectory(Path dir, HostOs os) {
        try {
            if (os == HostOs.WINDOWS) {
                return verifyAcl(Files.getFileAttributeView(dir, AclFileAttributeView.class), Files.getOwner(dir));
            }
            var perms = Files.getPosixFilePermissions(dir);
            boolean others = perms.stream().anyMatch(p -> p.name().startsWith("GROUP_") || p.name().startsWith("OTHERS_"));
            return others ? new Verdict(false, "group or other access is set on " + dir) : new Verdict(true, "owner only");
        } catch (UnsupportedOperationException e) {
            return new Verdict(false, "this filesystem exposes no permission model");
        } catch (IOException e) {
            return new Verdict(false, "cannot read permissions: " + e.getMessage());
        }
    }

    /** Only the owner (and the machine's own administrative principals) may appear in an ALLOW entry. */
    static Verdict verifyAcl(AclFileAttributeView view, UserPrincipal owner) throws IOException {
        if (view == null) {
            return new Verdict(false, "no access-control list is available");
        }
        for (AclEntry e : view.getAcl()) {
            if (e.type() != AclEntryType.ALLOW) {
                continue;
            }
            String name = e.principal().getName();
            if (e.principal().equals(owner) || name.equals(owner.getName()) || isPrivileged(name)) {
                continue;
            }
            return new Verdict(false, "another principal can access it: " + name);
        }
        return new Verdict(true, "owner only");
    }

    private static boolean isPrivileged(String principal) {
        String n = principal.toLowerCase(Locale.ROOT);
        return n.endsWith("\\system") || n.equals("system") || n.endsWith("\\administrators")
                || n.equals("administrators");
    }
}
