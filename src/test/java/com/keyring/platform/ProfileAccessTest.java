package com.keyring.platform;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProfileAccessTest {
    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void posixKeepsTheOwnerOnlyDirectoryItAlwaysHad(@TempDir Path root) throws Exception {
        Path dir = root.resolve("profile");
        ProfileAccess.secureDirectory(dir);
        assertEquals(EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE), Files.getPosixFilePermissions(dir));
        assertTrue(ProfileAccess.verifyDirectory(dir).ok());
        Files.setPosixFilePermissions(dir, EnumSet.allOf(PosixFilePermission.class));
        assertFalse(ProfileAccess.verifyDirectory(dir).ok(), "group/other access must be reported");
    }

    // ---- NTFS branch: driven by a fake ACL view. Proves the logic only, NOT Windows behaviour (check F2). ----

    private record Principal(String name) implements UserPrincipal {
        @Override public String getName() { return name; }
    }

    private static final class FakeView implements AclFileAttributeView {
        List<AclEntry> acl = new ArrayList<>();
        final boolean keepsWrites;
        FakeView(boolean keepsWrites) { this.keepsWrites = keepsWrites; }
        @Override public String name() { return "acl"; }
        @Override public List<AclEntry> getAcl() { return acl; }
        @Override public void setAcl(List<AclEntry> a) { if (keepsWrites) acl = new ArrayList<>(a); }
        @Override public UserPrincipal getOwner() { return new Principal("PC\\alice"); }
        @Override public void setOwner(UserPrincipal o) { }
    }

    private static AclEntry allow(String who) {
        return AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(new Principal(who))
                .setPermissions(java.nio.file.attribute.AclEntryPermission.READ_DATA).build();
    }

    @Test
    void ntfsSetsAnOwnerOnlyInheritableAclAndReadsItBack(@TempDir Path dir) throws Exception {
        FakeView view = new FakeView(true);
        view.acl.add(allow("PC\\bob")); // an inherited entry for another account
        ProfileAccess.secureWithAcl(dir, view, new Principal("PC\\alice"));
        assertEquals(1, view.acl.size());
        assertEquals("PC\\alice", view.acl.get(0).principal().getName());
        assertTrue(view.acl.get(0).flags().containsAll(EnumSet.of(
                java.nio.file.attribute.AclEntryFlag.FILE_INHERIT, java.nio.file.attribute.AclEntryFlag.DIRECTORY_INHERIT)));
    }

    @Test
    void ntfsFailsClosedWhenTheAclCannotBeAppliedOrReadBack(@TempDir Path dir) {
        assertThrows(IOException.class, () -> ProfileAccess.secureWithAcl(dir, null, new Principal("PC\\alice")));
        FakeView ignoresWrites = new FakeView(false);
        ignoresWrites.acl.add(allow("PC\\bob"));
        IOException e = assertThrows(IOException.class,
                () -> ProfileAccess.secureWithAcl(dir, ignoresWrites, new Principal("PC\\alice")));
        assertTrue(e.getMessage().contains("PC\\bob"), e.getMessage());
    }

    @Test
    void verifyAcceptsOwnerSystemAndAdministratorsButNotOthers() throws Exception {
        FakeView v = new FakeView(true);
        v.acl.add(allow("PC\\alice"));
        v.acl.add(allow("NT AUTHORITY\\SYSTEM"));
        v.acl.add(allow("BUILTIN\\Administrators"));
        assertTrue(ProfileAccess.verifyAcl(v, new Principal("PC\\alice")).ok());
        v.acl.add(allow("BUILTIN\\Users"));
        assertFalse(ProfileAccess.verifyAcl(v, new Principal("PC\\alice")).ok());
    }
}
