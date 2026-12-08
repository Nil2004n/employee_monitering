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

    @Test
    void windowsChecksTheArchitectureOfTheOperatingSystemNotJustTheRuntime() {
        HostOs.Host x64Jvm = HostOs.Host.of("Windows 11", "amd64");
        assertNull(x64Jvm.unsupportedReason(Map.of("PROCESSOR_ARCHITECTURE", "AMD64")), "native x64");
        assertNull(x64Jvm.unsupportedReason(Map.of("PROCESSOR_ARCHITECTURE", "x86", "PROCESSOR_ARCHITEW6432", "AMD64")),
                "a 32-bit launcher on x64 Windows: WOW64 variable wins");
        assertNotNull(x64Jvm.unsupportedReason(Map.of("PROCESSOR_ARCHITECTURE", "AMD64", "PROCESSOR_ARCHITEW6432", "ARM64")),
                "an x64 process emulated on ARM64 Windows is not accepted");
        assertNotNull(x64Jvm.unsupportedReason(Map.of("PROCESSOR_ARCHITECTURE", "ARM64")), "ARM64");
        assertNotNull(x64Jvm.unsupportedReason(Map.of("PROCESSOR_ARCHITECTURE", "x86")), "actual x86");
        assertNotNull(x64Jvm.unsupportedReason(Map.of()), "missing: never assumed to be x64");
        assertNotNull(x64Jvm.unsupportedReason(Map.of("PROCESSOR_ARCHITECTURE", "sparc")), "unexpected value");
        assertNotNull(HostOs.Host.of("Windows 11", "x86").unsupportedReason(Map.of("PROCESSOR_ARCHITECTURE", "AMD64")), "a 32-bit runtime is a separate runtime check");
        assertNull(HostOs.Host.of("Linux", "amd64").unsupportedReason(Map.of()), "Linux does not read the Windows variables");
        assertThrows(HostOs.UnsupportedPlatformException.class,
                () -> x64Jvm.requireDeclared(Map.of("PROCESSOR_ARCHITECTURE", "AMD64", "PROCESSOR_ARCHITEW6432", "ARM64")));
    }
}
