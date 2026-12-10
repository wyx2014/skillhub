package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.controller.ClientConfigController;
import com.tpcoworkhub.controller.SkillAuthAdminController;
import com.tpcoworkhub.dto.SkillAuthPolicyDto;
import com.tpcoworkhub.dto.SkillAuthPolicyDto.TargetRule;
import com.tpcoworkhub.entity.Users;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SkillAuthPolicyServiceTest {
    private ObjectMapper json;
    private JdbcTemplate jdbc;
    private AtomicReference<Map<String, Object>> storedRow;
    private SkillAuthPolicyService policyService;

    @BeforeEach
    void setUp() {
        json = new ObjectMapper();
        jdbc = mock(JdbcTemplate.class);
        storedRow = new AtomicReference<>();

        when(jdbc.queryForList(contains("FROM `skill_auth_policy`"))).thenAnswer(inv -> {
            Map<String, Object> row = storedRow.get();
            return row == null ? Collections.<Map<String, Object>>emptyList() : Collections.singletonList(row);
        });
        when(jdbc.update(contains("INSERT IGNORE INTO `skill_auth_policy`"), any(), any(), any(), any()))
                .thenAnswer(inv -> {
                    if (storedRow.get() == null) {
                        Map<String, Object> row = new HashMap<>();
                        row.put("policy_json", inv.getArgument(1));
                        row.put("revision", inv.getArgument(2));
                        row.put("updated_by", inv.getArgument(3));
                        row.put("updated_at", inv.getArgument(4));
                        storedRow.set(row);
                        return 1;
                    }
                    return 0;
                });
        when(jdbc.update(contains("ON DUPLICATE KEY UPDATE"), any(), any(), any(), any()))
                .thenAnswer(inv -> {
                    Map<String, Object> row = new HashMap<>();
                    row.put("policy_json", inv.getArgument(1));
                    row.put("revision", inv.getArgument(2));
                    row.put("updated_by", inv.getArgument(3));
                    row.put("updated_at", inv.getArgument(4));
                    storedRow.set(row);
                    return 1;
                });

        policyService = new SkillAuthPolicyService(jdbc, json, "", "isptest.tpasset.com,oa-dev.internal");
    }

    private static TargetRule rule(String id, String label, List<String> schemes, String host,
                                   List<Integer> ports, List<String> pathPrefixes,
                                   List<String> inject, List<String> tokenForms, boolean enabled) {
        TargetRule r = new TargetRule();
        r.setId(id);
        r.setLabel(label);
        r.setSchemes(schemes);
        r.setHostPattern(host);
        r.setPorts(ports);
        r.setPathPrefixes(pathPrefixes);
        r.setInject(inject);
        r.setTokenForms(tokenForms);
        r.setEnabled(enabled);
        return r;
    }

    @Test
    void validatesAllowedHttpsWildcardAndPrivateHttpRulesAndRejectsUnsafePatterns() {
        List<TargetRule> valid = Arrays.asList(
                rule("isp-main", "企业 ISP 网关", Collections.singletonList("https"), "ISP.tpasset.com",
                        Collections.singletonList(443), Collections.singletonList("/"),
                        Arrays.asList("header", "query", "jsonBody"), Arrays.asList("bearer", "raw"), true),
                rule("sub-corp", "子域 HTTPS", Collections.singletonList("https"), "*.tpasset.com",
                        Collections.<Integer>emptyList(), Collections.singletonList("/api/"),
                        Collections.singletonList("header"), Collections.singletonList("bearer"), true),
                rule("local-dev", "本地调试", Collections.singletonList("http"), "127.0.0.1",
                        Collections.singletonList(8080), Collections.singletonList("/api/"),
                        Collections.singletonList("header"), Collections.singletonList("bearer"), true),
                rule("rfc1918-a", "私网 A", Collections.singletonList("http"), "10.20.30.40",
                        null, Collections.singletonList("/"),
                        Collections.singletonList("header"), Collections.singletonList("raw"), true),
                rule("rfc1918-b", "私网 B", Collections.singletonList("http"), "172.16.8.9",
                        null, Collections.singletonList("/"),
                        Collections.singletonList("header"), Collections.singletonList("bearer"), true),
                rule("rfc1918-c", "私网 C", Collections.singletonList("http"), "192.168.1.50",
                        null, Collections.singletonList("/"),
                        Collections.singletonList("header"), Collections.singletonList("bearer"), true),
                rule("intranet-test", "测试网关", Arrays.asList("https", "http"), "isptest.tpasset.com",
                        Arrays.asList(80, 443), Collections.singletonList("/oa/"),
                        Collections.singletonList("header"), Collections.singletonList("bearer"), true)
        );
        List<TargetRule> normalized = policyService.validateAndNormalizeTargets(valid);
        assertEquals(7, normalized.size());
        assertEquals("isp.tpasset.com", normalized.get(0).getHostPattern());
        assertTrue(normalized.get(3).getPorts().isEmpty());

        // Reject global wildcard and single-label wildcard
        assertThrows(IllegalArgumentException.class, () -> policyService.validateAndNormalizeTargets(
                Collections.singletonList(rule("bad1", "Wild", Collections.singletonList("https"), "*",
                        null, Collections.singletonList("/"), Collections.singletonList("header"),
                        Collections.singletonList("bearer"), true))));
        assertThrows(IllegalArgumentException.class, () -> policyService.validateAndNormalizeTargets(
                Collections.singletonList(rule("bad2", "TLD", Collections.singletonList("https"), "*.com",
                        null, Collections.singletonList("/"), Collections.singletonList("header"),
                        Collections.singletonList("bearer"), true))));
        // Reject wildcard over HTTP
        assertThrows(IllegalArgumentException.class, () -> policyService.validateAndNormalizeTargets(
                Collections.singletonList(rule("bad3", "HttpWild", Collections.singletonList("http"), "*.tpasset.com",
                        null, Collections.singletonList("/"), Collections.singletonList("header"),
                        Collections.singletonList("bearer"), true))));
        // Reject public domain or public IP over HTTP
        assertThrows(IllegalArgumentException.class, () -> policyService.validateAndNormalizeTargets(
                Collections.singletonList(rule("bad4", "PubHttp", Collections.singletonList("http"), "isp.tpasset.com",
                        null, Collections.singletonList("/"), Collections.singletonList("header"),
                        Collections.singletonList("bearer"), true))));
        assertThrows(IllegalArgumentException.class, () -> policyService.validateAndNormalizeTargets(
                Collections.singletonList(rule("bad5", "PubIp", Collections.singletonList("http"), "8.8.8.8",
                        null, Collections.singletonList("/"), Collections.singletonList("header"),
                        Collections.singletonList("bearer"), true))));
        assertThrows(IllegalArgumentException.class, () -> policyService.validateAndNormalizeTargets(
                Collections.singletonList(rule("bad6", "NonPriv", Collections.singletonList("http"), "172.32.0.1",
                        null, Collections.singletonList("/"), Collections.singletonList("header"),
                        Collections.singletonList("bearer"), true))));
        // Reject userinfo/port/slash in hostPattern
        assertThrows(IllegalArgumentException.class, () -> policyService.validateAndNormalizeTargets(
                Collections.singletonList(rule("bad7", "PortInHost", Collections.singletonList("https"), "isp.tpasset.com:443",
                        null, Collections.singletonList("/"), Collections.singletonList("header"),
                        Collections.singletonList("bearer"), true))));
        // Reject path traversal & encoded slashes & query in pathPrefixes
        for (String badPrefix : new String[]{"api/", "/api/../secret", "/api/%2e%2e/", "/api/%2f", "/api\\x", "/api?a=1", "/api#x"}) {
            assertThrows(IllegalArgumentException.class, () -> policyService.validateAndNormalizeTargets(
                    Collections.singletonList(rule("bad-prefix", "Path", Collections.singletonList("https"), "isp.tpasset.com",
                            null, Collections.singletonList(badPrefix), Collections.singletonList("header"),
                            Collections.singletonList("bearer"), true))), "should reject: " + badPrefix);
        }
        // Reject duplicate rule IDs and invalid port
        assertThrows(IllegalArgumentException.class, () -> policyService.validateAndNormalizeTargets(Arrays.asList(
                rule("dup", "One", Collections.singletonList("https"), "a.example.com", null,
                        Collections.singletonList("/"), Collections.singletonList("header"), Collections.singletonList("bearer"), true),
                rule("dup", "Two", Collections.singletonList("https"), "b.example.com", null,
                        Collections.singletonList("/"), Collections.singletonList("header"), Collections.singletonList("bearer"), true)
        )));
        assertThrows(IllegalArgumentException.class, () -> policyService.validateAndNormalizeTargets(
                Collections.singletonList(rule("bad-port", "Port", Collections.singletonList("https"), "a.example.com",
                        Collections.singletonList(70000), Collections.singletonList("/"), Collections.singletonList("header"),
                        Collections.singletonList("bearer"), true))));
    }

    @Test
    void seedsDefaultPolicyFromEnvAndNormalizesNarrowLegacyRulesAndMinimalInputs() {
        // Legacy narrow stored rule (only inject=["header"] and tokenForms=["bearer"]) must normalize to full modes.
        String seedJson = "[{\"id\":\"isp-main\",\"label\":\"企业 ISP 网关\",\"schemes\":[\"https\"],"
                + "\"hostPattern\":\"isp.tpasset.com\",\"ports\":[443],\"pathPrefixes\":[\"/\"],"
                + "\"inject\":[\"header\"],\"tokenForms\":[\"bearer\"],\"enabled\":true},"
                + "{\"id\":\"disabled-one\",\"label\":\"停用项\",\"schemes\":[\"https\"],"
                + "\"hostPattern\":\"old.tpasset.com\",\"pathPrefixes\":[\"/\"],"
                + "\"inject\":[\"header\"],\"tokenForms\":[\"bearer\"],\"enabled\":false}]";
        SkillAuthPolicyService seeded = new SkillAuthPolicyService(jdbc, json, seedJson, "isptest.tpasset.com");

        SkillAuthPolicyDto.AdminPolicyResponse adminView = seeded.getAdminPolicy();
        assertEquals(2, adminView.getTargets().size());
        assertEquals(Arrays.asList("header", "query", "jsonBody"), adminView.getTargets().get(0).getInject());
        assertEquals(Arrays.asList("bearer", "raw"), adminView.getTargets().get(0).getTokenForms());

        SkillAuthPolicyDto.ClientConfigView clientView = seeded.clientView();
        assertEquals(1, clientView.getVersion());
        assertNotNull(clientView.getRevision());
        assertEquals(1, clientView.getTargets().size());
        assertEquals("isp-main", clientView.getTargets().get(0).getId());
        assertEquals(Arrays.asList("header", "query", "jsonBody"), clientView.getTargets().get(0).getInject());
        assertEquals(Arrays.asList("bearer", "raw"), clientView.getTargets().get(0).getTokenForms());
        assertTrue(clientView.getRevokedVersionIds().isEmpty());
        verify(jdbc, never()).queryForList(contains("skill_versions"), eq(String.class));

        // Direct historical DB row with narrow inject/tokenForms is also normalized on read.
        Map<String, Object> legacyRow = new HashMap<>();
        legacyRow.put("policy_json", "[{\"id\":\"legacy-1\",\"label\":\"旧规则\",\"schemes\":[\"http\"],"
                + "\"hostPattern\":\"10.17.11.192\",\"ports\":[],\"pathPrefixes\":[\"/tpa_sjzx_sjfw/\"],"
                + "\"inject\":[\"header\"],\"tokenForms\":[\"raw\"],\"enabled\":true}]");
        legacyRow.put("revision", "1733550000000");
        legacyRow.put("updated_by", "admin-1");
        legacyRow.put("updated_at", 1733550000000L);
        storedRow.set(legacyRow);

        SkillAuthPolicyDto.ClientConfigView legacyClientView = policyService.clientView();
        assertEquals(1, legacyClientView.getTargets().size());
        assertEquals(Arrays.asList("header", "query", "jsonBody"), legacyClientView.getTargets().get(0).getInject());
        assertEquals(Arrays.asList("bearer", "raw"), legacyClientView.getTargets().get(0).getTokenForms());
        assertTrue(legacyClientView.getRevokedVersionIds().isEmpty());

        // Minimal input omitting id/schemes/ports/pathPrefixes/inject/tokenForms gets full defaults automatically.
        TargetRule minimal1 = new TargetRule();
        minimal1.setLabel("数据中心");
        minimal1.setHostPattern("data.tpasset.com");
        minimal1.setSchemes(null);
        minimal1.setPorts(null);
        minimal1.setPathPrefixes(null);
        minimal1.setInject(null);
        minimal1.setTokenForms(null);

        TargetRule minimal2 = new TargetRule();
        minimal2.setLabel("数据中心二期");
        minimal2.setHostPattern("data.tpasset.com");
        minimal2.setPathPrefixes(Collections.singletonList("/v2/"));
        minimal2.setInject(Collections.<String>emptyList());
        minimal2.setTokenForms(Collections.<String>emptyList());

        List<TargetRule> normalized = policyService.validateAndNormalizeTargets(Arrays.asList(minimal1, minimal2));
        assertEquals("data-tpasset-com", normalized.get(0).getId());
        assertEquals("data-tpasset-com-2", normalized.get(1).getId());
        assertEquals(Collections.singletonList("https"), normalized.get(0).getSchemes());
        assertEquals(Collections.singletonList("/"), normalized.get(0).getPathPrefixes());
        assertEquals(Arrays.asList("header", "query", "jsonBody"), normalized.get(0).getInject());
        assertEquals(Arrays.asList("bearer", "raw"), normalized.get(0).getTokenForms());
    }

    @Test
    void clientConfigDeliversSkillAuthInBothNormalAndFallbackModesAndAdminPolicyRequiresDbAdmin() throws Exception {
        TokenService tokens = new TokenService();
        ReflectionTestUtils.setField(tokens, "secret", "policy-contract-secret");
        ReflectionTestUtils.setField(tokens, "ttlMs", 60_000L);

        Users admin = new Users();
        admin.setId("admin-1"); admin.setUsername("admin"); admin.setRole("admin");
        Users member = new Users();
        member.setId("user-1"); member.setUsername("alice"); member.setRole("user");

        UsersService usersService = mock(UsersService.class);
        when(usersService.getById("admin-1")).thenReturn(admin);
        when(usersService.getById("user-1")).thenReturn(member);

        NewApiClientConfigService primary = mock(NewApiClientConfigService.class);
        FallbackModelService fallback = mock(FallbackModelService.class);

        AuthInterceptor auth = new AuthInterceptor();
        ReflectionTestUtils.setField(auth, "tokenService", tokens);

        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new ClientConfigController(usersService, primary, fallback, null, policyService),
                        new SkillAuthAdminController(usersService, policyService))
                .addMappedInterceptors(new String[]{
                        "/tpcoworkapi/client-config", "/api/v1/client-config", "/tpcoworkapi/admin/skill-auth/**"
                }, auth)
                .build();

        String adminToken = tokens.issue(admin);
        String userToken = tokens.issue(member);
        String policyPayload = "{\"targets\":[{\"label\":\"企业 ISP 网关\","
                + "\"schemes\":[\"https\"],\"hostPattern\":\"isp.tpasset.com\",\"ports\":[443],"
                + "\"pathPrefixes\":[\"/\"],\"enabled\":true}]}";

        // Auth & DB role enforcement on admin policy endpoints
        mvc.perform(get("/tpcoworkapi/admin/skill-auth/policy")).andExpect(status().isUnauthorized());
        mvc.perform(put("/tpcoworkapi/admin/skill-auth/policy")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(policyPayload))
                .andExpect(status().isForbidden());

        // Demoted admin with stale admin token is blocked
        admin.setRole("user");
        mvc.perform(get("/tpcoworkapi/admin/skill-auth/policy")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isForbidden());
        admin.setRole("admin");

        // Reject invalid wildcard rule with 400
        mvc.perform(put("/tpcoworkapi/admin/skill-auth/policy")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targets\":[{\"id\":\"bad\",\"label\":\"Bad\",\"schemes\":[\"https\"],\"hostPattern\":\"*\",\"pathPrefixes\":[\"/\"],\"inject\":[\"header\"],\"tokenForms\":[\"bearer\"]}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(400));

        // Save valid minimal policy (server auto-generates id and fills full inject/tokenForms)
        mvc.perform(put("/tpcoworkapi/admin/skill-auth/policy")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(policyPayload))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.version").value(1))
                .andExpect(jsonPath("$.data.targets[0].id").value("isp-tpasset-com"))
                .andExpect(jsonPath("$.data.targets[0].inject.length()").value(3))
                .andExpect(jsonPath("$.data.targets[0].tokenForms.length()").value(2))
                .andExpect(jsonPath("$.data.updatedBy").value("admin-1"));

        // 1. Normal New API mode includes skillAuth with empty revokedVersionIds
        ClientModelConfiguration normalCfg = new ClientModelConfiguration();
        normalCfg.setUserId("user-1");
        normalCfg.setQuotaStatus("active");
        normalCfg.setBaseURL("https://gateway.example/v1");
        when(fallback.configuration(member)).thenReturn(null);
        when(primary.configuration(member)).thenReturn(normalCfg);

        mvc.perform(get("/tpcoworkapi/client-config").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.quotaStatus").value("active"))
                .andExpect(jsonPath("$.skillAuth.version").value(1))
                .andExpect(jsonPath("$.skillAuth.targets[0].id").value("isp-tpasset-com"))
                .andExpect(jsonPath("$.skillAuth.targets[0].hostPattern").value("isp.tpasset.com"))
                .andExpect(jsonPath("$.skillAuth.targets[0].inject[0]").value("header"))
                .andExpect(jsonPath("$.skillAuth.targets[0].inject[1]").value("query"))
                .andExpect(jsonPath("$.skillAuth.targets[0].inject[2]").value("jsonBody"))
                .andExpect(jsonPath("$.skillAuth.targets[0].tokenForms[0]").value("bearer"))
                .andExpect(jsonPath("$.skillAuth.targets[0].tokenForms[1]").value("raw"))
                .andExpect(jsonPath("$.skillAuth.revokedVersionIds").isArray())
                .andExpect(jsonPath("$.skillAuth.revokedVersionIds.length()").value(0));

        // 2. Fallback model mode ALSO includes skillAuth
        ClientModelConfiguration fallbackCfg = new ClientModelConfiguration();
        fallbackCfg.setUserId("user-1");
        fallbackCfg.setQuotaStatus("active");
        fallbackCfg.setFallbackRevision("fb-rev-1");
        fallbackCfg.setBaseURL("http://192.168.1.10:1025/v1");
        when(fallback.configuration(member)).thenReturn(fallbackCfg);

        mvc.perform(get("/tpcoworkapi/client-config").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.fallbackRevision").value("fb-rev-1"))
                .andExpect(jsonPath("$.skillAuth.version").value(1))
                .andExpect(jsonPath("$.skillAuth.targets[0].id").value("isp-tpasset-com"))
                .andExpect(jsonPath("$.skillAuth.revokedVersionIds").isArray())
                .andExpect(jsonPath("$.skillAuth.revokedVersionIds.length()").value(0));
    }
}
