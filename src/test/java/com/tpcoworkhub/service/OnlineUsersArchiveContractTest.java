package com.tpcoworkhub.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.controller.ClientConfigController;
import com.tpcoworkhub.controller.ClientPresenceController;
import com.tpcoworkhub.controller.OnlineUsersAdminController;
import com.tpcoworkhub.entity.CoworkClientSession;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.mapper.CoworkClientSessionMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class OnlineUsersArchiveContractTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private Map<String, CoworkClientSession> sessionStore;
    private Map<String, ActiveRow> dailyActiveStore;
    private Map<String, StatsRow> dailyStatsStore;
    private Map<String, Users> userDirectory;
    private AtomicLong nowMs;
    private AtomicInteger activeUpsertCount;
    private AtomicInteger deleteActiveCallCount;
    private AtomicInteger deleteStatsCallCount;
    private Clock clock;
    private CoworkClientSessionMapper sessionMapper;
    private JdbcTemplate jdbc;
    private UsersService usersService;
    private AuthInterceptor auth;
    private OnlineUsersArchiveService archiveService;
    private ClientPresenceService presenceService;
    private MockMvc mvc;

    private static final class ActiveRow {
        String statDate;
        String userId;
        String username;
        String source;
        String appVersion;
        String platform;
        String arch;
        String clientIp;
        String deviceIdsJson;
        int deviceCount;
        long firstSeenAt;
        long lastSeenAt;
        int heartbeatCount;
        long updatedAt;
    }

    private static final class StatsRow {
        String statDate;
        int dauUsers;
        int activeDevices;
        int peakOnlineUsers;
        Long peakOnlineAt;
        int peakOnlineDevices;
        Long peakDevicesAt;
        String platformDistJson;
        String versionDistJson;
        Long reconciledAt;
        long updatedAt;
    }

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), "archive-test"),
                CoworkClientSession.class
        );
        sessionStore = new LinkedHashMap<>();
        dailyActiveStore = new LinkedHashMap<>();
        dailyStatsStore = new LinkedHashMap<>();
        userDirectory = new LinkedHashMap<>();
        activeUpsertCount = new AtomicInteger();
        deleteActiveCallCount = new AtomicInteger();
        deleteStatsCallCount = new AtomicInteger();

        // 2026-12-28 10:00:00 Asia/Shanghai
        nowMs = new AtomicLong(ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, ZONE).toInstant().toEpochMilli());
        clock = new Clock() {
            @Override
            public ZoneId getZone() { return ZONE; }
            @Override
            public Clock withZone(ZoneId zone) { return this; }
            @Override
            public Instant instant() { return Instant.ofEpochMilli(nowMs.get()); }
        };

        addUser("u-alice", "alice", "张伟", "权益研究部", "user");
        addUser("u-bob", "bob", "李静", "量化交易部", "user");
        addUser("u-formula", "evil", "=CMD|' /C calc'!A0", "+信息技术部", "user");
        addUser("u-admin", "boss", "吴管理员", "信息技术部", "admin");

        sessionMapper = mockSessionMapper();
        jdbc = new FakeArchiveJdbcTemplate();
        usersService = mock(UsersService.class);
        when(usersService.getById(anyString())).thenAnswer(inv -> userDirectory.get(inv.getArgument(0)));
        when(usersService.listByIds(anyCollection())).thenAnswer(inv -> {
            Collection<?> ids = inv.getArgument(0);
            return ids.stream().map(id -> userDirectory.get(String.valueOf(id)))
                    .filter(Objects::nonNull).collect(Collectors.toList());
        });

        TokenService tokens = mock(TokenService.class);
        when(tokens.verify("alice-token")).thenReturn(new AuthUser("u-alice", "alice", "user"));
        when(tokens.verify("bob-token")).thenReturn(new AuthUser("u-bob", "bob", "user"));
        when(tokens.verify("formula-token")).thenReturn(new AuthUser("u-formula", "evil", "user"));
        when(tokens.verify("admin-token")).thenReturn(new AuthUser("u-admin", "boss", "admin"));

        auth = new AuthInterceptor();
        ReflectionTestUtils.setField(auth, "tokenService", tokens);

        archiveService = new OnlineUsersArchiveService(
                jdbc, sessionMapper, new ObjectMapper(), OnlineUsersArchiveService.DEFAULT_RETENTION_DAYS, clock);
        presenceService = new ClientPresenceService(sessionMapper, usersService, null, archiveService, clock);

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
                new ClientPresenceController(presenceService, usersService),
                new OnlineUsersAdminController(presenceService, usersService, archiveService),
                new ClientConfigController(usersService, configs, fallback, presenceService)
        ).addInterceptors(auth).build();
    }

    private void addUser(String id, String username, String displayName, String department, String role) {
        Users u = new Users();
        u.setId(id);
        u.setUsername(username);
        u.setDisplayName(displayName);
        u.setDepartment(department);
        u.setRole(role);
        userDirectory.put(id, u);
    }

    @Test
    void assertsMysql57PeakAndAntiDowngradeSqlEvaluationOrder() {
        String sampleSql = OnlineUsersArchiveService.UPSERT_DAILY_STATS_SAMPLE_SQL;
        int peakOnlineAtPos = sampleSql.indexOf("`peak_online_at` = IF(VALUES(`peak_online_users`) > `peak_online_users`");
        int peakOnlineUsersPos = sampleSql.indexOf("`peak_online_users` = GREATEST(`peak_online_users`, VALUES(`peak_online_users`))");
        int peakDevicesAtPos = sampleSql.indexOf("`peak_devices_at` = IF(VALUES(`peak_online_devices`) > `peak_online_devices`");
        int peakOnlineDevicesPos = sampleSql.indexOf("`peak_online_devices` = GREATEST(`peak_online_devices`, VALUES(`peak_online_devices`))");

        assertTrue(peakOnlineAtPos > 0, "peak_online_at update clause missing");
        assertTrue(peakOnlineUsersPos > peakOnlineAtPos,
                "MySQL 5.7 requires peak_online_at comparison BEFORE peak_online_users assignment");
        assertTrue(peakDevicesAtPos > 0, "peak_devices_at update clause missing");
        assertTrue(peakOnlineDevicesPos > peakDevicesAtPos,
                "MySQL 5.7 requires peak_devices_at comparison BEFORE peak_online_devices assignment");
        assertFalse(sampleSql.contains(" AS new"), "MySQL 8 alias syntax forbidden");
        assertFalse(sampleSql.contains("OVER("), "MySQL 8 window syntax forbidden");

        String activeSql = OnlineUsersArchiveService.UPSERT_DAILY_ACTIVE_SQL;
        int sourceUpdatePos = activeSql.indexOf("`source` = IF(`source` = 'heartbeat'");
        int versionPos = activeSql.indexOf("`app_version` = IF(");
        int platformPos = activeSql.indexOf("`platform` = IF(");
        int archPos = activeSql.indexOf("`arch` = IF(");
        int deviceIdsPos = activeSql.indexOf("`device_ids_json` = IF(");
        int deviceCountPos = activeSql.indexOf("`device_count` = IF(");
        assertTrue(sourceUpdatePos > versionPos && sourceUpdatePos > platformPos && sourceUpdatePos > archPos
                        && sourceUpdatePos > deviceIdsPos && sourceUpdatePos > deviceCountPos,
                "MySQL 5.7 anti-downgrade fields must evaluate BEFORE source is updated");
        assertTrue(deviceCountPos > deviceIdsPos,
                "device_ids_json must compare against old device_count BEFORE device_count is updated");
    }

    @Test
    void throttlesRepeatedHeartbeatsEvictsCrossDayAndProtectsLegacyAntiDowngrade() throws Exception {
        // 1st heartbeat of day -> always persists
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .header("X-Real-IP", "10.10.1.1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-mac-1\",\"appVersion\":\"v0.2.2\",\"platform\":\"darwin\",\"arch\":\"aarch64\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        assertEquals(1, activeUpsertCount.get());

        // 60s later, identical metadata/device -> throttled (0 extra writes)
        nowMs.addAndGet(60_000L);
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .header("X-Real-IP", "10.10.1.1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-mac-1\",\"appVersion\":\"0.2.2\",\"platform\":\"macos\",\"arch\":\"arm64\"}"))
                .andExpect(status().isOk());
        assertEquals(1, activeUpsertCount.get());

        // 120s later, version upgraded -> bypasses throttle
        nowMs.addAndGet(60_000L);
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-mac-1\",\"appVersion\":\"0.2.3\",\"platform\":\"macos\",\"arch\":\"arm64\"}"))
                .andExpect(status().isOk());
        assertEquals(2, activeUpsertCount.get());

        // 150s later, 2nd device connects -> bypasses throttle, device_count becomes 2
        nowMs.addAndGet(30_000L);
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-win-2\",\"appVersion\":\"0.2.3\",\"platform\":\"windows\",\"arch\":\"x64\"}"))
                .andExpect(status().isOk());
        assertEquals(3, activeUpsertCount.get());

        // Legacy client-config from old client -> MUST NOT downgrade source, platform, version, arch, or count legacy device
        nowMs.addAndGet(10_000L);
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer alice-token")
                        .header("User-Agent", "node"))
                .andExpect(status().isOk());

        ActiveRow aliceRow = dailyActiveStore.get("2026-12-28|u-alice");
        assertNotNull(aliceRow);
        assertEquals("heartbeat", aliceRow.source);
        assertEquals("0.2.3", aliceRow.appVersion);
        assertEquals("windows", aliceRow.platform);
        assertEquals("x64", aliceRow.arch);
        assertEquals(2, aliceRow.deviceCount);
        assertFalse(aliceRow.deviceIdsJson.contains("legacy"));

        // Bob starts on legacy client-config -> later upgrades via modern heartbeat -> replaces legacy device & upgrades metadata
        mvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer bob-token")
                        .header("User-Agent", "node"))
                .andExpect(status().isOk());
        ActiveRow bobBefore = dailyActiveStore.get("2026-12-28|u-bob");
        assertEquals("client_config", bobBefore.source);
        assertEquals(1, bobBefore.deviceCount);
        assertEquals("[\"legacy\"]", bobBefore.deviceIdsJson);

        nowMs.addAndGet(20_000L);
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-bob-1\",\"appVersion\":\"0.2.3\",\"platform\":\"linux\",\"arch\":\"x64\"}"))
                .andExpect(status().isOk());
        ActiveRow bobAfter = dailyActiveStore.get("2026-12-28|u-bob");
        assertEquals("heartbeat", bobAfter.source);
        assertEquals("0.2.3", bobAfter.appVersion);
        assertEquals("linux", bobAfter.platform);
        assertEquals("x64", bobAfter.arch);
        assertEquals(1, bobAfter.deviceCount);
        assertEquals("[\"dev-bob-1\"]", bobAfter.deviceIdsJson);

        // After 5+ minutes with unchanged metadata, Bob's heartbeat persists again
        int writesBefore = activeUpsertCount.get();
        nowMs.addAndGet(5 * 60_000L + 5_000L);
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-bob-1\",\"appVersion\":\"0.2.3\",\"platform\":\"linux\",\"arch\":\"x64\"}"))
                .andExpect(status().isOk());
        assertEquals(writesBefore + 1, activeUpsertCount.get());

        // Cross midnight to 2026-12-29 -> flushes previous day's pending activity, writes new day, evicts old keys
        nowMs.set(ZonedDateTime.of(2026, 12, 29, 0, 5, 0, 0, ZONE).toInstant().toEpochMilli());
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-bob-1\",\"appVersion\":\"0.2.3\",\"platform\":\"linux\",\"arch\":\"x64\"}"))
                .andExpect(status().isOk());
        assertNotNull(dailyActiveStore.get("2026-12-29|u-bob"));
        assertEquals(1, archiveService.getThrottleCacheSize());
    }

    @Test
    void preservesThrottledHeartbeatsOnOfflineAndRolloverAndKeepsBackfillDevicesInSync() throws Exception {
        // 4 identical heartbeats at 23:56..23:59 -> throttled writes MUST be flushed on rollover/offline
        long t2356 = ZonedDateTime.of(2026, 12, 27, 23, 56, 0, 0, ZONE).toInstant().toEpochMilli();
        long t2359 = ZonedDateTime.of(2026, 12, 27, 23, 59, 0, 0, ZONE).toInstant().toEpochMilli();
        for (int min = 0; min < 4; min++) {
            nowMs.set(t2356 + min * 60_000L);
            mvc.perform(post("/tpcoworkapi/client/heartbeat")
                            .header("Authorization", "Bearer alice-token")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"deviceId\":\"dev-a\",\"appVersion\":\"0.2.2\",\"platform\":\"macos\",\"arch\":\"arm64\"}"))
                    .andExpect(status().isOk());
        }
        // Roll over to 00:01 next day and reconcile -> buffered 23:57..23:59 observations are flushed first!
        nowMs.set(ZonedDateTime.of(2026, 12, 28, 0, 1, 0, 0, ZONE).toInstant().toEpochMilli());
        archiveService.reconcilePastDaysIfNeeded();
        ActiveRow aliceYesterday = dailyActiveStore.get("2026-12-27|u-alice");
        assertNotNull(aliceYesterday);
        assertEquals(t2359, aliceYesterday.lastSeenAt, "Throttled heartbeats must flush before day rollover");
        assertEquals(4, aliceYesterday.heartbeatCount, "All 4 heartbeats must be preserved");

        // At 00:01:30, Alice's 23:59 heartbeat is still within 3-min live window, so live onlineUsers=1,
        // but today's DAU and today's peak MUST stay 0!
        nowMs.set(ZonedDateTime.of(2026, 12, 28, 0, 1, 30, 0, ZONE).toInstant().toEpochMilli());
        mvc.perform(get("/tpcoworkapi/admin/online-users").header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.onlineUsers").value(1))
                .andExpect(jsonPath("$.data.summary.todayActiveUsers").value(0))
                .andExpect(jsonPath("$.data.summary.todayPeakOnlineUsers").value(0));

        // Bob sends 2 heartbeats within 1 min then explicitly goes offline -> pending heartbeat flushed immediately
        long t0900 = ZonedDateTime.of(2026, 12, 28, 9, 0, 0, 0, ZONE).toInstant().toEpochMilli();
        nowMs.set(t0900);
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-b1\",\"appVersion\":\"0.2.2\",\"platform\":\"windows\",\"arch\":\"x64\"}"))
                .andExpect(status().isOk());
        nowMs.set(t0900 + 60_000L);
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-b1\",\"appVersion\":\"0.2.2\",\"platform\":\"windows\",\"arch\":\"x64\"}"))
                .andExpect(status().isOk());
        nowMs.set(t0900 + 70_000L);
        mvc.perform(post("/tpcoworkapi/client/offline")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-b1\"}"))
                .andExpect(status().isOk());
        ActiveRow bobToday = dailyActiveStore.get("2026-12-28|u-bob");
        assertEquals(t0900 + 60_000L, bobToday.lastSeenAt);
        assertEquals(2, bobToday.heartbeatCount);

        // Concurrent startup backfill adding dev-b2 + subsequent heartbeat from dev-b3 must keep ALL 3 devices!
        putSession("u-bob", "bob", "dev-b2", "heartbeat", "offline", "0.2.2", "windows", "x64", t0900, t0900 + 30_000L);
        archiveService.backfillTodayFromSessions();
        nowMs.set(t0900 + 120_000L);
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer bob-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-b3\",\"appVersion\":\"0.2.2\",\"platform\":\"windows\",\"arch\":\"x64\"}"))
                .andExpect(status().isOk());
        bobToday = dailyActiveStore.get("2026-12-28|u-bob");
        assertEquals(3, bobToday.deviceCount);
        assertTrue(bobToday.deviceIdsJson.contains("dev-b1")
                && bobToday.deviceIdsJson.contains("dev-b2")
                && bobToday.deviceIdsJson.contains("dev-b3"));
    }

    @Test
    void enforcesReconcilePeakFloorPersistsIntradayPeakTracksIndependentPeakDevicesAndHandlesRetentionAndOffsetOverflow() throws Exception {
        // 1. Reconciliation must never drop dau_users / active_devices below already sampled peaks
        long yPeakAt = ZonedDateTime.of(2026, 12, 27, 15, 0, 0, 0, ZONE).toInstant().toEpochMilli();
        seedDailyStats("2026-12-27", 1, 2, 1, yPeakAt, 2, yPeakAt, "{}", "{}", null);
        nowMs.set(ZonedDateTime.of(2026, 12, 28, 0, 5, 0, 0, ZONE).toInstant().toEpochMilli());
        archiveService.reconcilePastDaysIfNeeded();
        StatsRow rec = dailyStatsStore.get("2026-12-27");
        assertEquals(1, rec.dauUsers, "Reconciliation must not lower DAU below sampled peak_online_users");
        assertEquals(2, rec.activeDevices, "Reconciliation must not lower active_devices below sampled peak_online_devices");

        // 2. Intraday peak observed on live query is persisted so disconnecting before 60s sample never regresses peak
        long t1000 = ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, ZONE).toInstant().toEpochMilli();
        nowMs.set(t1000);
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-a\",\"appVersion\":\"0.2.2\",\"platform\":\"macos\",\"arch\":\"arm64\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/tpcoworkapi/admin/online-users/history")
                        .param("startDate", "2026-12-28").param("endDate", "2026-12-28")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.peakOnlineUsers").value(1));
        // User disconnects before next scheduled sample -> peak must remain 1, NOT drop to 0!
        mvc.perform(post("/tpcoworkapi/client/offline")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-a\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/tpcoworkapi/admin/online-users/history")
                        .param("startDate", "2026-12-28").param("endDate", "2026-12-28")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.peakOnlineUsers").value(1));

        // 3. Peak online devices tracked independently across days (8u/15d vs 10u/10d -> peakUsers=10, peakDevices=15)
        seedDailyStats("2026-12-25", 10, 16, 8, yPeakAt, 15, yPeakAt, "{}", "{}", yPeakAt);
        seedDailyStats("2026-12-26", 12, 12, 10, yPeakAt, 10, yPeakAt, "{}", "{}", yPeakAt);
        mvc.perform(get("/tpcoworkapi/admin/online-users/history")
                        .param("startDate", "2026-12-25").param("endDate", "2026-12-26")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.peakOnlineUsers").value(10))
                .andExpect(jsonPath("$.data.summary.peakOnlineDevices").value(15))
                .andExpect(jsonPath("$.data.summary.totalUniqueUsersComplete").value(true));

        // 4. Range starting earlier than retention window reports totalUniqueUsers = null, totalUniqueUsersComplete = false
        mvc.perform(get("/tpcoworkapi/admin/online-users/history")
                        .param("startDate", "2025-11-01").param("endDate", "2025-11-10")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.totalUniqueUsers").value(nullValue()))
                .andExpect(jsonPath("$.data.summary.totalUniqueUsersComplete").value(false));

        // 5. Huge page number never overflows int offset back to 0
        mvc.perform(get("/tpcoworkapi/admin/online-users/daily-users")
                        .param("date", "2026-12-28")
                        .param("page", "1073741825")
                        .param("pageSize", "20")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items", hasSize(0)));
    }

    @Test
    void isolatesArchiveExceptionsFromHeartbeatUpdateSignalAndClientConfig() throws Exception {
        OnlineUsersArchiveService brokenArchive = mock(OnlineUsersArchiveService.class);
        doThrow(new RuntimeException("simulated archive failure"))
                .when(brokenArchive).recordActivity(any(), any(), any(), any(), any(), any(), any(), any(), anyLong());
        ClientReleaseService releaseService = mock(ClientReleaseService.class);
        when(releaseService.resolveHeartbeatUpdateSignal("macos", "arm64", "0.2.1", "u-alice"))
                .thenReturn(new ClientPresenceService.UpdateSignal(true, "0.2.2", false, false));

        ClientPresenceService isolatedPresence = new ClientPresenceService(
                sessionMapper, usersService, releaseService, brokenArchive, clock);
        NewApiClientConfigService configs = mock(NewApiClientConfigService.class);
        when(configs.configuration(any(Users.class))).thenAnswer(inv -> {
            ClientModelConfiguration cfg = new ClientModelConfiguration();
            cfg.setUserId(((Users) inv.getArgument(0)).getId());
            return cfg;
        });
        FallbackModelService fallback = mock(FallbackModelService.class);
        when(fallback.configuration(any(Users.class))).thenReturn(null);

        MockMvc isolatedMvc = MockMvcBuilders.standaloneSetup(
                new ClientPresenceController(isolatedPresence, usersService),
                new ClientConfigController(usersService, configs, fallback, isolatedPresence)
        ).addInterceptors(auth).build();

        isolatedMvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-1\",\"appVersion\":\"0.2.1\",\"platform\":\"macos\",\"arch\":\"arm64\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.updateSignal.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.updateSignal.version").value("0.2.2"));

        isolatedMvc.perform(get("/tpcoworkapi/client-config")
                        .header("Authorization", "Bearer bob-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value("u-bob"));
    }

    @Test
    void samplesPeakIgnoringYesterdaySessionsSuppressingLegacyAndNeverRegressingOnRestart() {
        // Set clock to 2026-12-28 00:02:00 Asia/Shanghai
        long midnightPlus2m = ZonedDateTime.of(2026, 12, 28, 0, 2, 0, 0, ZONE).toInstant().toEpochMilli();
        long yesterdayLastSeen = ZonedDateTime.of(2026, 12, 27, 23, 59, 30, 0, ZONE).toInstant().toEpochMilli();
        long todaySeen = ZonedDateTime.of(2026, 12, 28, 0, 1, 0, 0, ZONE).toInstant().toEpochMilli();
        nowMs.set(midnightPlus2m);

        // Alice was seen yesterday 23:59:30 (still within 3-min window, but last_seen_at < todayStartMs!)
        putSession("u-alice", "alice", "dev-a", "heartbeat", "online", "0.2.2", "macos", "arm64", yesterdayLastSeen, yesterdayLastSeen);
        // Bob is active today with BOTH a heartbeat device and a legacy placeholder
        putSession("u-bob", "bob", "dev-b", "heartbeat", "online", "0.2.2", "windows", "x64", todaySeen, todaySeen);
        putSession("u-bob", "bob", "legacy", "client_config", "online", null, "unknown", null, todaySeen, todaySeen);
        archiveService.recordActivity("u-bob", "bob", "dev-b", "heartbeat", "0.2.2", "windows", "x64", "10.0.0.2", todaySeen);

        archiveService.sampleCurrentOnlinePeak();

        StatsRow row = dailyStatsStore.get("2026-12-28");
        assertNotNull(row);
        assertEquals(1, row.peakOnlineUsers, "Yesterday carryover session must not leak into today's peak");
        assertEquals(1, row.peakOnlineDevices, "Legacy session must be suppressed when heartbeat is active");
        assertEquals(1, row.dauUsers);
        assertEquals(Long.valueOf(midnightPlus2m), row.peakOnlineAt);

        // Later at 10:00: both Alice and Bob online (3 devices total) -> new peak recorded
        long tenAm = ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, ZONE).toInstant().toEpochMilli();
        nowMs.set(tenAm);
        putSession("u-alice", "alice", "dev-a", "heartbeat", "online", "0.2.2", "macos", "arm64", tenAm, tenAm);
        putSession("u-alice", "alice", "dev-a2", "heartbeat", "online", "0.2.2", "windows", "x64", tenAm, tenAm);
        putSession("u-bob", "bob", "dev-b", "heartbeat", "online", "0.2.2", "windows", "x64", tenAm, tenAm);
        archiveService.recordActivity("u-alice", "alice", "dev-a", "heartbeat", "0.2.2", "macos", "arm64", "10.0.0.1", tenAm);
        archiveService.recordActivity("u-alice", "alice", "dev-a2", "heartbeat", "0.2.2", "windows", "x64", "10.0.0.1", tenAm);
        archiveService.sampleCurrentOnlinePeak();

        row = dailyStatsStore.get("2026-12-28");
        assertEquals(2, row.peakOnlineUsers);
        assertEquals(Long.valueOf(tenAm), row.peakOnlineAt);
        assertEquals(3, row.peakOnlineDevices);
        assertEquals(Long.valueOf(tenAm), row.peakDevicesAt);

        // Simulate restart / drop to 0 online at 10:10 -> previous peak and timestamps MUST remain intact!
        long tenTen = ZonedDateTime.of(2026, 12, 28, 10, 10, 0, 0, ZONE).toInstant().toEpochMilli();
        nowMs.set(tenTen);
        sessionStore.clear();
        archiveService.sampleCurrentOnlinePeak();

        row = dailyStatsStore.get("2026-12-28");
        assertEquals(2, row.peakOnlineUsers);
        assertEquals(Long.valueOf(tenAm), row.peakOnlineAt);
        assertEquals(3, row.peakOnlineDevices);
        assertEquals(Long.valueOf(tenAm), row.peakDevicesAt);
    }

    @Test
    void reconcilesYesterdayAfterMidnightEvenAfterRestartAndPreservesPeak() {
        long yPeakAt = ZonedDateTime.of(2026, 12, 27, 10, 30, 0, 0, ZONE).toInstant().toEpochMilli();
        seedDailyActive("2026-12-27", "u-alice", "alice", "heartbeat", "0.2.2", "macos", "arm64", "[\"d1\",\"d2\"]", 2, yPeakAt - 60000, yPeakAt);
        seedDailyActive("2026-12-27", "u-bob", "bob", "heartbeat", "0.2.1", "windows", "x64", "[\"d3\"]", 1, yPeakAt - 30000, yPeakAt);
        // Unreconciled stats row with stale DAU=1 but recorded peak=2 at 10:30
        seedDailyStats("2026-12-27", 1, 1, 2, yPeakAt, 2, yPeakAt, "{}", "{}", null);

        // Before 00:01 -> skips reconciliation
        nowMs.set(ZonedDateTime.of(2026, 12, 28, 0, 0, 30, 0, ZONE).toInstant().toEpochMilli());
        archiveService.reconcilePastDaysIfNeeded();
        assertNull(dailyStatsStore.get("2026-12-27").reconciledAt);

        // Restarted at 00:05 -> brand new service instance reconciles yesterday accurately
        long afterRestart = ZonedDateTime.of(2026, 12, 28, 0, 5, 0, 0, ZONE).toInstant().toEpochMilli();
        nowMs.set(afterRestart);
        OnlineUsersArchiveService restarted = new OnlineUsersArchiveService(
                jdbc, sessionMapper, new ObjectMapper(), 365, clock);
        restarted.reconcilePastDaysIfNeeded();

        StatsRow reconciled = dailyStatsStore.get("2026-12-27");
        assertEquals(2, reconciled.dauUsers);
        assertEquals(3, reconciled.activeDevices);
        assertEquals(2, reconciled.peakOnlineUsers, "Reconciliation must preserve yesterday's peak");
        assertEquals(Long.valueOf(yPeakAt), reconciled.peakOnlineAt);
        assertEquals(Long.valueOf(afterRestart), reconciled.reconciledAt);
        assertTrue(reconciled.platformDistJson.contains("\"macos\":1"));
        assertTrue(reconciled.platformDistJson.contains("\"windows\":1"));
    }

    @Test
    void backfillsTodayIdempotentlyOnStartupWithoutInflatingHeartbeatCount() {
        long todaySeen = ZonedDateTime.of(2026, 12, 28, 9, 0, 0, 0, ZONE).toInstant().toEpochMilli();
        long yesterdaySeen = ZonedDateTime.of(2026, 12, 27, 22, 0, 0, 0, ZONE).toInstant().toEpochMilli();

        putSession("u-alice", "alice", "dev-a", "heartbeat", "online", "0.2.2", "macos", "arm64", todaySeen - 120_000, todaySeen);
        putSession("u-alice", "alice", "legacy", "client_config", "offline", null, "unknown", null, todaySeen - 180_000, todaySeen - 60_000);
        putSession("u-bob", "bob", "dev-b", "heartbeat", "offline", "0.2.2", "windows", "x64", yesterdaySeen, yesterdaySeen);

        archiveService.backfillTodayFromSessions();
        archiveService.backfillTodayFromSessions();

        assertNull(dailyActiveStore.get("2026-12-28|u-bob"), "Yesterday sessions must not backfill into today");
        ActiveRow alice = dailyActiveStore.get("2026-12-28|u-alice");
        assertNotNull(alice);
        assertEquals("heartbeat", alice.source);
        assertEquals("[\"dev-a\"]", alice.deviceIdsJson);
        assertEquals(1, alice.deviceCount);
        assertEquals(1, alice.heartbeatCount, "Idempotent startup backfill must not inflate heartbeat_count");
        assertNotNull(dailyStatsStore.get("2026-12-28"));
        assertEquals(1, dailyStatsStore.get("2026-12-28").dauUsers);
    }

    @Test
    void prunesOnlyExpiredDailyActiveUsersAndRespectsZeroRetention() {
        long ts = nowMs.get();
        seedDailyActive("2025-12-20", "u-alice", "alice", "heartbeat", "0.1.0", "macos", "arm64", "[\"d1\"]", 1, ts, ts);
        seedDailyActive("2026-12-27", "u-alice", "alice", "heartbeat", "0.2.2", "macos", "arm64", "[\"d1\"]", 1, ts, ts);
        seedDailyStats("2025-01-01", 10, 12, 6, ts, 7, ts, "{}", "{}", ts);

        // retentionDays = 0 disables cleanup completely
        OnlineUsersArchiveService permanent = new OnlineUsersArchiveService(jdbc, sessionMapper, new ObjectMapper(), 0, clock);
        permanent.pruneExpiredDailyActiveUsers();
        assertEquals(0, deleteActiveCallCount.get());
        assertEquals(2, dailyActiveStore.size());

        // retentionDays = 365 removes 2025-12-20 (< 2025-12-28), keeps 2026-12-27, NEVER deletes stats
        archiveService.pruneExpiredDailyActiveUsers();
        assertTrue(deleteActiveCallCount.get() >= 1);
        assertEquals(0, deleteStatsCallCount.get());
        assertNull(dailyActiveStore.get("2025-12-20|u-alice"));
        assertNotNull(dailyActiveStore.get("2026-12-27|u-alice"));
        assertNotNull(dailyStatsStore.get("2025-01-01"), "Daily summary table must be retained permanently");
    }

    @Test
    void adminEndpointsEnforceAuthReturnHistoryDailyUsersAndSafeCsvWithBom() throws Exception {
        // Seed 2 days in previous period (2026-12-24..25) and 2 days in current period (2026-12-26..27) + live today (2026-12-28)
        long t24 = ZonedDateTime.of(2026, 12, 24, 10, 0, 0, 0, ZONE).toInstant().toEpochMilli();
        long t27 = ZonedDateTime.of(2026, 12, 27, 11, 15, 0, 0, ZONE).toInstant().toEpochMilli();
        seedDailyStats("2026-12-24", 1, 1, 1, t24, 1, t24, "{\"windows\":1}", "{\"0.2.2\":1}", t24);
        seedDailyStats("2026-12-25", 1, 1, 1, t24, 1, t24, "{\"windows\":1}", "{\"0.2.2\":1}", t24);
        seedDailyStats("2026-12-26", 2, 2, 1, t27 - 86_400_000L, 1, t27 - 86_400_000L, "{\"macos\":1,\"windows\":1}", "{\"0.2.2\":2}", t27);
        seedDailyStats("2026-12-27", 3, 4, 2, t27, 3, t27, "{\"macos\":1,\"windows\":2}", "{\"0.2.2\":3}", t27);

        seedDailyActive("2026-12-27", "u-alice", "alice", "heartbeat", "0.2.2", "macos", "arm64", "[\"dev-a\"]", 1, t27 - 3600_000L, t27);
        seedDailyActive("2026-12-27", "u-bob", "bob", "client_config", null, "windows", "x64", "[\"legacy\"]", 1, t27 - 1800_000L, t27 - 600_000L);
        seedDailyActive("2026-12-27", "u-formula", "evil", "heartbeat", "0.2.2", "windows", "x64", "[\"dev-e\"]", 1, t27 - 900_000L, t27 - 300_000L);
        seedDailyActive("2026-12-26", "u-alice", "alice", "heartbeat", "0.2.2", "macos", "arm64", "[\"dev-a\"]", 1, t27 - 86_400_000L, t27 - 86_400_000L);

        // Live heartbeat today (2026-12-28)
        mvc.perform(post("/tpcoworkapi/client/heartbeat")
                        .header("Authorization", "Bearer alice-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceId\":\"dev-a\",\"appVersion\":\"0.2.3\",\"platform\":\"macos\",\"arch\":\"arm64\"}"))
                .andExpect(status().isOk());

        // Auth checks across new endpoints
        mvc.perform(get("/tpcoworkapi/admin/online-users/history")).andExpect(status().isUnauthorized());
        mvc.perform(get("/tpcoworkapi/admin/online-users/history").header("Authorization", "Bearer alice-token"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/tpcoworkapi/admin/online-users/daily-users").header("Authorization", "Bearer alice-token"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/tpcoworkapi/admin/online-users/export").param("type", "summary")
                        .header("Authorization", "Bearer alice-token"))
                .andExpect(status().isForbidden());

        // Real-time dashboard exposes todayPeakOnlineUsers & todayPeakOnlineAt
        mvc.perform(get("/tpcoworkapi/admin/online-users").header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.summary.todayPeakOnlineUsers").value(1))
                .andExpect(jsonPath("$.data.summary.todayPeakOnlineAt").value(nowMs.get()));

        // History endpoint validation
        mvc.perform(get("/tpcoworkapi/admin/online-users/history")
                        .param("startDate", "2026-02-30")
                        .param("endDate", "2026-03-05")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/tpcoworkapi/admin/online-users/history")
                        .param("startDate", "2025-01-01")
                        .param("endDate", "2026-12-28")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isBadRequest());

        // History endpoint returns continuous 3-day range + KPIs + live today merge
        mvc.perform(get("/tpcoworkapi/admin/online-users/history")
                        .param("startDate", "2026-12-26")
                        .param("endDate", "2026-12-28")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.dayCount").value(3))
                .andExpect(jsonPath("$.data.retentionDays").value(365))
                .andExpect(jsonPath("$.data.days", hasSize(3)))
                .andExpect(jsonPath("$.data.days[2].date").value("2026-12-28"))
                .andExpect(jsonPath("$.data.days[2].dauUsers").value(1))
                .andExpect(jsonPath("$.data.days[2].peakOnlineUsers").value(1))
                .andExpect(jsonPath("$.data.summary.maxDau").value(3))
                .andExpect(jsonPath("$.data.summary.maxDauDate").value("2026-12-27"))
                .andExpect(jsonPath("$.data.summary.peakOnlineUsers").value(2))
                .andExpect(jsonPath("$.data.summary.peakOnlineDate").value("2026-12-27"))
                .andExpect(jsonPath("$.data.summary.totalUniqueUsers").value(3));

        // Daily users endpoint: LEFT JOIN display_name/department/role, search, filter, recent7dActive
        mvc.perform(get("/tpcoworkapi/admin/online-users/daily-users")
                        .param("date", "2026-12-27")
                        .param("search", "权益")
                        .param("page", "1")
                        .param("pageSize", "20")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].username").value("alice"))
                .andExpect(jsonPath("$.data.items[0].displayName").value("张伟"))
                .andExpect(jsonPath("$.data.items[0].department").value("权益研究部"))
                .andExpect(jsonPath("$.data.items[0].recent7dActive", hasSize(7)))
                .andExpect(jsonPath("$.data.items[0].recent7dActive[5]").value(true))
                .andExpect(jsonPath("$.data.items[0].recent7dActive[6]").value(true))
                .andExpect(jsonPath("$.data.items[0].recent7dActive[0]").value(false))
                .andExpect(jsonPath("$.data.departments", hasSize(3)));

        // Daily users pageSize bounds check
        mvc.perform(get("/tpcoworkapi/admin/online-users/daily-users")
                        .param("date", "2026-12-27")
                        .param("pageSize", "101")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isBadRequest());

        // Export summary CSV: BOM + headers + UTF-8 filename* + no-store
        MvcResult summaryCsv = mvc.perform(get("/tpcoworkapi/admin/online-users/export")
                        .param("type", "summary")
                        .param("startDate", "2026-12-26")
                        .param("endDate", "2026-12-28")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Type", "text/csv; charset=UTF-8"))
                .andExpect(header().string("Content-Disposition", containsString("filename=\"online-users-summary-2026-12-26_2026-12-28.csv\"")))
                .andExpect(header().string("Content-Disposition", containsString("filename*=UTF-8''")))
                .andReturn();
        byte[] summaryBytes = summaryCsv.getResponse().getContentAsByteArray();
        assertTrue(summaryBytes.length > 3);
        assertEquals((byte) 0xEF, summaryBytes[0]);
        assertEquals((byte) 0xBB, summaryBytes[1]);
        assertEquals((byte) 0xBF, summaryBytes[2]);
        String summaryText = new String(summaryBytes, 3, summaryBytes.length - 3, StandardCharsets.UTF_8);
        assertTrue(summaryText.startsWith("日期,星期,日活人数(DAU)"));
        assertTrue(summaryText.contains("2026-12-27,周日,3,2,11:15:00,3,4,66.7%,33.3%,0.0%,0.0%"));

        // Export daily-users CSV: neutralizes formula injection (= and +)
        MvcResult dailyCsv = mvc.perform(get("/tpcoworkapi/admin/online-users/export")
                        .param("type", "daily-users")
                        .param("date", "2026-12-27")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andReturn();
        byte[] dailyBytes = dailyCsv.getResponse().getContentAsByteArray();
        assertEquals((byte) 0xEF, dailyBytes[0]);
        assertEquals((byte) 0xBB, dailyBytes[1]);
        assertEquals((byte) 0xBF, dailyBytes[2]);
        String dailyText = new String(dailyBytes, 3, dailyBytes.length - 3, StandardCharsets.UTF_8);
        assertTrue(dailyText.contains("'=CMD|' /C calc'!A0"), "Leading = must be neutralized with leading quote");
        assertTrue(dailyText.contains("'+信息技术部"), "Leading + must be neutralized with leading quote");

        // Export range-users > 90 days rejected with 400
        mvc.perform(get("/tpcoworkapi/admin/online-users/export")
                        .param("type", "range-users")
                        .param("startDate", "2026-09-01")
                        .param("endDate", "2026-12-28")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message", containsString("90")));

        // Direct CSV formula neutralization helper edge cases
        assertEquals("'-1+1", OnlineUsersArchiveService.escapeCsvCell("-1+1"));
        assertEquals("'@SUM(A1)", OnlineUsersArchiveService.escapeCsvCell("@SUM(A1)"));
        assertEquals("'\t=1+1", OnlineUsersArchiveService.escapeCsvCell("\t=1+1"));
        assertEquals("' =1+1", OnlineUsersArchiveService.escapeCsvCell(" =1+1"));
        assertEquals("\"a,\"\"b\"\"\"", OnlineUsersArchiveService.escapeCsvCell("a,\"b\""));
    }

    private void putSession(String userId, String username, String deviceId, String source, String status,
                            String appVersion, String platform, String arch, long onlineSince, long lastSeenAt) {
        CoworkClientSession s = new CoworkClientSession();
        s.setId(userId + "|" + deviceId);
        s.setUserId(userId);
        s.setUsername(username);
        s.setDeviceId(deviceId);
        s.setSource(source);
        s.setStatus(status);
        s.setAppVersion(appVersion);
        s.setPlatform(platform);
        s.setArch(arch);
        s.setOnlineSince(onlineSince);
        s.setLastSeenAt(lastSeenAt);
        s.setCreatedAt(onlineSince);
        s.setUpdatedAt(lastSeenAt);
        sessionStore.put(userId + "|" + deviceId, s);
    }

    private void seedDailyActive(String statDate, String userId, String username, String source,
                                 String appVersion, String platform, String arch, String deviceIdsJson,
                                 int deviceCount, long firstSeenAt, long lastSeenAt) {
        ActiveRow r = new ActiveRow();
        r.statDate = statDate;
        r.userId = userId;
        r.username = username;
        r.source = source;
        r.appVersion = appVersion;
        r.platform = platform;
        r.arch = arch;
        r.deviceIdsJson = deviceIdsJson;
        r.deviceCount = deviceCount;
        r.firstSeenAt = firstSeenAt;
        r.lastSeenAt = lastSeenAt;
        r.heartbeatCount = 1;
        r.updatedAt = lastSeenAt;
        dailyActiveStore.put(statDate + "|" + userId, r);
    }

    private void seedDailyStats(String statDate, int dau, int activeDevices, int peakUsers, Long peakAt,
                                int peakDevices, Long peakDevicesAt, String platJson, String verJson, Long reconciledAt) {
        StatsRow s = new StatsRow();
        s.statDate = statDate;
        s.dauUsers = dau;
        s.activeDevices = activeDevices;
        s.peakOnlineUsers = peakUsers;
        s.peakOnlineAt = peakAt;
        s.peakOnlineDevices = peakDevices;
        s.peakDevicesAt = peakDevicesAt;
        s.platformDistJson = platJson;
        s.versionDistJson = verJson;
        s.reconciledAt = reconciledAt;
        s.updatedAt = peakAt == null ? nowMs.get() : peakAt.longValue();
        dailyStatsStore.put(statDate, s);
    }

    private final class FakeArchiveJdbcTemplate extends JdbcTemplate {
        @Override
        public int update(String sql, Object... args) {
            if (sql.contains("INTO `cowork_daily_active_users`")) {
                activeUpsertCount.incrementAndGet();
                return simulateUpsertDailyActive(args);
            }
            if (sql.contains("INTO `cowork_daily_online_stats`") && sql.contains("`reconciled_at` = VALUES(`reconciled_at`)")) {
                return simulateReconcileStats(args);
            }
            if (sql.contains("INTO `cowork_daily_online_stats`")) {
                return simulateSampleStats(args);
            }
            if (sql.startsWith("DELETE FROM `cowork_daily_active_users`")) {
                deleteActiveCallCount.incrementAndGet();
                String cutoff = (String) args[0];
                int limit = ((Number) args[1]).intValue();
                int removed = 0;
                Iterator<Map.Entry<String, ActiveRow>> it = dailyActiveStore.entrySet().iterator();
                while (it.hasNext() && removed < limit) {
                    if (it.next().getValue().statDate.compareTo(cutoff) < 0) {
                        it.remove();
                        removed++;
                    }
                }
                return removed;
            }
            if (sql.startsWith("DELETE FROM `cowork_daily_online_stats`")) {
                deleteStatsCallCount.incrementAndGet();
                return 0;
            }
            return 0;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            if (requiredType == Long.class) {
                if (sql.contains("COUNT(DISTINCT `user_id`)")) {
                    String start = (String) args[0];
                    String end = (String) args[1];
                    return (T) Long.valueOf(dailyActiveStore.values().stream()
                            .filter(r -> r.statDate.compareTo(start) >= 0 && r.statDate.compareTo(end) <= 0)
                            .map(r -> r.userId).distinct().count());
                }
                if (sql.startsWith("SELECT COUNT(*) FROM `cowork_daily_active_users`")) {
                    return (T) Long.valueOf(filterJoinedRows(sql, args, false).size());
                }
                return (T) Long.valueOf(0L);
            }
            return null;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
            if (elementType == String.class) {
                if (sql.contains("FROM `cowork_daily_online_stats`") && sql.contains("`reconciled_at` IS NULL")) {
                    String from = (String) args[0];
                    String before = (String) args[1];
                    return (List<T>) dailyStatsStore.values().stream()
                            .filter(s -> s.statDate.compareTo(from) >= 0 && s.statDate.compareTo(before) < 0 && s.reconciledAt == null)
                            .map(s -> s.statDate).sorted().collect(Collectors.toList());
                }
                if (sql.contains("SELECT DISTINCT u.`department`")) {
                    String date = (String) args[0];
                    return (List<T>) dailyActiveStore.values().stream()
                            .filter(r -> date.equals(r.statDate))
                            .map(r -> userDirectory.get(r.userId))
                            .filter(Objects::nonNull)
                            .map(Users::getDepartment)
                            .filter(d -> d != null && !d.trim().isEmpty())
                            .distinct().sorted().collect(Collectors.toList());
                }
            }
            return Collections.emptyList();
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
            try {
                if (sql.startsWith("SELECT `device_ids_json`, `source`")) {
                    ActiveRow row = dailyActiveStore.get(args[0] + "|" + args[1]);
                    if (row == null) return Collections.emptyList();
                    return Collections.singletonList(mapper.mapRow(rsForActiveMeta(row), 0));
                }
                if (sql.startsWith("SELECT `reconciled_at` FROM `cowork_daily_online_stats`")) {
                    StatsRow row = dailyStatsStore.get(args[0]);
                    if (row == null) return Collections.emptyList();
                    ResultSet rs = mock(ResultSet.class);
                    if (row.reconciledAt == null) {
                        when(rs.getLong("reconciled_at")).thenReturn(0L);
                        when(rs.wasNull()).thenReturn(true);
                    } else {
                        when(rs.getLong("reconciled_at")).thenReturn(row.reconciledAt.longValue());
                        when(rs.wasNull()).thenReturn(false);
                    }
                    return Collections.singletonList(mapper.mapRow(rs, 0));
                }
                if (sql.contains("FROM `cowork_daily_online_stats` WHERE `stat_date` = ?")) {
                    StatsRow row = dailyStatsStore.get(args[0]);
                    if (row == null) return Collections.emptyList();
                    return Collections.singletonList(mapper.mapRow(rsForStats(row), 0));
                }
                if (sql.contains("FROM `cowork_daily_online_stats` WHERE `stat_date` >= ? AND `stat_date` <= ?")) {
                    String start = (String) args[0];
                    String end = (String) args[1];
                    List<T> out = new ArrayList<>();
                    List<StatsRow> matched = dailyStatsStore.values().stream()
                            .filter(s -> s.statDate.compareTo(start) >= 0 && s.statDate.compareTo(end) <= 0)
                            .sorted(Comparator.comparing(s -> s.statDate))
                            .collect(Collectors.toList());
                    for (int i = 0; i < matched.size(); i++) {
                        out.add(mapper.mapRow(rsForStats(matched.get(i)), i));
                    }
                    return out;
                }
                if (sql.startsWith("SELECT `user_id`, `platform`, `app_version`, `device_count`")) {
                    String date = (String) args[0];
                    List<T> out = new ArrayList<>();
                    List<ActiveRow> matched = dailyActiveStore.values().stream()
                            .filter(r -> date.equals(r.statDate)).collect(Collectors.toList());
                    for (int i = 0; i < matched.size(); i++) {
                        ActiveRow r = matched.get(i);
                        ResultSet rs = mock(ResultSet.class);
                        when(rs.getString("user_id")).thenReturn(r.userId);
                        when(rs.getString("platform")).thenReturn(r.platform);
                        when(rs.getString("app_version")).thenReturn(r.appVersion);
                        when(rs.getInt("device_count")).thenReturn(r.deviceCount);
                        out.add(mapper.mapRow(rs, i));
                    }
                    return out;
                }
                if (sql.startsWith("SELECT `user_id`, `stat_date` FROM `cowork_daily_active_users`")) {
                    String start = (String) args[0];
                    String end = (String) args[1];
                    Set<String> ids = new HashSet<>();
                    for (int i = 2; i < args.length; i++) {
                        ids.add(String.valueOf(args[i]));
                    }
                    List<T> out = new ArrayList<>();
                    int idx = 0;
                    for (ActiveRow r : dailyActiveStore.values()) {
                        if (ids.contains(r.userId) && r.statDate.compareTo(start) >= 0 && r.statDate.compareTo(end) <= 0) {
                            ResultSet rs = mock(ResultSet.class);
                            when(rs.getString("user_id")).thenReturn(r.userId);
                            when(rs.getString("stat_date")).thenReturn(r.statDate);
                            out.add(mapper.mapRow(rs, idx++));
                        }
                    }
                    return out;
                }
                if (sql.contains("LEFT JOIN `users` u ON u.`id` = d.`user_id`")) {
                    boolean paged = sql.contains("LIMIT ? OFFSET ?");
                    List<ActiveRow> matched = filterJoinedRows(sql, args, paged);
                    List<T> out = new ArrayList<>();
                    for (int i = 0; i < matched.size(); i++) {
                        out.add(mapper.mapRow(rsForJoined(matched.get(i)), i));
                    }
                    return out;
                }
                return Collections.emptyList();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    private int simulateUpsertDailyActive(Object[] args) {
        String statDate = (String) args[0];
        String userId = (String) args[1];
        String username = (String) args[2];
        String source = (String) args[3];
        String appVersion = (String) args[4];
        String platform = (String) args[5];
        String arch = (String) args[6];
        String clientIp = (String) args[7];
        String deviceIdsJson = (String) args[8];
        int deviceCount = ((Number) args[9]).intValue();
        long firstSeenAt = ((Number) args[10]).longValue();
        long lastSeenAt = ((Number) args[11]).longValue();
        long updatedAt = ((Number) args[12]).longValue();
        int hbIncrement = ((Number) args[13]).intValue();

        String key = statDate + "|" + userId;
        ActiveRow cur = dailyActiveStore.get(key);
        if (cur == null) {
            ActiveRow created = new ActiveRow();
            created.statDate = statDate;
            created.userId = userId;
            created.username = username;
            created.source = source;
            created.appVersion = appVersion;
            created.platform = platform;
            created.arch = arch;
            created.clientIp = clientIp;
            created.deviceIdsJson = deviceIdsJson;
            created.deviceCount = deviceCount;
            created.firstSeenAt = firstSeenAt;
            created.lastSeenAt = lastSeenAt;
            created.heartbeatCount = 1;
            created.updatedAt = updatedAt;
            dailyActiveStore.put(key, created);
            return 1;
        }
        // Strictly emulate MySQL 5.7 left-to-right ON DUPLICATE KEY UPDATE evaluation!
        if (username != null && !username.isEmpty()) cur.username = username;
        if ("heartbeat".equals(source)) {
            if (appVersion != null && !appVersion.isEmpty()) cur.appVersion = appVersion;
            if (platform != null && !platform.isEmpty() && !"unknown".equals(platform)) cur.platform = platform;
            if (arch != null && !arch.isEmpty()) cur.arch = arch;
            if (clientIp != null && !clientIp.isEmpty()) cur.clientIp = clientIp;
        } else {
            if (!("heartbeat".equals(cur.source) && cur.appVersion != null && !cur.appVersion.isEmpty())
                    && appVersion != null && !appVersion.isEmpty()) {
                cur.appVersion = appVersion;
            }
            if (!("heartbeat".equals(cur.source) && cur.platform != null && !cur.platform.isEmpty() && !"unknown".equals(cur.platform))
                    && platform != null && !platform.isEmpty() && !"unknown".equals(platform)) {
                cur.platform = platform;
            }
            if (!("heartbeat".equals(cur.source) && cur.arch != null && !cur.arch.isEmpty())
                    && arch != null && !arch.isEmpty()) {
                cur.arch = arch;
            }
            if (!("heartbeat".equals(cur.source) && cur.clientIp != null && !cur.clientIp.isEmpty())
                    && clientIp != null && !clientIp.isEmpty()) {
                cur.clientIp = clientIp;
            }
        }
        if (!("heartbeat".equals(cur.source) && !"heartbeat".equals(source))) {
            if (deviceCount >= cur.deviceCount || (cur.deviceIdsJson != null && cur.deviceIdsJson.contains("\"legacy\""))) {
                cur.deviceIdsJson = deviceIdsJson;
            }
            cur.deviceCount = Math.max(cur.deviceCount, deviceCount);
        }
        cur.source = ("heartbeat".equals(cur.source) || "heartbeat".equals(source)) ? "heartbeat" : source;
        cur.firstSeenAt = Math.min(cur.firstSeenAt, firstSeenAt);
        cur.lastSeenAt = Math.max(cur.lastSeenAt, lastSeenAt);
        cur.heartbeatCount += hbIncrement;
        cur.updatedAt = Math.max(cur.updatedAt, updatedAt);
        return 2;
    }

    private int simulateSampleStats(Object[] args) {
        String statDate = (String) args[0];
        int dauUsers = ((Number) args[1]).intValue();
        int activeDevices = ((Number) args[2]).intValue();
        int peakUsers = ((Number) args[3]).intValue();
        Long peakOnlineAt = (Long) args[4];
        int peakDevices = ((Number) args[5]).intValue();
        Long peakDevicesAt = (Long) args[6];
        String platJson = (String) args[7];
        String verJson = (String) args[8];
        long updatedAt = ((Number) args[9]).longValue();

        StatsRow cur = dailyStatsStore.get(statDate);
        if (cur == null) {
            StatsRow created = new StatsRow();
            created.statDate = statDate;
            created.dauUsers = dauUsers;
            created.activeDevices = activeDevices;
            created.peakOnlineUsers = peakUsers;
            created.peakOnlineAt = peakOnlineAt;
            created.peakOnlineDevices = peakDevices;
            created.peakDevicesAt = peakDevicesAt;
            created.platformDistJson = platJson;
            created.versionDistJson = verJson;
            created.reconciledAt = null;
            created.updatedAt = updatedAt;
            dailyStatsStore.put(statDate, created);
            return 1;
        }
        cur.dauUsers = Math.max(cur.dauUsers, dauUsers);
        cur.activeDevices = Math.max(cur.activeDevices, activeDevices);
        if (peakUsers > cur.peakOnlineUsers) cur.peakOnlineAt = peakOnlineAt;
        cur.peakOnlineUsers = Math.max(cur.peakOnlineUsers, peakUsers);
        if (peakDevices > cur.peakOnlineDevices) cur.peakDevicesAt = peakDevicesAt;
        cur.peakOnlineDevices = Math.max(cur.peakOnlineDevices, peakDevices);
        cur.platformDistJson = platJson;
        cur.versionDistJson = verJson;
        cur.updatedAt = Math.max(cur.updatedAt, updatedAt);
        return 2;
    }

    private int simulateReconcileStats(Object[] args) {
        String statDate = (String) args[0];
        int dauUsers = ((Number) args[1]).intValue();
        int activeDevices = ((Number) args[2]).intValue();
        String platJson = (String) args[3];
        String verJson = (String) args[4];
        long reconciledAt = ((Number) args[5]).longValue();
        long updatedAt = ((Number) args[6]).longValue();

        StatsRow cur = dailyStatsStore.get(statDate);
        if (cur == null) {
            StatsRow created = new StatsRow();
            created.statDate = statDate;
            created.dauUsers = dauUsers;
            created.activeDevices = activeDevices;
            created.peakOnlineUsers = 0;
            created.peakOnlineAt = null;
            created.peakOnlineDevices = 0;
            created.peakDevicesAt = null;
            created.platformDistJson = platJson;
            created.versionDistJson = verJson;
            created.reconciledAt = Long.valueOf(reconciledAt);
            created.updatedAt = updatedAt;
            dailyStatsStore.put(statDate, created);
            return 1;
        }
        cur.dauUsers = Math.max(dauUsers, cur.peakOnlineUsers);
        cur.activeDevices = Math.max(activeDevices, cur.peakOnlineDevices);
        cur.platformDistJson = platJson;
        cur.versionDistJson = verJson;
        cur.reconciledAt = Long.valueOf(reconciledAt);
        cur.updatedAt = updatedAt;
        return 2;
    }

    private List<ActiveRow> filterJoinedRows(String sql, Object[] args, boolean paged) {
        int idx = 0;
        String exactDate = null;
        String startDate = null;
        String endDate = null;
        if (sql.contains("d.`stat_date` = ?")) {
            exactDate = (String) args[idx++];
        } else {
            startDate = (String) args[idx++];
            endDate = (String) args[idx++];
        }
        String searchPattern = null;
        if (sql.contains("LIKE ? ESCAPE '!'")) {
            String raw = (String) args[idx];
            idx += 3;
            searchPattern = raw.substring(1, raw.length() - 1).replace("!%", "%").replace("!_", "_").replace("!!", "!");
        }
        String dept = null;
        if (sql.contains("u.`department` = ?")) {
            dept = (String) args[idx++];
        }
        String platform = null;
        boolean unknownPlatform = sql.contains("LOWER(d.`platform`) = 'unknown'");
        if (!unknownPlatform && sql.contains("LOWER(d.`platform`) = ?")) {
            platform = (String) args[idx++];
        }
        String cursorDate = null;
        Long cursorLastSeen = null;
        String cursorUserId = null;
        if (sql.contains("AND (d.`stat_date` < ? OR (d.`stat_date` = ? AND d.`last_seen_at` < ?)")) {
            cursorDate = (String) args[idx];
            cursorLastSeen = (Long) args[idx + 2];
            cursorUserId = (String) args[idx + 5];
            idx += 6;
        }
        final String fDate = exactDate;
        final String fStart = startDate;
        final String fEnd = endDate;
        final String fSearch = searchPattern;
        final String fDept = dept;
        final String fPlat = platform;
        final String fCursorDate = cursorDate;
        final Long fCursorLastSeen = cursorLastSeen;
        final String fCursorUserId = cursorUserId;

        List<ActiveRow> list = dailyActiveStore.values().stream()
                .filter(r -> fDate != null ? fDate.equals(r.statDate) : (r.statDate.compareTo(fStart) >= 0 && r.statDate.compareTo(fEnd) <= 0))
                .filter(r -> {
                    Users u = userDirectory.get(r.userId);
                    if (fSearch != null) {
                        String uname = r.username == null ? "" : r.username.toLowerCase(Locale.ROOT);
                        String dname = u == null || u.getDisplayName() == null ? "" : u.getDisplayName().toLowerCase(Locale.ROOT);
                        String ud = u == null || u.getDepartment() == null ? "" : u.getDepartment().toLowerCase(Locale.ROOT);
                        if (!uname.contains(fSearch) && !dname.contains(fSearch) && !ud.contains(fSearch)) return false;
                    }
                    if (fDept != null) {
                        if (u == null || !fDept.equals(u.getDepartment())) return false;
                    }
                    if (unknownPlatform) {
                        if (r.platform != null && !r.platform.isEmpty() && !"unknown".equalsIgnoreCase(r.platform)) return false;
                    } else if (fPlat != null) {
                        if (r.platform == null || !fPlat.equalsIgnoreCase(r.platform)) return false;
                    }
                    if (fCursorDate != null) {
                        int dCmp = r.statDate.compareTo(fCursorDate);
                        if (dCmp > 0) return false;
                        if (dCmp == 0) {
                            if (r.lastSeenAt > fCursorLastSeen.longValue()) return false;
                            if (r.lastSeenAt == fCursorLastSeen.longValue() && r.userId.compareTo(fCursorUserId) <= 0) return false;
                        }
                    }
                    return true;
                })
                .sorted(Comparator.comparing((ActiveRow r) -> r.statDate, Comparator.reverseOrder())
                        .thenComparing(r -> Long.valueOf(r.lastSeenAt), Comparator.reverseOrder())
                        .thenComparing(r -> r.userId))
                .collect(Collectors.toList());

        if (paged) {
            int limit = ((Number) args[idx]).intValue();
            long offset = ((Number) args[idx + 1]).longValue();
            if (offset >= list.size() || offset < 0) return Collections.emptyList();
            return list.subList((int) offset, Math.min(list.size(), (int) offset + limit));
        }
        if (sql.endsWith("LIMIT ?")) {
            int limit = ((Number) args[idx]).intValue();
            return list.subList(0, Math.min(list.size(), limit));
        }
        return list;
    }

    private ResultSet rsForActiveMeta(ActiveRow r) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("device_ids_json")).thenReturn(r.deviceIdsJson);
        when(rs.getString("source")).thenReturn(r.source);
        when(rs.getString("app_version")).thenReturn(r.appVersion);
        when(rs.getString("platform")).thenReturn(r.platform);
        when(rs.getString("arch")).thenReturn(r.arch);
        return rs;
    }

    private ResultSet rsForStats(StatsRow s) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("stat_date")).thenReturn(s.statDate);
        when(rs.getInt("dau_users")).thenReturn(s.dauUsers);
        when(rs.getInt("active_devices")).thenReturn(s.activeDevices);
        when(rs.getInt("peak_online_users")).thenReturn(s.peakOnlineUsers);
        when(rs.getInt("peak_online_devices")).thenReturn(s.peakOnlineDevices);
        when(rs.getString("platform_dist_json")).thenReturn(s.platformDistJson);
        when(rs.getString("version_dist_json")).thenReturn(s.versionDistJson);
        final boolean[] lastWasNull = {false};
        when(rs.getLong(anyString())).thenAnswer(inv -> {
            String col = inv.getArgument(0);
            Long val;
            if ("peak_online_at".equals(col)) val = s.peakOnlineAt;
            else if ("peak_devices_at".equals(col)) val = s.peakDevicesAt;
            else if ("reconciled_at".equals(col)) val = s.reconciledAt;
            else val = Long.valueOf(0L);
            lastWasNull[0] = (val == null);
            return val == null ? 0L : val.longValue();
        });
        when(rs.wasNull()).thenAnswer(inv -> Boolean.valueOf(lastWasNull[0]));
        return rs;
    }

    private ResultSet rsForJoined(ActiveRow r) throws Exception {
        Users u = userDirectory.get(r.userId);
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("stat_date")).thenReturn(r.statDate);
        when(rs.getString("user_id")).thenReturn(r.userId);
        when(rs.getString("username")).thenReturn(r.username);
        when(rs.getString("display_name")).thenReturn(u == null ? null : u.getDisplayName());
        when(rs.getString("department")).thenReturn(u == null ? null : u.getDepartment());
        when(rs.getString("role")).thenReturn(u == null ? null : u.getRole());
        when(rs.getString("source")).thenReturn(r.source);
        when(rs.getString("app_version")).thenReturn(r.appVersion);
        when(rs.getString("platform")).thenReturn(r.platform);
        when(rs.getString("arch")).thenReturn(r.arch);
        when(rs.getString("client_ip")).thenReturn(r.clientIp);
        when(rs.getString("device_ids_json")).thenReturn(r.deviceIdsJson);
        when(rs.getInt("device_count")).thenReturn(r.deviceCount);
        when(rs.getLong("first_seen_at")).thenReturn(r.firstSeenAt);
        when(rs.getLong("last_seen_at")).thenReturn(r.lastSeenAt);
        when(rs.getInt("heartbeat_count")).thenReturn(r.heartbeatCount);
        return rs;
    }

    @SuppressWarnings("unchecked")
    private CoworkClientSessionMapper mockSessionMapper() {
        CoworkClientSessionMapper mapper = mock(CoworkClientSessionMapper.class);
        when(mapper.insert(any(CoworkClientSession.class))).thenAnswer(inv -> {
            CoworkClientSession row = copy(inv.getArgument(0));
            sessionStore.put(row.getUserId() + "|" + row.getDeviceId(), row);
            return 1;
        });
        when(mapper.selectOne(any())).thenAnswer(inv -> {
            LambdaQueryWrapper<CoworkClientSession> w = inv.getArgument(0);
            return sessionStore.values().stream()
                    .filter(r -> matchesWhere(r, w.getSqlSegment(), w.getParamNameValuePairs()))
                    .map(OnlineUsersArchiveContractTest::copy).findFirst().orElse(null);
        });
        when(mapper.selectList(any())).thenAnswer(inv -> {
            LambdaQueryWrapper<CoworkClientSession> w = inv.getArgument(0);
            return sessionStore.values().stream()
                    .filter(r -> matchesWhere(r, w.getSqlSegment(), w.getParamNameValuePairs()))
                    .map(OnlineUsersArchiveContractTest::copy).collect(Collectors.toList());
        });
        when(mapper.update(isNull(), any())).thenAnswer(inv -> {
            LambdaUpdateWrapper<CoworkClientSession> w = inv.getArgument(1);
            int updated = 0;
            for (CoworkClientSession r : sessionStore.values()) {
                if (matchesWhere(r, w.getSqlSegment(), w.getParamNameValuePairs())) {
                    applySet(r, w.getSqlSet(), w.getParamNameValuePairs());
                    updated++;
                }
            }
            return updated;
        });
        return mapper;
    }

    private static final Pattern WHERE_PATTERN = Pattern.compile("([a-z_]+)\\s*(=|>=)\\s*#\\{[^}]*\\.([^}.]+)\\}");

    private static boolean matchesWhere(CoworkClientSession row, String sqlSegment, Map<String, Object> params) {
        if (sqlSegment == null || sqlSegment.trim().isEmpty()) return true;
        Matcher m = WHERE_PATTERN.matcher(sqlSegment);
        while (m.find()) {
            String col = m.group(1);
            String op = m.group(2);
            Object val = params.get(m.group(3));
            if ("user_id".equals(col) && !Objects.equals(row.getUserId(), val)) return false;
            if ("device_id".equals(col) && !Objects.equals(row.getDeviceId(), val)) return false;
            if ("source".equals(col) && !Objects.equals(row.getSource(), val)) return false;
            if ("status".equals(col) && !Objects.equals(row.getStatus(), val)) return false;
            if ("last_seen_at".equals(col) && ">=".equals(op)) {
                if (row.getLastSeenAt() == null || !(val instanceof Number)
                        || row.getLastSeenAt().longValue() < ((Number) val).longValue()) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void applySet(CoworkClientSession target, String sqlSet, Map<String, Object> params) {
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
                if (start >= 0 && end > start) val = params.get(placeholder.substring(start + 1, end));
            }
            if ("username".equals(col)) target.setUsername((String) val);
            else if ("source".equals(col)) target.setSource((String) val);
            else if ("status".equals(col)) target.setStatus((String) val);
            else if ("app_version".equals(col)) target.setAppVersion((String) val);
            else if ("platform".equals(col)) target.setPlatform((String) val);
            else if ("arch".equals(col)) target.setArch((String) val);
            else if ("client_ip".equals(col)) target.setClientIp((String) val);
            else if ("user_agent".equals(col)) target.setUserAgent((String) val);
            else if ("online_since".equals(col)) target.setOnlineSince((Long) val);
            else if ("last_seen_at".equals(col)) target.setLastSeenAt((Long) val);
            else if ("offline_at".equals(col)) target.setOfflineAt((Long) val);
            else if ("updated_at".equals(col)) target.setUpdatedAt((Long) val);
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
}
