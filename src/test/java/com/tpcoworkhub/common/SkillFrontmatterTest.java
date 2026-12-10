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

    @Test
    void parseAndValidateAcceptsCanonicalFrontmatterMatchingDesktopContract() {
        SkillFrontmatter.ParsedFrontmatter parsed = SkillFrontmatter.parseAndValidate(
                "---\r\n"
                        + "name: pdf-tools-2\r\n"
                        + "description: \"功能: 编辑与提取 PDF\"\r\n"
                        + "disable-model-invocation: true\r\n"
                        + "user-invocable: \"yes\"\r\n"
                        + "metadata:\r\n"
                        + "  author: alice\r\n"
                        + "---\r\n"
                        + "# Body\r\nUse tools.");
        assertEquals("pdf-tools-2", parsed.getName());
        assertEquals("功能: 编辑与提取 PDF", parsed.getDescription());
        assertTrue(parsed.getBody().contains("# Body"));

        // YAML 1.2 keeps date-like and yes/on words as strings instead of coercing to Date/Boolean.
        SkillFrontmatter.ParsedFrontmatter yaml12 = SkillFrontmatter.parseAndValidate(
                "---\nname: 2026-01-01\ndescription: |\n  Line one\n  Line two\n---\nBody");
        assertEquals("2026-01-01", yaml12.getName());
        assertTrue(yaml12.getDescription().contains("Line one"));
    }

    @Test
    void parseAndValidateRejectsInvalidDelimitersYamlFieldsAndLegacyKeys() {
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate("# Plain markdown"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "\uFEFF---\nname: bom-skill\ndescription: Has BOM\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "--- \nname: trailing-open\ndescription: Space on opening\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: trailing-close\ndescription: Space on closing\n--- \n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: dot-close\ndescription: Dot closing\n...\n# Body"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: unquoted-colon\ndescription: 功能: 更新说明\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: MySkill\ndescription: Uppercase name\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: 123\ndescription: Numeric name\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\ndescription: Too long\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: missing-desc\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: blank-desc\ndescription: \"   \"\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: legacy-1\ndescription: ok\ndisableModelInvocation: true\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: legacy-2\ndescription: ok\nmodelInvocable: false\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: legacy-3\ndescription: ok\nuserInvocable: true\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: bad-bool\ndescription: ok\nuser-invocable: maybe\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: bad-meta\ndescription: ok\nmetadata: not-a-map\n---\n"));
    }

    @Test
    void parseAndValidateAcceptsLegacySkillsWithMetadataAuth() {
        SkillFrontmatter.ParsedFrontmatter blockAuth = SkillFrontmatter.parseAndValidate(
                "---\n"
                        + "name: caihui-stock-basic\n"
                        + "description: Query stock basic info\n"
                        + "metadata:\n"
                        + "  auth:\n"
                        + "    mode: hub-token\n"
                        + "    targets:\n"
                        + "      - http://10.17.11.192/tpa_sjzx_sjfw/\n"
                        + "    inject:\n"
                        + "      - header\n"
                        + "    reason: Query corporate data service\n"
                        + "---\n# Body");
        assertEquals("caihui-stock-basic", blockAuth.getName());
        assertEquals("Query stock basic info", blockAuth.getDescription());
        assertTrue(blockAuth.getData().get("metadata") instanceof java.util.Map);

        // Arbitrary metadata.auth shapes are also accepted as ordinary metadata without strict auth schema enforcement.
        SkillFrontmatter.ParsedFrontmatter customAuth = SkillFrontmatter.parseAndValidate(
                "---\nname: legacy-custom\ndescription: ok\nmetadata:\n  auth:\n    mode: custom\n    targets: []\n---\nBody");
        assertEquals("legacy-custom", customAuth.getName());
    }
}
