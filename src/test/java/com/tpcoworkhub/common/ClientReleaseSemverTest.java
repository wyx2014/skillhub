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
    void normalizesCanonicalPrecedenceWithoutBuildMetadata() {
        assertEquals("0.1.0-rc.85", ClientReleaseSemver.canonicalPrecedence("0.1.0-rc.85+build.42"));
        assertEquals("1.2.3", ClientReleaseSemver.canonicalPrecedence("1.2.3"));
        assertThrows(IllegalArgumentException.class, () -> ClientReleaseSemver.canonicalPrecedence("invalid"));
    }
}
