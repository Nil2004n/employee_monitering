package com.keyring.platform;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Pure selection logic (unit test with strings; says nothing about a real Windows or macOS machine). */
class HostOsTest {
    @Test
    void parsesOperatingSystemNames() {
        assertEquals(HostOs.LINUX, HostOs.parse("Linux"));
        assertEquals(HostOs.WINDOWS, HostOs.parse("Windows 11"));
        assertEquals(HostOs.MACOS, HostOs.parse("Mac OS X"));
        assertEquals(HostOs.OTHER, HostOs.parse("FreeBSD"));
        assertEquals(HostOs.OTHER, HostOs.parse(null));
    }

    @Test
    void normalizesArchitectures() {
        assertEquals("x86_64", HostOs.normalizeArch("amd64"));
        assertEquals("x86_64", HostOs.normalizeArch("x86_64"));
        assertEquals("aarch64", HostOs.normalizeArch("arm64"));
        assertEquals("aarch64", HostOs.normalizeArch("aarch64"));
        assertEquals("unknown", HostOs.normalizeArch(""));
    }

    @Test
    void onlyTheDeclaredTargetsAreDeclared() {
        assertTrue(HostOs.Host.of("Linux", "amd64").declaredTarget());
        assertTrue(HostOs.Host.of("Windows 11", "amd64").declaredTarget());
        assertTrue(HostOs.Host.of("Mac OS X", "aarch64").declaredTarget());
        assertFalse(HostOs.Host.of("Mac OS X", "x86_64").declaredTarget(), "no Intel Mac");
        assertFalse(HostOs.Host.of("Windows 11", "aarch64").declaredTarget(), "no Windows ARM");
        assertFalse(HostOs.Host.of("Linux", "aarch64").declaredTarget());
        assertFalse(HostOs.Host.of("FreeBSD", "amd64").declaredTarget());
    }

    @Test
    void undeclaredCombinationsFailClearlyUnlessOverridden() {
        var intelMac = HostOs.Host.of("Mac OS X", "x86_64");
        var e = assertThrows(HostOs.UnsupportedPlatformException.class, () -> intelMac.requireDeclared(Map.of()));
        assertTrue(e.getMessage().contains("Intel Macs are not supported"), e.getMessage());
        assertThrows(HostOs.UnsupportedPlatformException.class,
                () -> intelMac.requireDeclared(Map.of(HostOs.ALLOW_UNSUPPORTED_ENV, "yes")));
        assertDoesNotThrow(() -> intelMac.requireDeclared(Map.of(HostOs.ALLOW_UNSUPPORTED_ENV, "1")));
        assertDoesNotThrow(() -> HostOs.Host.of("Linux", "amd64").requireDeclared(Map.of()));
    }
}
