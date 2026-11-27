package com.tpcoworkhub.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.config.NewApiProperties;
import com.tpcoworkhub.controller.ClientConfigController;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.NewApiClientConfigService;
import com.tpcoworkhub.service.FallbackModelService;
import com.tpcoworkhub.service.UsersService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;

import java.util.Collections;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ClientConfigContractTest {
    private static final String KEY = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private TokenService tokens;
    private Users user;
    private UsersService users;
    private NewApiProperties settings;
    private MockRestServiceServer upstream;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        settings = new NewApiProperties();
        settings.setApiUrl("http://localhost:5175/modelgw");
        settings.setPublicBaseUrl("https://gateway.example/modelgw/v1");
        settings.setManagementToken("pat-management-fixture");
        settings.setManagementUserId(7);
        settings.setBindingsJson("{\"hub-alice\":21,\"hub-bob\":22}");
        settings.setDefaultModel("missing-model");
        tokens = new TokenService();
        ReflectionTestUtils.setField(tokens, "secret", "client-config-fixture-secret");
        ReflectionTestUtils.setField(tokens, "ttlMs", 60000L);
        ReflectionTestUtils.setField(tokens, "refreshTtlMs", 60000L);
        user = new Users();
        user.setId("hub-alice"); user.setUsername("alice"); user.setRole("user");
        users = mock(UsersService.class);
        when(users.getById("hub-alice")).thenReturn(user);
        mount();
    }

    private void mount() {
        NewApiClientConfigService configs = new NewApiClientConfigService(settings, new ObjectMapper());
        upstream = MockRestServiceServer.bindTo((RestTemplate) ReflectionTestUtils.getField(configs, "http")).build();
        AuthInterceptor auth = new AuthInterceptor();
        ReflectionTestUtils.setField(auth, "tokenService", tokens);
        mvc = MockMvcBuilders.standaloneSetup(new ClientConfigController(users, configs, mock(FallbackModelService.class)))
                .addInterceptors(auth).build();
    }

    private void token(int status, long expiry, long quota, String name, int owner) {
        upstream.expect(requestTo(settings.getApiUrl() + "/api/token/21"))
                .andExpect(header("Authorization", "Bearer " + settings.getManagementToken()))
                .andRespond(withSuccess("{\"success\":true,\"data\":{\"id\":21,\"user_id\":" + owner
                        + ",\"name\":\"" + name + "\",\"status\":" + status + ",\"expired_time\":" + expiry
                        + ",\"unlimited_quota\":false,\"remain_quota\":" + quota + "}}", MediaType.APPLICATION_JSON));
    }

    @Test
    void returnsOnlyTheBoundUsersKeyAndModelsAndDisablesCaching() throws Exception {
        token(1, -1, 100, "alice", 7);
        upstream.expect(requestTo(settings.getApiUrl() + "/api/token/21/key"))
                .andExpect(method(HttpMethod.POST)).andExpect(header("Authorization", "Bearer pat-management-fixture"))
                .andRespond(withSuccess("{\"success\":true,\"data\":{\"key\":\"" + KEY + "\"}}", MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(settings.getApiUrl() + "/v1/models"))
                .andExpect(header("Authorization", "Bearer sk-" + KEY))
                .andRespond(withSuccess("{\"data\":[{\"id\":\"qwen-chat\"},{\"id\":\"bge-m3\"},{\"id\":\"qwen-chat\"}]}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/tpcoworkapi/client-config").header("Authorization", "Bearer " + tokens.issue(user))
                        .param("username", "bob").header("x-user-name", "bob"))
                .andExpect(status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.userId").value("hub-alice"))
                .andExpect(jsonPath("$.apiKey").value("sk-" + KEY))
                .andExpect(jsonPath("$.baseURL").value(settings.getPublicBaseUrl()))
                .andExpect(jsonPath("$.models.length()").value(1))
                .andExpect(jsonPath("$.defaultModel").value("qwen-chat"))
                .andExpect(jsonPath("$.quotaStatus").value("active"));
        upstream.verify();
    }

    @Test
    void rejectsAnonymousSpoofedRefreshTamperedAndExpiredCredentials() throws Exception {
        for (String credential : new String[]{"", "user_alice", tokens.issue(user) + "tampered", tokens.issueSession(user).getRefreshToken()}) {
            mvc.perform(get("/api/v1/client-config").header("Authorization", "Bearer " + credential)
                            .param("username", "alice").header("x-user-name", "alice"))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.apiKey").doesNotExist());
        }
        ReflectionTestUtils.setField(tokens, "ttlMs", -1000L);
        mvc.perform(get("/api/v1/client-config").header("Authorization", "Bearer " + tokens.issue(user)))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(users);
        upstream.verify();
    }

    @Test
    void refusesDeletedUsersAndInvalidExplicitBindingsWithoutCallingNewApi() throws Exception {
        when(users.getById("hub-alice")).thenReturn(null);
        mvc.perform(get("/api/v1/client-config").header("Authorization", "Bearer " + tokens.issue(user)))
                .andExpect(status().isUnauthorized());
        when(users.getById("hub-alice")).thenReturn(user);
        settings.setBindingsJson("{\"hub-alice\":0}"); mount();
        mvc.perform(get("/api/v1/client-config").header("Authorization", "Bearer " + tokens.issue(user)))
                .andExpect(jsonPath("$.quotaStatus").value("not_assigned"))
                .andExpect(jsonPath("$.assignmentReason").value("invalid_binding")).andExpect(jsonPath("$.apiKey").value(""));
        upstream.verify();
    }

    private void tokenSearch(String encodedUsername, int page, int total, String items) {
        upstream.expect(requestTo(settings.getApiUrl() + "/api/token/search?keyword=" + encodedUsername + "&size=100&p=" + page))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer pat-management-fixture"))
                .andExpect(header("New-Api-User", "7"))
                .andRespond(withSuccess("{\"success\":true,\"data\":{\"total\":" + total
                        + ",\"items\":[" + items + "]}}", MediaType.APPLICATION_JSON));
    }

    @Test
    void findsAnUnboundUsersTokenByAuthenticatedUsernameAndKeepsTheKeyScoped() throws Exception {
        settings.setBindingsJson("{}");
        user.setUsername("alice+office@example.test");
        mount();
        tokenSearch("alice%2Boffice%40example.test", 1, 2,
                "{\"id\":30,\"user_id\":7,\"name\":\"bob\",\"apikey_name\":\"alice+office@example.test\"},"
                        + "{\"id\":31,\"user_id\":7,\"name\":\"alice+office@example.test\",\"status\":1,\"expired_time\":-1,\"unlimited_quota\":true}");
        upstream.expect(requestTo(settings.getApiUrl() + "/api/token/31/key"))
                .andExpect(method(HttpMethod.POST)).andExpect(header("New-Api-User", "7"))
                .andRespond(withSuccess("{\"success\":true,\"data\":{\"key\":\"" + KEY + "\"}}", MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(settings.getApiUrl() + "/v1/models"))
                .andExpect(header("Authorization", "Bearer sk-" + KEY))
                .andRespond(withSuccess("{\"data\":[{\"id\":\"qwen-chat\"}]}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/tpcoworkapi/client-config").header("Authorization", "Bearer " + tokens.issue(user))
                        .param("username", "bob").header("x-user-name", "bob"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.userId").value("hub-alice"))
                .andExpect(jsonPath("$.quotaStatus").value("active"))
                .andExpect(jsonPath("$.models[0].id").value("qwen-chat"));
        upstream.verify();
    }

    @Test
    void withholdsKeysForAbsentAmbiguousOrForeignSearchResults() throws Exception {
        settings.setBindingsJson("{}");
        String token = "{\"id\":31,\"user_id\":7,\"name\":\"alice\"}";
        Object[][] cases = {
                {0, "", "token_name_not_found"},
                {1, "{\"id\":31,\"user_id\":7,\"name\":\"ALICE\",\"apikey_name\":\"alice\"}", "token_name_not_found"},
                {1, "{\"id\":31,\"user_id\":8,\"name\":\"alice\"}", "token_mismatch"},
                {2, token + "," + token.replace("31", "32"), "token_name_ambiguous"},
        };
        for (Object[] row : cases) {
            mount();
            tokenSearch("alice", 1, (int) row[0], (String) row[1]);
            mvc.perform(get("/api/v1/client-config").header("Authorization", "Bearer " + tokens.issue(user)))
                    .andExpect(jsonPath("$.quotaStatus").value("not_assigned"))
                    .andExpect(jsonPath("$.assignmentReason").value(row[2]))
                    .andExpect(jsonPath("$.apiKey").value(""));
            upstream.verify();
        }
    }

    @Test
    void checksLaterSearchPagesForDuplicatesBeforeRevealingAnyKey() throws Exception {
        settings.setBindingsJson("{}"); mount();
        String token = "{\"id\":31,\"user_id\":7,\"name\":\"alice\"}";
        tokenSearch("alice", 1, 101, token + "," + String.join(",", Collections.nCopies(99,
                "{\"name\":\"other\",\"apikey_name\":\"alice\"}")));
        tokenSearch("alice", 2, 101, token.replace("31", "32"));
        mvc.perform(get("/api/v1/client-config").header("Authorization", "Bearer " + tokens.issue(user)))
                .andExpect(jsonPath("$.quotaStatus").value("not_assigned"))
                .andExpect(jsonPath("$.assignmentReason").value("token_name_ambiguous"))
                .andExpect(jsonPath("$.apiKey").value(""));
        upstream.verify();
    }

    @Test
    void withholdsKeysForDisabledExpiredExhaustedOrMismatchedTokens() throws Exception {
        Object[][] cases = {{2, -1L, 100L, "alice", 7, "disabled"}, {3, -1L, 100L, "alice", 7, "expired"},
                {4, -1L, 100L, "alice", 7, "exhausted"}, {1, 1L, 100L, "alice", 7, "expired"},
                {1, -1L, 0L, "alice", 7, "exhausted"}, {1, -1L, 100L, "bob", 7, "not_assigned"},
                {1, -1L, 100L, "alice", 8, "not_assigned"}};
        for (Object[] row : cases) {
            mount(); token((int) row[0], (long) row[1], (long) row[2], (String) row[3], (int) row[4]);
            mvc.perform(get("/api/v1/client-config").header("Authorization", "Bearer " + tokens.issue(user)))
                    .andExpect(jsonPath("$.quotaStatus").value(row[5])).andExpect(jsonPath("$.apiKey").value(""))
                    .andExpect(jsonPath("$.models.length()").value(0));
            upstream.verify();
        }
    }

    @Test
    void upstreamFailuresNeverExposeCredentialsOrReturnDefaultKeys() throws Exception {
        upstream.expect(anything()).andRespond(withStatus(HttpStatus.FORBIDDEN).body("secret-response-body"));
        mvc.perform(get("/api/v1/client-config").header("Authorization", "Bearer " + tokens.issue(user)))
                .andExpect(status().isBadGateway()).andExpect(content().string(""));
        upstream.verify();
    }

    @Test
    void usesTheBoundOwnersScopedCredentialAndWithholdsTheKeyWhenNoChatModelsAreAllowed() throws Exception {
        settings.setManagementToken(""); settings.setManagementUserId(0);
        settings.setBindingsJson("{\"hub-alice\":{\"userId\":9,\"tokenId\":31,\"managementToken\":\"owner-pat\"}}");
        mount();
        upstream.expect(requestTo(settings.getApiUrl() + "/api/token/31"))
                .andExpect(header("Authorization", "Bearer owner-pat"))
                .andRespond(withSuccess("{\"success\":true,\"data\":{\"id\":31,\"user_id\":9,\"name\":\"alice\",\"status\":1,\"expired_time\":-1,\"unlimited_quota\":true}}", MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(settings.getApiUrl() + "/api/token/31/key"))
                .andExpect(header("Authorization", "Bearer owner-pat"))
                .andRespond(withSuccess("{\"success\":true,\"data\":{\"key\":\"sk-" + KEY + "\"}}", MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(settings.getApiUrl() + "/v1/models"))
                .andExpect(header("Authorization", "Bearer sk-" + KEY))
                .andRespond(withSuccess("{\"data\":[{\"id\":\"bge-m3\"}]}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/v1/client-config").header("Authorization", "Bearer " + tokens.issue(user)))
                .andExpect(jsonPath("$.quotaStatus").value("no_models")).andExpect(jsonPath("$.apiKey").value(""));
        upstream.verify();
    }

    @Test
    void rejectsRedirectsAndDoesNotIssueAKeyWhenIntegrationIsUnconfigured() throws Exception {
        settings.setApiUrl("");
        mvc.perform(get("/api/v1/client-config").header("Authorization", "Bearer " + tokens.issue(user)))
                .andExpect(jsonPath("$.quotaStatus").value("not_configured")).andExpect(jsonPath("$.apiKey").value(""));
        settings.setApiUrl("http://localhost:5175/modelgw");
        HttpHeaders redirect = new HttpHeaders();
        redirect.set("Location", "https://other.example/");
        upstream.expect(anything()).andRespond(withStatus(HttpStatus.FOUND).headers(redirect));
        mvc.perform(get("/api/v1/client-config").header("Authorization", "Bearer " + tokens.issue(user)))
                .andExpect(status().isBadGateway());
        upstream.verify();
        settings.setPublicBaseUrl("http://public.example/modelgw/v1");
        mvc.perform(get("/api/v1/client-config").header("Authorization", "Bearer " + tokens.issue(user)))
                .andExpect(status().isBadGateway());
    }
}
