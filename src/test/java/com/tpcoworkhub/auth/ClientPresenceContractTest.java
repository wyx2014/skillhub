package com.tpcoworkhub.auth;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.tpcoworkhub.controller.ClientConfigController;
import com.tpcoworkhub.controller.ClientPresenceController;
import com.tpcoworkhub.controller.OnlineUsersAdminController;
import com.tpcoworkhub.entity.CoworkClientSession;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.mapper.CoworkClientSessionMapper;
import com.tpcoworkhub.service.ClientModelConfiguration;
import com.tpcoworkhub.service.ClientPresenceService;
import com.tpcoworkhub.service.ClientReleaseService;
import com.tpcoworkhub.service.FallbackModelService;
import com.tpcoworkhub.service.NewApiClientConfigService;
import com.tpcoworkhub.service.UsersService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ClientPresenceContractTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private Map<String, CoworkClientSession> store;
    private AtomicLong nowMs;
    private CoworkClientSessionMapper mapper;
    private AuthInterceptor auth;
    private UsersService users;
    private MockMvc mvc;
    private Map<String, Users> userDirectory;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), "presence-test"),
                CoworkClientSession.class
        );
        store = new LinkedHashMap<>();
        nowMs = new AtomicLong(Instant.parse("2026-11-26T02:00:00Z").toEpochMilli()); // 10:00 Asia/Shanghai
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() { return ZONE; }
            @Override
            public Clock withZone(ZoneId zone) { return this; }
            @Override
            public Instant instant() { return Instant.ofEpochMilli(nowMs.get()); }
        };

        CoworkClientSessionMapper mapper = mockSessionMapper();
        this.mapper = mapper;
        userDirectory = new LinkedHashMap<>();
        addUser("u-alice", "alice", "user");
        addUser("u-bob", "bob", "user");
        addUser("u-admin", "boss", "admin");

        users = mock(UsersService.class);
        when(users.getById(any(String.class))).thenAnswer(inv -> userDirectory.get(inv.getArgument(0)));
        when(users.listByIds(anyCollection())).thenAnswer(inv -> {
            Collection<?> ids = inv.getArgument(0);
            return ids.stream().map(id -> userDirectory.get(String.valueOf(id)))
                    .filter(Objects::nonNull).collect(Collectors.toList());
        });

        TokenService tokens = mock(TokenService.class);
        when(tokens.verify("alice-token")).thenReturn(new AuthUser("u-alice", "alice", "user"));
        when(tokens.verify("bob-token")).thenReturn(new AuthUser("u-bob", "bob", "user"));
        when(tokens.verify("admin-token")).thenReturn(new AuthUser("u-admin", "boss", "admin"));
        when(tokens.verify("deleted-token")).thenReturn(new AuthUser("u-gone", "ghost", "user"));

        AuthInterceptor auth = new AuthInterceptor();
        ReflectionTestUtils.setField(auth, "tokenService", tokens);
        this.auth = auth;

        ClientPresenceService presence = new ClientPresenceService(mapper, users, clock);
        NewApiClientConfigService configs = mock(NewApiClientConfigService.class);
        when(configs.configuration(any(Users.class))).thenAnswer(inv -> {
            Users u = inv.getArgument(0);
            ClientModelConfiguration cfg = new ClientModelConfiguration();
            cfg.setUserId(u.getId());
            return cfg;
        });
        FallbackModelService fallback = mock(FallbackModelService.class);
        when(fallback.configuration(any(Users.class))).thenReturn(null);

        mvc = MockMvcBuilders.standaloneSetup(
                new ClientPresenceController(presence, users),
                new OnlineUsersAdminController(presence, users),
                new ClientConfigController(users, configs, fallback, presence)
        ).addInterceptors(auth).build();
    }

    private void addUser(String id, String username, String role) {
        Users u = new Users();
        u.setId(id);
        u.setUsername(username);
        u.setRole(role);
        userDirectory.put(id, u);
    }

    @SuppressWarnings("unchecked")
    private CoworkClientSessionMapper mockSessionMapper() {
        CoworkClientSessionMapper mapper = mock(CoworkClientSessionMapper.class);
        when(mapper.insert(any(CoworkClientSession.class))).thenAnswer(inv -> {
            CoworkClientSession row = copy(inv.getArgument(0));
            String key = row.getUserId() + "|" + row.getDeviceId();
            if (store.containsKey(key)) {
                throw new org.springframework.dao.DuplicateKeyException("duplicate " + key);
            }
            store.put(key, row);
            return 1;
        });
        when(mapper.selectOne(any())).thenAnswer(inv -> {
            LambdaQueryWrapper<CoworkClientSession> wrapper = inv.getArgument(0);
            String sqlSegment = wrapper.getSqlSegment();
            Map<String, Object> params = wrapper.getParamNameValuePairs();
            return store.values().stream()
                    .filter(row -> matchesWhere(row, sqlSegment, params))
                    .map(ClientPresenceContractTest::copy)
                    .findFirst().orElse(null);
        });
        when(mapper.selectList(any())).thenAnswer(inv -> {
            LambdaQueryWrapper<CoworkClientSession> wrapper = inv.getArgument(0);
            String sqlSegment = wrapper.getSqlSegment();
            Map<String, Object> params = wrapper.getParamNameValuePairs();
            return store.values().stream()
                    .filter(row -> matchesWhere(row, sqlSegment, params))
                    .map(ClientPresenceContractTest::copy)
                    .collect(Collectors.toList());
        });
        when(mapper.update(isNull(), any())).thenAnswer(inv -> {
            LambdaUpdateWrapper<CoworkClientSession> wrapper = inv.getArgument(1);
            String sqlSegment = wrapper.getSqlSegment();
            String sqlSet = wrapper.getSqlSet();
            Map<String, Object> params = wrapper.getParamNameValuePairs();
            int updated = 0;
            for (CoworkClientSession target : store.values()) {
                if (matchesWhere(target, sqlSegment, params)) {
                    applySetAssignments(target, sqlSet, params);
                    updated++;
                }
            }
            return updated;
        });
        return mapper;
    }

    private static final Pattern WHERE_CLAUSE_PATTERN = Pattern.compile(
            "([a-z_]+)\\s*(=|>=)\\s*#\\{[^}]*\\.([^}.]+)\\}");

    private static boolean matchesWhere(CoworkClientSession row, String sqlSegment, Map<String, Object> params) {
        if (sqlSegment == null || sqlSegment.trim().isEmpty()) {
            return true;
        }
        Matcher matcher = WHERE_CLAUSE_PATTERN.matcher(sqlSegment);
        while (matcher.find()) {
            String col = matcher.group(1);
            String op = matcher.group(2);
            Object val = params.get(matcher.group(3));
            switch (col) {
                case "user_id":
                    if (!Objects.equals(row.getUserId(), val)) return false;
                    break;
                case "device_id":
                    if (!Objects.equals(row.getDeviceId(), val)) return false;
                    break;
                case "source":
                    if (!Objects.equals(row.getSource(), val)) return false;
                    break;
                case "status":
                    if (!Objects.equals(row.getStatus(), val)) return false;
                    break;
                case "last_seen_at":
                    if (">=".equals(op)) {
                        if (row.getLastSeenAt() == null || !(val instanceof Number)
                                || row.getLastSeenAt() < ((Number) val).longValue()) {
                            return false;
                        }
                    } else if (!Objects.equals(row.getLastSeenAt(), val)) {
                        return false;
                    }
                    break;
                default:
                    break;
            }
        }
        return true;
    }

    private static void applySetAssignments(CoworkClientSession target, String sqlSet, Map<String, Object> params) {
        if (sqlSet == null) return;
        for (String part : sqlSet.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length != 2) continue;
            String col = kv[0].trim();
            String placeholder = kv[1].trim();
            Object val = null;
            if (!"null".equalsIgnoreCase(placeholder)) {
                int start = placeholder.lastIndexOf('.');
                int end = placeholder.lastIndexOf('}');
                if (start >= 0 && end > start) {
                    val = params.get(placeholder.substring(start + 1, end));
                }
            }
            switch (col) {
                case "username": target.setUsername((String) val); break;
                case "source": target.setSource((String) val); break;
                case "status": target.setStatus((String) val); break;
                case "app_version": target.setAppVersion((String) val); break;
                case "platform": target.setPlatform((String) val); break;
                case "arch": target.setArch((String) val); break;
                case "client_ip": target.setClientIp((String) val); break;
                case "user_agent": target.setUserAgent((String) val); break;
                case "online_since": target.setOnlineSince((Long) val); break;
                case "last_seen_at": target.setLastSeenAt((Long) val); break;
                case "offline_at": target.setOfflineAt((Long) val); break;
                case "updated_at": target.setUpdatedAt((Long) val); break;
                default: break;
            }
        }
    }

    private static CoworkClientSession copy(CoworkClientSession src) {
        CoworkClientSession c = new CoworkClientSession();
        c.setId(src.getId());
        c.setUserId(src.getUserId());
        c.setUsername(src.getUsername());
        c.setDeviceId(src.getDeviceId());
        c.setSource(src.getSource());
        c.setStatus(src.getStatus());
        c.setAppVersion(src.getAppVersion());
        c.setPlatform(src.getPlatform());
        c.setArch(src.getArch());
        c.setClientIp(src.getClientIp());
        c.setUserAgent(src.getUserAgent());
        c.setOnlineSince(src.getOnlineSince());
        c.setLastSeenAt(src.getLastSeenAt());
        c.setOfflineAt(src.getOfflineAt());
        c.setCreatedAt(src.getCreatedAt());
        c.setUpdatedAt(src.getUpdatedAt());
        return c;
    }

    @Test
    void enforcesAuthenticationAndAdminOnlyAccess() throws Exception {
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"deviceId\":\"dev-1\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer deleted-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"deviceId\":\"dev-1\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/tpcoworkapi/admin/online-users"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer alice-token"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(0));
    }

    @Test
    void tracksHeartbeatFocusDurationOfflineAndTodayDau() throws Exception {
        long t0 = nowMs.get();
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"legacy\"}"))
                .andExpect(jsonPath("$.code").value(400));

        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .header("X-Forwarded-For", "10.12.3.45, 172.16.0.1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-mac-1\",\"appVersion\":\"0.2.1\",\"platform\":\"darwin\",\"arch\":\"aarch64\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.nextIntervalSec").value(60))
                .andExpect(jsonPath("$.data.updateSignal").value(nullValue()));

        // 60s later: continuous heartbeat keeps original onlineSince.
        nowMs.addAndGet(60_000L);
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .header("X-Forwarded-For", "10.12.3.45")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-mac-1\",\"appVersion\":\"0.2.1\",\"platform\":\"darwin\",\"arch\":\"aarch64\"}"))
                .andExpect(jsonPath("$.code").value(200));

        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(1))
                .andExpect(jsonPath("$.data.summary.onlineDevices").value(1))
                .andExpect(jsonPath("$.data.summary.todayActiveUsers").value(1))
                .andExpect(jsonPath("$.data.items[0].username").value("alice"))
                .andExpect(jsonPath("$.data.items[0].onlineSince").value(t0))
                .andExpect(jsonPath("$.data.items[0].primaryPlatform").value("macos"))
                .andExpect(jsonPath("$.data.items[0].devices[0].arch").value("arm64"))
                .andExpect(jsonPath("$.data.items[0].devices[0].clientIp").value("10.12.3.45"));

        // Explicit offline removes seat immediately while preserving today's DAU.
        nowMs.addAndGet(10_000L);
        mvc.perform(post("/tpcoworkapi/client/offline")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-mac-1\"}"))
                .andExpect(jsonPath("$.code").value(200));

        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(0))
                .andExpect(jsonPath("$.data.summary.todayActiveUsers").value(1))
                .andExpect(jsonPath("$.data.items", hasSize(0)));

        // Reconnecting after going offline starts a fresh focus session.
        long reconnectAt = nowMs.addAndGet(20_000L);
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-mac-1\",\"appVersion\":\"0.2.1\",\"platform\":\"darwin\"}"))
                .andExpect(jsonPath("$.code").value(200));

        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.items[0].onlineSince").value(reconnectAt));
    }

    @Test
    void supportsHybridFallbackSuppressesDuplicateLegacyAndFiltersCleanly() throws Exception {
        // Bob is on an older Cowork client calling only /client-config (7-minute window).
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer bob-token")
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                        .header("X-Real-IP", "10.20.1.8"))
                .andExpect(status().isOk());

        // Alice calls both /client-config and two modern heartbeat devices (macOS + Windows).
        nowMs.addAndGet(15_000L);
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer alice-token")
                        .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)"))
                .andExpect(status().isOk());
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .header("X-Real-IP", "10.20.1.9")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"alice-mac\",\"appVersion\":\"0.2.2\",\"platform\":\"macos\",\"arch\":\"arm64\"}"))
                .andExpect(jsonPath("$.code").value(200));
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .header("X-Real-IP", "10.20.1.10")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"alice-win\",\"appVersion\":\"0.2.2\",\"platform\":\"windows\",\"arch\":\"x64\"}"))
                .andExpect(jsonPath("$.code").value(200));

        // 2 online users (bob arrived first, then alice), 3 effective devices (alice's legacy suppressed!).
        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(2))
                .andExpect(jsonPath("$.data.summary.onlineDevices").value(3))
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.items[0].username").value("bob"))
                .andExpect(jsonPath("$.data.items[0].legacyOnly").value(true))
                .andExpect(jsonPath("$.data.items[0].primaryPlatform").value("windows"))
                .andExpect(jsonPath("$.data.items[1].username").value("alice"))
                .andExpect(jsonPath("$.data.items[1].legacyOnly").value(false))
                .andExpect(jsonPath("$.data.items[1].deviceCount").value(2));

        // Filter by platform=macos keeps only Alice in items, while summary stays global.
        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .param("platform", "macos")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(2))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].username").value("alice"));

        // Advance 4 minutes: heartbeat devices (3m window) expire, while legacy client-config (7m window) stays online!
        nowMs.addAndGet(4 * 60_000L);
        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(1))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].username").value("bob"))
                .andExpect(jsonPath("$.data.items[0].legacyOnly").value(true));

        // Verify Bob's legacy session is still stored and expires after 7 minutes total.
        nowMs.addAndGet(4 * 60_000L);
        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(0))
                .andExpect(jsonPath("$.data.summary.todayActiveUsers").value(2));
        assertEquals(4, store.size());
    }

    @Test
    void recordsNodeClientConfigAsUnknownWithoutMetadataHeaders() throws Exception {
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer bob-token")
                        .header("User-Agent", "node"))
                .andExpect(status().isOk());

        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(1))
                .andExpect(jsonPath("$.data.summary.platforms[0].key").value("unknown"))
                .andExpect(jsonPath("$.data.summary.platforms[0].count").value(1))
                .andExpect(jsonPath("$.data.summary.versions[0].key").value("unknown"))
                .andExpect(jsonPath("$.data.summary.versions[0].count").value(1))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].legacyOnly").value(true))
                .andExpect(jsonPath("$.data.items[0].primaryPlatform").value("unknown"))
                .andExpect(jsonPath("$.data.items[0].primaryVersion").value(nullValue()))
                .andExpect(jsonPath("$.data.items[0].devices[0].deviceId").value("legacy"))
                .andExpect(jsonPath("$.data.items[0].devices[0].source").value("client_config"))
                .andExpect(jsonPath("$.data.items[0].devices[0].platform").value("unknown"))
                .andExpect(jsonPath("$.data.items[0].devices[0].appVersion").value(nullValue()))
                .andExpect(jsonPath("$.data.items[0].devices[0].arch").value(nullValue()));
    }

    @Test
    void extractsLegacyMetadataFromCoworkHeadersSecChUaAndUserAgent() throws Exception {
        // Bob sends only User-Agent: TPCowork/0.2.2 (macos; arm64) without X-Cowork-* headers.
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer bob-token")
                        .header("User-Agent", "TPCowork/0.2.2 (macos; arm64)"))
                .andExpect(status().isOk());

        // Alice arrives 5s later and sends node UA + Sec-CH-UA-Platform: "Windows".
        nowMs.addAndGet(5_000L);
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer alice-token")
                        .header("User-Agent", "node")
                        .header("Sec-CH-UA-Platform", "\"Windows\""))
                .andExpect(status().isOk());

        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.items[0].username").value("bob"))
                .andExpect(jsonPath("$.data.items[0].primaryPlatform").value("macos"))
                .andExpect(jsonPath("$.data.items[0].primaryVersion").value("0.2.2"))
                .andExpect(jsonPath("$.data.items[0].devices[0].arch").value("arm64"))
                .andExpect(jsonPath("$.data.items[1].username").value("alice"))
                .andExpect(jsonPath("$.data.items[1].primaryPlatform").value("windows"))
                .andExpect(jsonPath("$.data.items[1].primaryVersion").value(nullValue()));

        // Explicit X-Cowork-* headers override UA and strip optional leading v on appVersion.
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer bob-token")
                        .header("User-Agent", "node")
                        .header("X-Cowork-Version", "v0.2.3")
                        .header("X-Cowork-Platform", "darwin")
                        .header("X-Cowork-Arch", "aarch64"))
                .andExpect(status().isOk());

        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.items[0].primaryPlatform").value("macos"))
                .andExpect(jsonPath("$.data.items[0].primaryVersion").value("0.2.3"))
                .andExpect(jsonPath("$.data.items[0].devices[0].arch").value("arm64"));
    }

    @Test
    void stripsLeadingVFromAppVersionInHeartbeatSummaryAndFilters() throws Exception {
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-v1\",\"appVersion\":\"v0.2.2\",\"platform\":\"macos\",\"arch\":\"arm64\"}"))
                .andExpect(jsonPath("$.code").value(200));

        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-v2\",\"appVersion\":\"V1.3.0-rc.1\",\"platform\":\"linux\",\"arch\":\"x64\"}"))
                .andExpect(jsonPath("$.code").value(200));

        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .param("version", "v0.2.2")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.versions[?(@.key=='0.2.2')].count", contains(1)))
                .andExpect(jsonPath("$.data.summary.versions[?(@.key=='1.3.0-rc.1')].count", contains(1)))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].username").value("alice"))
                .andExpect(jsonPath("$.data.items[0].primaryVersion").value("0.2.2"))
                .andExpect(jsonPath("$.data.items[0].devices[0].appVersion").value("0.2.2"));

        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .param("version", "1.3.0-rc.1")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].username").value("bob"))
                .andExpect(jsonPath("$.data.items[0].primaryVersion").value("1.3.0-rc.1"));
    }

    @Test
    void skipsLegacySessionWhenClientConfigCarriesModernDeviceIdHeader() throws Exception {
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer alice-token")
                        .header("User-Agent", "node")
                        .header("X-Cowork-Device-Id", "dev-modern-1"))
                .andExpect(status().isOk());

        assertFalse(store.containsKey("u-alice|legacy"));
        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(0))
                .andExpect(jsonPath("$.data.items", hasSize(0)));

        // A legacy client on the same account without X-Cowork-Device-Id still records legacy fallback.
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer alice-token")
                        .header("User-Agent", "node"))
                .andExpect(status().isOk());

        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(1))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].legacyOnly").value(true));
    }

    @Test
    void preventsZombieLegacyRevivalAcrossOfflineAndTimeout() throws Exception {
        // Scenario A: legacy client-config -> heartbeat -> legacy client-config -> offline(dev-1) => no zombie legacy.
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer alice-token")
                        .header("User-Agent", "node"))
                .andExpect(status().isOk());
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-1\",\"appVersion\":\"0.2.2\",\"platform\":\"macos\",\"arch\":\"arm64\"}"))
                .andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer alice-token")
                        .header("User-Agent", "node"))
                .andExpect(status().isOk());
        mvc.perform(post("/tpcoworkapi/client/offline")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-1\"}"))
                .andExpect(jsonPath("$.code").value(200));

        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(0))
                .andExpect(jsonPath("$.data.items", hasSize(0)));

        // Scenario B: multi-device dev-1 + dev-2 + client-config(X-Cowork-Device-Id) => offline(dev-1) keeps dev-2, offline(dev-2) clears all.
        nowMs.addAndGet(10_000L);
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-1\",\"appVersion\":\"0.2.2\",\"platform\":\"macos\"}"))
                .andExpect(jsonPath("$.code").value(200));
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-2\",\"appVersion\":\"0.2.2\",\"platform\":\"windows\"}"))
                .andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer bob-token")
                        .header("X-Cowork-Device-Id", "dev-1"))
                .andExpect(status().isOk());

        mvc.perform(post("/tpcoworkapi/client/offline")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-1\"}"))
                .andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(1))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].username").value("bob"))
                .andExpect(jsonPath("$.data.items[0].legacyOnly").value(false))
                .andExpect(jsonPath("$.data.items[0].deviceCount").value(1));

        mvc.perform(post("/tpcoworkapi/client/offline")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-2\"}"))
                .andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(0))
                .andExpect(jsonPath("$.data.items", hasSize(0)));

        // Scenario C: legacy client-config -> heartbeat(dev-1) -> 4 minutes timeout => no zombie legacy revival.
        nowMs.addAndGet(10_000L);
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer alice-token")
                        .header("User-Agent", "node"))
                .andExpect(status().isOk());
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-1\",\"appVersion\":\"0.2.2\",\"platform\":\"macos\"}"))
                .andExpect(jsonPath("$.code").value(200));
        nowMs.addAndGet(4 * 60_000L);
        mvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(0))
                .andExpect(jsonPath("$.data.items", hasSize(0)));
    }

    @Test
    void includesUpdateSignalWithExactIsGrayKeyDegradesToNullAndIsolatesReleaseErrors() throws Exception {
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() { return ZONE; }
            @Override
            public Clock withZone(ZoneId zone) { return this; }
            @Override
            public Instant instant() { return Instant.ofEpochMilli(nowMs.get()); }
        };
        ClientReleaseService releaseService = mock(ClientReleaseService.class);
        when(releaseService.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", "u-alice"))
                .thenReturn(new ClientPresenceService.UpdateSignal(true, "0.1.0-rc.85", true, false));
        when(releaseService.resolveHeartbeatUpdateSignal("macos", "arm64", "0.1.0-rc.85", "u-alice"))
                .thenReturn(new ClientPresenceService.UpdateSignal(true, "0.1.0-rc.86", false, true));
        when(releaseService.resolveHeartbeatUpdateSignal("linux", "x64", "0.1.0-rc.85", "u-bob"))
                .thenReturn(new ClientPresenceService.UpdateSignal(false, null, false, false));
        when(releaseService.resolveHeartbeatUpdateSignal("macos", null, "0.1.0-rc.85", "u-bob"))
                .thenReturn(null);
        when(releaseService.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.85", "u-bob"))
                .thenThrow(new RuntimeException("simulated release db failure"));

        ClientPresenceService presenceWithRelease = new ClientPresenceService(mapper, users, releaseService, clock);
        MockMvc releaseMvc = MockMvcBuilders.standaloneSetup(
                new ClientPresenceController(presenceWithRelease, users),
                new OnlineUsersAdminController(presenceWithRelease, users)
        ).addInterceptors(auth).build();

        // Official update signal: hasUpdate=true, forceUpdate=true, isGray=false (and never "gray")
        releaseMvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-win-1\",\"appVersion\":\"v0.1.0-rc.80\",\"platform\":\"win32\",\"arch\":\"x86_64\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.updateSignal.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.updateSignal.version").value("0.1.0-rc.85"))
                .andExpect(jsonPath("$.data.updateSignal.forceUpdate").value(true))
                .andExpect(jsonPath("$.data.updateSignal.isGray").value(false))
                .andExpect(jsonPath("$.data.updateSignal.gray").doesNotExist());

        // Gray update signal: isGray=true (and never "gray")
        releaseMvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-mac-1\",\"appVersion\":\"0.1.0-rc.85\",\"platform\":\"darwin\",\"arch\":\"aarch64\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.updateSignal.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.updateSignal.version").value("0.1.0-rc.86"))
                .andExpect(jsonPath("$.data.updateSignal.forceUpdate").value(false))
                .andExpect(jsonPath("$.data.updateSignal.isGray").value(true))
                .andExpect(jsonPath("$.data.updateSignal.gray").doesNotExist());

        // No update / waiting in rollout window: explicit { hasUpdate: false, version: null, forceUpdate: false, isGray: false }
        releaseMvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-lin-1\",\"appVersion\":\"0.1.0-rc.85\",\"platform\":\"linux\",\"arch\":\"x64\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.updateSignal.hasUpdate").value(false))
                .andExpect(jsonPath("$.data.updateSignal.version").value(nullValue()))
                .andExpect(jsonPath("$.data.updateSignal.forceUpdate").value(false))
                .andExpect(jsonPath("$.data.updateSignal.isGray").value(false))
                .andExpect(jsonPath("$.data.updateSignal.gray").doesNotExist());

        // Missing arch -> "updateSignal": null key explicitly serialized
        releaseMvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-mac-no-arch\",\"appVersion\":\"0.1.0-rc.85\",\"platform\":\"macos\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.updateSignal").value(nullValue()))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"updateSignal\":null")));

        // Exception isolation: release service throws -> heartbeat still returns 200 with updateSignal: null and user stays online
        releaseMvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-win-err\",\"appVersion\":\"0.1.0-rc.85\",\"platform\":\"windows\",\"arch\":\"x64\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.nextIntervalSec").value(60))
                .andExpect(jsonPath("$.data.updateSignal").value(nullValue()))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"updateSignal\":null")));

        releaseMvc.perform(get("/tpcoworkapi/admin/online-users")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(2));
    }
}
