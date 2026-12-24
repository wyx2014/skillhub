package com.tpcoworkhub.service;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.controller.WebSearchAdminController;
import com.tpcoworkhub.controller.WebSearchController;
import com.tpcoworkhub.dto.WebSearchDto.AdminSettingsUpdate;
import com.tpcoworkhub.dto.WebSearchDto.AdminSettingsView;
import com.tpcoworkhub.dto.WebSearchDto.ProviderUpdateInput;
import com.tpcoworkhub.entity.Users;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WebSearchContractTest {
    private static final String CONFIG_PATH = "/tpcoworkapi/web-search/config";
    private static final String LEGACY_PROXY_PATH = "/tpcoworkapi/web-search";
    private static final String ADMIN_PATH = "/tpcoworkapi/admin/web-search";
    private static final String LEGACY_TEST_PATH = ADMIN_PATH + "/test";
    private static final String BOCHA_KEY = "sk-bocha-secret-value-12345";
    private static final String QIANFAN_KEY = "bce-v3/ALTAK-qianfan-secret-67890";

    private final TokenService tokens = new TokenService();
    private final UsersService users = mock(UsersService.class);

    private InMemorySettingsState db;
    private WebSearchSettingsService settingsService;
    private MockMvc mvc;
    private Users admin;
    private Users member;

    static class InMemorySettingsState {
        int enabled = 0;
        String primaryProvider = "bocha";
        String bochaBaseUrl = WebSearchSettingsService.DEFAULT_BOCHA_BASE_URL;
        String bochaEncrypted = null;
        String qianfanBaseUrl = WebSearchSettingsService.DEFAULT_QIANFAN_BASE_URL;
        String qianfanEncrypted = null;
        int revision = 0;
        String updatedAt = null;
        String updatedBy = null;
    }

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(tokens, "secret", "web-search-test-auth-secret");
        ReflectionTestUtils.setField(tokens, "ttlMs", 60_000L);
        ReflectionTestUtils.setField(tokens, "refreshTtlMs", 300_000L);

        admin = createUser("admin-id", "admin", "admin");
        member = createUser("user-id", "alice", "user");

        db = new InMemorySettingsState();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class))).thenAnswer(inv -> {
            WebSearchSettingsService.StoredSettings row = new WebSearchSettingsService.StoredSettings(
                    db.enabled != 0, db.primaryProvider,
                    db.bochaBaseUrl, db.bochaEncrypted,
                    db.qianfanBaseUrl, db.qianfanEncrypted,
                    db.revision, db.updatedAt, db.updatedBy);
            return Collections.singletonList(row);
        });
        when(jdbc.update(anyString(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> {
                    db.enabled = (Integer) inv.getArgument(1);
                    db.primaryProvider = (String) inv.getArgument(2);
                    db.bochaBaseUrl = (String) inv.getArgument(3);
                    db.bochaEncrypted = (String) inv.getArgument(4);
                    db.qianfanBaseUrl = (String) inv.getArgument(5);
                    db.qianfanEncrypted = (String) inv.getArgument(6);
                    db.revision = db.revision + 1;
                    db.updatedAt = (String) inv.getArgument(7);
                    db.updatedBy = (String) inv.getArgument(8);
                    return 1;
                });

        settingsService = new WebSearchSettingsService(jdbc, "web-search-test-auth-secret");

        AuthInterceptor auth = new AuthInterceptor();
        ReflectionTestUtils.setField(auth, "tokenService", tokens);
        mvc = MockMvcBuilders.standaloneSetup(
                        new WebSearchController(users, settingsService),
                        new WebSearchAdminController(users, settingsService))
                .addMappedInterceptors(new String[]{CONFIG_PATH, ADMIN_PATH}, auth)
                .build();
    }

    private Users createUser(String id, String username, String role) {
        Users u = new Users();
        u.setId(id);
        u.setUsername(username);
        u.setRole(role);
        when(users.getById(id)).thenReturn(u);
        return u;
    }

    private void saveConfig(boolean enabled, String primary,
                            String bochaUrl, String bochaKey, Boolean clearBocha,
                            String qianfanUrl, String qianfanKey, Boolean clearQianfan) {
        AdminSettingsUpdate input = new AdminSettingsUpdate();
        input.enabled = enabled;
        input.primaryProvider = primary;
        input.bocha = new ProviderUpdateInput();
        input.bocha.baseUrl = bochaUrl;
        input.bocha.apiKey = bochaKey;
        input.bocha.clearApiKey = clearBocha;
        input.qianfan = new ProviderUpdateInput();
        input.qianfan.baseUrl = qianfanUrl;
        input.qianfan.apiKey = qianfanKey;
        input.qianfan.clearApiKey = clearQianfan;
        settingsService.saveSettings(input, "admin");
    }

    @Test
    void rejectsUnauthorizedMissingInvalidRefreshAndDeletedUserTokensOnClientConfig() throws Exception {
        String refreshToken = tokens.issueSession(member).getRefreshToken();

        mvc.perform(get(CONFIG_PATH))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", WebSearchController.NO_STORE_CACHE_CONTROL))
                .andExpect(header().string("Pragma", WebSearchController.PRAGMA_NO_CACHE))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value("登录状态已失效，请重新登录后再试。"));

        mvc.perform(get(CONFIG_PATH).header("Authorization", "Bearer invalid-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", WebSearchController.NO_STORE_CACHE_CONTROL))
                .andExpect(header().string("Pragma", WebSearchController.PRAGMA_NO_CACHE))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mvc.perform(get(CONFIG_PATH).header("Authorization", "Bearer " + refreshToken))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", WebSearchController.NO_STORE_CACHE_CONTROL))
                .andExpect(header().string("Pragma", WebSearchController.PRAGMA_NO_CACHE))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        Users ghost = new Users();
        ghost.setId("deleted-user");
        ghost.setUsername("deleted");
        ghost.setRole("user");
        mvc.perform(get(CONFIG_PATH).header("Authorization", "Bearer " + tokens.issue(ghost)))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", WebSearchController.NO_STORE_CACHE_CONTROL))
                .andExpect(header().string("Pragma", WebSearchController.PRAGMA_NO_CACHE))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void returnsEmptyProvidersAndNeverLeaksKeysWhenDisabled() throws Exception {
        saveConfig(false, "bocha",
                "https://api.bocha.cn/v1/web-search", BOCHA_KEY, false,
                "https://qianfan.baidubce.com/v2/ai_search/web_search", QIANFAN_KEY, false);

        String userToken = tokens.issue(member);
        String body = mvc.perform(get(CONFIG_PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", WebSearchController.NO_STORE_CACHE_CONTROL))
                .andExpect(header().string("Pragma", WebSearchController.PRAGMA_NO_CACHE))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.primary").value("bocha"))
                .andExpect(jsonPath("$.providers").isArray())
                .andExpect(jsonPath("$.providers.length()").value(0))
                .andReturn().getResponse().getContentAsString();
        assertFalse(body.contains(BOCHA_KEY));
        assertFalse(body.contains(QIANFAN_KEY));
    }

    @Test
    void deliversOrderedDecryptedProvidersWithNormalizedUrlsAndSwitchesImmediately() throws Exception {
        saveConfig(true, "bocha",
                "https://api.bocha.cn/v1/web-search/", BOCHA_KEY, false,
                "https://qianfan.baidubce.com/v2/ai_search/web_search/", QIANFAN_KEY, false);

        String userToken = tokens.issue(member);
        mvc.perform(get(CONFIG_PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", WebSearchController.NO_STORE_CACHE_CONTROL))
                .andExpect(header().string("Pragma", WebSearchController.PRAGMA_NO_CACHE))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.primary").value("bocha"))
                .andExpect(jsonPath("$.providers.length()").value(2))
                .andExpect(jsonPath("$.providers[0].id").value("bocha"))
                .andExpect(jsonPath("$.providers[0].baseUrl").value("https://api.bocha.cn/v1/web-search"))
                .andExpect(jsonPath("$.providers[0].apiKey").value(BOCHA_KEY))
                .andExpect(jsonPath("$.providers[1].id").value("qianfan"))
                .andExpect(jsonPath("$.providers[1].baseUrl").value("https://qianfan.baidubce.com/v2/ai_search/web_search"))
                .andExpect(jsonPath("$.providers[1].apiKey").value(QIANFAN_KEY));

        // Switching primary to Qianfan immediately updates client ordering.
        saveConfig(true, "qianfan",
                "https://api.bocha.cn/v1/web-search", null, false,
                "https://qianfan.baidubce.com/v2/ai_search/web_search", null, false);
        mvc.perform(get(CONFIG_PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.primary").value("qianfan"))
                .andExpect(jsonPath("$.providers.length()").value(2))
                .andExpect(jsonPath("$.providers[0].id").value("qianfan"))
                .andExpect(jsonPath("$.providers[0].apiKey").value(QIANFAN_KEY))
                .andExpect(jsonPath("$.providers[1].id").value("bocha"))
                .andExpect(jsonPath("$.providers[1].apiKey").value(BOCHA_KEY));
    }

    @Test
    void handlesSingleProviderEmptyBaseUrlDefaultsAndDecryptionFailuresGracefully() throws Exception {
        String userToken = tokens.issue(member);

        // Only Qianfan configured while primary is bocha -> returns only Qianfan with default URL fallback.
        saveConfig(true, "bocha",
                "https://api.bocha.cn/v1/web-search", null, true,
                "https://qianfan.baidubce.com/v2/ai_search/web_search", QIANFAN_KEY, false);
        db.qianfanBaseUrl = "   ";
        mvc.perform(get(CONFIG_PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.primary").value("bocha"))
                .andExpect(jsonPath("$.providers.length()").value(1))
                .andExpect(jsonPath("$.providers[0].id").value("qianfan"))
                .andExpect(jsonPath("$.providers[0].baseUrl").value(WebSearchSettingsService.DEFAULT_QIANFAN_BASE_URL))
                .andExpect(jsonPath("$.providers[0].apiKey").value(QIANFAN_KEY));

        // Corrupted primary ciphertext skips primary without 500 and still delivers healthy backup.
        saveConfig(true, "bocha",
                "https://api.bocha.cn/v1/web-search", BOCHA_KEY, false,
                "https://qianfan.baidubce.com/v2/ai_search/web_search", QIANFAN_KEY, false);
        db.bochaEncrypted = "corrupted-not-valid-base64!!!";
        mvc.perform(get(CONFIG_PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.providers.length()").value(1))
                .andExpect(jsonPath("$.providers[0].id").value("qianfan"))
                .andExpect(jsonPath("$.providers[0].apiKey").value(QIANFAN_KEY));

        // All ciphertexts undecryptable -> still returns 200 with empty providers list.
        db.qianfanEncrypted = "also-corrupted!!!";
        mvc.perform(get(CONFIG_PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.providers.length()").value(0));

        // Corrupted baseUrl in storage is skipped safely.
        saveConfig(true, "bocha",
                "https://api.bocha.cn/v1/web-search", BOCHA_KEY, false,
                "https://qianfan.baidubce.com/v2/ai_search/web_search", QIANFAN_KEY, false);
        db.bochaBaseUrl = "ftp://invalid.scheme.example";
        mvc.perform(get(CONFIG_PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.providers.length()").value(1))
                .andExpect(jsonPath("$.providers[0].id").value("qianfan"));
    }

    @Test
    void encryptsKeysInStorageNeverEchoesKeysAndSupportsPreserveAndClear() throws Exception {
        String adminToken = tokens.issue(admin);
        String userToken = tokens.issue(member);

        // Non-admin and demoted admin are rejected.
        mvc.perform(get(ADMIN_PATH).header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden());
        admin.setRole("user");
        mvc.perform(get(ADMIN_PATH).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isForbidden());
        admin.setRole("admin");

        // Save both keys including an intranet private IP reverse proxy URL.
        String savePayload = "{"
                + "\"enabled\":true,"
                + "\"primaryProvider\":\"bocha\","
                + "\"bocha\":{\"baseUrl\":\"http://10.20.30.40:8080/bocha/\",\"apiKey\":\"" + BOCHA_KEY + "\"},"
                + "\"qianfan\":{\"baseUrl\":\"https://qianfan.baidubce.com/v2/ai_search/web_search/\",\"apiKey\":\"" + QIANFAN_KEY + "\"}"
                + "}";
        String saveResponse = mvc.perform(put(ADMIN_PATH)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(savePayload))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.primaryProvider").value("bocha"))
                .andExpect(jsonPath("$.bocha.baseUrl").value("http://10.20.30.40:8080/bocha"))
                .andExpect(jsonPath("$.bocha.hasApiKey").value(true))
                .andExpect(jsonPath("$.qianfan.baseUrl").value("https://qianfan.baidubce.com/v2/ai_search/web_search"))
                .andExpect(jsonPath("$.qianfan.hasApiKey").value(true))
                .andExpect(jsonPath("$.revision").doesNotExist())
                .andExpect(jsonPath("$.updatedAt").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertFalse(saveResponse.contains(BOCHA_KEY));
        assertFalse(saveResponse.contains(QIANFAN_KEY));
        assertFalse(saveResponse.contains("apiKey\""));

        // Ciphertext stored in DB is not plaintext and decrypts cleanly.
        assertNotEquals(BOCHA_KEY, db.bochaEncrypted);
        assertNotEquals(QIANFAN_KEY, db.qianfanEncrypted);
        assertEquals(BOCHA_KEY, settingsService.decryptKey(db.bochaEncrypted));
        assertEquals(QIANFAN_KEY, settingsService.decryptKey(db.qianfanEncrypted));
        assertEquals(1, db.revision);
        String savedBochaCipher = db.bochaEncrypted;

        // Omitting apiKey preserves existing encrypted key even when baseUrl changes.
        String updateUrlOnly = "{"
                + "\"enabled\":true,"
                + "\"primaryProvider\":\"qianfan\","
                + "\"bocha\":{\"baseUrl\":\"https://api.bocha.cn/v1/web-search\"},"
                + "\"qianfan\":{\"baseUrl\":\"https://qianfan.baidubce.com/v2/ai_search/web_search\",\"apiKey\":\"   \"}"
                + "}";
        mvc.perform(put(ADMIN_PATH)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateUrlOnly))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.primaryProvider").value("qianfan"))
                .andExpect(jsonPath("$.bocha.hasApiKey").value(true))
                .andExpect(jsonPath("$.qianfan.hasApiKey").value(true));
        assertEquals(savedBochaCipher, db.bochaEncrypted);
        assertEquals(2, db.revision);

        // clearApiKey removes only the targeted key.
        String clearBocha = "{"
                + "\"enabled\":true,"
                + "\"primaryProvider\":\"qianfan\","
                + "\"bocha\":{\"baseUrl\":\"https://api.bocha.cn/v1/web-search\",\"clearApiKey\":true},"
                + "\"qianfan\":{\"baseUrl\":\"https://qianfan.baidubce.com/v2/ai_search/web_search\"}"
                + "}";
        mvc.perform(put(ADMIN_PATH)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(clearBocha))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bocha.hasApiKey").value(false))
                .andExpect(jsonPath("$.qianfan.hasApiKey").value(true));
        assertNull(db.bochaEncrypted);
        assertNotNull(db.qianfanEncrypted);

        // GET never exposes secrets or internal revision.
        String getResponse = mvc.perform(get(ADMIN_PATH)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString();
        assertFalse(getResponse.contains(BOCHA_KEY));
        assertFalse(getResponse.contains(QIANFAN_KEY));
        assertFalse(getResponse.contains("encrypted"));
        assertFalse(getResponse.contains("revision"));

        // Invalid inputs return 400.
        mvc.perform(put(ADMIN_PATH)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"primaryProvider\":\"other\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(ADMIN_PATH)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"primaryProvider\":\"bocha\",\"bocha\":{\"baseUrl\":\"ftp://bad.host\"}}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(ADMIN_PATH)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"primaryProvider\":\"bocha\",\"bocha\":{\"baseUrl\":\"https://api.bocha.cn/v1/web-search\",\"apiKey\":\"bad key\",\"clearApiKey\":true}}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void legacyServerProxyAndAdminTestEndpointsAreRemoved() throws Exception {
        String userToken = tokens.issue(member);
        String adminToken = tokens.issue(admin);

        mvc.perform(post(LEGACY_PROXY_PATH)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"hello\"}"))
                .andExpect(status().isNotFound());

        mvc.perform(post(LEGACY_TEST_PATH)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"bocha\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void adminViewNeverExposesRevisionOrSecrets() {
        saveConfig(true, "bocha",
                "https://api.bocha.cn/v1/web-search", BOCHA_KEY, false,
                "https://qianfan.baidubce.com/v2/ai_search/web_search", null, true);
        AdminSettingsView view = settingsService.getAdminSettings();
        assertTrue(view.enabled);
        assertEquals("bocha", view.primaryProvider);
        assertTrue(view.bocha.hasApiKey);
        assertFalse(view.qianfan.hasApiKey);
    }
}
