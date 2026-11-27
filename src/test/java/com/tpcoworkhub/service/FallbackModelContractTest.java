package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.controller.ClientConfigController;
import com.tpcoworkhub.controller.FallbackModelController;
import com.tpcoworkhub.entity.Users;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class FallbackModelContractTest {
    private static final String ADMIN = "/tpcoworkapi/admin/model-fallback";
    private static final String MODELS = ADMIN + "/models";
    private static final String CONFIG = "/tpcoworkapi/client-config";
    private static final String STATUS = "/tpcoworkapi/model-fallback/status";
    private static final String CHAT = "/tpcoworkapi/model-fallback/v1/chat/completions";
    private static final String UPSTREAM_KEY = "backup-provider-key-fixture";
    private static final String STREAM = "data: {\"choices\":[]}\n\ndata: [DONE]\n\n";
    private static final String CHAT_BODY = "{\"model\":\"backup-chat\",\"stream\":true,\"messages\":[]}";
    private final ObjectMapper json = new ObjectMapper();
    private final TokenService tokens = new TokenService();
    private final UsersService users = mock(UsersService.class);
    private final NewApiClientConfigService primary = mock(NewApiClientConfigService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final HttpURLConnection provider = mock(HttpURLConnection.class);
    private FallbackModelService fallback;
    private MockMvc mvc;
    private Users admin;
    private Users user;
    private URI upstreamUri;

    @BeforeEach
    void mount() throws Exception {
        ReflectionTestUtils.setField(tokens, "secret", "fallback-test-auth-secret");
        ReflectionTestUtils.setField(tokens, "ttlMs", 60_000L);
        admin = account("admin", "admin");
        user = account("member", "user");
        fallback = spy(new FallbackModelService(jdbc, json, tokens, "fallback-test-auth-secret"));
        doReturn(new FallbackModelService.Settings("initial", false, "", "", Collections.emptyList(), "", ""))
                .when(fallback).settings();
        when(jdbc.update(anyString(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        AuthInterceptor auth = new AuthInterceptor();
        ReflectionTestUtils.setField(auth, "tokenService", tokens);
        FallbackChatRelay relay = new FallbackChatRelay(fallback, tokens, users, json) {
            @Override protected HttpURLConnection connect(URI uri) {
                upstreamUri = uri;
                return provider;
            }
        };
        when(provider.getOutputStream()).thenReturn(new ByteArrayOutputStream());
        when(provider.getResponseCode()).thenReturn(200);
        when(provider.getContentType()).thenReturn("text/event-stream; charset=utf-8");
        when(provider.getInputStream()).thenReturn(new ByteArrayInputStream(STREAM.getBytes(StandardCharsets.UTF_8)));
        mvc = MockMvcBuilders.standaloneSetup(new ClientConfigController(users, primary, fallback),
                        new FallbackModelController(users, fallback, relay))
                .addMappedInterceptors(new String[]{ADMIN, MODELS, CONFIG, STATUS}, auth)
                .build();
    }

    private Users account(String id, String role) {
        Users account = new Users();
        account.setId(id);
        account.setUsername(id);
        account.setRole(role);
        when(users.getById(id)).thenReturn(account);
        return account;
    }

    private FallbackModelService.Update update(String revision, boolean enabled, String key) {
        FallbackModelService.Update input = new FallbackModelService.Update();
        input.revision = revision;
        input.enabled = enabled;
        input.providerName = "Backup";
        input.baseURL = "https://provider.example/v1/";
        input.defaultModel = "backup-chat";
        input.models = Collections.singletonList("backup-chat");
        input.apiKey = key;
        return input;
    }

    @Test
    void adminUsesCurrentDatabaseRoleAndResponseOmitsTheSavedKey() throws Exception {
        String update = "{\"revision\":\"initial\",\"enabled\":true,\"providerName\":\"Backup\","
                + "\"baseURL\":\"https://provider.example/v1/\",\"models\":[\"backup-chat\"],"
                + "\"defaultModel\":\"backup-chat\",\"apiKey\":\"" + UPSTREAM_KEY + "\"}";
        mvc.perform(get(ADMIN)).andExpect(status().isUnauthorized());
        mvc.perform(put(ADMIN).header("Authorization", "Bearer " + tokens.issue(user))
                        .contentType(MediaType.APPLICATION_JSON).content(update)).andExpect(status().isForbidden());
        String adminGrant = tokens.issue(admin);
        admin.setRole("user");
        mvc.perform(get(ADMIN).header("Authorization", "Bearer " + adminGrant)).andExpect(status().isForbidden());
        admin.setRole("admin");
        mvc.perform(put(ADMIN).header("Authorization", "Bearer " + adminGrant)
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.enabled").value(true)).andExpect(jsonPath("$.keyConfigured").value(true))
                .andExpect(jsonPath("$.apiKey").doesNotExist()).andExpect(jsonPath("$.encryptedKey").doesNotExist());
        FallbackModelService.Settings settings = fallback.save(update("initial", false, UPSTREAM_KEY));
        assertNotEquals(UPSTREAM_KEY, settings.getEncryptedKey());
        assertEquals(UPSTREAM_KEY, fallback.upstreamKey(settings));
        doReturn(settings).when(fallback).settings();
        assertEquals(settings.getEncryptedKey(), fallback.save(update(settings.getRevision(), true, null)).getEncryptedKey());
        mvc.perform(put(ADMIN).header("Authorization", "Bearer " + adminGrant)
                        .contentType(MediaType.APPLICATION_JSON).content(update)).andExpect(status().isConflict());
    }

    @Test
    void discoversModelsFromIntranetHttpAndEnrichedCatalogsWithoutFilteringValidIds() throws Exception {
        String intranetKey = "sk-PF8lxxxxxxxxxxm497782438551846078eC6DdB8C45f9129";
        String request = "{\"baseURL\":\"http://192.168.1.118:1025/v1/\",\"apiKey\":\"" + intranetKey + "\"}";
        mvc.perform(post(MODELS).contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(MODELS).header("Authorization", "Bearer " + tokens.issue(user))
                        .contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isForbidden());
        verifyNoInteractions(provider);
        providerCatalog("{\"data\":[{\"id\":\"whisper-1\"},{\"id\":\"ds_32b\"},{\"id\":\"ds_32b\"},{\"id\":\"BGE\"},"
                + "{\"id\":\"deepseek_v4_flash_api\"},{\"id\":\"bge-m3\"},{\"id\":\"deepseek_v4_flash\"},"
                + "{\"id\":\"deepseek_v4_flash_chat\"},{\"id\":\"deepseek_v4_flash_chat1\"},{\"id\":\"qwen3_32b\"},"
                + "{\"id\":\"qwen-vl\"},{\"id\":\"qwen3-asr_1.7b\"},{\"id\":\"minimax_m2.7\"},"
                + "{\"id\":\"bge-reranker-v2-m3\"},{\"id\":\"ocr\"},{\"id\":5}],\"object\":\"list\"}");
        mvc.perform(post(MODELS).header("Authorization", "Bearer " + tokens.issue(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("{\"models\":[\"whisper-1\",\"ds_32b\",\"BGE\",\"deepseek_v4_flash_api\","
                        + "\"bge-m3\",\"deepseek_v4_flash\",\"deepseek_v4_flash_chat\",\"deepseek_v4_flash_chat1\","
                        + "\"qwen3_32b\",\"qwen-vl\",\"qwen3-asr_1.7b\",\"minimax_m2.7\",\"bge-reranker-v2-m3\",\"ocr\"]}", true));
        assertEquals(URI.create("http://192.168.1.118:1025/v1/models"), upstreamUri);
        verify(provider).setRequestMethod("GET");
        verify(provider).setRequestProperty("Authorization", "Bearer " + intranetKey);
        verify(provider).setInstanceFollowRedirects(false);
        verify(provider).disconnect();
        verifyNoInteractions(jdbc);

        providerCatalog("{\"models\":{\"deepseek_v4_flash\":{\"name\":\"DeepSeek\"},\"qwen3_32b\":{},\"meta\":1}}");
        mvc.perform(post(MODELS).header("Authorization", "Bearer " + tokens.issue(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"models\":[\"deepseek_v4_flash\",\"qwen3_32b\"]}", true));
    }

    @Test
    void reusesTheSavedKeyOnlyForTheSavedAddressAndProbesNewAddressUnauthenticated() throws Exception {
        FallbackModelService.Settings settings = fallback.save(update("initial", false, UPSTREAM_KEY));
        doReturn(settings).when(fallback).settings();
        String auth = "Bearer " + tokens.issue(admin);
        String request = "{\"revision\":\"" + settings.getRevision()
                + "\",\"baseURL\":\"https://provider.example/v1/\"}";
        mvc.perform(post(MODELS).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content(request.replace(settings.getRevision(), "old"))).andExpect(status().isConflict());
        verifyNoInteractions(provider);

        providerCatalog("{\"data\":[{\"id\":\"intranet-model\"}]}");
        mvc.perform(post(MODELS).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baseURL\":\"http://192.168.1.118:1025/v1\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.models[0]").value("intranet-model"));
        verify(provider, never()).setRequestProperty(eq("Authorization"), anyString());

        providerCatalog("{\"data\":[{\"id\":\"backup-chat\"}]}");
        mvc.perform(post(MODELS).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk()).andExpect(jsonPath("$.models[0]").value("backup-chat"));
        verify(provider).setRequestProperty("Authorization", "Bearer " + UPSTREAM_KEY);
        when(provider.getResponseCode()).thenReturn(403);
        mvc.perform(post(MODELS).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isUnprocessableEntity());
        when(provider.getResponseCode()).thenReturn(404);
        mvc.perform(post(MODELS).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isFailedDependency());
    }

    private void providerCatalog(String listing) throws Exception {
        when(provider.getInputStream()).thenReturn(new ByteArrayInputStream(listing.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void switchingReturnsDirectFallbackProviderWithoutRelayAndRestoresPrimary() throws Exception {
        FallbackModelService.Settings settings = fallback.save(update("initial", true, UPSTREAM_KEY));
        doReturn(settings).when(fallback).settings();
        doReturn(settings.getRevision()).when(fallback).activeRevision();
        String login = tokens.issue(user);
        mvc.perform(get(STATUS).header("Authorization", "Bearer " + login)).andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(settings.getRevision()));
        mvc.perform(get(CONFIG).header("Authorization", "Bearer " + login))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.baseURL").value("https://provider.example/v1"))
                .andExpect(jsonPath("$.apiKey").value(UPSTREAM_KEY))
                .andExpect(jsonPath("$.fallbackRevision").value(settings.getRevision()))
                .andExpect(jsonPath("$.defaultModel").value("backup-chat"))
                .andExpect(jsonPath("$.models[0].id").value("backup-chat"))
                .andExpect(jsonPath("$.models[0].name").value("backup-chat"));
        verifyNoInteractions(primary);

        // Chat requests go directly to the fallback provider; SkillHub no longer exposes a chat relay endpoint.
        mvc.perform(post(CHAT).header("Authorization", "Bearer " + login)
                        .contentType(MediaType.APPLICATION_JSON).content(CHAT_BODY))
                .andExpect(status().isNotFound());

        // Intranet fallback providers without an API key supply a non-empty placeholder for direct clients.
        FallbackModelService.Update keyless = update(settings.getRevision(), true, "");
        keyless.baseURL = "http://192.168.1.118:1025/v1/";
        FallbackModelService.Settings keylessSettings = fallback.save(keyless);
        doReturn(keylessSettings).when(fallback).settings();
        mvc.perform(get(CONFIG).header("Authorization", "Bearer " + login))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.baseURL").value("http://192.168.1.118:1025/v1"))
                .andExpect(jsonPath("$.apiKey").value(FallbackModelService.DIRECT_NO_KEY_PLACEHOLDER));

        // Null columns from legacy or manually edited tables never cause a NullPointerException.
        FallbackModelService.Settings nullSafe = new FallbackModelService.Settings(
                null, false, null, null, null, null, null);
        assertFalse(nullSafe.isKeyConfigured());
        assertEquals("", nullSafe.getEncryptedKey());
        assertTrue(nullSafe.getModels().isEmpty());

        doReturn(fallback.save(update(keylessSettings.getRevision(), false, null))).when(fallback).settings();
        ClientModelConfiguration normal = new ClientModelConfiguration();
        normal.setUserId(user.getId());
        normal.setBaseURL("https://new-api.example/v1");
        when(primary.configuration(user)).thenReturn(normal);
        mvc.perform(get(CONFIG).header("Authorization", "Bearer " + login)).andExpect(status().isOk())
                .andExpect(jsonPath("$.baseURL").value("https://new-api.example/v1"))
                .andExpect(jsonPath("$.fallbackRevision").doesNotExist());
    }
}
