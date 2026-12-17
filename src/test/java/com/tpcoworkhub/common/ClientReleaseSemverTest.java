package com.tpcoworkhub.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClientReleaseSemverTest {

    @Test
    void comparesPrereleaseAndStableVersionsAccordingToSemver2() {
        assertTrue(ClientReleaseSemver.compare("0.1.0-rc.84", "0.1.0-rc.83") > 0);
        assertTrue(ClientReleaseSemver.compare("0.1.0-rc.100", "0.1.0-rc.99") > 0);
        assertTrue(ClientReleaseSemver.compare("0.1.0", "0.1.0-rc.99") > 0);
        assertTrue(ClientReleaseSemver.compare("0.1.0-rc.99", "0.1.0") < 0);
        assertTrue(ClientReleaseSemver.compare("0.2.0-rc.1", "0.1.0") > 0);
        assertTrue(ClientReleaseSemver.compare("1.0.0-alpha.1", "1.0.0-alpha") > 0);
        assertTrue(ClientReleaseSemver.compare("1.0.0-beta", "1.0.0-alpha.99") > 0);
        assertTrue(ClientReleaseSemver.compare("1.0.0-alpha", "1.0.0-1") > 0);
        assertEquals(0, ClientReleaseSemver.compare("0.1.0-rc.85+build.1", "0.1.0-rc.85+build.2"));
        assertEquals(0, ClientReleaseSemver.compare("1.2.3", "1.2.3"));
    }

    @Test
    void validatesStrictSemverAndNormalizesClientVersions() {
        assertTrue(ClientReleaseSemver.isValid("0.1.0-rc.85"));
        assertTrue(ClientReleaseSemver.isValid("1.0.0"));
        assertTrue(ClientReleaseSemver.isValid("2.10.3-beta.0+20261217"));

        assertFalse(ClientReleaseSemver.isValid(null));
        assertFalse(ClientReleaseSemver.isValid(""));
        assertFalse(ClientReleaseSemver.isValid("v0.1.0"));
        assertFalse(ClientReleaseSemver.isValid("01.0.0"));
        assertFalse(ClientReleaseSemver.isValid("1.0.0-rc.01"));
        assertFalse(ClientReleaseSemver.isValid("1.0"));
        assertFalse(ClientReleaseSemver.isValid("1.0.0-"));

        assertEquals("0.1.0-rc.83", ClientReleaseSemver.normalizeClientVersion("v0.1.0-rc.83"));
        assertEquals("0.1.0-rc.83", ClientReleaseSemver.normalizeClientVersion(" V0.1.0-rc.83 "));
        assertEquals("0.1.0-rc.83", ClientReleaseSemver.normalizeClientVersion("0.1.0-rc.83"));
        assertThrows(IllegalArgumentException.class, () -> ClientReleaseSemver.normalizeClientVersion("not-a-version"));
    }

    @Test
    void estimatesVersionLagAcrossPrereleasePatchMinorMajorAndFallbacks() {
        // Same major.minor.patch with matching numeric pre-release suffix (<prefix>.<digits> or <digits>)
        assertEquals(5, ClientReleaseSemver.estimateVersionLag("0.1.0-rc.80", "0.1.0-rc.85"));
        assertEquals(3, ClientReleaseSemver.estimateVersionLag("0.1.0-rc.82", "0.1.0-rc.85"));
        assertEquals(4, ClientReleaseSemver.estimateVersionLag("0.1.0-rc.81", "0.1.0-rc.85"));
        assertEquals(5, ClientReleaseSemver.estimateVersionLag("0.1.0-beta.5", "0.1.0-beta.10"));
        assertEquals(5, ClientReleaseSemver.estimateVersionLag("0.1.0-5", "0.1.0-10"));
        assertEquals(4, ClientReleaseSemver.estimateVersionLag("0.1.0-rc.0", "0.1.0-rc.4"));
        assertEquals(5, ClientReleaseSemver.estimateVersionLag("0.1.0-rc.linux.80", "0.1.0-rc.linux.85"));
        assertEquals(5, ClientReleaseSemver.estimateVersionLag("0.1.0-rc.80+build.1", "0.1.0-rc.85+build.2"));

        // Same major.minor with non-prerelease patch releases
        assertEquals(4, ClientReleaseSemver.estimateVersionLag("0.1.1", "0.1.5"));
        assertEquals(1, ClientReleaseSemver.estimateVersionLag("0.1.0-rc.80", "0.1.5"));
        assertEquals(1, ClientReleaseSemver.estimateVersionLag("0.1.0", "0.1.5-rc.1"));

        // Same major with minor diff > 0 (single minor jump 0.1.9 -> 0.2.0 must return 1)
        assertEquals(1, ClientReleaseSemver.estimateVersionLag("0.1.9", "0.2.0"));
        assertEquals(1, ClientReleaseSemver.estimateVersionLag("0.1.0-rc.85", "0.2.0-rc.1"));
        assertEquals(4, ClientReleaseSemver.estimateVersionLag("0.1.0", "0.5.0"));

        // Major diff > 0 (single major jump 1.x -> 2.0.0 must return 1)
        assertEquals(1, ClientReleaseSemver.estimateVersionLag("1.0.0", "2.0.0"));
        assertEquals(1, ClientReleaseSemver.estimateVersionLag("1.9.9", "2.0.0"));
        assertEquals(4, ClientReleaseSemver.estimateVersionLag("1.0.0", "5.0.0"));

        // Unquantifiable forward jumps fall back to 1
        assertEquals(1, ClientReleaseSemver.estimateVersionLag("0.1.0-rc.85", "0.1.0"));
        assertEquals(1, ClientReleaseSemver.estimateVersionLag("0.1.0-alpha.1", "0.1.0-beta.10"));
        assertEquals(1, ClientReleaseSemver.estimateVersionLag("0.1.0-rc.1", "0.1.0-rc.1.5"));
        assertEquals(1, ClientReleaseSemver.estimateVersionLag("0.1.0-alpha.a", "0.1.0-alpha.z"));

        // Equal or older latest returns 0
        assertEquals(0, ClientReleaseSemver.estimateVersionLag("0.1.0-rc.85", "0.1.0-rc.85"));
        assertEquals(0, ClientReleaseSemver.estimateVersionLag("0.1.0-rc.86", "0.1.0-rc.85"));
        assertEquals(0, ClientReleaseSemver.estimateVersionLag("0.1.0-rc.85+a", "0.1.0-rc.85+b"));

        // Huge numeric identifiers saturate cleanly at Integer.MAX_VALUE
        assertEquals(Integer.MAX_VALUE,
                ClientReleaseSemver.estimateVersionLag("0.1.0-rc.1", "0.1.0-rc.99999999999999999999"));

        // Canonical precedence strips build metadata only
        assertEquals("0.1.0-rc.85", ClientReleaseSemver.canonicalPrecedence("0.1.0-rc.85+build.42"));
        assertEquals("1.2.3", ClientReleaseSemver.canonicalPrecedence("1.2.3"));
        assertThrows(IllegalArgumentException.class, () -> ClientReleaseSemver.estimateVersionLag("invalid", "0.1.0"));
    }
}
