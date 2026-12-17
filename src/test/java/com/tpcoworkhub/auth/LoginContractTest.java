package com.tpcoworkhub.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.controller.UsersController;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.UsersService;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LoginContractTest {
    private static final String SECRET = "login-contract-test-secret";
    private final ObjectMapper mapper = new ObjectMapper();
    private TokenService tokens;
    private UsersService users;
    private UsersController controller;
    private DesktopHandoffCodeService handoffCodes;
    private MutableClock handoffClock;
    private MockMvc mvc;
    private Users user;

    private static final class MutableClock extends Clock {
        private final AtomicLong millis;

        private MutableClock(long initialMillis) {
            this.millis = new AtomicLong(initialMillis);
        }

        void advanceMillis(long delta) {
            millis.addAndGet(delta);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        @Override
        public long millis() {
            return millis.get();
        }
    }

    @RestController
    static class ProtectedController {
        @GetMapping("/protected")
        public AuthUser currentUser(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser user) {
            return user;
        }
    }

    @BeforeEach
    void setUp() {
        tokens = new TokenService();
        ReflectionTestUtils.setField(tokens, "secret", SECRET);
        ReflectionTestUtils.setField(tokens, "ttlMs", 36000000L);
        ReflectionTestUtils.setField(tokens, "refreshTtlMs", 2592000000L);
        ReflectionTestUtils.setField(tokens, "clientId", "skillhub");
        ReflectionTestUtils.setField(tokens, "issuer", "https://hub.example.com");
        ReflectionTestUtils.setField(tokens, "license", "https://hub.example.com");
        users = mock(UsersService.class);
        user = new Users();
        user.setId("user-id"); user.setUsername("admin"); user.setPasswordHash("private-password"); user.setRole("admin");
        when(users.login("admin", "private-password")).thenReturn(user);
        when(users.getById("user-id")).thenReturn(user);
        handoffClock = new MutableClock(1_700_000_000_000L);
        handoffCodes = new DesktopHandoffCodeService(30_000L, 10_000, handoffClock, new SecureRandom());
        controller = new UsersController();
        ReflectionTestUtils.setField(controller, "usersService", users);
        ReflectionTestUtils.setField(controller, "tokenService", tokens);
        ReflectionTestUtils.setField(controller, "desktopHandoffCodeService", handoffCodes);
        AuthInterceptor interceptor = new AuthInterceptor();
        ReflectionTestUtils.setField(interceptor, "tokenService", tokens);
        mvc = MockMvcBuilders.standaloneSetup(controller, new ProtectedController())
                .addMappedInterceptors(new String[]{
                        "/protected",
                        "/tpcoworkapi/users/desktop-handoff-code",
                        "/tpcoworkapi/users/desktop-handoff-status"
                }, interceptor)
                .build();
    }

    private JsonNode login() throws Exception {
        MvcResult result = mvc.perform(post("/tpcoworkapi/users/login").contentType("application/json")
                        .content("{\"username\":\"admin\",\"passwordHash\":\"private-password\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200)).andReturn();
        return mapper.readTree(result.getResponse().getContentAsString()).get("data");
    }

    @Test
    void returnsInternalLoginContractWithSecondBasedTimesAndNoPasswordHash() throws Exception {
        JsonNode data = login();
        assertEquals("admin", data.get("sub").asText());
        assertEquals("skillhub", data.get("clientId").asText());
        assertEquals("https://hub.example.com", data.get("iss").asText());
        assertEquals("Bearer", data.get("tokenType").asText());
        assertEquals("skillhub", data.get("aud").get(0).asText());
        assertEquals("https://hub.example.com", data.get("license").asText());
        assertEquals("server", data.get("scope").get(0).asText());
        assertEquals(36000, data.get("expiresIn").asLong());
        assertEquals(data.get("iat"), data.get("nbf"));
        assertEquals(36000, data.get("exp").asLong() - data.get("iat").asLong());
        assertTrue(Math.abs(System.currentTimeMillis() / 1000 - data.get("iat").asLong()) < 5);
        assertEquals("user-id", data.at("/userInfo/id").asText());
        assertEquals("admin", data.at("/userInfo/username").asText());
        assertEquals("admin", data.at("/userInfo/name").asText());
        assertEquals("admin", data.at("/userInfo/role").asText());
        assertTrue(data.at("/userInfo/password").isNull());
        assertTrue(data.at("/userInfo/accountNonExpired").isNull());
        assertTrue(data.at("/userInfo/accountNonLocked").isNull());
        assertTrue(data.at("/userInfo/credentialsNonExpired").isNull());
        assertTrue(data.at("/userInfo/deptId").isNull());
        assertTrue(data.at("/userInfo/phone").isNull());
        assertTrue(data.at("/userInfo/enabled").asBoolean());
        assertTrue(data.at("/userInfo/authorities").isArray());
        assertTrue(data.at("/userInfo/attributes").isObject());
        assertFalse(data.has("token")); assertFalse(data.has("user"));
        assertFalse(data.toString().contains("private-password"));
        assertFalse(data.toString().contains("passwordHash"));
        assertEquals("private-password", user.getPasswordHash());
        String accessToken = data.get("accessToken").asText();
        assertEquals("user-id", tokens.verify(accessToken).getId());
        JsonNode payload = mapper.readTree(Base64.getUrlDecoder().decode(accessToken.split("\\.")[0]));
        assertEquals(data.get("jti"), payload.get("jti"));
        assertEquals(data.get("exp").asLong(), payload.get("exp").asLong() / 1000);
    }

    @Test
    void acceptsAccessTokenAsBearerButRejectsRefreshTokenForProtectedRequests() throws Exception {
        JsonNode data = login();
        mvc.perform(get("/protected").header("Authorization", "Bearer " + data.get("accessToken").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value("user-id"));
        mvc.perform(get("/protected").header("Authorization", "Bearer " + data.get("refreshToken").asText()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void refreshesUsingCurrentUserDataAndIssuesNewCredentials() throws Exception {
        JsonNode data = login();
        user.setRole("user");
        mvc.perform(post("/tpcoworkapi/users/refresh").contentType("application/json")
                        .content(mapper.createObjectNode().put("refreshToken", data.get("refreshToken").asText()).toString()))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.userInfo.role").value("user"))
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
                .andExpect(jsonPath("$.data.jti").value(Matchers.not(data.get("jti").asText())));
    }

    @Test
    void rejectsWrongPasswordWithoutReturningCredentials() throws Exception {
        mvc.perform(post("/tpcoworkapi/users/login").contentType("application/json")
                        .content("{\"username\":\"admin\",\"passwordHash\":\"wrong\"}"))
                .andExpect(jsonPath("$.code").value(401)).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void acceptsWebsiteAesCfbPasswordWithTheSuppliedBasicCredentials() throws Exception {
        mvc.perform(post("/tpcoworkapi/users/login").contentType("application/json")
                        .header("Authorization", "Basic cGlnOlRwYW0xMjM0NTYh")
                        .content("{\"username\":\"admin\",\"passwordHash\":\"IKgHRqPtz7YgtKZAo50LZQ==\"}"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.data.userInfo.username").value("admin"));
        verify(users).login("admin", "private-password");
        assertEquals("private-password", user.getPasswordHash());
    }

    @Test
    void decryptsUtf8PasswordsWithPartialAesBlocks() throws Exception {
        String password = "密码\uD83D\uDD10é";
        when(users.login("admin", password)).thenReturn(user);
        mvc.perform(post("/tpcoworkapi/users/login").contentType("application/json")
                        .header("Authorization", "Basic cGlnOlRwYW0xMjM0NTYh")
                        .content("{\"username\":\"admin\",\"passwordHash\":\"tXXo12IYWgTERRaa\"}"))
                .andExpect(jsonPath("$.code").value(200));
        verify(users).login("admin", password);
    }

    @Test
    void rejectsEncryptedWrongPasswordsWithoutReturningCredentials() throws Exception {
        mvc.perform(post("/tpcoworkapi/users/login").contentType("application/json")
                        .header("Authorization", "Basic cGlnOlRwYW0xMjM0NTYh")
                        .content("{\"username\":\"admin\",\"passwordHash\":\"J6gBXqU=\"}"))
                .andExpect(jsonPath("$.code").value(401)).andExpect(jsonPath("$.data").isEmpty());
        verify(users).login("admin", "wrong");
    }

    @Test
    void rejectsInvalidBasicAndMalformedCiphertextWithoutFallingBackToPlaintext() throws Exception {
        mvc.perform(post("/tpcoworkapi/users/login").contentType("application/json")
                        .header("Authorization", "Basic invalid-client")
                        .content("{\"username\":\"admin\",\"passwordHash\":\"IKgHRqPtz7YgtKZAo50LZQ==\"}"))
                .andExpect(jsonPath("$.code").value(401)).andExpect(jsonPath("$.data").isEmpty());
        for (String invalid : new String[]{null, "", "not:base64", "private-password"}) {
            mvc.perform(post("/tpcoworkapi/users/login").contentType("application/json")
                            .header("Authorization", "Basic cGlnOlRwYW0xMjM0NTYh")
                            .content(mapper.createObjectNode().put("username", "admin").put("passwordHash", invalid).toString()))
                    .andExpect(jsonPath("$.code").value(401)).andExpect(jsonPath("$.data").isEmpty());
        }
        verifyNoInteractions(users);
    }

    @Test
    void rejectsAccessTokenTamperedRefreshAndDeletedUserDuringRefresh() throws Exception {
        JsonNode data = login();
        for (String invalid : new String[]{data.get("accessToken").asText(), data.get("refreshToken").asText() + "x", "", "not-a-token"}) {
            mvc.perform(post("/tpcoworkapi/users/refresh").contentType("application/json")
                            .content(mapper.createObjectNode().put("refreshToken", invalid).toString()))
                    .andExpect(jsonPath("$.code").value(401));
        }
        when(users.getById("user-id")).thenReturn(null);
        mvc.perform(post("/tpcoworkapi/users/refresh").contentType("application/json")
                        .content(mapper.createObjectNode().put("refreshToken", data.get("refreshToken").asText()).toString()))
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    void rejectsExpiredCredentials() throws Exception {
        ReflectionTestUtils.setField(tokens, "ttlMs", -1000L);
        ReflectionTestUtils.setField(tokens, "refreshTtlMs", -1000L);
        LoginResponse expired = tokens.issueSession(user);
        mvc.perform(get("/protected").header("Authorization", "Bearer " + expired.getAccessToken()))
                .andExpect(status().isUnauthorized());
        assertNull(tokens.verifyRefresh(expired.getRefreshToken()));
    }

    @Test
    void preservesExistingAccessTokensWithoutAllowingThemToRefresh() throws Exception {
        String payload = "{\"sub\":\"user-id\",\"username\":\"admin\",\"role\":\"admin\",\"exp\":"
                + (System.currentTimeMillis() + 60000) + "}";
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String body = encoder.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String legacy = body + "." + encoder.encodeToString(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        mvc.perform(get("/protected").header("Authorization", "Bearer " + legacy))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value("user-id"));
        assertNull(tokens.verifyRefresh(legacy));
    }

    @Test
    void removedLegacyDesktopAuthConfigEndpointReturnsNotFound() throws Exception {
        mvc.perform(get("/tpcoworkapi/users/desktop-auth-config"))
                .andExpect(status().isNotFound());
    }

    @Test
    void desktopHandoffCodeRequiresValidAuthenticatedUserAndRejectsRefreshOrDeletedUser() throws Exception {
        JsonNode session = login();
        String accessToken = session.get("accessToken").asText();
        String refreshToken = session.get("refreshToken").asText();

        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-code"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401));

        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-code")
                        .header("Authorization", "Bearer invalid-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401));

        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-code")
                        .header("Authorization", "Bearer " + refreshToken))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401));

        when(users.getById("user-id")).thenReturn(null);
        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-code")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    void desktopHandoffCodeIssuesAndExchangesOriginalAccessTokenOnceWithNoStore() throws Exception {
        JsonNode session = login();
        String accessToken = session.get("accessToken").asText();

        MvcResult issueResult = mvc.perform(post("/tpcoworkapi/users/desktop-handoff-code")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.expiresIn").value(30))
                .andReturn();

        JsonNode issueBody = mapper.readTree(issueResult.getResponse().getContentAsString());
        String code = issueBody.at("/data/code").asText();
        assertEquals(43, code.length());
        assertTrue(DesktopHandoffCodeService.isValidCodeFormat(code));

        // Desktop Host calls exchange WITHOUT Authorization header.
        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-exchange")
                        .contentType("application/json")
                        .content(mapper.createObjectNode().put("code", code).toString()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.accessToken").value(accessToken));

        // Replay of the same code must fail with 401.
        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-exchange")
                        .contentType("application/json")
                        .content(mapper.createObjectNode().put("code", code).toString()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("授权码无效或已过期"))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void desktopHandoffExchangeRejectsExpiredUnknownAndMalformedCodes() throws Exception {
        JsonNode session = login();
        String accessToken = session.get("accessToken").asText();

        MvcResult issueResult = mvc.perform(post("/tpcoworkapi/users/desktop-handoff-code")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andReturn();
        String expiredCode = mapper.readTree(issueResult.getResponse().getContentAsString()).at("/data/code").asText();

        handoffClock.advanceMillis(30_000L);
        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-exchange")
                        .contentType("application/json")
                        .content(mapper.createObjectNode().put("code", expiredCode).toString()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("授权码无效或已过期"));

        // Missing body
        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-exchange")
                        .contentType("application/json"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401));

        // Invalid formats and unknown well-formed code
        StringBuilder tooLong = new StringBuilder();
        for (int i = 0; i < 129; i++) {
            tooLong.append('z');
        }
        String[] invalidCodes = new String[]{
                "",
                "short-code",
                "bad!char-code-that-is-longer-than-32-chars",
                " " + expiredCode + " ",
                tooLong.toString(),
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        };
        for (String candidate : invalidCodes) {
            mvc.perform(post("/tpcoworkapi/users/desktop-handoff-exchange")
                            .contentType("application/json")
                            .content(mapper.createObjectNode().put("code", candidate).toString()))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                    .andExpect(jsonPath("$.code").value(401))
                    .andExpect(jsonPath("$.message").value("授权码无效或已过期"));
        }
    }

    @Test
    void desktopHandoffCodeReturnsServiceUnavailableWhenCapacityExceeded() throws Exception {
        JsonNode session = login();
        String accessToken = session.get("accessToken").asText();
        DesktopHandoffCodeService tinyStore = new DesktopHandoffCodeService(30_000L, 1, handoffClock, new SecureRandom());
        ReflectionTestUtils.setField(controller, "desktopHandoffCodeService", tinyStore);

        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-code")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk());

        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-code")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(503));
    }

    @Test
    void desktopHandoffStatusRequiresValidAuthenticatedUserAndRejectsRefreshOrDeletedUser() throws Exception {
        JsonNode session = login();
        String accessToken = session.get("accessToken").asText();
        String refreshToken = session.get("refreshToken").asText();
        String dummyCode = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

        mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status").queryParam("code", dummyCode))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401));

        mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status")
                        .queryParam("code", dummyCode)
                        .header("Authorization", "Bearer invalid-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401));

        mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status")
                        .queryParam("code", dummyCode)
                        .header("Authorization", "Bearer " + refreshToken))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401));

        when(users.getById("user-id")).thenReturn(null);
        mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status")
                        .queryParam("code", dummyCode)
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    void desktopHandoffStatusTracksLifecycleWithOwnerIsolationAndWipesTokenOnExchange() throws Exception {
        JsonNode session = login();
        String accessToken = session.get("accessToken").asText();

        Users otherUser = new Users();
        otherUser.setId("other-user-id");
        otherUser.setUsername("bob");
        otherUser.setRole("user");
        when(users.getById("other-user-id")).thenReturn(otherUser);
        String otherAccessToken = tokens.issueSession(otherUser).getAccessToken();

        MvcResult issueResult = mvc.perform(post("/tpcoworkapi/users/desktop-handoff-code")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andReturn();
        String code = mapper.readTree(issueResult.getResponse().getContentAsString()).at("/data/code").asText();

        // Owner queries right after issue -> pending.
        mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status")
                        .queryParam("code", code)
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.status").value("pending"));

        // Different user querying same code -> HTTP 200 expired (no leakage).
        mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status")
                        .queryParam("code", code)
                        .header("Authorization", "Bearer " + otherAccessToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("expired"));

        // Desktop exchanges once -> token returned, stored accessToken erased immediately.
        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-exchange")
                        .contentType("application/json")
                        .content(mapper.createObjectNode().put("code", code).toString()))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.accessToken").value(accessToken));
        assertFalse(handoffCodes.hasStoredAccessToken(code));

        // Second exchange must still return 401.
        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-exchange")
                        .contentType("application/json")
                        .content(mapper.createObjectNode().put("code", code).toString()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401));

        // Owner sees completed; other user still sees expired.
        mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status")
                        .queryParam("code", code)
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("completed"));

        mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status")
                        .queryParam("code", code)
                        .header("Authorization", "Bearer " + otherAccessToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("expired"));

        // Still completed right before 60s retention boundary; expired at 60s.
        handoffClock.advanceMillis(59_999L);
        mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status")
                        .queryParam("code", code)
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("completed"));

        handoffClock.advanceMillis(1L);
        mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status")
                        .queryParam("code", code)
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("expired"));
    }

    @Test
    void desktopHandoffStatusReturnsHttp200ExpiredForTtlTimeoutMissingAndMalformedCodes() throws Exception {
        JsonNode session = login();
        String accessToken = session.get("accessToken").asText();

        MvcResult issueResult = mvc.perform(post("/tpcoworkapi/users/desktop-handoff-code")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andReturn();
        String code = mapper.readTree(issueResult.getResponse().getContentAsString()).at("/data/code").asText();

        // Advance past 30s TTL without exchanging -> HTTP 200 expired.
        handoffClock.advanceMillis(30_000L);
        mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status")
                        .queryParam("code", code)
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("expired"));

        // Missing query parameter -> HTTP 200 expired.
        mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("expired"));

        // Empty, malformed, and unknown well-formed codes -> HTTP 200 expired.
        for (String candidate : new String[]{"", "short", "bad!char-code-that-is-longer-than-32-chars",
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"}) {
            mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status")
                            .queryParam("code", candidate)
                            .header("Authorization", "Bearer " + accessToken))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.status").value("expired"));
        }
    }
}
