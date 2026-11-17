package com.tpcoworkhub.service;

import com.tpcoworkhub.controller.PluginsController;
import com.tpcoworkhub.controller.SpaController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PluginCatalogTest {
    private MockMvc mvc;
    private MockRestServiceServer upstream;

    @BeforeEach
    void setUp() {
        PluginCatalogService catalog = new PluginCatalogService("https://catalog.example");
        upstream = MockRestServiceServer.bindTo((RestTemplate) ReflectionTestUtils.getField(catalog, "client")).build();
        mvc = MockMvcBuilders.standaloneSetup(new PluginsController(catalog), new SpaController()).build();
    }

    @Test
    void forwardsEncodedSearchAndPaginationAndCachesRepeatedReads() throws Exception {
        upstream.expect(requestTo("https://catalog.example/api/v1/plugins?page=2&page_size=24&sort=updated&q=%E8%AE%B0%E5%BF%86%20%26%20a%2Bb%3F%23&category=memory"))
                .andExpect(headerDoesNotExist("Authorization"))
                .andRespond(withSuccess("{\"items\":[],\"total\":24,\"page\":2,\"pageSize\":24}", MediaType.APPLICATION_JSON));
        for (int i = 0; i < 2; i++) {
            mvc.perform(get("/tpcoworkapi/plugins").param("q", "记忆 & a+b?#").param("page", "2")
                            .param("sort", "updated").param("category", "memory").header("Authorization", "Bearer private-token"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.page").value(2));
        }
        upstream.verify();
    }

    @Test
    void rejectsInvalidFiltersAndRepositoryPathsBeforeCallingUpstream() throws Exception {
        mvc.perform(get("/tpcoworkapi/plugins").param("page", "0")).andExpect(status().isBadRequest());
        mvc.perform(get("/tpcoworkapi/plugins").param("pageSize", "101")).andExpect(status().isBadRequest());
        mvc.perform(get("/tpcoworkapi/plugins").param("sort", "injected")).andExpect(status().isBadRequest());
        mvc.perform(get("/tpcoworkapi/plugins").param("category", "../../other")).andExpect(status().isBadRequest());
        mvc.perform(get("/tpcoworkapi/plugins/owner./repo")).andExpect(status().isBadRequest());
        upstream.verify();
    }

    @Test
    void servesCategoriesDetailAndUtf8ReadmeWithCorrectContentTypes() throws Exception {
        upstream.expect(requestTo("https://catalog.example/api/v1/plugins/categories"))
                .andRespond(withSuccess("{\"items\":[{\"key\":\"memory\",\"displayName\":\"记忆\"}]}", MediaType.APPLICATION_JSON));
        upstream.expect(requestTo("https://catalog.example/api/v1/plugins/author/plugin"))
                .andRespond(withSuccess("{\"owner\":\"author\",\"name\":\"plugin\"}", MediaType.APPLICATION_JSON));
        upstream.expect(requestTo("https://catalog.example/api/v1/plugins/author/plugin/readme"))
                .andRespond(withSuccess("# 插件说明\n你好", new MediaType("text", "plain", java.nio.charset.StandardCharsets.UTF_8)));
        mvc.perform(get("/tpcoworkapi/plugins/categories")).andExpect(jsonPath("$.items[0].key").value("memory"));
        mvc.perform(get("/tpcoworkapi/plugins/author/plugin")).andExpect(jsonPath("$.name").value("plugin"));
        mvc.perform(get("/tpcoworkapi/plugins/author/plugin/readme")).andExpect(content().contentType("text/plain;charset=UTF-8"))
                .andExpect(content().string("# 插件说明\n你好"));
        upstream.verify();
    }

    @Test
    void preservesNotFoundAndInstallationRejectionAndDoesNotCacheInstallPlans() throws Exception {
        upstream.expect(requestTo("https://catalog.example/api/v1/plugins/author/plugin"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));
        upstream.expect(requestTo("https://catalog.example/api/v1/plugins/author/plugin/install-plan"))
                .andRespond(withSuccess("{\"source\":\"github:author/plugin#commit1\"}", MediaType.APPLICATION_JSON));
        upstream.expect(requestTo("https://catalog.example/api/v1/plugins/author/plugin/install-plan"))
                .andRespond(withStatus(HttpStatus.CONFLICT).body("upstream-private-diagnostics"));
        mvc.perform(get("/tpcoworkapi/plugins/author/plugin")).andExpect(status().isNotFound());
        mvc.perform(get("/tpcoworkapi/plugins/author/plugin/install-plan")).andExpect(status().isOk());
        mvc.perform(get("/tpcoworkapi/plugins/author/plugin/install-plan")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("这个 Plugin 暂时无法安装"));
        upstream.verify();
    }

    @Test
    void returnsRetryableErrorsWithoutLeakingUpstreamBodiesOrCachingFailures() throws Exception {
        upstream.expect(requestTo("https://catalog.example/api/v1/plugins/categories"))
                .andRespond(withServerError().body("private-upstream-error"));
        upstream.expect(requestTo("https://catalog.example/api/v1/plugins/categories"))
                .andRespond(withSuccess("{\"items\":[]}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/tpcoworkapi/plugins/categories")).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value("Plugin 目录暂时无法连接，请稍后重试"));
        mvc.perform(get("/tpcoworkapi/plugins/categories")).andExpect(status().isOk());
        upstream.verify();
    }

    @Test
    void supportsDirectNavigationAndRefreshForBothPluginRoutes() throws Exception {
        mvc.perform(get("/plugins")).andExpect(forwardedUrl("/index.html"));
        mvc.perform(get("/plugins/author/plugin")).andExpect(forwardedUrl("/index.html"));
    }
}
