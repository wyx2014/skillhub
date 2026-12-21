package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.controller.ClientConfigController;
import com.tpcoworkhub.controller.McpAdminController;
import com.tpcoworkhub.controller.McpClientController;
import com.tpcoworkhub.dto.McpDto.ClientServerView;
import com.tpcoworkhub.dto.McpDto.HubTokenBinding;
import com.tpcoworkhub.dto.McpDto.MyServersResponse;
import com.tpcoworkhub.dto.McpDto.ProbeResult;
import com.tpcoworkhub.dto.McpDto.RoleAdminView;
import com.tpcoworkhub.dto.McpDto.RoleUpsertRequest;
import com.tpcoworkhub.dto.McpDto.ServerAdminView;
import com.tpcoworkhub.dto.McpDto.ServerUpsertRequest;
import com.tpcoworkhub.entity.Users;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.crypto.AEADBadTagException;
import java.sql.ResultSet;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class McpManagementServiceTest {

    private ObjectMapper json;
    private InMemoryMcpRepository repo;
    private McpConnectivityProbe probe;
    private McpManagementService service;
    private TokenService tokens;
    private UsersService usersService;
    private NewApiClientConfigService primaryConfig;
    private FallbackModelService fallbackModel;
    private MockMvc mvc;
    private Users admin;
    private Users alice;
    private Users bob;

    @BeforeEach
    void setUp() {
        json = new ObjectMapper();
        repo = new InMemoryMcpRepository();
        probe = new McpConnectivityProbe(json);
        service = new McpManagementService(repo, probe, json, "mcp-unit-test-secret");

        tokens = new TokenService();
        ReflectionTestUtils.setField(tokens, "secret", "mcp-unit-test-secret");
        ReflectionTestUtils.setField(tokens, "ttlMs", 60_000L);
        ReflectionTestUtils.setField(tokens, "refreshTtlMs", 120_000L);

        admin = user("u-admin", "admin", "admin", "系统管理员", "平台研发部");
        alice = user("u-alice", "alice", "user", "张爱丽", "投研一部");
        bob = user("u-bob", "bob", "user", "李博", "风控合规部");
        repo.addUser(new McpRepository.UserRow("u-admin", "admin", "系统管理员", "平台研发部", "admin"));
        repo.addUser(new McpRepository.UserRow("u-alice", "alice", "张爱丽", "投研一部", "user"));
        repo.addUser(new McpRepository.UserRow("u-bob", "bob", "李博", "风控合规部", "user"));

        usersService = mock(UsersService.class);
        when(usersService.getById("u-admin")).thenReturn(admin);
        when(usersService.getById("u-alice")).thenReturn(alice);
        when(usersService.getById("u-bob")).thenReturn(bob);

        primaryConfig = mock(NewApiClientConfigService.class);
        fallbackModel = mock(FallbackModelService.class);

        AuthInterceptor auth = new AuthInterceptor();
        ReflectionTestUtils.setField(auth, "tokenService", tokens);

        mvc = MockMvcBuilders.standaloneSetup(
                        new McpAdminController(usersService, service),
                        new McpClientController(usersService, service),
                        new ClientConfigController(usersService, primaryConfig, fallbackModel, null, null, service))
                .addInterceptors(auth)
                .build();
    }

    private static Users user(String id, String username, String role, String displayName, String department) {
        Users u = new Users();
        u.setId(id);
        u.setUsername(username);
        u.setRole(role);
        u.setDisplayName(displayName);
        u.setDepartment(department);
        return u;
    }

    private static ServerUpsertRequest serverReq(String name, String displayName, String endpoint, String authMode) {
        ServerUpsertRequest req = new ServerUpsertRequest();
        req.setName(name);
        req.setDisplayName(displayName);
        req.setDescription("desc-" + name);
        req.setProtocolType("streamableHttp");
        req.setEndpoint(endpoint);
        req.setAuthMode(authMode);
        req.setTimeoutSeconds(60);
        req.setEnabled(true);
        return req;
    }

    @Test
    void encryptsSecretsRoundTripAndMasksAdminReadsAndSupportsRetentionSemantics() throws Exception {
        ServerUpsertRequest create = serverReq("juyuan-ds-mcp", "聚源综合数据", "https://juyuan.example.com/mcp", "fixed");
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Api-Key", "super-secret-api-key-123");
        headers.put("X-Old-Header", "old-val-456");
        create.setHeaders(headers);
        create.setQuery(Collections.singletonMap("token", "query-secret-789"));

        ServerAdminView created = service.createServer(create, "admin");
        McpRepository.ServerRow stored = repo.findServerById(created.getId());
        assertNotNull(stored);
        assertNotNull(stored.getEncryptedHeaders());
        assertFalse(stored.getEncryptedHeaders().contains("super-secret-api-key-123"));
        assertFalse(stored.getEncryptedQuery().contains("query-secret-789"));

        Map<String, String> decryptedHeaders = service.decryptSecretMap(stored.getEncryptedHeaders());
        assertEquals("super-secret-api-key-123", decryptedHeaders.get("X-Api-Key"));
        assertEquals("old-val-456", decryptedHeaders.get("X-Old-Header"));
        assertEquals("query-secret-789", service.decryptSecretMap(stored.getEncryptedQuery()).get("token"));

        // Admin GET never exposes secret plaintext or ciphertext.
        String adminBearer = "Bearer " + tokens.issue(admin);
        mvc.perform(get("/tpcoworkapi/admin/mcp/servers").header("Authorization", adminBearer))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].headerKeys[0]").value("X-Api-Key"))
                .andExpect(jsonPath("$.data[0].headerKeys[1]").value("X-Old-Header"))
                .andExpect(jsonPath("$.data[0].queryKeys[0]").value("token"))
                .andExpect(jsonPath("$.data[0].hasSecrets").value(true))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("super-secret-api-key-123"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("query-secret-789"))));

        // Retention update: null keeps X-Api-Key, omitting X-Old-Header deletes it, X-New adds new, omitting query retains query.
        ServerUpsertRequest update = serverReq("juyuan-ds-mcp", "聚源综合数据 V2", "https://juyuan.example.com/mcp", "fixed");
        Map<String, String> nextHeaders = new LinkedHashMap<>();
        nextHeaders.put("X-Api-Key", null);
        nextHeaders.put("X-New", "added-secret-999");
        update.setHeaders(nextHeaders);
        update.setQuery(null);
        ServerAdminView updated = service.updateServer(created.getId(), update, "admin");
        assertEquals(Arrays.asList("X-Api-Key", "X-New"), updated.getHeaderKeys());
        assertEquals(Collections.singletonList("token"), updated.getQueryKeys());

        McpRepository.ServerRow storedAfter = repo.findServerById(created.getId());
        Map<String, String> decryptedAfter = service.decryptSecretMap(storedAfter.getEncryptedHeaders());
        assertEquals("super-secret-api-key-123", decryptedAfter.get("X-Api-Key"));
        assertEquals("added-secret-999", decryptedAfter.get("X-New"));
        assertFalse(decryptedAfter.containsKey("X-Old-Header"));
        assertEquals("query-secret-789", service.decryptSecretMap(storedAfter.getEncryptedQuery()).get("token"));

        // clearHeaders & clearQuery clear everything.
        ServerUpsertRequest clearReq = serverReq("juyuan-ds-mcp", "聚源综合数据 V3", "https://juyuan.example.com/mcp", "none");
        clearReq.setClearHeaders(true);
        clearReq.setClearQuery(true);
        ServerAdminView cleared = service.updateServer(created.getId(), clearReq, "admin");
        assertTrue(cleared.getHeaderKeys().isEmpty());
        assertTrue(cleared.getQueryKeys().isEmpty());
        assertFalse(cleared.isHasSecrets());

        // Attempting to retain a non-existent key fails.
        ServerUpsertRequest badRetain = serverReq("juyuan-ds-mcp", "Bad", "https://juyuan.example.com/mcp", "fixed");
        badRetain.setHeaders(Collections.<String, String>singletonMap("Missing-Key", null));
        assertThrows(IllegalArgumentException.class, () -> service.updateServer(created.getId(), badRetain, "admin"));
    }

    @Test
    void enforcesStrictValidationForNameEndpointHeadersBindingsAndTimeouts() {
        // 32-char name accepted, 33-char / uppercase / leading dash rejected.
        String maxName = "a1234567890123456789012345678901";
        assertEquals(32, maxName.length());
        ServerAdminView created = service.createServer(
                serverReq(maxName, "Max Name", "http://192.168.1.20:8080/mcp", "none"), "admin");
        assertEquals(maxName, created.getName());

        for (String badName : new String[]{"", "a" + maxName, "UpperCase", "-dash", "bad.name", "bad name"}) {
            assertThrows(IllegalArgumentException.class, () ->
                    service.createServer(serverReq(badName, "Name", "https://mcp.example.com/mcp", "none"), "admin"),
                    "Expected rejection for name: " + badName);
        }
        // Immutable name on update
        assertThrows(IllegalArgumentException.class, () ->
                service.updateServer(created.getId(), serverReq("different-name", "Name", "https://mcp.example.com/mcp", "none"), "admin"));

        // Endpoint validation: rejects query, fragment, userinfo, metadata/link-local/0.0.0.0/8, obfuscated numeric IP.
        for (String badEndpoint : new String[]{
                "https://mcp.example.com/mcp?token=1",
                "https://mcp.example.com/mcp#frag",
                "https://user:pass@mcp.example.com/mcp",
                "ftp://mcp.example.com/mcp",
                "http://169.254.169.254/latest/meta-data",
                "http://169.254.1.2/mcp",
                "http://0.0.0.0:8080/mcp",
                "http://0.1.2.3/mcp",
                "http://[::ffff:169.254.169.254]/mcp",
                "http://[fe80::1]/mcp",
                "http://[::]/mcp",
                "http://2852039166/mcp",
                "http://0xa9fea9fe/mcp",
                "http://0251.0376.0251.0376/mcp",
                "http://metadata.google.internal/computeMetadata/v1"
        }) {
            assertThrows(IllegalArgumentException.class, () ->
                    service.createServer(serverReq("ep-test", "EP", badEndpoint, "none"), "admin"),
                    "Expected rejection for endpoint: " + badEndpoint);
        }

        // Permits normal intranet RFC1918, loopback, and DNS endpoints.
        assertDoesNotThrow(() -> McpManagementService.validateEndpoint("http://10.10.1.5:9000/mcp"));
        assertDoesNotThrow(() -> McpManagementService.validateEndpoint("http://172.16.0.9/mcp"));
        assertDoesNotThrow(() -> McpManagementService.validateEndpoint("http://127.0.0.1:18080/mcp"));
        assertDoesNotThrow(() -> McpManagementService.validateEndpoint("https://mcp.internal.company/v1/mcp"));

        // Forbidden hop-by-hop / reserved headers rejected.
        for (String badHeader : new String[]{
                "Host", "Content-Length", "Transfer-Encoding", "Connection", "Cookie",
                "Proxy-Authorization", "X-Forwarded-For", "Mcp-Session-Id", "MCP-Protocol-Version"
        }) {
            ServerUpsertRequest req = serverReq("hdr-test", "HDR", "https://mcp.example.com/mcp", "fixed");
            req.setHeaders(Collections.singletonMap(badHeader, "val"));
            assertThrows(IllegalArgumentException.class, () -> service.createServer(req, "admin"),
                    "Expected rejection for header: " + badHeader);
        }

        // hub-token bindings: defaults when null, rejects empty list, rejects invalid target/format.
        ServerUpsertRequest defaultHub = serverReq("hub-default", "Hub Default", "https://mcp.example.com/mcp", "hub-token");
        defaultHub.setHubTokenBindings(null);
        ServerAdminView hubCreated = service.createServer(defaultHub, "admin");
        assertEquals(1, hubCreated.getHubTokenBindings().size());
        assertEquals("Authorization", hubCreated.getHubTokenBindings().get(0).getKey());
        assertEquals("bearer", hubCreated.getHubTokenBindings().get(0).getFormat());

        ServerUpsertRequest emptyHub = serverReq("hub-empty", "Hub Empty", "https://mcp.example.com/mcp", "hub-token");
        emptyHub.setHubTokenBindings(Collections.<HubTokenBinding>emptyList());
        assertThrows(IllegalArgumentException.class, () -> service.createServer(emptyHub, "admin"));

        // Timeout bounds
        ServerUpsertRequest lowTimeout = serverReq("t-low", "T", "https://mcp.example.com/mcp", "none");
        lowTimeout.setTimeoutSeconds(4);
        assertThrows(IllegalArgumentException.class, () -> service.createServer(lowTimeout, "admin"));
        ServerUpsertRequest highTimeout = serverReq("t-high", "T", "https://mcp.example.com/mcp", "none");
        highTimeout.setTimeoutSeconds(601);
        assertThrows(IllegalArgumentException.class, () -> service.createServer(highTimeout, "admin"));
    }

    @Test
    void enforcesAlwaysManagedRoleResolutionAdminBypassIsolationAndUserSearch() throws Exception {
        ServerUpsertRequest fixedReq = serverReq("juyuan-mcp", "聚源数据", "https://juyuan.example.com/mcp", "fixed");
        fixedReq.setHeaders(Collections.singletonMap("X-Api-Key", "jy-secret-key"));
        ServerAdminView s1 = service.createServer(fixedReq, "admin");

        ServerUpsertRequest hubReq = serverReq("oa-mcp", "企业 OA", "https://oa.example.com/mcp", "hub-token");
        hubReq.setHeaders(Collections.singletonMap("X-Tenant", "tpasset"));
        hubReq.setHubTokenBindings(Collections.singletonList(new HubTokenBinding("header", "X-Hub-Token", "raw")));
        ServerAdminView s2 = service.createServer(hubReq, "admin");

        ServerUpsertRequest disabledReq = serverReq("disabled-mcp", "已停用服务", "https://disabled.example.com/mcp", "none");
        disabledReq.setEnabled(false);
        ServerAdminView s3 = service.createServer(disabledReq, "admin");

        RoleUpsertRequest roleReq = new RoleUpsertRequest();
        roleReq.setName("research-team");
        roleReq.setDisplayName("投研组");
        roleReq.setEnabled(true);
        RoleAdminView researchRole = service.createRole(roleReq, "admin");
        service.replaceRoleServers(researchRole.getId(), Arrays.asList(s1.getId(), s2.getId(), s3.getId()), "admin");
        service.replaceRoleUsers(researchRole.getId(), Arrays.asList("alice", "preprovisioned-emp"), "admin");

        RoleUpsertRequest disabledRoleReq = new RoleUpsertRequest();
        disabledRoleReq.setName("disabled-role");
        disabledRoleReq.setDisplayName("停用角色");
        disabledRoleReq.setEnabled(false);
        RoleAdminView disabledRole = service.createRole(disabledRoleReq, "admin");
        service.replaceRoleServers(disabledRole.getId(), Collections.singletonList(s1.getId()), "admin");
        service.replaceRoleUsers(disabledRole.getId(), Collections.singletonList("bob"), "admin");

        String adminToken = tokens.issue(admin);
        String aliceToken = tokens.issue(alice);
        String bobToken = tokens.issue(bob);

        // GET /settings returns counts & revision without managedEnabled; PUT /settings is removed (405).
        mvc.perform(get("/tpcoworkapi/admin/mcp/settings").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.managedEnabled").doesNotExist())
                .andExpect(jsonPath("$.data.revision").isNotEmpty())
                .andExpect(jsonPath("$.data.serverCount").value(3))
                .andExpect(jsonPath("$.data.enabledServerCount").value(2))
                .andExpect(jsonPath("$.data.roleCount").value(2));

        mvc.perform(put("/tpcoworkapi/admin/mcp/settings")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"managedEnabled\":true}"))
                .andExpect(status().isMethodNotAllowed());

        // Admin always receives managed=true and ALL enabled servers (s1 & s2), excluding disabled s3.
        mvc.perform(get("/tpcoworkapi/mcp/my-servers").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.managed").value(true))
                .andExpect(jsonPath("$.data.servers.length()").value(2))
                .andExpect(jsonPath("$.data.servers[0].name").value("juyuan-mcp"))
                .andExpect(jsonPath("$.data.servers[0].headers['X-Api-Key']").value("jy-secret-key"))
                .andExpect(jsonPath("$.data.servers[0].roles.length()").value(1))
                .andExpect(jsonPath("$.data.servers[0].roles[0]").value("research-team"))
                .andExpect(jsonPath("$.data.servers[1].name").value("oa-mcp"))
                .andExpect(jsonPath("$.data.servers[1].headers['X-Tenant']").value("tpasset"))
                .andExpect(jsonPath("$.data.servers[1].hubTokenBindings[0].key").value("X-Hub-Token"))
                .andExpect(jsonPath("$.data.servers[1].roles.length()").value(1))
                .andExpect(jsonPath("$.data.servers[1].roles[0]").value("research-team"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(adminToken))));

        // Alice receives enabled servers from her enabled role (s1, s2), excluding disabled s3, and never receives her own token embedded.
        mvc.perform(get("/tpcoworkapi/mcp/my-servers").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.managed").value(true))
                .andExpect(jsonPath("$.data.servers.length()").value(2))
                .andExpect(jsonPath("$.data.servers[0].roles[0]").value("research-team"))
                .andExpect(jsonPath("$.data.servers[1].roles[0]").value("research-team"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(aliceToken))));

        // Bob only belongs to a disabled role -> receives 0 servers.
        mvc.perform(get("/tpcoworkapi/mcp/my-servers").header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.managed").value(true))
                .andExpect(jsonPath("$.data.servers.length()").value(0));

        // Normal user cannot call admin endpoints (403); demoted admin is immediately rejected by DB re-check.
        mvc.perform(get("/tpcoworkapi/admin/mcp/settings").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isForbidden());
        admin.setRole("user");
        mvc.perform(get("/tpcoworkapi/admin/mcp/settings").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isForbidden());
        admin.setRole("admin");

        // User directory search by displayName / department never leaks password_hash.
        mvc.perform(get("/tpcoworkapi/admin/mcp/users").param("q", "投研")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].username").value("alice"))
                .andExpect(jsonPath("$.data[0].department").value("投研一部"))
                .andExpect(jsonPath("$.data[0].mcpRoleIds[0]").value(researchRole.getId()))
                .andExpect(jsonPath("$.data[0].passwordHash").doesNotExist());
    }

    @Test
    void supportsServerSidePaginationBeyond100UsersSearchFilteringBatchMutationsAndRbac() throws Exception {
        // Seed 320 additional users (total 323 including admin, alice, bob).
        String[] departments = new String[]{"投研一部", "量化研究部", "风控合规部", "信息技术部", "资产配置部"};
        List<String> seededIds = new ArrayList<>();
        for (int i = 1; i <= 320; i++) {
            String num = String.format(Locale.ROOT, "%03d", i);
            String id = "u-emp-" + num;
            String username = "emp" + num;
            String displayName = "测试员工" + num;
            String dept = departments[(i - 1) % departments.length];
            repo.addUser(new McpRepository.UserRow(id, username, displayName, dept, "user"));
            seededIds.add(id);
        }

        RoleUpsertRequest roleReq = new RoleUpsertRequest();
        roleReq.setName("large-research-role");
        roleReq.setDisplayName("大规模投研角色");
        roleReq.setEnabled(true);
        RoleAdminView role = service.createRole(roleReq, "admin");

        String adminBearer = "Bearer " + tokens.issue(admin);
        String aliceBearer = "Bearer " + tokens.issue(alice);

        // Batch add 135 users (> 100) in one request.
        List<String> initial135 = new ArrayList<>(seededIds.subList(0, 135));
        String batch135Body = json.writeValueAsString(Collections.singletonMap("userIds", initial135));
        mvc.perform(post("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members/batch-add")
                        .header("Authorization", adminBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(batch135Body))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.addedCount").value(135))
                .andExpect(jsonPath("$.data.skippedCount").value(0))
                .andExpect(jsonPath("$.data.memberCount").value(135))
                .andExpect(jsonPath("$.data.userCount").value(135));

        // Role list reflects exact SQL COUNT(*) = 135 (not capped at 100).
        mvc.perform(get("/tpcoworkapi/admin/mcp/roles").header("Authorization", adminBearer))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data[0].memberCount").value(135))
                .andExpect(jsonPath("$.data[0].userCount").value(135));

        // Page through ALL unassigned candidates (323 - 135 = 188) at pageSize=20 -> 10 pages, zero duplicates/gaps.
        Set<String> seenUnassigned = new LinkedHashSet<>();
        int expectedUnassigned = 323 - 135;
        int expectedUnassignedPages = (expectedUnassigned + 19) / 20;
        for (int p = 1; p <= expectedUnassignedPages; p++) {
            String resp = mvc.perform(get("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/candidates")
                            .param("membership", "unassigned")
                            .param("page", String.valueOf(p))
                            .param("pageSize", "20")
                            .header("Authorization", adminBearer))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.data.total").value(expectedUnassigned))
                    .andExpect(jsonPath("$.data.totalPages").value(expectedUnassignedPages))
                    .andExpect(jsonPath("$.data.page").value(p))
                    .andExpect(jsonPath("$.data.pageSize").value(20))
                    .andExpect(jsonPath("$.data.memberCount").value(135))
                    .andReturn().getResponse().getContentAsString();
            JsonNode items = json.readTree(resp).path("data").path("items");
            assertTrue(items.size() > 0 && items.size() <= 20);
            for (JsonNode item : items) {
                assertFalse(item.path("assigned").asBoolean());
                assertTrue(seenUnassigned.add(item.path("username").asText()),
                        "Duplicate username across pages: " + item.path("username").asText());
            }
        }
        assertEquals(expectedUnassigned, seenUnassigned.size());
        assertTrue(seenUnassigned.contains("emp320"));
        assertFalse(seenUnassigned.contains("emp001"));

        // Page through ALL assigned members (135 > 100) at pageSize=20 -> 7 pages, zero duplicates/gaps.
        Set<String> seenAssigned = new LinkedHashSet<>();
        for (int p = 1; p <= 7; p++) {
            String resp = mvc.perform(get("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members")
                            .param("page", String.valueOf(p))
                            .param("pageSize", "20")
                            .header("Authorization", adminBearer))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.total").value(135))
                    .andExpect(jsonPath("$.data.totalPages").value(7))
                    .andExpect(jsonPath("$.data.memberCount").value(135))
                    .andReturn().getResponse().getContentAsString();
            JsonNode items = json.readTree(resp).path("data").path("items");
            for (JsonNode item : items) {
                assertTrue(item.path("assigned").asBoolean());
                assertTrue(item.path("assignedAt").asLong() > 0);
                assertTrue(seenAssigned.add(item.path("username").asText()));
            }
        }
        assertEquals(135, seenAssigned.size());
        assertTrue(seenAssigned.contains("emp001"));
        assertTrue(seenAssigned.contains("emp135"));

        // membership=all returns all 323 users with accurate assigned boolean flags (supports filter alias too).
        mvc.perform(get("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/candidates")
                        .param("filter", "all")
                        .param("page", "1")
                        .param("pageSize", "50")
                        .header("Authorization", adminBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membership").value("all"))
                .andExpect(jsonPath("$.data.total").value(323))
                .andExpect(jsonPath("$.data.totalPages").value(7))
                .andExpect(jsonPath("$.data.items.length()").value(50));

        // Keyword search on unassigned candidates and assigned members (matches username, displayName, department).
        mvc.perform(get("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/candidates")
                        .param("q", "测试员工250")
                        .param("membership", "unassigned")
                        .header("Authorization", adminBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].username").value("emp250"))
                .andExpect(jsonPath("$.data.items[0].assigned").value(false))
                .andExpect(jsonPath("$.data.items[0].passwordHash").doesNotExist());

        mvc.perform(get("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members")
                        .param("q", "emp120")
                        .header("Authorization", adminBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].username").value("emp120"))
                .andExpect(jsonPath("$.data.items[0].assigned").value(true));

        // Batch add idempotency: mix of 30 already-assigned + 120 new -> addedCount=120, skippedCount=30, memberCount=255.
        String revBeforeAdd = service.getSettings().getRevision();
        List<String> mixedBatch = new ArrayList<>();
        mixedBatch.addAll(seededIds.subList(105, 255)); // 105..134 (30 already in) + 135..254 (120 new)
        mvc.perform(post("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members/batch-add")
                        .header("Authorization", adminBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Collections.singletonMap("userIds", mixedBatch))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.addedCount").value(120))
                .andExpect(jsonPath("$.data.skippedCount").value(30))
                .andExpect(jsonPath("$.data.memberCount").value(255));
        String revAfterAdd = service.getSettings().getRevision();
        assertNotEquals(revBeforeAdd, revAfterAdd);

        // Re-running exact same batch-add is fully idempotent and does not bump revision.
        mvc.perform(post("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members/batch-add")
                        .header("Authorization", adminBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Collections.singletonMap("userIds", mixedBatch))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.addedCount").value(0))
                .andExpect(jsonPath("$.data.skippedCount").value(150))
                .andExpect(jsonPath("$.data.memberCount").value(255));
        assertEquals(revAfterAdd, service.getSettings().getRevision());

        // Batch add rejects non-existent userId with 400.
        mvc.perform(post("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members/batch-add")
                        .header("Authorization", adminBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userIds\":[\"u-emp-300\",\"u-does-not-exist\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        // Batch remove 25 ids (20 assigned + 5 unassigned) -> removedCount=20, skippedCount=5, memberCount=235.
        List<String> removeBatch = new ArrayList<>();
        removeBatch.addAll(seededIds.subList(235, 260)); // 235..254 (20 assigned) + 255..259 (5 unassigned)
        mvc.perform(post("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members/batch-remove")
                        .header("Authorization", adminBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Collections.singletonMap("userIds", removeBatch))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.removedCount").value(20))
                .andExpect(jsonPath("$.data.skippedCount").value(5))
                .andExpect(jsonPath("$.data.memberCount").value(235));

        // Single delete endpoint removes 1 user -> memberCount=234.
        mvc.perform(delete("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members/u-emp-001")
                        .header("Authorization", adminBearer))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.removedCount").value(1))
                .andExpect(jsonPath("$.data.memberCount").value(234));

        // Pre-provisioned username (not in users table) is visible and removable in members page.
        mvc.perform(post("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members/batch-add")
                        .header("Authorization", adminBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"usernames\":[\"future-hire-01\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.addedCount").value(1))
                .andExpect(jsonPath("$.data.memberCount").value(235));

        mvc.perform(get("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members")
                        .param("q", "future-hire-01")
                        .header("Authorization", adminBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].username").value("future-hire-01"))
                .andExpect(jsonPath("$.data.items[0].id").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.items[0].assigned").value(true));

        mvc.perform(post("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members/batch-remove")
                        .header("Authorization", adminBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"usernames\":[\"future-hire-01\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.removedCount").value(1))
                .andExpect(jsonPath("$.data.memberCount").value(234));

        // Validation errors & 404 for unknown role.
        mvc.perform(get("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/candidates")
                        .param("membership", "invalid-mode")
                        .header("Authorization", adminBearer))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/tpcoworkapi/admin/mcp/roles/missing-role/candidates")
                        .header("Authorization", adminBearer))
                .andExpect(status().isNotFound());

        // Non-admin user receives 403 across all paginated/batch endpoints.
        mvc.perform(get("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/candidates")
                        .header("Authorization", aliceBearer))
                .andExpect(status().isForbidden());
        mvc.perform(get("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members")
                        .header("Authorization", aliceBearer))
                .andExpect(status().isForbidden());
        mvc.perform(post("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members/batch-add")
                        .header("Authorization", aliceBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userIds\":[\"u-alice\"]}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members/batch-remove")
                        .header("Authorization", aliceBearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userIds\":[\"u-alice\"]}"))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/tpcoworkapi/admin/mcp/roles/" + role.getId() + "/members/u-emp-002")
                        .header("Authorization", aliceBearer))
                .andExpect(status().isForbidden());
    }

    @Test
    void clientConfigCarriesMcpManagedAndRevisionInNormalAndFallbackModes() throws Exception {
        service.createServer(serverReq("rev-check", "Rev Check", "https://mcp.example.com/mcp", "none"), "admin");
        String expectedRev = service.getSettings().getRevision();
        String aliceToken = tokens.issue(alice);

        // Normal mode
        ClientModelConfiguration normal = new ClientModelConfiguration();
        normal.setUserId("u-alice");
        normal.setBaseURL("https://new-api.example/v1");
        normal.setQuotaStatus("active");
        when(fallbackModel.configuration(alice)).thenReturn(null);
        when(primaryConfig.configuration(alice)).thenReturn(normal);

        mvc.perform(get("/tpcoworkapi/client-config").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.baseURL").value("https://new-api.example/v1"))
                .andExpect(jsonPath("$.mcpManaged").value(true))
                .andExpect(jsonPath("$.mcpRevision").value(expectedRev));

        // Fallback mode
        ClientModelConfiguration backup = new ClientModelConfiguration();
        backup.setUserId("u-alice");
        backup.setBaseURL("https://backup.example/v1");
        backup.setFallbackRevision("fb-rev-1");
        backup.setQuotaStatus("active");
        when(fallbackModel.configuration(alice)).thenReturn(backup);

        mvc.perform(get("/tpcoworkapi/client-config").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.baseURL").value("https://backup.example/v1"))
                .andExpect(jsonPath("$.fallbackRevision").value("fb-rev-1"))
                .andExpect(jsonPath("$.mcpManaged").value(true))
                .andExpect(jsonPath("$.mcpRevision").value(expectedRev));
    }

    @Test
    void probesLocalHttpMcpServerOverJsonAndSseAndRedactsSecretsOnErrors() throws Exception {
        final AtomicReference<String> receivedApiKey = new AtomicReference<>();
        final AtomicReference<String> receivedQueryToken = new AtomicReference<>();
        final AtomicReference<String> receivedHubHeader = new AtomicReference<>();
        final AtomicReference<String> receivedSessionOnList = new AtomicReference<>();

        HttpServer httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            httpServer.createContext("/mcp-json", new HttpHandler() {
                @Override
                public void handle(HttpExchange exchange) throws IOException {
                    receivedApiKey.set(exchange.getRequestHeaders().getFirst("X-Api-Key"));
                    receivedQueryToken.set(exchange.getRequestURI().getQuery());
                    JsonNode body = json.readTree(readAll(exchange.getRequestBody()));
                    String method = body.path("method").asText("");
                    if ("initialize".equals(method)) {
                        exchange.getResponseHeaders().add("Content-Type", "application/json");
                        exchange.getResponseHeaders().add("Mcp-Session-Id", "sess-json-42");
                        writeResponse(exchange, 200,
                                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{}}}");
                    } else if ("notifications/initialized".equals(method)) {
                        exchange.sendResponseHeaders(202, -1);
                        exchange.close();
                    } else if ("tools/list".equals(method)) {
                        receivedSessionOnList.set(exchange.getRequestHeaders().getFirst("Mcp-Session-Id"));
                        exchange.getResponseHeaders().add("Content-Type", "application/json");
                        writeResponse(exchange, 200,
                                "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":["
                                        + "{\"name\":\"query_stock\",\"description\":\"查询股票行情\"},"
                                        + "{\"name\":\"query_report\",\"description\":\"查询研报\"}"
                                        + "]}}");
                    }
                }
            });

            httpServer.createContext("/mcp-sse", new HttpHandler() {
                @Override
                public void handle(HttpExchange exchange) throws IOException {
                    receivedHubHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
                    JsonNode body = json.readTree(readAll(exchange.getRequestBody()));
                    String method = body.path("method").asText("");
                    if ("initialize".equals(method)) {
                        exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
                        exchange.getResponseHeaders().add("Mcp-Session-Id", "sess-sse-99");
                        writeResponse(exchange, 200,
                                "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\"}}\n\n");
                    } else if ("notifications/initialized".equals(method)) {
                        exchange.sendResponseHeaders(202, -1);
                        exchange.close();
                    } else if ("tools/list".equals(method)) {
                        exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
                        writeResponse(exchange, 200,
                                ": keep-alive\n\nevent: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"oa_todo\",\"description\":\"获取待办\"}]}}\n\n");
                    }
                }
            });

            httpServer.createContext("/mcp-error", new HttpHandler() {
                @Override
                public void handle(HttpExchange exchange) throws IOException {
                    String leakedKey = exchange.getRequestHeaders().getFirst("X-Api-Key");
                    exchange.getResponseHeaders().add("Content-Type", "text/plain");
                    writeResponse(exchange, 401, "Invalid credential: " + leakedKey);
                }
            });

            httpServer.createContext("/mcp-redirect", new HttpHandler() {
                @Override
                public void handle(HttpExchange exchange) throws IOException {
                    exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + httpServer.getAddress().getPort() + "/mcp-json");
                    exchange.sendResponseHeaders(302, -1);
                    exchange.close();
                }
            });

            httpServer.start();
            int port = httpServer.getAddress().getPort();

            // 1. Fixed auth over JSON response
            ServerUpsertRequest jsonSrv = serverReq("local-json", "Local JSON", "http://127.0.0.1:" + port + "/mcp-json", "fixed");
            jsonSrv.setHeaders(Collections.singletonMap("X-Api-Key", "probe-secret-key"));
            jsonSrv.setQuery(Collections.singletonMap("api_token", "probe-query-secret"));
            ServerAdminView sJson = service.createServer(jsonSrv, "admin");

            ProbeResult jsonRes = service.testServer(sJson.getId(), null);
            assertTrue(jsonRes.isOk());
            assertEquals("2025-03-26", jsonRes.getProtocolVersion());
            assertEquals(2, jsonRes.getToolCount());
            assertEquals("query_stock", jsonRes.getTools().get(0).getName());
            assertEquals("probe-secret-key", receivedApiKey.get());
            assertEquals("api_token=probe-query-secret", receivedQueryToken.get());
            assertEquals("sess-json-42", receivedSessionOnList.get());

            // 2. hub-token auth over SSE response via MockMvc controller (injects caller's Bearer token)
            ServerUpsertRequest sseSrv = serverReq("local-sse", "Local SSE", "http://127.0.0.1:" + port + "/mcp-sse", "hub-token");
            ServerAdminView sSse = service.createServer(sseSrv, "admin");
            String adminToken = tokens.issue(admin);
            mvc.perform(post("/tpcoworkapi/admin/mcp/servers/" + sSse.getId() + "/test")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.ok").value(true))
                    .andExpect(jsonPath("$.data.toolCount").value(1))
                    .andExpect(jsonPath("$.data.tools[0].name").value("oa_todo"));
            assertEquals("Bearer " + adminToken, receivedHubHeader.get());

            // 3. Error redaction: echoed secret must be replaced with [REDACTED]
            ServerUpsertRequest errSrv = serverReq("local-err", "Local Err", "http://127.0.0.1:" + port + "/mcp-error", "fixed");
            errSrv.setHeaders(Collections.singletonMap("X-Api-Key", "super-secret-leaked-value"));
            ServerAdminView sErr = service.createServer(errSrv, "admin");
            ProbeResult errRes = service.testServer(sErr.getId(), null);
            assertFalse(errRes.isOk());
            assertEquals("initialize", errRes.getStage());
            assertNotNull(errRes.getError());
            assertFalse(errRes.getError().contains("super-secret-leaked-value"));
            assertTrue(errRes.getError().contains("[REDACTED]"));

            // 4. Redirect rejected without following
            ServerUpsertRequest redirSrv = serverReq("local-redir", "Local Redirect", "http://127.0.0.1:" + port + "/mcp-redirect", "none");
            ServerAdminView sRedir = service.createServer(redirSrv, "admin");
            ProbeResult redirRes = service.testServer(sRedir.getId(), null);
            assertFalse(redirRes.isOk());
            assertTrue(redirRes.getError().contains("302"));
        } finally {
            httpServer.stop(0);
        }
    }

    @Test
    void isolatesCorruptedSecretServerInMyServersAndReturnsConfigFailureOnTest() throws Exception {
        McpManagementService legacyService = new McpManagementService(repo, probe, json, "old-rotated-secret");

        ServerUpsertRequest goodReq = serverReq("good-mcp", "正常服务", "https://good.example.com/mcp", "fixed");
        goodReq.setHeaders(Collections.singletonMap("X-Api-Key", "good-secret"));
        ServerAdminView good = service.createServer(goodReq, "admin");

        ServerUpsertRequest badReq = serverReq("bad-mcp", "密钥错配服务", "https://bad.example.com/mcp", "fixed");
        badReq.setHeaders(Collections.singletonMap("Authorization", "Bearer stale-secret"));
        badReq.setQuery(Collections.singletonMap("token", "stale-query"));
        ServerAdminView bad = legacyService.createServer(badReq, "admin");

        McpRepository.ServerRow badRow = repo.findServerById(bad.getId());
        IllegalStateException decryptErr = assertThrows(IllegalStateException.class,
                () -> service.decryptSecretMap(badRow.getEncryptedHeaders()));
        assertTrue(decryptErr.getCause() instanceof AEADBadTagException);

        RoleUpsertRequest roleReq = new RoleUpsertRequest();
        roleReq.setName("mixed-role");
        roleReq.setDisplayName("混合角色");
        roleReq.setEnabled(true);
        RoleAdminView role = service.createRole(roleReq, "admin");
        service.replaceRoleServers(role.getId(), Arrays.asList(good.getId(), bad.getId()), "admin");
        service.replaceRoleUsers(role.getId(), Collections.singletonList("alice"), "admin");

        MyServersResponse adminResp = service.myServers(admin);
        assertEquals(1, adminResp.getServers().size());
        assertEquals("good-mcp", adminResp.getServers().get(0).getName());
        assertEquals("good-secret", adminResp.getServers().get(0).getHeaders().get("X-Api-Key"));

        String aliceToken = tokens.issue(alice);
        mvc.perform(get("/tpcoworkapi/mcp/my-servers").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.servers.length()").value(1))
                .andExpect(jsonPath("$.data.servers[0].name").value("good-mcp"));

        ProbeResult probeRes = service.testServer(bad.getId(), null);
        assertFalse(probeRes.isOk());
        assertEquals("config", probeRes.getStage());
        assertEquals(0L, probeRes.getDurationMs());
        assertTrue(probeRes.getError().contains("无法使用当前密钥解密"));

        String adminToken = tokens.issue(admin);
        mvc.perform(post("/tpcoworkapi/admin/mcp/servers/" + bad.getId() + "/test")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.ok").value(false))
                .andExpect(jsonPath("$.data.stage").value("config"));
    }

    @Test
    void allowsDisablingClearingAndReencryptingCorruptedSecretServerOnUpdate() throws Exception {
        McpManagementService legacyService = new McpManagementService(repo, probe, json, "old-rotated-secret");

        ServerUpsertRequest badReq = serverReq("corrupted-mcp", "损坏密文服务", "https://bad.example.com/mcp", "fixed");
        badReq.setHeaders(Collections.singletonMap("Authorization", "Bearer stale-secret"));
        badReq.setQuery(Collections.singletonMap("token", "stale-query"));
        ServerAdminView bad = legacyService.createServer(badReq, "admin");
        McpRepository.ServerRow before = repo.findServerById(bad.getId());

        // 1. Disable-only update (headers=null, query=null) preserves original ciphertext and succeeds.
        ServerUpsertRequest disableReq = serverReq("corrupted-mcp", "损坏密文服务", "https://bad.example.com/mcp", "fixed");
        disableReq.setEnabled(false);
        ServerAdminView disabled = service.updateServer(bad.getId(), disableReq, "admin");
        assertFalse(disabled.isEnabled());
        assertEquals(Collections.singletonList("Authorization"), disabled.getHeaderKeys());
        assertEquals(Collections.singletonList("token"), disabled.getQueryKeys());
        McpRepository.ServerRow afterDisable = repo.findServerById(bad.getId());
        assertEquals(before.getEncryptedHeaders(), afterDisable.getEncryptedHeaders());
        assertEquals(before.getHeaderKeysJson(), afterDisable.getHeaderKeysJson());
        assertEquals(before.getEncryptedQuery(), afterDisable.getEncryptedQuery());
        assertEquals(before.getQueryKeysJson(), afterDisable.getQueryKeysJson());

        // 2. Attempting to retain unreadable header/query via null or blank value throws 400 IllegalArgumentException.
        ServerUpsertRequest retainHeaderReq = serverReq("corrupted-mcp", "损坏密文服务", "https://bad.example.com/mcp", "fixed");
        retainHeaderReq.setHeaders(Collections.<String, String>singletonMap("Authorization", null));
        IllegalArgumentException headerEx = assertThrows(IllegalArgumentException.class,
                () -> service.updateServer(bad.getId(), retainHeaderReq, "admin"));
        assertTrue(headerEx.getMessage().contains("原有请求头"));

        ServerUpsertRequest blankHeaderReq = serverReq("corrupted-mcp", "损坏密文服务", "https://bad.example.com/mcp", "fixed");
        blankHeaderReq.setHeaders(Collections.singletonMap("Authorization", "   "));
        assertThrows(IllegalArgumentException.class, () -> service.updateServer(bad.getId(), blankHeaderReq, "admin"));

        ServerUpsertRequest retainQueryReq = serverReq("corrupted-mcp", "损坏密文服务", "https://bad.example.com/mcp", "fixed");
        retainQueryReq.setQuery(Collections.<String, String>singletonMap("token", null));
        IllegalArgumentException queryEx = assertThrows(IllegalArgumentException.class,
                () -> service.updateServer(bad.getId(), retainQueryReq, "admin"));
        assertTrue(queryEx.getMessage().contains("原有查询参数"));

        String adminToken = tokens.issue(admin);
        mvc.perform(put("/tpcoworkapi/admin/mcp/servers/" + bad.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"损坏密文服务\",\"endpoint\":\"https://bad.example.com/mcp\",\"authMode\":\"fixed\",\"headers\":{\"Authorization\":null}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        // 3. Supplying complete new values re-encrypts with current key and restores myServers() delivery.
        ServerUpsertRequest repairReq = serverReq("corrupted-mcp", "已修复服务", "https://bad.example.com/mcp", "fixed");
        repairReq.setEnabled(true);
        repairReq.setHeaders(Collections.singletonMap("Authorization", "Bearer fresh-secret"));
        repairReq.setQuery(Collections.singletonMap("token", "fresh-query"));
        service.updateServer(bad.getId(), repairReq, "admin");

        MyServersResponse repairedResp = service.myServers(admin);
        assertEquals(1, repairedResp.getServers().size());
        assertEquals("corrupted-mcp", repairedResp.getServers().get(0).getName());
        assertEquals("Bearer fresh-secret", repairedResp.getServers().get(0).getHeaders().get("Authorization"));
        assertEquals("fresh-query", repairedResp.getServers().get(0).getQuery().get("token"));

        // 4. Explicit clearHeaders=true clears unreadable headers without decrypting, preserving untouched fields.
        ServerUpsertRequest bad2Req = serverReq("clearable-mcp", "可清空服务", "https://clearable.example.com/mcp", "fixed");
        bad2Req.setHeaders(Collections.singletonMap("Authorization", "Bearer stale-2"));
        bad2Req.setQuery(Collections.singletonMap("sig", "stale-sig"));
        ServerAdminView bad2 = legacyService.createServer(bad2Req, "admin");

        ServerUpsertRequest clearHeadersReq = serverReq("clearable-mcp", "可清空服务", "https://clearable.example.com/mcp", "fixed");
        clearHeadersReq.setClearHeaders(true);
        ServerAdminView afterClearHeaders = service.updateServer(bad2.getId(), clearHeadersReq, "admin");
        assertTrue(afterClearHeaders.getHeaderKeys().isEmpty());
        assertEquals(Collections.singletonList("sig"), afterClearHeaders.getQueryKeys());
        assertNull(repo.findServerById(bad2.getId()).getEncryptedHeaders());

        ServerUpsertRequest clearQueryReq = serverReq("clearable-mcp", "可清空服务", "https://clearable.example.com/mcp", "none");
        clearQueryReq.setClearQuery(true);
        ServerAdminView afterClearQuery = service.updateServer(bad2.getId(), clearQueryReq, "admin");
        assertTrue(afterClearQuery.getQueryKeys().isEmpty());
        assertFalse(afterClearQuery.isHasSecrets());
        assertEquals(2, service.myServers(admin).getServers().size());
    }

    @Test
    void deliversSortedDeduplicatedRoleSlugsPerServerForRegularAndAdminUsers() throws Exception {
        // Servers:
        // - shared-mcp: linked to finance_suite (enabled), all_staff (enabled), disabled_suite (disabled)
        // - finance-only-mcp: linked to finance_suite (enabled) only
        // - orphan-mcp: enabled, not linked to any enabled role (linked only to disabled_suite)
        // - unbound-mcp: enabled, not linked to any role at all
        // - disabled-mcp: disabled, linked to finance_suite
        ServerAdminView shared = service.createServer(
                serverReq("shared-mcp", "共享服务", "https://shared.example.com/mcp", "none"), "admin");
        ServerAdminView financeOnly = service.createServer(
                serverReq("finance-only-mcp", "投研专属服务", "https://finance.example.com/mcp", "none"), "admin");
        ServerAdminView orphan = service.createServer(
                serverReq("orphan-mcp", "仅绑停用角色服务", "https://orphan.example.com/mcp", "none"), "admin");
        ServerAdminView unbound = service.createServer(
                serverReq("unbound-mcp", "未绑定角色服务", "https://unbound.example.com/mcp", "none"), "admin");
        ServerUpsertRequest disabledServerReq = serverReq("disabled-mcp", "已停用服务", "https://disabled.example.com/mcp", "none");
        disabledServerReq.setEnabled(false);
        ServerAdminView disabledServer = service.createServer(disabledServerReq, "admin");

        // Create roles in reverse alphabetical order to assert natural ascending sorting.
        RoleUpsertRequest financeReq = new RoleUpsertRequest();
        financeReq.setName("finance_suite");
        financeReq.setDisplayName("金融投研工具包");
        financeReq.setEnabled(true);
        RoleAdminView financeRole = service.createRole(financeReq, "admin");

        RoleUpsertRequest allStaffReq = new RoleUpsertRequest();
        allStaffReq.setName("all_staff");
        allStaffReq.setDisplayName("全员基础工具");
        allStaffReq.setEnabled(true);
        RoleAdminView allStaffRole = service.createRole(allStaffReq, "admin");

        RoleUpsertRequest disabledRoleReq = new RoleUpsertRequest();
        disabledRoleReq.setName("disabled_suite");
        disabledRoleReq.setDisplayName("停用工具包");
        disabledRoleReq.setEnabled(false);
        RoleAdminView disabledRole = service.createRole(disabledRoleReq, "admin");

        service.replaceRoleServers(financeRole.getId(),
                Arrays.asList(shared.getId(), financeOnly.getId(), disabledServer.getId()), "admin");
        service.replaceRoleServers(allStaffRole.getId(),
                Collections.singletonList(shared.getId()), "admin");
        service.replaceRoleServers(disabledRole.getId(),
                Arrays.asList(shared.getId(), orphan.getId()), "admin");

        // Alice belongs to finance_suite, all_staff, and disabled_suite.
        // Bob belongs only to all_staff and disabled_suite (NOT finance_suite).
        // Admin is NOT assigned to any role in mcp_role_users.
        service.replaceRoleUsers(financeRole.getId(), Collections.singletonList("alice"), "admin");
        service.replaceRoleUsers(allStaffRole.getId(), Arrays.asList("alice", "bob"), "admin");
        service.replaceRoleUsers(disabledRole.getId(), Arrays.asList("alice", "bob"), "admin");

        // 1. Alice (multi-role user): shared-mcp has [all_staff, finance_suite] sorted ascending (disabled_suite excluded);
        //    finance-only-mcp has [finance_suite]. Single batched role lookup per call (no N+1).
        repo.resetRoleLookupCounts();
        String aliceToken = tokens.issue(alice);
        String aliceJson = mvc.perform(get("/tpcoworkapi/mcp/my-servers").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.managed").value(true))
                .andExpect(jsonPath("$.data.servers.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        Map<String, List<String>> aliceRoles = extractServerRolesFromJson(aliceJson);
        assertEquals(Arrays.asList("all_staff", "finance_suite"), aliceRoles.get("shared-mcp"));
        assertEquals(Collections.singletonList("finance_suite"), aliceRoles.get("finance-only-mcp"));
        assertEquals(1, repo.userRoleLookupCalls);
        assertEquals(0, repo.adminRoleLookupCalls);

        // 2. Bob (single active role): shared-mcp is linked to both finance_suite and all_staff,
        //    but Bob only has all_staff -> finance_suite must NOT leak and disabled_suite is excluded.
        repo.resetRoleLookupCounts();
        String bobToken = tokens.issue(bob);
        mvc.perform(get("/tpcoworkapi/mcp/my-servers").header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.servers.length()").value(1))
                .andExpect(jsonPath("$.data.servers[0].name").value("shared-mcp"))
                .andExpect(jsonPath("$.data.servers[0].roles.length()").value(1))
                .andExpect(jsonPath("$.data.servers[0].roles[0]").value("all_staff"));
        assertEquals(1, repo.userRoleLookupCalls);

        // 3. Admin bypass: receives ALL 4 enabled servers (excluding disabled-mcp) despite zero mcp_role_users rows,
        //    with all enabled linked roles per server (disabled_suite excluded; orphan/unbound get []).
        repo.resetRoleLookupCounts();
        String adminToken = tokens.issue(admin);
        String adminJson = mvc.perform(get("/tpcoworkapi/mcp/my-servers").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.servers.length()").value(4))
                .andReturn().getResponse().getContentAsString();
        Map<String, List<String>> adminRoles = extractServerRolesFromJson(adminJson);
        assertEquals(Arrays.asList("all_staff", "finance_suite"), adminRoles.get("shared-mcp"));
        assertEquals(Collections.singletonList("finance_suite"), adminRoles.get("finance-only-mcp"));
        assertEquals(Collections.<String>emptyList(), adminRoles.get("orphan-mcp"));
        assertEquals(Collections.<String>emptyList(), adminRoles.get("unbound-mcp"));
        assertFalse(adminRoles.containsKey("disabled-mcp"));
        assertEquals(1, repo.adminRoleLookupCalls);
        assertEquals(0, repo.userRoleLookupCalls);

        // 4. Disabling finance_suite bumps revision and removes finance_suite from both Alice and Admin responses.
        String revBeforeDisable = service.getSettings().getRevision();
        RoleUpsertRequest disableFinanceReq = new RoleUpsertRequest();
        disableFinanceReq.setName("finance_suite");
        disableFinanceReq.setDisplayName("金融投研工具包");
        disableFinanceReq.setEnabled(false);
        service.updateRole(financeRole.getId(), disableFinanceReq, "admin");
        assertNotEquals(revBeforeDisable, service.getSettings().getRevision());

        MyServersResponse aliceAfter = service.myServers(alice);
        assertEquals(1, aliceAfter.getServers().size());
        assertEquals("shared-mcp", aliceAfter.getServers().get(0).getName());
        assertEquals(Collections.singletonList("all_staff"), aliceAfter.getServers().get(0).getRoles());

        MyServersResponse adminAfter = service.myServers(admin);
        Map<String, List<String>> adminRolesByName = new HashMap<>();
        for (ClientServerView view : adminAfter.getServers()) {
            assertNotNull(view.getRoles());
            adminRolesByName.put(view.getName(), view.getRoles());
        }
        assertEquals(Collections.singletonList("all_staff"), adminRolesByName.get("shared-mcp"));
        assertEquals(Collections.<String>emptyList(), adminRolesByName.get("finance-only-mcp"));
        assertEquals(Collections.<String>emptyList(), adminRolesByName.get("orphan-mcp"));
        assertEquals(Collections.<String>emptyList(), adminRolesByName.get("unbound-mcp"));

        // 5. User with zero enabled servers skips the role lookup query completely.
        Users outsider = user("u-outsider", "outsider", "user", "无角色员工", "市场部");
        repo.resetRoleLookupCounts();
        MyServersResponse outsiderResp = service.myServers(outsider);
        assertTrue(outsiderResp.getServers().isEmpty());
        assertEquals(0, repo.userRoleLookupCalls);
    }

    @Test
    @SuppressWarnings("unchecked")
    void jdbcRepositoryBatchedRoleQueriesFilterEnabledRowsAndSortNaturally() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JdbcMcpRepository jdbcRepo = new JdbcMcpRepository(jdbc);

        final ResultSet adminRs = mock(ResultSet.class);
        when(adminRs.next()).thenReturn(true, true, true, true, false);
        when(adminRs.getString("server_id")).thenReturn("s1", "s1", "s1", "s2");
        when(adminRs.getString("role_name")).thenReturn("finance_suite", "all_staff", "finance_suite", "ops-team");
        when(jdbc.query(anyString(), any(ResultSetExtractor.class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            assertTrue(sql.contains("s.`enabled` = 1"));
            assertTrue(sql.contains("r.`enabled` = 1"));
            assertFalse(sql.contains("mcp_role_users"));
            ResultSetExtractor<Map<String, List<String>>> extractor = inv.getArgument(1);
            return extractor.extractData(adminRs);
        });

        Map<String, List<String>> adminRoles = jdbcRepo.listEnabledRoleNamesByServerId();
        assertEquals(Arrays.asList("all_staff", "finance_suite"), adminRoles.get("s1"));
        assertEquals(Collections.singletonList("ops-team"), adminRoles.get("s2"));

        final ResultSet userRs = mock(ResultSet.class);
        when(userRs.next()).thenReturn(true, true, false);
        when(userRs.getString("server_id")).thenReturn("s1", "s1");
        when(userRs.getString("role_name")).thenReturn("z_role", "a_role");
        when(jdbc.query(anyString(), any(ResultSetExtractor.class), eq("alice"))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            assertTrue(sql.contains("s.`enabled` = 1"));
            assertTrue(sql.contains("r.`enabled` = 1"));
            assertTrue(sql.contains("ru.`username` = ?"));
            ResultSetExtractor<Map<String, List<String>>> extractor = inv.getArgument(1);
            return extractor.extractData(userRs);
        });

        Map<String, List<String>> userRoles = jdbcRepo.listEnabledRoleNamesByServerIdForUsername("alice");
        assertEquals(Arrays.asList("a_role", "z_role"), userRoles.get("s1"));
    }

    private Map<String, List<String>> extractServerRolesFromJson(String responseBody) throws Exception {
        JsonNode serversNode = json.readTree(responseBody).path("data").path("servers");
        assertTrue(serversNode.isArray());
        Map<String, List<String>> byName = new LinkedHashMap<>();
        for (JsonNode server : serversNode) {
            String name = server.path("name").asText();
            JsonNode rolesNode = server.path("roles");
            assertTrue(rolesNode.isArray(), "Expected roles array on server " + name);
            List<String> roles = new ArrayList<>();
            for (JsonNode role : rolesNode) {
                roles.add(role.asText());
            }
            byName.put(name, roles);
        }
        return byName;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static void writeResponse(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** Lightweight in-memory McpRepository for deterministic unit & MockMvc contract tests. */
    static class InMemoryMcpRepository implements McpRepository {
        private SettingsRow settings;
        private final Map<String, ServerRow> servers = new LinkedHashMap<>();
        private final Map<String, RoleRow> roles = new LinkedHashMap<>();
        private final List<RoleServerRow> roleServers = new ArrayList<>();
        private final List<RoleUserRow> roleUsers = new ArrayList<>();
        private final List<UserRow> users = new ArrayList<>();
        int adminRoleLookupCalls;
        int userRoleLookupCalls;

        void resetRoleLookupCounts() {
            adminRoleLookupCalls = 0;
            userRoleLookupCalls = 0;
        }

        void addUser(UserRow user) {
            users.add(user);
        }

        @Override
        public SettingsRow findSettings() {
            return settings;
        }

        @Override
        public void seedSettingsIfAbsent(SettingsRow row) {
            if (settings == null) {
                settings = row;
            }
        }

        @Override
        public void upsertSettings(SettingsRow row) {
            settings = row;
        }

        @Override
        public List<ServerRow> listServers() {
            List<ServerRow> list = new ArrayList<>(servers.values());
            sortServers(list);
            return list;
        }

        @Override
        public List<ServerRow> listEnabledServers() {
            List<ServerRow> list = new ArrayList<>();
            for (ServerRow row : servers.values()) {
                if (row.isEnabled()) {
                    list.add(row);
                }
            }
            sortServers(list);
            return list;
        }

        @Override
        public List<ServerRow> listEnabledServersForUsername(String username) {
            Set<String> activeRoleIds = new HashSet<>();
            for (RoleUserRow ru : roleUsers) {
                if (username.equals(ru.getUsername())) {
                    RoleRow role = roles.get(ru.getRoleId());
                    if (role != null && role.isEnabled()) {
                        activeRoleIds.add(role.getId());
                    }
                }
            }
            Set<String> serverIds = new HashSet<>();
            for (RoleServerRow rs : roleServers) {
                if (activeRoleIds.contains(rs.getRoleId())) {
                    serverIds.add(rs.getServerId());
                }
            }
            List<ServerRow> result = new ArrayList<>();
            for (String serverId : serverIds) {
                ServerRow row = servers.get(serverId);
                if (row != null && row.isEnabled()) {
                    result.add(row);
                }
            }
            sortServers(result);
            return result;
        }

        @Override
        public Map<String, List<String>> listEnabledRoleNamesByServerId() {
            adminRoleLookupCalls++;
            Map<String, Set<String>> grouped = new HashMap<>();
            for (RoleServerRow rs : roleServers) {
                ServerRow server = servers.get(rs.getServerId());
                RoleRow role = roles.get(rs.getRoleId());
                if (server != null && server.isEnabled() && role != null && role.isEnabled()) {
                    grouped.computeIfAbsent(server.getId(), k -> new TreeSet<String>()).add(role.getName());
                }
            }
            Map<String, List<String>> result = new HashMap<>(grouped.size());
            for (Map.Entry<String, Set<String>> entry : grouped.entrySet()) {
                result.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            }
            return result;
        }

        @Override
        public Map<String, List<String>> listEnabledRoleNamesByServerIdForUsername(String username) {
            userRoleLookupCalls++;
            Set<String> activeRoleIds = new HashSet<>();
            for (RoleUserRow ru : roleUsers) {
                if (username.equals(ru.getUsername())) {
                    RoleRow role = roles.get(ru.getRoleId());
                    if (role != null && role.isEnabled()) {
                        activeRoleIds.add(role.getId());
                    }
                }
            }
            Map<String, Set<String>> grouped = new HashMap<>();
            for (RoleServerRow rs : roleServers) {
                if (!activeRoleIds.contains(rs.getRoleId())) {
                    continue;
                }
                ServerRow server = servers.get(rs.getServerId());
                RoleRow role = roles.get(rs.getRoleId());
                if (server != null && server.isEnabled() && role != null && role.isEnabled()) {
                    grouped.computeIfAbsent(server.getId(), k -> new TreeSet<String>()).add(role.getName());
                }
            }
            Map<String, List<String>> result = new HashMap<>(grouped.size());
            for (Map.Entry<String, Set<String>> entry : grouped.entrySet()) {
                result.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            }
            return result;
        }

        @Override
        public ServerRow findServerById(String id) {
            return servers.get(id);
        }

        @Override
        public ServerRow findServerByName(String name) {
            for (ServerRow row : servers.values()) {
                if (name.equals(row.getName())) {
                    return row;
                }
            }
            return null;
        }

        @Override
        public void insertServer(ServerRow row) {
            servers.put(row.getId(), row);
        }

        @Override
        public void updateServer(ServerRow row) {
            servers.put(row.getId(), row);
        }

        @Override
        public boolean deleteServer(String id) {
            return servers.remove(id) != null;
        }

        @Override
        public void deleteRoleServersByServerId(String serverId) {
            roleServers.removeIf(row -> serverId.equals(row.getServerId()));
        }

        @Override
        public List<RoleRow> listRoles() {
            List<RoleRow> list = new ArrayList<>(roles.values());
            Collections.sort(list, new Comparator<RoleRow>() {
                @Override
                public int compare(RoleRow a, RoleRow b) {
                    int c = Long.compare(a.getCreatedAt(), b.getCreatedAt());
                    return c != 0 ? c : a.getName().compareTo(b.getName());
                }
            });
            return list;
        }

        @Override
        public RoleRow findRoleById(String id) {
            return roles.get(id);
        }

        @Override
        public RoleRow findRoleByName(String name) {
            for (RoleRow row : roles.values()) {
                if (name.equals(row.getName())) {
                    return row;
                }
            }
            return null;
        }

        @Override
        public void insertRole(RoleRow row) {
            roles.put(row.getId(), row);
        }

        @Override
        public void updateRole(RoleRow row) {
            roles.put(row.getId(), row);
        }

        @Override
        public boolean deleteRole(String id) {
            return roles.remove(id) != null;
        }

        @Override
        public void deleteRoleServersByRoleId(String roleId) {
            roleServers.removeIf(row -> roleId.equals(row.getRoleId()));
        }

        @Override
        public void deleteRoleUsersByRoleId(String roleId) {
            roleUsers.removeIf(row -> roleId.equals(row.getRoleId()));
        }

        @Override
        public List<RoleServerRow> listAllRoleServers() {
            return new ArrayList<>(roleServers);
        }

        @Override
        public void replaceRoleServers(String roleId, List<RoleServerRow> rows) {
            deleteRoleServersByRoleId(roleId);
            roleServers.addAll(rows);
        }

        @Override
        public List<RoleUserRow> listAllRoleUsers() {
            return new ArrayList<>(roleUsers);
        }

        @Override
        public Map<String, Integer> countUsersByRole() {
            Map<String, Integer> counts = new HashMap<>();
            for (RoleUserRow row : roleUsers) {
                Integer prev = counts.get(row.getRoleId());
                counts.put(row.getRoleId(), Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
            }
            return counts;
        }

        @Override
        public int countRoleUsers(String roleId) {
            int count = 0;
            for (RoleUserRow row : roleUsers) {
                if (roleId.equals(row.getRoleId())) {
                    count++;
                }
            }
            return count;
        }

        @Override
        public long countRoleUsersPage(String roleId, String query, String membership) {
            return buildRoleUserPageRows(roleId, query, membership).size();
        }

        @Override
        public List<RoleUserPageRow> listRoleUsersPage(String roleId, String query, String membership, int limit, int offset) {
            List<RoleUserPageRow> matched = buildRoleUserPageRows(roleId, query, membership);
            if (offset >= matched.size()) {
                return Collections.emptyList();
            }
            return new ArrayList<>(matched.subList(offset, Math.min(matched.size(), offset + limit)));
        }

        private List<RoleUserPageRow> buildRoleUserPageRows(String roleId, String query, String membership) {
            String q = query == null ? "" : query.toLowerCase(Locale.ROOT);
            Map<String, RoleUserRow> assignedByUsername = new HashMap<>();
            for (RoleUserRow ru : roleUsers) {
                if (roleId.equals(ru.getRoleId())) {
                    assignedByUsername.put(ru.getUsername(), ru);
                }
            }
            Map<String, UserRow> userByUsername = new HashMap<>();
            for (UserRow u : users) {
                userByUsername.put(u.getUsername(), u);
            }

            List<RoleUserPageRow> result = new ArrayList<>();
            if (McpManagementService.MEMBERSHIP_ASSIGNED.equals(membership)) {
                for (RoleUserRow ru : assignedByUsername.values()) {
                    UserRow u = userByUsername.get(ru.getUsername());
                    if (matchesQuery(q, ru.getUsername(), u == null ? null : u.getDisplayName(), u == null ? null : u.getDepartment())) {
                        result.add(new RoleUserPageRow(
                                u == null ? null : u.getId(),
                                ru.getUsername(),
                                u == null ? null : u.getDisplayName(),
                                u == null ? null : u.getDepartment(),
                                u == null ? null : u.getRole(),
                                true,
                                Long.valueOf(ru.getCreatedAt())
                        ));
                    }
                }
            } else {
                for (UserRow u : users) {
                    RoleUserRow ru = assignedByUsername.get(u.getUsername());
                    boolean isAssigned = ru != null;
                    if (McpManagementService.MEMBERSHIP_UNASSIGNED.equals(membership) && isAssigned) {
                        continue;
                    }
                    if (matchesQuery(q, u.getUsername(), u.getDisplayName(), u.getDepartment())) {
                        result.add(new RoleUserPageRow(
                                u.getId(),
                                u.getUsername(),
                                u.getDisplayName(),
                                u.getDepartment(),
                                u.getRole(),
                                isAssigned,
                                isAssigned ? Long.valueOf(ru.getCreatedAt()) : null
                        ));
                    }
                }
            }
            Collections.sort(result, new Comparator<RoleUserPageRow>() {
                @Override
                public int compare(RoleUserPageRow a, RoleUserPageRow b) {
                    int c = a.getUsername().compareTo(b.getUsername());
                    if (c != 0) {
                        return c;
                    }
                    String aid = a.getId() == null ? "" : a.getId();
                    String bid = b.getId() == null ? "" : b.getId();
                    return aid.compareTo(bid);
                }
            });
            return result;
        }

        private static boolean matchesQuery(String q, String username, String displayName, String department) {
            if (q == null || q.isEmpty()) {
                return true;
            }
            return (username != null && username.toLowerCase(Locale.ROOT).contains(q))
                    || (displayName != null && displayName.toLowerCase(Locale.ROOT).contains(q))
                    || (department != null && department.toLowerCase(Locale.ROOT).contains(q));
        }

        @Override
        public List<String> listRoleUsernames(String roleId) {
            List<String> names = new ArrayList<>();
            for (RoleUserRow row : roleUsers) {
                if (roleId.equals(row.getRoleId())) {
                    names.add(row.getUsername());
                }
            }
            Collections.sort(names);
            return names;
        }

        @Override
        public void replaceRoleUsers(String roleId, List<RoleUserRow> rows) {
            deleteRoleUsersByRoleId(roleId);
            roleUsers.addAll(rows);
        }

        @Override
        public int addRoleUsers(String roleId, List<RoleUserRow> rows) {
            Set<String> existing = new HashSet<>(listRoleUsernames(roleId));
            int added = 0;
            for (RoleUserRow row : rows) {
                if (existing.add(row.getUsername())) {
                    roleUsers.add(row);
                    added++;
                }
            }
            return added;
        }

        @Override
        public int removeRoleUsers(String roleId, Collection<String> usernames) {
            Set<String> targets = new HashSet<>(usernames);
            int before = roleUsers.size();
            roleUsers.removeIf(row -> roleId.equals(row.getRoleId()) && targets.contains(row.getUsername()));
            return before - roleUsers.size();
        }

        @Override
        public UserRow findUserById(String id) {
            for (UserRow u : users) {
                if (id.equals(u.getId())) {
                    return u;
                }
            }
            return null;
        }

        @Override
        public List<UserRow> findUsersByIds(Collection<String> ids) {
            Set<String> targetIds = new HashSet<>(ids);
            List<UserRow> found = new ArrayList<>();
            for (UserRow u : users) {
                if (targetIds.contains(u.getId())) {
                    found.add(u);
                }
            }
            return found;
        }

        @Override
        public List<UserRow> searchUsers(String query, int limit) {
            String q = query == null ? "" : query.toLowerCase(Locale.ROOT);
            List<UserRow> matched = new ArrayList<>();
            for (UserRow u : users) {
                if (q.isEmpty()
                        || (u.getUsername() != null && u.getUsername().toLowerCase(Locale.ROOT).contains(q))
                        || (u.getDisplayName() != null && u.getDisplayName().toLowerCase(Locale.ROOT).contains(q))
                        || (u.getDepartment() != null && u.getDepartment().toLowerCase(Locale.ROOT).contains(q))) {
                    matched.add(u);
                }
            }
            Collections.sort(matched, new Comparator<UserRow>() {
                @Override
                public int compare(UserRow a, UserRow b) {
                    return a.getUsername().compareTo(b.getUsername());
                }
            });
            return matched.size() <= limit ? matched : matched.subList(0, limit);
        }

        private static void sortServers(List<ServerRow> list) {
            Collections.sort(list, new Comparator<ServerRow>() {
                @Override
                public int compare(ServerRow a, ServerRow b) {
                    int c = Long.compare(a.getCreatedAt(), b.getCreatedAt());
                    return c != 0 ? c : a.getName().compareTo(b.getName());
                }
            });
        }
    }
}
