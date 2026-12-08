package com.tpcoworkhub.config;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.controller.SpaController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WebBasePathTest {
    private AnnotationConfigWebApplicationContext context;
    private MockMvc mvc;

    @Configuration
    @EnableWebMvc
    static class TestConfig {
    }

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(TestConfig.class, WebConfig.class, SpaController.class, AuthInterceptor.class, TokenService.class);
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
}
