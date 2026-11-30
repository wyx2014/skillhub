package com.tpcoworkhub.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SkillFrontmatterTest {

    @Test
    void extractsTrimmedAndUnquotedTopLevelName() {
        assertEquals("self-improvement", SkillFrontmatter.extractName(
                "---\nname: self-improvement\ndescription: Improves workflows\n---\n# Heading"));
        assertEquals("self-improvement", SkillFrontmatter.extractName(
                "\uFEFF---\r\nname: \"  self-improvement  \"\r\n---\r\nBody"));
        assertEquals("my-skill", SkillFrontmatter.extractName(
                "---\nname: 'my-skill'\n---\n"));
        assertEquals("quoted: colon", SkillFrontmatter.extractName(
                "---\nname: \"quoted: colon\"\n---\n"));
        assertEquals("block skill", SkillFrontmatter.extractName(
                "---\nname: |\n  block\n  skill\ndescription: test\n---\n"));
    }

    @Test
    void ignoresNestedKeysAndBodyOutsideFrontmatter() {
        assertEquals("top-level", SkillFrontmatter.extractName(
                "---\nmetadata:\n  name: nested-name\nname: top-level\n---\n"));
        assertNull(SkillFrontmatter.extractName(
                "---\nmetadata:\n  name: nested-only\n---\n"));
        assertNull(SkillFrontmatter.extractName(
                "# No frontmatter\n---\nname: body-name\n---\n"));
        assertNull(SkillFrontmatter.extractName(
                "---\ndescription: missing name\n---\nname: after-frontmatter\n"));
        assertNull(SkillFrontmatter.extractName(
                "---\nname: \"   \"\n---\n"));
    }

    @Test
    void fallsBackToSlugWhenFrontmatterNameIsMissing() {
        assertEquals("self-improvement", SkillFrontmatter.resolveSkillName(
                "---\nname: self-improvement\n---\n# Doc", "self-improving-agent"));
        assertEquals("self-improving-agent", SkillFrontmatter.resolveSkillName(
                "# Plain markdown without frontmatter", "self-improving-agent"));
        assertEquals("self-improving-agent", SkillFrontmatter.resolveSkillName(
                null, "  self-improving-agent  "));
    }

    @Test
    void capsVeryLongNamesToColumnLimit() {
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            longName.append('a');
        }
        String extracted = SkillFrontmatter.extractName("---\nname: " + longName + "\n---\n");
        assertNotNull(extracted);
        assertEquals(SkillFrontmatter.MAX_SKILL_NAME_LENGTH, extracted.length());
    }
}
