package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.config.WebSearchProperties;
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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WebSearchContractTest {
    private static final String SEARCH_PATH = "/tpcoworkapi/web-search";
    private static final String ADMIN_PATH = "/tpcoworkapi/admin/web-search";
    private static final String TEST_PATH = ADMIN_PATH + "/test";
    private static final String BOCHA_KEY = "sk-bocha-secret-value-12345";
    private static final String QIANFAN_KEY = "bce-qianfan-secret-value-67890";

    private final ObjectMapper json = new ObjectMapper();
    private final TokenService tokens = new TokenService();
    private final UsersService users = mock(UsersService.class);
    private final AtomicLong clock = new AtomicLong(1_700_000_000_000L);

    private InMemorySettingsState db;
    private WebSearchSettingsService settingsService;
    private WebSearchProxyService proxyService;
    private WebSearchProperties properties;
    private MockMvc mvc;
    private Users admin;
    private Users member;
    private List<RecordedCall> calls;
    private UpstreamHandler upstreamHandler;

    @FunctionalInterface
    interface UpstreamHandler {
        MockReply handle(RecordedCall call) throws IOException;
    }

    static class MockReply {
        final int status;
        final String body;
        final IOException error;

        MockReply(int status, String body) {
            this.status = status;
            this.body = body;
            this.error = null;
        }

        MockReply(IOException error) {
            this.status = 0;
            this.body = "";
            this.error = error;
        }
    }

    static class RecordedCall {
        final URI uri;
        final ByteArrayOutputStream requestBody = new ByteArrayOutputStream();
        String method;
        String authHeader;
        boolean followRedirects = true;

        RecordedCall(URI uri) {
            this.uri = uri;
        }

        JsonNode bodyJson(ObjectMapper mapper) throws IOException {
            return mapper.readTree(requestBody.toByteArray());
        }
    }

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
        properties = new WebSearchProperties();
        properties.setRateLimitPerMinute(20);
        properties.setMaxConcurrency(24);
        calls = new ArrayList<>();
        upstreamHandler = call -> new MockReply(500, "{\"error\":\"unmocked\"}");

        rebuildMvc(properties);
    }

    private void rebuildMvc(WebSearchProperties props) {
        proxyService = new WebSearchProxyService(settingsService, props, json) {
            @Override
            protected HttpURLConnection openConnection(URI uri) {
                RecordedCall recorded = new RecordedCall(uri);
                calls.add(recorded);
                return fakeConnection(recorded);
            }

            @Override
            protected long nowMs() {
                return clock.get();
            }
        };
        AuthInterceptor auth = new AuthInterceptor();
        ReflectionTestUtils.setField(auth, "tokenService", tokens);
        mvc = MockMvcBuilders.standaloneSetup(
                        new WebSearchController(users, proxyService),
                        new WebSearchAdminController(users, settingsService, proxyService))
                .addMappedInterceptors(new String[]{SEARCH_PATH, ADMIN_PATH, TEST_PATH}, auth)
                .build();
    }

    private HttpURLConnection fakeConnection(RecordedCall recorded) {
        HttpURLConnection conn = mock(HttpURLConnection.class);
        AtomicReference<MockReply> replyRef = new AtomicReference<>();
        try {
            doAnswer(inv -> {
                recorded.followRedirects = inv.getArgument(0);
                return null;
            }).when(conn).setInstanceFollowRedirects(anyBoolean());
            doAnswer(inv -> {
                recorded.method = inv.getArgument(0);
                return null;
            }).when(conn).setRequestMethod(anyString());
            doAnswer(inv -> {
                if ("Authorization".equalsIgnoreCase(inv.getArgument(0))) {
                    recorded.authHeader = inv.getArgument(1);
                }
                return null;
            }).when(conn).setRequestProperty(anyString(), anyString());
            when(conn.getOutputStream()).thenReturn(recorded.requestBody);
            when(conn.getResponseCode()).thenAnswer(inv -> {
                MockReply reply = upstreamHandler.handle(recorded);
                replyRef.set(reply);
                if (reply.error != null) {
                    throw reply.error;
                }
                return reply.status;
            });
            when(conn.getInputStream()).thenAnswer(inv -> {
                MockReply reply = replyRef.get();
                byte[] bytes = reply == null ? new byte[0] : reply.body.getBytes(StandardCharsets.UTF_8);
                return new ByteArrayInputStream(bytes);
            });
            when(conn.getErrorStream()).thenAnswer(inv -> {
                MockReply reply = replyRef.get();
                byte[] bytes = reply == null ? new byte[0] : reply.body.getBytes(StandardCharsets.UTF_8);
                return new ByteArrayInputStream(bytes);
            });
        } catch (IOException ignored) {
            throw new AssertionError("Failed to stub HttpURLConnection");
        }
        return conn;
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
                + "\"bocha\":{\"baseUrl\":\"https://api.bocha.cn/v1\"},"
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
    void rejectsUnauthorizedMissingInvalidRefreshAndDeletedUserTokens() throws Exception {
        String refreshToken = tokens.issueSession(member).getRefreshToken();
        mvc.perform(post(SEARCH_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"hello\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value("登录状态已失效，请重新登录后再试。"));

        mvc.perform(post(SEARCH_PATH)
                        .header("Authorization", "Bearer " + refreshToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"hello\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value("登录状态已失效，请重新登录后再试。"));

        Users ghost = new Users();
        ghost.setId("deleted-user");
        ghost.setUsername("deleted");
        ghost.setRole("user");
        mvc.perform(post(SEARCH_PATH)
                        .header("Authorization", "Bearer " + tokens.issue(ghost))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"hello\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void returns400ForInvalidQueryAnd503WhenDisabledOrWithoutKeys() throws Exception {
        String userToken = tokens.issue(member);
        mvc.perform(post(SEARCH_PATH)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("搜索内容不能为空。"));

        String tooLong = String.join("", Collections.nCopies(501, "a"));
        mvc.perform(post(SEARCH_PATH)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"" + tooLong + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        // Disabled by default -> 503.
        mvc.perform(post(SEARCH_PATH)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"gold\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("WEB_SEARCH_DISABLED"))
                .andExpect(jsonPath("$.message").value("网页搜索服务暂未开启，请联系管理员。"));

        // Enabled but no keys configured -> still 503.
        saveConfig(true, "bocha",
                "https://api.bocha.cn/v1/web-search", null, true,
                "https://qianfan.baidubce.com/v2/ai_search/web_search", null, true);
        mvc.perform(post(SEARCH_PATH)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"gold\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("WEB_SEARCH_DISABLED"));
    }

    @Test
    void formatsBochaAndQianfanRequestsFiltersInvalidUrlsAndRedactsProviderInfo() throws Exception {
        saveConfig(true, "bocha",
                "https://api.bocha.cn/v1/", BOCHA_KEY, false,
                "https://qianfan.baidubce.com/v2/ai_search/", QIANFAN_KEY, false);
        upstreamHandler = call -> new MockReply(200, "{"
                + "\"code\":200,"
                + "\"data\":{\"webPages\":{\"value\":["
                + "{\"url\":\"https://example.com/a\",\"name\":\"Title A\",\"summary\":\"Summary A\",\"datePublished\":\"2026-12-01\"},"
                + "{\"url\":\"javascript:alert(1)\",\"name\":\"Bad\",\"snippet\":\"XSS\"},"
                + "{\"url\":\"https://example.com/a\",\"name\":\"Dup A\",\"snippet\":\"Dup\"},"
                + "{\"url\":\"http://example.com/b\",\"name\":\"Title B\",\"snippet\":\"Snippet B\",\"dateLastCrawled\":\"2026-12-02\"}"
                + "]}}}");

        String userToken = tokens.issue(member);
        String body = mvc.perform(post(SEARCH_PATH)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"  Spring Boot  \",\"maxResults\":1}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.truncated").value(true))
                .andExpect(jsonPath("$.sources.length()").value(1))
                .andExpect(jsonPath("$.sources[0].url").value("https://example.com/a"))
                .andExpect(jsonPath("$.sources[0].title").value("Title A"))
                .andExpect(jsonPath("$.sources[0].snippet").value("Summary A"))
                .andExpect(jsonPath("$.sources[0].publishedAt").value("2026-12-01"))
                .andReturn().getResponse().getContentAsString();
        assertFalse(body.toLowerCase().contains("bocha"));
        assertFalse(body.toLowerCase().contains("qianfan"));
        assertFalse(body.contains(BOCHA_KEY));
        assertFalse(body.contains("api.bocha.cn"));

        assertEquals(1, calls.size());
        RecordedCall bochaCall = calls.get(0);
        assertEquals(URI.create("https://api.bocha.cn/v1/web-search"), bochaCall.uri);
        assertEquals("POST", bochaCall.method);
        assertEquals("Bearer " + BOCHA_KEY, bochaCall.authHeader);
        assertFalse(bochaCall.followRedirects);
        JsonNode sent = bochaCall.bodyJson(json);
        assertEquals("Spring Boot", sent.path("query").asText());
        assertEquals("noLimit", sent.path("freshness").asText());
        assertTrue(sent.path("summary").asBoolean());
        assertEquals(1, sent.path("count").asInt());

        // Switch primary to Qianfan and confirm immediate effect + maxResults clamping to 20.
        calls.clear();
        saveConfig(true, "qianfan",
                "https://api.bocha.cn/v1", null, false,
                "https://qianfan.baidubce.com/v2/ai_search", null, false);
        upstreamHandler = call -> new MockReply(200, "{"
                + "\"error_code\":\"0\","
                + "\"references\":["
                + "{\"url\":\"https://baidu.example/1\",\"title\":\"QF 1\",\"content\":\"Content 1\",\"date\":\"2026-12-10\"},"
                + "{\"url\":\"ftp://bad.example/2\",\"title\":\"Bad\"}"
                + "]}");
        String qfBody = mvc.perform(post(SEARCH_PATH)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"AI\",\"maxResults\":99}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.truncated").value(false))
                .andExpect(jsonPath("$.sources.length()").value(1))
                .andExpect(jsonPath("$.sources[0].url").value("https://baidu.example/1"))
                .andExpect(jsonPath("$.sources[0].title").value("QF 1"))
                .andExpect(jsonPath("$.sources[0].snippet").value("Content 1"))
                .andExpect(jsonPath("$.sources[0].publishedAt").value("2026-12-10"))
                .andReturn().getResponse().getContentAsString();
        assertFalse(qfBody.toLowerCase().contains("qianfan"));
        assertFalse(qfBody.contains(QIANFAN_KEY));

        RecordedCall qfCall = calls.get(0);
        assertEquals(URI.create("https://qianfan.baidubce.com/v2/ai_search/web_search"), qfCall.uri);
        assertEquals("Bearer " + QIANFAN_KEY, qfCall.authHeader);
        assertFalse(qfCall.followRedirects);
        JsonNode qfSent = qfCall.bodyJson(json);
        assertEquals("user", qfSent.path("messages").get(0).path("role").asText());
        assertEquals("AI", qfSent.path("messages").get(0).path("content").asText());
        assertEquals("baidu_search_v2", qfSent.path("search_source").asText());
        assertEquals("web", qfSent.path("resource_type_filter").get(0).path("type").asText());
        assertEquals(20, qfSent.path("resource_type_filter").get(0).path("top_k").asInt());
    }

    @Test
    void automaticallyFailsOverFromPrimaryToBackupAndRedactsWhenBothFail() throws Exception {
        saveConfig(true, "bocha",
                "https://api.bocha.cn/v1/web-search", BOCHA_KEY, false,
                "https://qianfan.baidubce.com/v2/ai_search/web_search", QIANFAN_KEY, false);
        upstreamHandler = call -> {
            if (call.uri.getHost().contains("bocha")) {
                return new MockReply(500, "{\"error\":\"secret bocha internal stacktrace " + BOCHA_KEY + "\"}");
            }
            return new MockReply(200, "{"
                    + "\"code\":0,"
                    + "\"references\":[{\"url\":\"https://backup.example/ok\",\"title\":\"Backup Hit\",\"snippet\":\"Fallback snippet\",\"date\":\"2026-12-20\"}]}");
        };

        String userToken = tokens.issue(member);
        mvc.perform(post(SEARCH_PATH)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"failover\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sources[0].url").value("https://backup.example/ok"))
                .andExpect(jsonPath("$.sources[0].snippet").value("Fallback snippet"));
        assertEquals(2, calls.size());
        assertTrue(calls.get(0).uri.getHost().contains("bocha"));
        assertTrue(calls.get(1).uri.getHost().contains("qianfan"));

        // Both timeout -> 504 UPSTREAM_TIMEOUT.
        calls.clear();
        upstreamHandler = call -> new MockReply(new SocketTimeoutException("connect timed out to " + call.uri));
        String timeoutBody = mvc.perform(post(SEARCH_PATH)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"timeout\"}"))
                .andExpect(status().isGatewayTimeout())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("UPSTREAM_TIMEOUT"))
                .andExpect(jsonPath("$.message").value("网页搜索暂时不可用，请稍后再试。"))
                .andReturn().getResponse().getContentAsString();
        assertFalse(timeoutBody.toLowerCase().contains("bocha"));
        assertFalse(timeoutBody.toLowerCase().contains("qianfan"));

        // Primary biz error + backup HTTP error -> 502 UPSTREAM_FAILED with no leaked text.
        calls.clear();
        upstreamHandler = call -> {
            if (call.uri.getHost().contains("bocha")) {
                return new MockReply(200, "{\"code\":403,\"msg\":\"bocha quota exhausted " + BOCHA_KEY + "\"}");
            }
            return new MockReply(429, "{\"error_code\":18,\"error_msg\":\"qianfan qps limit " + QIANFAN_KEY + "\"}");
        };
        String failedBody = mvc.perform(post(SEARCH_PATH)
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"all-fail\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("UPSTREAM_FAILED"))
                .andExpect(jsonPath("$.message").value("网页搜索暂时不可用，请稍后再试。"))
                .andReturn().getResponse().getContentAsString();
        assertFalse(failedBody.toLowerCase().contains("bocha"));
        assertFalse(failedBody.toLowerCase().contains("qianfan"));
        assertFalse(failedBody.contains(BOCHA_KEY));
        assertFalse(failedBody.contains(QIANFAN_KEY));
        assertFalse(failedBody.contains("quota"));
    }

    @Test
    void enforcesPerUserSlidingWindowRateLimitAndResetsAfterOneMinute() throws Exception {
        properties.setRateLimitPerMinute(2);
        rebuildMvc(properties);
        saveConfig(true, "bocha",
                "https://api.bocha.cn/v1/web-search", BOCHA_KEY, false,
                "https://qianfan.baidubce.com/v2/ai_search/web_search", null, true);
        upstreamHandler = call -> new MockReply(200, "{\"code\":200,\"data\":{\"webPages\":{\"value\":[]}}}");
        String userToken = tokens.issue(member);

        mvc.perform(post(SEARCH_PATH).header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"q1\"}"))
                .andExpect(status().isOk());
        mvc.perform(post(SEARCH_PATH).header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"q2\"}"))
                .andExpect(status().isOk());
        mvc.perform(post(SEARCH_PATH).header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"q3\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.message").value("当前网页搜索请求较多，请稍后再试。"));

        clock.addAndGet(61_000L);
        mvc.perform(post(SEARCH_PATH).header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"q4\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void adminConnectivityTestSupportsUnsavedKeyAndSavedKeyWithRedaction() throws Exception {
        saveConfig(false, "bocha",
                "https://api.bocha.cn/v1/web-search", BOCHA_KEY, false,
                "https://qianfan.baidubce.com/v2/ai_search/web_search", null, true);
        String adminToken = tokens.issue(admin);
        String unsavedKey = "sk-unsaved-probe-key-999";
        upstreamHandler = call -> new MockReply(200, "{"
                + "\"code\":200,"
                + "\"data\":{\"webPages\":{\"value\":[{\"url\":\"https://example.com\",\"name\":\"OK\",\"summary\":\"S\"}]}}}");

        // Unsaved key is used without overwriting stored key.
        String savedBefore = db.bochaEncrypted;
        mvc.perform(post(TEST_PATH)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"bocha\",\"baseUrl\":\"http://192.168.10.5/bocha\",\"apiKey\":\"" + unsavedKey + "\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.resultCount").value(1));
        assertEquals(savedBefore, db.bochaEncrypted);
        assertEquals("Bearer " + unsavedKey, calls.get(0).authHeader);
        assertEquals(URI.create("http://192.168.10.5/bocha/web-search"), calls.get(0).uri);

        // Omitting apiKey uses saved encrypted key.
        calls.clear();
        mvc.perform(post(TEST_PATH)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"bocha\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        assertEquals("Bearer " + BOCHA_KEY, calls.get(0).authHeader);

        // Provider without key fails politely.
        mvc.perform(post(TEST_PATH)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"qianfan\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.resultCount").value(0));

        // 401 from upstream returns redacted failure message without echoing key or upstream body.
        upstreamHandler = call -> new MockReply(401, "{\"error\":\"bad token " + BOCHA_KEY + "\"}");
        String failBody = mvc.perform(post(TEST_PATH)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"provider\":\"bocha\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(false))
                .andReturn().getResponse().getContentAsString();
        assertFalse(failBody.contains(BOCHA_KEY));
        assertFalse(failBody.contains("bad token"));
    }

    @Test
    void supportsLegacyBochaWebPagesEnvelopeAndHandlesDecryptionFailureGracefully() throws Exception {
        // Legacy envelope (webPages.value directly without data wrapper) and empty query results.
        JsonNode legacy = json.readTree("{\"webPages\":{\"value\":[{\"url\":\"https://legacy.example\",\"name\":\"Legacy\",\"snippet\":\"Snip\"}]}}");
        assertEquals(1, WebSearchProxyService.parseBochaResponse(legacy, 8).sources.size());
        assertEquals("Snip", WebSearchProxyService.parseBochaResponse(legacy, 8).sources.get(0).snippet);

        // Corrupted primary ciphertext fails over cleanly to backup provider.
        saveConfig(true, "bocha",
                "https://api.bocha.cn/v1/web-search", BOCHA_KEY, false,
                "https://qianfan.baidubce.com/v2/ai_search/web_search", QIANFAN_KEY, false);
        db.bochaEncrypted = "not-valid-base64-ciphertext!!!";
        upstreamHandler = call -> new MockReply(200, "{\"references\":[{\"url\":\"https://qf.example\",\"title\":\"Recovered\"}]}");

        mvc.perform(post(SEARCH_PATH)
                        .header("Authorization", "Bearer " + tokens.issue(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"recover\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sources[0].url").value("https://qf.example"));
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
