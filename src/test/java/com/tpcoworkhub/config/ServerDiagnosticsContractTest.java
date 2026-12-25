package com.tpcoworkhub.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.controller.ClientConfigController;
import com.tpcoworkhub.controller.ClientPresenceController;
import com.tpcoworkhub.controller.ConvexController;
import com.tpcoworkhub.controller.FallbackModelController;
import com.tpcoworkhub.controller.PluginsController;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.ClientPresenceService;
import com.tpcoworkhub.service.FallbackChatRelay;
import com.tpcoworkhub.service.FallbackModelService;
import com.tpcoworkhub.service.NewApiClientConfigService;
import com.tpcoworkhub.service.PluginCatalogService;
import com.tpcoworkhub.service.ServerDiagnosticEventService;
import com.tpcoworkhub.service.SkillsService;
import com.tpcoworkhub.service.UsersService;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ServerDiagnosticsContractTest {

    @Test
    void requestTraceFilterPropagatesValidRequestIdGeneratesSafeIdAndNeverPersistsHealthyHeartbeat() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        List<Object[]> inserted = captureInserts(jdbc);
        Clock fixedClock = Clock.fixed(Instant.ofEpochMilli(1_795_600_000_000L), ZoneOffset.UTC);
        ServerDiagnosticEventService events = new ServerDiagnosticEventService(jdbc, 14, 500, 30_000L, fixedClock);
        RequestTraceFilter filter = new RequestTraceFilter(events, 3000L, fixedClock);

        TokenService tokens = mock(TokenService.class);
        UsersService users = mock(UsersService.class);
        ClientPresenceService presence = mock(ClientPresenceService.class);
        FallbackModelService fallback = mock(FallbackModelService.class);
        Users alice = user("u-alice", "alice", "user");
        when(tokens.verify("alice-token")).thenReturn(new AuthUser("u-alice", "alice", "user"));
        when(users.getById("u-alice")).thenReturn(alice);
        when(presence.heartbeat(any(), any(), any())).thenReturn(new ClientPresenceService.HeartbeatAck(1_795_600_000_000L, 60));
        when(fallback.activeRevision()).thenReturn(null);

        AuthInterceptor auth = new AuthInterceptor();
        ReflectionTestUtils.setField(auth, "tokenService", tokens);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new ClientPresenceController(presence, users),
                        new FallbackModelController(users, fallback, mock(FallbackChatRelay.class)))
                .addFilters(filter)
                .addInterceptors(auth)
                .build();

        // Valid inbound X-Request-Id is echoed verbatim and healthy heartbeat writes zero diagnostic rows.
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .header("X-Request-Id", "req_client_12345678")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-1\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Request-Id", "req_client_12345678"));

        // Healthy fallback status polling also writes zero rows and replaces invalid/CRLF X-Request-Id.
        MvcResult polling = mvc.perform(get("/tpcoworkapi/model-fallback/status")
                        .header("Authorization", "Bearer alice-token")
                        .header("X-Request-Id", "bad\r\ninjected"))
                .andExpect(status().isOk())
                .andReturn();
        String generated = polling.getResponse().getHeader("X-Request-Id");
        assertNotNull(generated);
        assertTrue(generated.matches("^[A-Za-z0-9._-]{8,64}$"), "Generated requestId: " + generated);
        assertNull(MDC.get(RequestTraceFilter.MDC_REQUEST_ID));
        assertNull(MDC.get(RequestTraceFilter.MDC_USER_ID));
        assertEquals(0, inserted.size());

        // 401 unauthorized API call records a WARN http_error with sanitized path (no query string).
        mvc.perform(get("/tpcoworkapi/model-fallback/status?secret=should-not-log")
                        .header("X-Request-Id", "req_unauth_00001")
                        .header("X-Cowork-Device-Id", "dev-unauth"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Request-Id", "req_unauth_00001"));

        assertEquals(1, inserted.size());
        Object[] row = inserted.get(0);
        assertEquals("req_unauth_00001", row[1]);
        assertEquals("WARN", row[2]);
        assertEquals("http_error", row[3]);
        assertEquals("GET", row[4]);
        assertEquals("/tpcoworkapi/model-fallback/status", row[5]);
        assertEquals(401, row[6]);
        assertEquals("dev-unauth", row[9]);
        assertEquals("http_401", row[10]);
        assertFalse(String.valueOf(row[11]).contains("should-not-log"));
    }

    @Test
    void requestTraceFilterRecordsSlowNonTransferRequestsSkipsTransfersAndIgnoresClientDisconnects() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        List<Object[]> inserted = captureInserts(jdbc);
        AtomicLong now = new AtomicLong(1_795_600_000_000L);
        Clock ticking = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return Instant.ofEpochMilli(now.get()); }
        };
        ServerDiagnosticEventService events = new ServerDiagnosticEventService(jdbc, 14, 500, 0L, ticking);
        RequestTraceFilter filter = new RequestTraceFilter(events, 3000L, ticking);

        // Slow non-transfer endpoint -> records slow_request
        MockHttpServletRequest slowReq = new MockHttpServletRequest("GET", "/tpcoworkapi/skills/popular");
        slowReq.addHeader("X-Request-Id", "req_slow_0000001");
        MockHttpServletResponse slowResp = new MockHttpServletResponse();
        filter.doFilter(slowReq, slowResp, (req, resp) -> now.addAndGet(3450L));

        // Slow file download endpoint -> skipped from slow_request
        MockHttpServletRequest dlReq = new MockHttpServletRequest("GET", "/tpcoworkapi/client-releases/rel-1/download");
        MockHttpServletResponse dlResp = new MockHttpServletResponse();
        filter.doFilter(dlReq, dlResp, (req, resp) -> now.addAndGet(9000L));

        // Client disconnect (Broken pipe) -> not recorded as ERROR
        MockHttpServletRequest abortReq = new MockHttpServletRequest("GET", "/tpcoworkapi/admin/feedback/1/logs");
        MockHttpServletResponse abortResp = new MockHttpServletResponse();
        assertThrows(IOException.class, () -> filter.doFilter(abortReq, abortResp, (req, resp) -> {
            throw new IOException("Broken pipe");
        }));

        // Static web asset -> skipped completely by shouldNotFilter
        MockHttpServletRequest staticReq = new MockHttpServletRequest("GET", "/tp-cowork/assets/app.js");
        MockHttpServletResponse staticResp = new MockHttpServletResponse();
        filter.doFilter(staticReq, staticResp, new MockFilterChain());
        assertNull(staticResp.getHeader("X-Request-Id"));

        assertEquals(1, inserted.size());
        assertEquals("req_slow_0000001", inserted.get(0)[1]);
        assertEquals("slow_request", inserted.get(0)[3]);
        assertEquals(3450, inserted.get(0)[7]);
    }

    @Test
    void diagnosticEventServiceRedactsSecretsFoldsDuplicatesRateLimitsAndPrunesExpiredRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        List<Object[]> inserted = captureInserts(jdbc);
        AtomicLong now = new AtomicLong(1_795_600_000_000L);
        Clock ticking = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return Instant.ofEpochMilli(now.get()); }
        };
        ServerDiagnosticEventService service = new ServerDiagnosticEventService(jdbc, 14, 2, 30_000L, ticking);

        assertTrue(service.record("req_redact_00001", "ERROR", "upstream_error", "GET",
                "/tpcoworkapi/client-config?token=raw-query-secret", 502, 120, "u-1", "dev-1",
                "newapi_models_502", "Failed Bearer secretToken123456 sk-abc1234567890 password=topsecret\nnext"));
        // Same key within 30s is folded.
        assertFalse(service.record("req_redact_00002", "ERROR", "upstream_error", "GET",
                "/tpcoworkapi/client-config", 502, 120, "u-1", "dev-1",
                "newapi_models_502", "duplicate within dedup window"));
        // Different errorCode succeeds (count=2, reaches per-minute cap of 2).
        assertTrue(service.record("req_redact_00003", "WARN", "http_error", "POST",
                "/tpcoworkapi/feedback/issues", 400, 15, "u-1", "dev-1", "http_400", "bad input"));
        // Third distinct event in same minute hits rate cap.
        assertFalse(service.record("req_redact_00004", "WARN", "http_error", "POST",
                "/tpcoworkapi/other", 404, 15, "u-2", "dev-2", "http_404", "not found"));

        assertEquals(2, inserted.size());
        Object[] first = inserted.get(0);
        assertEquals("/tpcoworkapi/client-config", first[5]);
        String summary = String.valueOf(first[11]);
        assertFalse(summary.contains("secretToken123456"));
        assertFalse(summary.contains("sk-abc1234567890"));
        assertFalse(summary.contains("topsecret"));
        assertFalse(summary.contains("\n"));

        // Scheduled pruning deletes rows older than 14 days in bounded batches.
        long expectedCutoff = now.get() - 14L * 24L * 60L * 60L * 1000L;
        when(jdbc.update(contains("DELETE FROM `server_diagnostic_events`"), eq(expectedCutoff), eq(5000)))
                .thenReturn(5000, 120);
        service.pruneExpiredEvents();
        verify(jdbc, times(2)).update(contains("DELETE FROM `server_diagnostic_events`"), eq(expectedCutoff), eq(5000));

        // DB failure during write never propagates to callers.
        now.addAndGet(65_000L);
        when(jdbc.update(contains("INSERT INTO `server_diagnostic_events`"),
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("mysql unavailable"));
        assertFalse(service.record("req_failsafe_001", "ERROR", "http_error", "GET",
                "/tpcoworkapi/fail", 500, 10, "u-1", null, "http_500", "fail"));
    }

    @Test
    void newApiFailuresAndNonActiveStatesRecordRedactedDiagnosticEventsWithoutDuplicateFilterRow() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        List<Object[]> inserted = captureInserts(jdbc);
        Clock fixedClock = Clock.fixed(Instant.ofEpochMilli(1_795_600_000_000L), ZoneOffset.UTC);
        ServerDiagnosticEventService events = new ServerDiagnosticEventService(jdbc, 14, 500, 0L, fixedClock);
        RequestTraceFilter filter = new RequestTraceFilter(events, 3000L, fixedClock);

        NewApiProperties props = new NewApiProperties();
        props.setApiUrl("http://localhost:5175/modelgw");
        props.setPublicBaseUrl("https://gateway.example/modelgw/v1");
        props.setManagementToken("pat-secret-management-value");
        props.setManagementUserId(7);
        props.setBindingsJson("{\"hub-alice\":21}");

        NewApiClientConfigService configs = new NewApiClientConfigService(props, new ObjectMapper(), events);
        MockRestServiceServer upstream = MockRestServiceServer.bindTo(
                (RestTemplate) ReflectionTestUtils.getField(configs, "http")).build();

        TokenService tokens = mock(TokenService.class);
        UsersService users = mock(UsersService.class);
        Users alice = user("hub-alice", "alice", "user");
        when(tokens.verify("alice-token")).thenReturn(new AuthUser("hub-alice", "alice", "user"));
        when(users.getById("hub-alice")).thenReturn(alice);
        AuthInterceptor auth = new AuthInterceptor();
        ReflectionTestUtils.setField(auth, "tokenService", tokens);

        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new ClientConfigController(users, configs, mock(FallbackModelService.class)))
                .addFilters(filter)
                .addInterceptors(auth)
                .build();

        // 1. Upstream HTTP 403 -> exact 1 upstream_error row (no duplicate http_error), zero secrets leaked.
        upstream.expect(anything()).andRespond(withStatus(HttpStatus.FORBIDDEN).body("pat-secret-management-value sk-leakedbody1234567890"));
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer alice-token")
                        .header("X-Request-Id", "req_newapi_502_1"))
                .andExpect(status().isBadGateway())
                .andExpect(header().string("X-Request-Id", "req_newapi_502_1"))
                .andExpect(content().string(""));
        upstream.verify();
        upstream.reset();

        // 2. Non-active quota status (exhausted) -> keeps HTTP 200 payload and records client_config WARN event.
        upstream.expect(requestTo(props.getApiUrl() + "/api/token/21"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"success\":true,\"data\":{\"id\":21,\"user_id\":7,\"name\":\"alice\",\"status\":4,\"expired_time\":-1,\"unlimited_quota\":false,\"remain_quota\":0}}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer alice-token")
                        .header("X-Request-Id", "req_newapi_quota1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quotaStatus").value("exhausted"));
        upstream.verify();

        assertEquals(2, inserted.size());

        Object[] upstreamRow = inserted.get(0);
        assertEquals("req_newapi_502_1", upstreamRow[1]);
        assertEquals("ERROR", upstreamRow[2]);
        assertEquals("upstream_error", upstreamRow[3]);
        assertEquals(502, upstreamRow[6]);
        assertEquals("hub-alice", upstreamRow[8]);
        assertEquals("newapi_token_lookup_403", upstreamRow[10]);
        String upstreamSummary = String.valueOf(upstreamRow[11]);
        assertTrue(upstreamSummary.contains("token_lookup") && upstreamSummary.contains("403"));
        assertFalse(upstreamSummary.contains("pat-secret"));
        assertFalse(upstreamSummary.contains("sk-leakedbody"));

        Object[] quotaRow = inserted.get(1);
        assertEquals("req_newapi_quota1", quotaRow[1]);
        assertEquals("WARN", quotaRow[2]);
        assertEquals("client_config", quotaRow[3]);
        assertEquals("client_config_exhausted", quotaRow[10]);
    }

    @Test
    void fallbackPluginAndConvexErrorsRecordDiagnosticEventsWithoutAlteringContracts() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        List<Object[]> inserted = captureInserts(jdbc);
        Clock fixedClock = Clock.fixed(Instant.ofEpochMilli(1_795_600_000_000L), ZoneOffset.UTC);
        ServerDiagnosticEventService events = new ServerDiagnosticEventService(jdbc, 14, 500, 0L, fixedClock);
        ObjectMapper mapper = new ObjectMapper();

        // 1. FallbackModelService decrypt failure -> 503 + fallback_credential_decrypt_failed event
        FallbackModelService fallback = spy(new FallbackModelService(jdbc, mapper, new TokenService(), "secret", events));
        FallbackModelService.Settings corrupt = mock(FallbackModelService.Settings.class);
        when(corrupt.isEnabled()).thenReturn(true);
        when(corrupt.getEncryptedKey()).thenReturn("not-valid-ciphertext");
        doReturn(corrupt).when(fallback).settings();
        ResponseStatusException ex503 = assertThrows(ResponseStatusException.class, () -> fallback.configuration(user("u-1", "alice", "user")));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex503.getStatus());

        // 2. FallbackChatRelay.listModels timeout -> 504 + fallback_models_timeout event
        FallbackChatRelay relay = new FallbackChatRelay(fallback, new TokenService(), mock(UsersService.class), mapper, events) {
            @Override protected HttpURLConnection connect(URI uri) throws IOException {
                throw new SocketTimeoutException("read timed out");
            }
        };
        FallbackModelService.DiscoveryInput disc = new FallbackModelService.DiscoveryInput();
        disc.baseURL = "https://provider.example/v1";
        disc.apiKey = "sk-provider-secret-1234567890";
        ResponseStatusException ex504 = assertThrows(ResponseStatusException.class, () -> relay.listModels(disc));
        assertEquals(HttpStatus.GATEWAY_TIMEOUT, ex504.getStatus());

        // 3. PluginCatalogService upstream 500 -> 502 + plugin_catalog_http_500 event
        PluginCatalogService catalog = new PluginCatalogService("https://catalog.example", events);
        MockRestServiceServer pluginServer = MockRestServiceServer.bindTo(
                (RestTemplate) ReflectionTestUtils.getField(catalog, "client")).build();
        pluginServer.expect(anything()).andRespond(withServerError().body("internal-upstream-body"));
        MockMvc pluginMvc = MockMvcBuilders.standaloneSetup(new PluginsController(catalog)).build();
        pluginMvc.perform(get("/tpcoworkapi/plugins/categories")).andExpect(status().isBadGateway());
        pluginServer.verify();

        // 4. ConvexController unhandled 500 -> preserves {"error": ...} JSON and records ERROR event
        ConvexController convex = new ConvexController();
        SkillsService skills = mock(SkillsService.class);
        when(skills.versions(any(), any())).thenThrow(new RuntimeException("boom"));
        ReflectionTestUtils.setField(convex, "skillsService", skills);
        ReflectionTestUtils.setField(convex, "usersService", mock(UsersService.class));
        ReflectionTestUtils.setField(convex, "tokenService", mock(TokenService.class));
        ReflectionTestUtils.setField(convex, "diagnosticEvents", events);
        MockMvc convexMvc = MockMvcBuilders.standaloneSetup(convex)
                .addFilters(new RequestTraceFilter(events, 3000L, fixedClock))
                .build();
        convexMvc.perform(post("/tpcoworkapi/convex/query")
                        .header("X-Request-Id", "req_convex_500_1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"skills:listVersions\",\"args\":{\"skillId\":\"s-1\"}}"))
                .andExpect(status().isInternalServerError())
                .andExpect(header().string("X-Request-Id", "req_convex_500_1"))
                .andExpect(jsonPath("$.error").value("boom"));

        assertEquals(4, inserted.size());
        assertEquals("fallback_credential_decrypt_failed", inserted.get(0)[10]);
        assertEquals("fallback_models_timeout", inserted.get(1)[10]);
        assertFalse(String.valueOf(inserted.get(1)[11]).contains("sk-provider-secret"));
        assertEquals("plugin_catalog_http_500", inserted.get(2)[10]);
        assertFalse(String.valueOf(inserted.get(2)[11]).contains("internal-upstream-body"));
        assertEquals("req_convex_500_1", inserted.get(3)[1]);
        assertEquals("convex_RuntimeException", inserted.get(3)[10]);
    }

    private static List<Object[]> captureInserts(JdbcTemplate jdbc) {
        List<Object[]> rows = new ArrayList<>();
        when(jdbc.update(contains("INSERT INTO `server_diagnostic_events`"),
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> {
                    Object[] raw = inv.getArguments();
                    rows.add(Arrays.copyOfRange(raw, 1, raw.length));
                    return 1;
                });
        return rows;
    }

    private static Users user(String id, String username, String role) {
        Users u = new Users();
        u.setId(id);
        u.setUsername(username);
        u.setRole(role);
        return u;
    }
}
