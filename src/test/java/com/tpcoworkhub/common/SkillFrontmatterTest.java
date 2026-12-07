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
    void parseAndValidateNormalizesMetadataAuthAndRejectsInvalidDeclarations() {
        SkillFrontmatter.ParsedFrontmatter parsed = SkillFrontmatter.parseAndValidate(
                "---\n"
                        + "name: oa-leave-query\n"
                        + "description: Query OA leave records\n"
                        + "metadata:\n"
                        + "  auth:\n"
                        + "    mode: hub-token\n"
                        + "    targets:\n"
                        + "      - https://ISP.tpasset.com/api/oa/\n"
                        + "      - http://127.0.0.1:8080\n"
                        + "    inject:\n"
                        + "      - header\n"
                        + "      - jsonBody\n"
                        + "    reason: \"  调用企业 OA 接口查询本人待办与请假单  \"\n"
                        + "---\n# Body");
        SkillAuthManifest manifest = parsed.getAuthManifest();
        assertNotNull(manifest);
        assertEquals("hub-token", manifest.getMode());
        assertEquals(java.util.Arrays.asList("https://isp.tpasset.com/api/oa/", "http://127.0.0.1:8080/"),
                manifest.getTargets());
        assertEquals(java.util.Arrays.asList("header", "jsonBody"), manifest.getInject());
        assertEquals("调用企业 OA 接口查询本人待办与请假单", manifest.getReason());

        SkillFrontmatter.ParsedFrontmatter defaultInject = SkillFrontmatter.parseAndValidate(
                "---\nname: minimal-auth\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/\n---\nBody");
        assertNotNull(defaultInject.getAuthManifest());
        assertEquals(java.util.Collections.singletonList("header"), defaultInject.getAuthManifest().getInject());
        assertNull(defaultInject.getAuthManifest().getReason());

        SkillFrontmatter.ParsedFrontmatter nullAuth = SkillFrontmatter.parseAndValidate(
                "---\nname: no-auth\ndescription: ok\nmetadata:\n  auth: null\n---\nBody");
        assertNull(nullAuth.getAuthManifest());

        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: bad-auth-type\ndescription: ok\nmetadata:\n  auth: hub-token\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: bad-mode\ndescription: ok\nmetadata:\n  auth:\n    mode: static-key\n    targets:\n      - https://isp.tpasset.com/\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: empty-targets\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets: []\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: bad-scheme\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - ftp://isp.tpasset.com/\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: userinfo-target\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://user:pass@isp.tpasset.com/\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: query-target\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/api?foo=1\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: hash-target\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/api#frag\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: traversal-target\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/api/../secret\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: pct-traversal\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/api/%2e%2e/secret\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: bad-inject\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/\n    inject:\n      - cookie\n---\n"));
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: dup-inject\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/\n    inject:\n      - header\n      - header\n---\n"));
        StringBuilder longReason = new StringBuilder();
        for (int i = 0; i < 201; i++) longReason.append('x');
        assertThrows(IllegalArgumentException.class, () -> SkillFrontmatter.parseAndValidate(
                "---\nname: long-reason\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/\n    reason: " + longReason + "\n---\n"));
    }
}
