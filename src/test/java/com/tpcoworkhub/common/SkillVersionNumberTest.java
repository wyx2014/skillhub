package com.tpcoworkhub.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class SkillVersionNumberTest {
    @ParameterizedTest
    @ValueSource(strings = {"0.0.0", "1.0.0", "2.10.100", "9999999999999999999999999.0.1"})
    void acceptsStableVersions(String value) {
        assertDoesNotThrow(() -> SkillVersionNumber.validate(value));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "1", "1.0", "v1.0.0", "01.0.0", "1.00.0", "1.0.-1", "1.0.0-beta", " 1.0.0", "1.0.0\n"})
    void rejectsInvalidVersions(String value) {
        assertThrows(IllegalArgumentException.class, () -> SkillVersionNumber.validate(value));
    }

    @Test
    void comparesNumbersAcrossDigitBoundariesWithoutOverflow() {
        assertTrue(SkillVersionNumber.compare("1.10.0", "1.9.99") > 0);
        assertTrue(SkillVersionNumber.compare("2.0.0", "1.999.999") > 0);
        assertTrue(SkillVersionNumber.compare("1.0.99999999999999999999", "1.0.9999999999999999999") > 0);
        assertEquals(0, SkillVersionNumber.compare("1.2.3", "1.2.3"));
        assertTrue(SkillVersionNumber.compare("1.0.0", "2.0.0") < 0);
        assertFalse(SkillVersionNumber.isValid(null));
    }
}
