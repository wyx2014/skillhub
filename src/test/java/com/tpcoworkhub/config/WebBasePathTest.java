package com.tpcoworkhub.config;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.DesktopHandoffCodeService;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.controller.ClientReleaseAdminController;
import com.tpcoworkhub.controller.ClientReleaseController;
import com.tpcoworkhub.controller.SkillsController;
import com.tpcoworkhub.controller.SpaController;
import com.tpcoworkhub.controller.UsersController;
import com.tpcoworkhub.controller.WebSearchAdminController;
import com.tpcoworkhub.controller.WebSearchController;
import com.tpcoworkhub.service.ClientReleaseService;
import com.tpcoworkhub.service.SkillsService;
import com.tpcoworkhub.service.UsersService;
import com.tpcoworkhub.service.WebSearchSettingsService;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.StreamUtils;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.io.InputStream;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WebBasePathTest {
    private AnnotationConfigWebApplicationContext context;
    private MockMvc mvc;

    @Configuration
    @EnableWebMvc
    static class TestConfig {
        @Bean
        UsersService usersService() {
            return Mockito.mock(UsersService.class);
        }

        @Bean
        DesktopHandoffCodeService desktopHandoffCodeService() {
            return new DesktopHandoffCodeService(30_000L);
        }

        @Bean
        ClientReleaseService clientReleaseService() {
            return Mockito.mock(ClientReleaseService.class);
        }

        @Bean
        WebSearchSettingsService webSearchSettingsService() {
            return Mockito.mock(WebSearchSettingsService.class);
        }

        @Bean
        SkillsService skillsService() {
            SkillsService mock = Mockito.mock(SkillsService.class);
            Mockito.when(mock.listPopularSkills(Mockito.anyInt()))
                    .thenReturn(new SkillsService.PopularSkillsResponse(java.util.Collections.<SkillsService.PopularSkillItem>emptyList()));
            return mock;
        }
    }

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(TestConfig.class, WebConfig.class, SpaController.class, UsersController.class,
                SkillsController.class, ClientReleaseController.class, ClientReleaseAdminController.class,
                WebSearchController.class, WebSearchAdminController.class,
                AuthInterceptor.class, TokenService.class);
        context.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void servesPrefixedPagesOnDirectNavigationAndRefresh() throws Exception {
        for (String path : new String[]{"/tp-cowork", "/tp-cowork/", "/tp-cowork/login",
                "/tp-cowork/desktop/authorize", "/tp-cowork/admin/review", "/tp-cowork/admin/skill-auth",
                "/tp-cowork/admin/mcp", "/admin/mcp",
                "/tp-cowork/admin/web-search", "/admin/web-search",
                "/tp-cowork/admin/client-releases", "/admin/client-releases",
                "/tp-cowork/admin/online-users", "/tp-cowork/skills/publish", "/tp-cowork/author/skills/sample"}) {
            mvc.perform(get(path).queryParam("state", "test-state"))
                    .andExpect(status().isOk()).andExpect(forwardedUrl("/index.html"));
        }
    }

    @Test
    void servesRealStaticFilesUnderTheWebPrefixAndDoesNotReturnHtmlForMissingAssets() throws Exception {
        try (InputStream input = new ClassPathResource("static/favicon.svg").getInputStream()) {
            mvc.perform(get("/tp-cowork/favicon.svg"))
                    .andExpect(status().isOk()).andExpect(content().bytes(StreamUtils.copyToByteArray(input)));
        }
        mvc.perform(get("/tp-cowork/assets/missing.js")).andExpect(status().isNotFound());
        mvc.perform(get("/tp-cowork/tpcoworkapi/users/login")).andExpect(status().isNotFound());
    }

    @Test
    void enforcesAuthOnHandoffCodeIssueAllowsAnonymousExchangeAndRemovesDesktopAuthConfig() throws Exception {
        mvc.perform(get("/tpcoworkapi/users/desktop-auth-config"))
                .andExpect(status().isNotFound());

        // Issue and status endpoints are protected by AuthInterceptor.
        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-code"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("未登录或登录已过期"));

        mvc.perform(get("/tpcoworkapi/users/desktop-handoff-status")
                        .queryParam("code", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("未登录或登录已过期"));

        // Exchange endpoint bypasses AuthInterceptor and reaches UsersController directly.
        mvc.perform(post("/tpcoworkapi/users/desktop-handoff-exchange")
                        .contentType("application/json")
                        .content("{\"code\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("授权码无效或已过期"));

        // Client release check and admin endpoints must require Bearer auth via AuthInterceptor.
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .queryParam("platform", "windows")
                        .queryParam("currentVersion", "0.1.0-rc.83"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")));

        mvc.perform(get("/tpcoworkapi/admin/client-releases"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")));

        // Popular skills leaderboard bypasses AuthInterceptor anonymously while personal skill endpoints stay protected.
        mvc.perform(get("/tpcoworkapi/skills/popular"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items").isArray());

        mvc.perform(get("/tpcoworkapi/skills"))
                .andExpect(status().isUnauthorized());

        mvc.perform(get("/tpcoworkapi/skills/some-skill-id"))
                .andExpect(status().isUnauthorized());

        // Web search client config and admin endpoints require Bearer auth; legacy proxy/test endpoints are gone.
        mvc.perform(get("/tpcoworkapi/web-search/config"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", WebSearchController.NO_STORE_CACHE_CONTROL))
                .andExpect(header().string("Pragma", WebSearchController.PRAGMA_NO_CACHE))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mvc.perform(get("/tpcoworkapi/admin/web-search"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", Matchers.containsString("no-store")));

        mvc.perform(post("/tpcoworkapi/web-search")
                        .contentType("application/json")
                        .content("{\"query\":\"hello\"}"))
                .andExpect(status().isNotFound());

        mvc.perform(post("/tpcoworkapi/admin/web-search/test")
                        .contentType("application/json")
                        .content("{\"provider\":\"bocha\"}"))
                .andExpect(status().isNotFound());

        // CORS exposes X-Request-Id so browser clients can correlate failed responses.
        mvc.perform(get("/tpcoworkapi/skills/popular")
                        .header("Origin", "https://hub.example.com"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Expose-Headers", Matchers.containsString("X-Request-Id")));
    }
}
