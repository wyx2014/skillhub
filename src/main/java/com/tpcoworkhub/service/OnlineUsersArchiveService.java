package com.tpcoworkhub.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.entity.CoworkClientSession;
import com.tpcoworkhub.mapper.CoworkClientSessionMapper;
import lombok.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import javax.annotation.PreDestroy;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Persists daily active user archives ({@code cowork_daily_active_users}) and permanent daily
 * online trend summaries ({@code cowork_daily_online_stats}) using Asia/Shanghai business days.
 * All writes are isolated from live heartbeat/client-config responses and strictly follow
 * MySQL 5.7 left-to-right {@code ON DUPLICATE KEY UPDATE} evaluation order.
 */
@Service
public class OnlineUsersArchiveService {
    private static final Logger log = LoggerFactory.getLogger(OnlineUsersArchiveService.class);

    public static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    public static final int DEFAULT_RETENTION_DAYS = 365;
    public static final int DEFAULT_HISTORY_DAYS = 30;
    public static final int MAX_HISTORY_SPAN_DAYS = 366;
    public static final int MAX_RANGE_EXPORT_DAYS = 90;
    public static final int MAX_PAGE_SIZE = 100;
    public static final long ACTIVITY_THROTTLE_MS = 5L * 60L * 1000L;

    static final int EXPORT_BATCH_SIZE = 2000;
    private static final int MAX_DEVICES_PER_USER_DAY = 50;
    private static final int MAX_THROTTLE_ENTRIES = 100_000;
    private static final int PRUNE_BATCH_SIZE = 5000;
    private static final int MAX_PRUNE_BATCHES = 20;
    private static final int MAX_RECONCILE_LOOKBACK_DAYS = 30;
    private static final int USER_LOCK_STRIPES = 64;

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("uuuu-MM-dd")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter TIME_HMS_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter DATETIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern STRICT_DATE_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");

    static final String UPSERT_DAILY_ACTIVE_SQL =
            "INSERT INTO `cowork_daily_active_users` (" +
                    "`stat_date`, `user_id`, `username`, `source`, `app_version`, `platform`, `arch`, `client_ip`, " +
                    "`device_ids_json`, `device_count`, `first_seen_at`, `last_seen_at`, `heartbeat_count`, `updated_at`" +
                    ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?) " +
                    "ON DUPLICATE KEY UPDATE " +
                    "`username` = IF(VALUES(`username`) IS NOT NULL AND VALUES(`username`) <> '', VALUES(`username`), `username`), " +
                    "`app_version` = IF(" +
                    "  VALUES(`source`) = 'heartbeat', " +
                    "  IF(VALUES(`app_version`) IS NOT NULL AND VALUES(`app_version`) <> '', VALUES(`app_version`), `app_version`), " +
                    "  IF(`source` = 'heartbeat' AND `app_version` IS NOT NULL AND `app_version` <> '', `app_version`, " +
                    "    IF(VALUES(`app_version`) IS NOT NULL AND VALUES(`app_version`) <> '', VALUES(`app_version`), `app_version`))" +
                    "), " +
                    "`platform` = IF(" +
                    "  VALUES(`source`) = 'heartbeat', " +
                    "  IF(VALUES(`platform`) IS NOT NULL AND VALUES(`platform`) <> '' AND VALUES(`platform`) <> 'unknown', VALUES(`platform`), `platform`), " +
                    "  IF(`source` = 'heartbeat' AND `platform` IS NOT NULL AND `platform` <> '' AND `platform` <> 'unknown', `platform`, " +
                    "    IF(VALUES(`platform`) IS NOT NULL AND VALUES(`platform`) <> '' AND VALUES(`platform`) <> 'unknown', VALUES(`platform`), `platform`))" +
                    "), " +
                    "`arch` = IF(" +
                    "  VALUES(`source`) = 'heartbeat', " +
                    "  IF(VALUES(`arch`) IS NOT NULL AND VALUES(`arch`) <> '', VALUES(`arch`), `arch`), " +
                    "  IF(`source` = 'heartbeat' AND `arch` IS NOT NULL AND `arch` <> '', `arch`, " +
                    "    IF(VALUES(`arch`) IS NOT NULL AND VALUES(`arch`) <> '', VALUES(`arch`), `arch`))" +
                    "), " +
                    "`client_ip` = IF(" +
                    "  VALUES(`source`) = 'heartbeat', " +
                    "  IF(VALUES(`client_ip`) IS NOT NULL AND VALUES(`client_ip`) <> '', VALUES(`client_ip`), `client_ip`), " +
                    "  IF(`source` = 'heartbeat' AND `client_ip` IS NOT NULL AND `client_ip` <> '', `client_ip`, " +
                    "    IF(VALUES(`client_ip`) IS NOT NULL AND VALUES(`client_ip`) <> '', VALUES(`client_ip`), `client_ip`))" +
                    "), " +
                    "`device_ids_json` = IF(" +
                    "  `source` = 'heartbeat' AND VALUES(`source`) <> 'heartbeat', " +
                    "  `device_ids_json`, " +
                    "  IF(VALUES(`device_count`) >= `device_count` OR `device_ids_json` LIKE '%\"legacy\"%', VALUES(`device_ids_json`), `device_ids_json`)" +
                    "), " +
                    "`device_count` = IF(" +
                    "  `source` = 'heartbeat' AND VALUES(`source`) <> 'heartbeat', " +
                    "  `device_count`, " +
                    "  GREATEST(`device_count`, VALUES(`device_count`))" +
                    "), " +
                    "`source` = IF(`source` = 'heartbeat' OR VALUES(`source`) = 'heartbeat', 'heartbeat', VALUES(`source`)), " +
                    "`first_seen_at` = LEAST(`first_seen_at`, VALUES(`first_seen_at`)), " +
                    "`last_seen_at` = GREATEST(`last_seen_at`, VALUES(`last_seen_at`)), " +
                    "`heartbeat_count` = `heartbeat_count` + ?, " +
                    "`updated_at` = GREATEST(`updated_at`, VALUES(`updated_at`))";

    /**
     * Strictly preserves MySQL 5.7 left-to-right evaluation: peak_online_at is compared against
     * the old peak_online_users BEFORE peak_online_users is raised, and peak_devices_at BEFORE
     * peak_online_devices.
     */
    static final String UPSERT_DAILY_STATS_SAMPLE_SQL =
            "INSERT INTO `cowork_daily_online_stats` (" +
                    "`stat_date`, `dau_users`, `active_devices`, " +
                    "`peak_online_users`, `peak_online_at`, `peak_online_devices`, `peak_devices_at`, " +
                    "`platform_dist_json`, `version_dist_json`, `reconciled_at`, `updated_at`" +
                    ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?) " +
                    "ON DUPLICATE KEY UPDATE " +
                    "`dau_users` = GREATEST(`dau_users`, VALUES(`dau_users`)), " +
                    "`active_devices` = GREATEST(`active_devices`, VALUES(`active_devices`)), " +
                    "`peak_online_at` = IF(VALUES(`peak_online_users`) > `peak_online_users`, VALUES(`peak_online_at`), `peak_online_at`), " +
                    "`peak_online_users` = GREATEST(`peak_online_users`, VALUES(`peak_online_users`)), " +
                    "`peak_devices_at` = IF(VALUES(`peak_online_devices`) > `peak_online_devices`, VALUES(`peak_devices_at`), `peak_devices_at`), " +
                    "`peak_online_devices` = GREATEST(`peak_online_devices`, VALUES(`peak_online_devices`)), " +
                    "`platform_dist_json` = VALUES(`platform_dist_json`), " +
                    "`version_dist_json` = VALUES(`version_dist_json`), " +
                    "`updated_at` = GREATEST(`updated_at`, VALUES(`updated_at`))";

    /**
     * Reconciles historical day totals from {@code cowork_daily_active_users} while ensuring DAU
     * and active device counts never drop below already sampled peak concurrency maxima.
     */
    static final String UPSERT_DAILY_STATS_RECONCILE_SQL =
            "INSERT INTO `cowork_daily_online_stats` (" +
                    "`stat_date`, `dau_users`, `active_devices`, " +
                    "`peak_online_users`, `peak_online_at`, `peak_online_devices`, `peak_devices_at`, " +
                    "`platform_dist_json`, `version_dist_json`, `reconciled_at`, `updated_at`" +
                    ") VALUES (?, ?, ?, 0, NULL, 0, NULL, ?, ?, ?, ?) " +
                    "ON DUPLICATE KEY UPDATE " +
                    "`dau_users` = GREATEST(VALUES(`dau_users`), `peak_online_users`), " +
                    "`active_devices` = GREATEST(VALUES(`active_devices`), `peak_online_devices`), " +
                    "`platform_dist_json` = VALUES(`platform_dist_json`), " +
                    "`version_dist_json` = VALUES(`version_dist_json`), " +
                    "`reconciled_at` = VALUES(`reconciled_at`), " +
                    "`updated_at` = VALUES(`updated_at`)";

    private static final RowMapper<DailyStatsRow> DAILY_STATS_ROW_MAPPER = new RowMapper<DailyStatsRow>() {
        @Override
        public DailyStatsRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            long peakAtVal = rs.getLong("peak_online_at");
            Long peakOnlineAt = rs.wasNull() ? null : Long.valueOf(peakAtVal);
            long peakDevAtVal = rs.getLong("peak_devices_at");
            Long peakDevicesAt = rs.wasNull() ? null : Long.valueOf(peakDevAtVal);
            long recVal = rs.getLong("reconciled_at");
            Long reconciledAt = rs.wasNull() ? null : Long.valueOf(recVal);
            return new DailyStatsRow(
                    rs.getString("stat_date"),
                    rs.getInt("dau_users"),
                    rs.getInt("active_devices"),
                    rs.getInt("peak_online_users"),
                    peakOnlineAt,
                    rs.getInt("peak_online_devices"),
                    peakDevicesAt,
                    rs.getString("platform_dist_json"),
                    rs.getString("version_dist_json"),
                    reconciledAt
            );
        }
    };

    private static final RowMapper<DailyActiveAggregateRow> DAILY_ACTIVE_AGG_MAPPER = new RowMapper<DailyActiveAggregateRow>() {
        @Override
        public DailyActiveAggregateRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new DailyActiveAggregateRow(
                    rs.getString("user_id"),
                    rs.getString("platform"),
                    rs.getString("app_version"),
                    rs.getInt("device_count")
            );
        }
    };

    private static final RowMapper<JoinedDailyUserRow> JOINED_DAILY_USER_MAPPER = new RowMapper<JoinedDailyUserRow>() {
        @Override
        public JoinedDailyUserRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new JoinedDailyUserRow(
                    rs.getString("stat_date"),
                    rs.getString("user_id"),
                    rs.getString("username"),
                    rs.getString("display_name"),
                    rs.getString("department"),
                    rs.getString("role"),
                    rs.getString("source"),
                    rs.getString("app_version"),
                    rs.getString("platform"),
                    rs.getString("arch"),
                    rs.getString("client_ip"),
                    rs.getString("device_ids_json"),
                    rs.getInt("device_count"),
                    rs.getLong("first_seen_at"),
                    rs.getLong("last_seen_at"),
                    rs.getInt("heartbeat_count")
            );
        }
    };

    private final JdbcTemplate jdbc;
    private final CoworkClientSessionMapper sessionMapper;
    private final ObjectMapper objectMapper;
    private final int retentionDays;
    private final Clock clock;

    private final Object[] userLocks = new Object[USER_LOCK_STRIPES];
    private final ConcurrentHashMap<String, ThrottleEntry> throttleCache = new ConcurrentHashMap<>();
    private final Object rolloverLock = new Object();
    private volatile String throttleDate = "";
    private volatile String lastReconciledYesterday = "";

    @Autowired
    public OnlineUsersArchiveService(
            JdbcTemplate jdbc,
            CoworkClientSessionMapper sessionMapper,
            ObjectMapper objectMapper,
            @org.springframework.beans.factory.annotation.Value(
                    "${tpcoworkhub.online-archive.retention-days:" + DEFAULT_RETENTION_DAYS + "}") int retentionDays) {
        this(jdbc, sessionMapper, objectMapper, retentionDays, Clock.system(BUSINESS_ZONE));
    }

    public OnlineUsersArchiveService(
            JdbcTemplate jdbc,
            CoworkClientSessionMapper sessionMapper,
            ObjectMapper objectMapper,
            int retentionDays,
            Clock clock) {
        this.jdbc = jdbc;
        this.sessionMapper = sessionMapper;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
        this.retentionDays = retentionDays;
        this.clock = clock == null ? Clock.system(BUSINESS_ZONE) : clock;
        for (int i = 0; i < USER_LOCK_STRIPES; i++) {
            userLocks[i] = new Object();
        }
    }

    @Value
    public static class TodayPeakSnapshot {
        long todayActiveUsers;
        long todayPeakOnlineUsers;
        Long todayPeakOnlineAt;
    }

    @Value
    public static class DailyStatItem {
        String date;
        int dauUsers;
        int activeDevices;
        int peakOnlineUsers;
        Long peakOnlineAt;
        int peakOnlineDevices;
        Long peakDevicesAt;
        Map<String, Integer> platformDist;
        Map<String, Integer> versionDist;
        boolean reconciled;
    }

    @Value
    public static class HistorySummary {
        double avgDau;
        Double prevAvgDau;
        Double dauChangePct;
        int maxDau;
        String maxDauDate;
        int peakOnlineUsers;
        String peakOnlineDate;
        Long peakOnlineAt;
        int peakOnlineDevices;
        Long totalUniqueUsers;
        boolean totalUniqueUsersComplete;
    }

    @Value
    public static class HistoryResponse {
        String startDate;
        String endDate;
        int dayCount;
        int retentionDays;
        HistorySummary summary;
        List<DailyStatItem> days;
    }

    @Value
    public static class DailyUserItem {
        String date;
        String userId;
        String username;
        String displayName;
        String department;
        String role;
        String source;
        String appVersion;
        String platform;
        String arch;
        String clientIp;
        int deviceCount;
        List<String> deviceIds;
        long firstSeenAt;
        long lastSeenAt;
        int heartbeatCount;
        List<Boolean> recent7dActive;
    }

    @Value
    public static class DailyUsersResponse {
        String date;
        int page;
        int pageSize;
        long total;
        int totalPages;
        DailyStatItem summary;
        List<String> departments;
        List<String> recent7dDates;
        List<DailyUserItem> items;
    }

    @Value
    public static class ExportPlan {
        String type;
        LocalDate startDate;
        LocalDate endDate;
        LocalDate singleDate;
        String search;
        String department;
        String platform;
        String asciiFilename;
        String utf8Filename;
    }

    private static final class ThrottleEntry {
        final String statDate;
        final String userId;
        final String username;
        final long lastWriteMs;
        final String source;
        final String appVersion;
        final String platform;
        final String arch;
        final Set<String> deviceIds;
        long pendingLastSeenAt;
        int pendingHeartbeats;
        String pendingClientIp;

        ThrottleEntry(String statDate, String userId, String username, long lastWriteMs,
                      String source, String appVersion, String platform, String arch,
                      String clientIp, Set<String> deviceIds) {
            this.statDate = statDate;
            this.userId = userId;
            this.username = username;
            this.lastWriteMs = lastWriteMs;
            this.source = source;
            this.appVersion = appVersion;
            this.platform = platform;
            this.arch = arch;
            this.pendingClientIp = clientIp;
            this.deviceIds = deviceIds;
        }
    }

    private static final class DailyStatsRow {
        final String statDate;
        final int dauUsers;
        final int activeDevices;
        final int peakOnlineUsers;
        final Long peakOnlineAt;
        final int peakOnlineDevices;
        final Long peakDevicesAt;
        final String platformDistJson;
        final String versionDistJson;
        final Long reconciledAt;

        DailyStatsRow(String statDate, int dauUsers, int activeDevices, int peakOnlineUsers, Long peakOnlineAt,
                      int peakOnlineDevices, Long peakDevicesAt, String platformDistJson, String versionDistJson,
                      Long reconciledAt) {
            this.statDate = statDate;
            this.dauUsers = dauUsers;
            this.activeDevices = activeDevices;
            this.peakOnlineUsers = peakOnlineUsers;
            this.peakOnlineAt = peakOnlineAt;
            this.peakOnlineDevices = peakOnlineDevices;
            this.peakDevicesAt = peakDevicesAt;
            this.platformDistJson = platformDistJson;
            this.versionDistJson = versionDistJson;
            this.reconciledAt = reconciledAt;
        }
    }

    private static final class DailyActiveAggregateRow {
        final String userId;
        final String platform;
        final String appVersion;
        final int deviceCount;

        DailyActiveAggregateRow(String userId, String platform, String appVersion, int deviceCount) {
            this.userId = userId;
            this.platform = platform;
            this.appVersion = appVersion;
            this.deviceCount = deviceCount;
        }
    }

    private static final class JoinedDailyUserRow {
        final String statDate;
        final String userId;
        final String username;
        final String displayName;
        final String department;
        final String role;
        final String source;
        final String appVersion;
        final String platform;
        final String arch;
        final String clientIp;
        final String deviceIdsJson;
        final int deviceCount;
        final long firstSeenAt;
        final long lastSeenAt;
        final int heartbeatCount;

        JoinedDailyUserRow(String statDate, String userId, String username, String displayName, String department,
                           String role, String source, String appVersion, String platform, String arch, String clientIp,
                           String deviceIdsJson, int deviceCount, long firstSeenAt, long lastSeenAt, int heartbeatCount) {
            this.statDate = statDate;
            this.userId = userId;
            this.username = username;
            this.displayName = displayName;
            this.department = department;
            this.role = role;
            this.source = source;
            this.appVersion = appVersion;
            this.platform = platform;
            this.arch = arch;
            this.clientIp = clientIp;
            this.deviceIdsJson = deviceIdsJson;
            this.deviceCount = deviceCount;
            this.firstSeenAt = firstSeenAt;
            this.lastSeenAt = lastSeenAt;
            this.heartbeatCount = heartbeatCount;
        }
    }

    private static final class AggregateSnapshot {
        final int dauUsers;
        final int activeDevices;
        final Map<String, Integer> platformDist;
        final Map<String, Integer> versionDist;
        final Set<String> userIds;

        AggregateSnapshot(int dauUsers, int activeDevices, Map<String, Integer> platformDist,
                          Map<String, Integer> versionDist, Set<String> userIds) {
            this.dauUsers = dauUsers;
            this.activeDevices = activeDevices;
            this.platformDist = platformDist;
            this.versionDist = versionDist;
            this.userIds = userIds;
        }
    }

    private static final class ExistingDailyRow {
        final Set<String> deviceIds;
        final String source;
        final String appVersion;
        final String platform;
        final String arch;

        ExistingDailyRow(Set<String> deviceIds, String source, String appVersion, String platform, String arch) {
            this.deviceIds = deviceIds;
            this.source = source;
            this.appVersion = appVersion;
            this.platform = platform;
            this.arch = arch;
        }
    }

    /**
     * Records a user's daily activity from heartbeat or client-config fallback with 5-minute
     * in-process write throttling (deferring skipped timestamps/counts for later flush) and
     * MySQL 5.7 atomic anti-downgrade upsert.
     */
    public void recordActivity(String userId, String username, String deviceId, String source,
                               String appVersion, String platform, String arch, String clientIp, long nowMs) {
        if (jdbc == null || isBlank(userId)) {
            return;
        }
        String statDate = formatStatDate(nowMs);
        String cleanUserId = userId.trim();
        String cleanUsername = username == null ? "" : username.trim();
        String cleanSource = ClientPresenceService.SOURCE_HEARTBEAT.equals(source)
                ? ClientPresenceService.SOURCE_HEARTBEAT
                : ClientPresenceService.SOURCE_CLIENT_CONFIG;
        String cleanDeviceId = isBlank(deviceId) ? ClientPresenceService.LEGACY_DEVICE_ID : deviceId.trim();
        String cleanVersion = ClientPresenceService.normalizeVersion(appVersion);
        String cleanPlatform = normalizeStoredPlatform(platform);
        String cleanArch = ClientPresenceService.normalizeArch(arch);
        String cleanIp = sanitizeText(clientIp, 64);

        flushAndEvictPastDayEntriesIfDayChanged(statDate);
        String cacheKey = statDate + "|" + cleanUserId;

        synchronized (userLock(cleanUserId)) {
            ThrottleEntry cached = throttleCache.get(cacheKey);
            if (cached != null
                    && nowMs - cached.lastWriteMs < ACTIVITY_THROTTLE_MS
                    && cached.deviceIds.contains(cleanDeviceId)
                    && Objects.equals(cached.source, cleanSource)
                    && Objects.equals(cached.appVersion, cleanVersion)
                    && Objects.equals(cached.platform, cleanPlatform)
                    && Objects.equals(cached.arch, cleanArch)) {
                // Defer skipped heartbeat observations so last_seen_at and heartbeat_count are never lost.
                if (nowMs > cached.pendingLastSeenAt) {
                    cached.pendingLastSeenAt = nowMs;
                }
                cached.pendingHeartbeats += 1;
                if (cleanIp != null) {
                    cached.pendingClientIp = cleanIp;
                }
                return;
            }

            // Reload authoritative DB devices whenever cache is absent or a new device arrives so concurrent
            // backfill/instances cannot lose previously persisted device IDs.
            boolean needDbReload = cached == null || !cached.deviceIds.contains(cleanDeviceId);
            ExistingDailyRow existing;
            if (needDbReload) {
                ExistingDailyRow fromDb = loadExistingDailyRow(statDate, cleanUserId);
                Set<String> combined = new LinkedHashSet<>(fromDb.deviceIds);
                if (cached != null) {
                    combined.addAll(cached.deviceIds);
                }
                String baseSource = ClientPresenceService.SOURCE_HEARTBEAT.equals(fromDb.source)
                        || (cached != null && ClientPresenceService.SOURCE_HEARTBEAT.equals(cached.source))
                        ? ClientPresenceService.SOURCE_HEARTBEAT
                        : (fromDb.source != null ? fromDb.source : (cached == null ? null : cached.source));
                String baseVer = !isBlank(fromDb.appVersion) ? fromDb.appVersion : (cached == null ? null : cached.appVersion);
                String basePlat = !"unknown".equals(fromDb.platform) ? fromDb.platform : (cached == null ? "unknown" : cached.platform);
                String baseArch = !isBlank(fromDb.arch) ? fromDb.arch : (cached == null ? null : cached.arch);
                existing = new ExistingDailyRow(combined, baseSource, baseVer, basePlat, baseArch);
            } else {
                existing = new ExistingDailyRow(cached.deviceIds, cached.source, cached.appVersion, cached.platform, cached.arch);
            }

            Set<String> mergedDevices = mergeDeviceIds(existing.deviceIds, cleanDeviceId);
            String devicesJson = writeJsonList(mergedDevices);
            int deviceCount = Math.max(1, mergedDevices.size());
            int pendingCount = cached == null ? 0 : cached.pendingHeartbeats;
            long effectiveLastSeen = cached != null && cached.pendingLastSeenAt > nowMs ? cached.pendingLastSeenAt : nowMs;
            String effectiveIp = cleanIp != null ? cleanIp : (cached == null ? null : cached.pendingClientIp);

            jdbc.update(
                    UPSERT_DAILY_ACTIVE_SQL,
                    statDate,
                    cleanUserId,
                    cleanUsername,
                    cleanSource,
                    cleanVersion,
                    cleanPlatform,
                    cleanArch,
                    effectiveIp,
                    devicesJson,
                    Integer.valueOf(deviceCount),
                    Long.valueOf(nowMs),
                    Long.valueOf(effectiveLastSeen),
                    Long.valueOf(effectiveLastSeen),
                    Integer.valueOf(1 + pendingCount)
            );

            boolean preserveHeartbeatMeta = ClientPresenceService.SOURCE_HEARTBEAT.equals(existing.source)
                    && !ClientPresenceService.SOURCE_HEARTBEAT.equals(cleanSource);
            String effectiveSource = preserveHeartbeatMeta ? existing.source : cleanSource;
            String effectiveVersion = preserveHeartbeatMeta
                    ? (!isBlank(existing.appVersion) ? existing.appVersion : cleanVersion)
                    : (!isBlank(cleanVersion) ? cleanVersion : existing.appVersion);
            String effectivePlatform = preserveHeartbeatMeta
                    ? (!"unknown".equals(existing.platform) ? existing.platform : cleanPlatform)
                    : (!"unknown".equals(cleanPlatform) ? cleanPlatform : existing.platform);
            String effectiveArch = preserveHeartbeatMeta
                    ? (!isBlank(existing.arch) ? existing.arch : cleanArch)
                    : (!isBlank(cleanArch) ? cleanArch : existing.arch);

            // Enforce hard memory cap in O(1) without scanning the map on the heartbeat hot path.
            if (cached != null || throttleCache.size() < MAX_THROTTLE_ENTRIES) {
                throttleCache.put(cacheKey, new ThrottleEntry(
                        statDate, cleanUserId, cleanUsername, nowMs,
                        effectiveSource, effectiveVersion, effectivePlatform, effectiveArch,
                        effectiveIp, mergedDevices));
            }
        }
    }

    /**
     * Flushes any throttled activity buffered for a user (e.g. when the client signals offline).
     */
    public void flushPendingUserActivity(String userId) {
        if (jdbc == null || isBlank(userId)) {
            return;
        }
        String cleanUserId = userId.trim();
        String todayStr = formatStatDate(clock.millis());
        String key = todayStr + "|" + cleanUserId;
        synchronized (userLock(cleanUserId)) {
            ThrottleEntry entry = throttleCache.get(key);
            if (entry != null && entry.pendingHeartbeats > 0) {
                persistPendingEntry(key, entry);
            }
        }
    }

    /**
     * Flushes buffered throttled activity on graceful shutdown.
     */
    @PreDestroy
    public void flushAllPendingActivity() {
        flushPendingEntries(true);
    }

    /**
     * Runs once after application startup (and after {@code DatabaseMigration}) to backfill today's
     * active users from existing {@code cowork_client_sessions} rows without losing earlier activity
     * on the first day of deployment.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        try {
            backfillTodayFromSessions();
        } catch (Exception e) {
            log.warn("Failed to backfill today's online archive on startup: {}", e.getMessage());
        }
        try {
            reconcilePastDaysIfNeeded();
        } catch (Exception e) {
            log.warn("Failed to reconcile historical online stats on startup: {}", e.getMessage());
        }
    }

    public void backfillTodayFromSessions() {
        if (jdbc == null || sessionMapper == null) {
            return;
        }
        long now = clock.millis();
        LocalDate today = toBusinessDate(now);
        String todayStr = formatDate(today);
        long todayStartMs = dayStartMs(today);

        List<CoworkClientSession> sessions = sessionMapper.selectList(Wrappers.<CoworkClientSession>lambdaQuery()
                .ge(CoworkClientSession::getLastSeenAt, todayStartMs));
        if (sessions != null && !sessions.isEmpty()) {
            Map<String, List<CoworkClientSession>> byUser = new LinkedHashMap<>();
            for (CoworkClientSession session : sessions) {
                if (session == null || isBlank(session.getUserId()) || session.getLastSeenAt() == null
                        || session.getLastSeenAt().longValue() < todayStartMs) {
                    continue;
                }
                byUser.computeIfAbsent(session.getUserId().trim(), k -> new ArrayList<>()).add(session);
            }

            for (Map.Entry<String, List<CoworkClientSession>> entry : byUser.entrySet()) {
                String userId = entry.getKey();
                List<CoworkClientSession> userSessions = entry.getValue();
                userSessions.sort(Comparator
                        .comparing((CoworkClientSession s) -> ClientPresenceService.SOURCE_HEARTBEAT.equals(s.getSource()) ? 0 : 1)
                        .thenComparing(CoworkClientSession::getLastSeenAt, Comparator.reverseOrder()));

                CoworkClientSession primary = userSessions.get(0);
                boolean hasHeartbeat = false;
                String username = "";
                String version = null;
                String platform = "unknown";
                String arch = null;
                String clientIp = null;
                long firstSeenAt = Long.MAX_VALUE;
                long lastSeenAt = 0L;
                Set<String> devices = new LinkedHashSet<>();

                for (CoworkClientSession s : userSessions) {
                    if (ClientPresenceService.SOURCE_HEARTBEAT.equals(s.getSource())) {
                        hasHeartbeat = true;
                    }
                    if (isBlank(username) && !isBlank(s.getUsername())) {
                        username = s.getUsername().trim();
                    }
                    String normalizedVer = ClientPresenceService.normalizeVersion(s.getAppVersion());
                    if (version == null && normalizedVer != null) {
                        version = normalizedVer;
                    }
                    String normalizedPlat = normalizeStoredPlatform(
                            ClientPresenceService.normalizePlatform(s.getPlatform(), s.getUserAgent()));
                    if ("unknown".equals(platform) && !"unknown".equals(normalizedPlat)) {
                        platform = normalizedPlat;
                    }
                    String normalizedArch = ClientPresenceService.normalizeArch(s.getArch());
                    if (arch == null && normalizedArch != null) {
                        arch = normalizedArch;
                    }
                    if (clientIp == null && !isBlank(s.getClientIp())) {
                        clientIp = sanitizeText(s.getClientIp(), 64);
                    }
                    long sLast = s.getLastSeenAt().longValue();
                    long rawFirst = s.getOnlineSince() != null ? s.getOnlineSince().longValue() : sLast;
                    long clampedFirst = Math.min(sLast, Math.max(todayStartMs, rawFirst));
                    if (clampedFirst < firstSeenAt) {
                        firstSeenAt = clampedFirst;
                    }
                    if (sLast > lastSeenAt) {
                        lastSeenAt = sLast;
                    }
                    if (!isBlank(s.getDeviceId())) {
                        devices.add(s.getDeviceId().trim());
                    }
                }
                if (firstSeenAt == Long.MAX_VALUE) {
                    firstSeenAt = lastSeenAt;
                }
                if (isBlank(username) && primary.getUsername() != null) {
                    username = primary.getUsername().trim();
                }

                synchronized (userLock(userId)) {
                    String cacheKey = todayStr + "|" + userId;
                    ThrottleEntry cached = throttleCache.get(cacheKey);
                    if (cached != null && cached.pendingHeartbeats > 0) {
                        persistPendingEntry(cacheKey, cached);
                    }
                    ExistingDailyRow existing = loadExistingDailyRow(todayStr, userId);
                    Set<String> merged = mergeDeviceIds(existing.deviceIds, devices);
                    String source = hasHeartbeat ? ClientPresenceService.SOURCE_HEARTBEAT : ClientPresenceService.SOURCE_CLIENT_CONFIG;
                    jdbc.update(
                            UPSERT_DAILY_ACTIVE_SQL,
                            todayStr,
                            userId,
                            username,
                            source,
                            version,
                            platform,
                            arch,
                            clientIp,
                            writeJsonList(merged),
                            Integer.valueOf(Math.max(1, merged.size())),
                            Long.valueOf(firstSeenAt),
                            Long.valueOf(lastSeenAt),
                            Long.valueOf(now),
                            Integer.valueOf(0)
                    );
                    // Invalidate cached throttle state so subsequent heartbeats reload the merged device set.
                    throttleCache.remove(cacheKey);
                }
            }
        }

        sampleCurrentOnlinePeak();
    }

    /**
     * Flushes stale/previous-day throttled activity, samples live online concurrency every 60 seconds,
     * and reconciles yesterday after 00:01 Asia/Shanghai.
     */
    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    public void scheduledSampleAndReconcile() {
        try {
            flushPendingEntries(false);
        } catch (Exception e) {
            log.warn("Failed to flush pending daily activity: {}", e.getMessage());
        }
        try {
            sampleCurrentOnlinePeak();
        } catch (Exception e) {
            log.warn("Failed to sample daily online peak: {}", e.getMessage());
        }
        try {
            reconcilePastDaysIfNeeded();
        } catch (Exception e) {
            log.warn("Failed to reconcile historical daily online stats: {}", e.getMessage());
        }
    }

    public void sampleCurrentOnlinePeak() {
        if (jdbc == null || sessionMapper == null) {
            return;
        }
        long now = clock.millis();
        LocalDate today = toBusinessDate(now);
        String todayStr = formatDate(today);
        long todayStartMs = dayStartMs(today);

        List<CoworkClientSession> effectiveOnline = loadEffectiveTodayOnlineSessions(todayStartMs, now);
        Set<String> onlineUserIds = new HashSet<>();
        for (CoworkClientSession s : effectiveOnline) {
            if (!isBlank(s.getUserId())) {
                onlineUserIds.add(s.getUserId().trim());
            }
        }
        int onlineUsers = onlineUserIds.size();
        int onlineDevices = effectiveOnline.size();

        AggregateSnapshot agg = aggregateDailyActiveUsers(todayStr);
        int dauUsers = Math.max(agg.dauUsers, onlineUsers);
        int activeDevices = Math.max(agg.activeDevices, onlineDevices);
        Long peakOnlineAt = onlineUsers > 0 ? Long.valueOf(now) : null;
        Long peakDevicesAt = onlineDevices > 0 ? Long.valueOf(now) : null;

        jdbc.update(
                UPSERT_DAILY_STATS_SAMPLE_SQL,
                todayStr,
                Integer.valueOf(dauUsers),
                Integer.valueOf(activeDevices),
                Integer.valueOf(onlineUsers),
                peakOnlineAt,
                Integer.valueOf(onlineDevices),
                peakDevicesAt,
                writeJsonMap(agg.platformDist),
                writeJsonMap(agg.versionDist),
                Long.valueOf(now)
        );
    }

    public void reconcilePastDaysIfNeeded() {
        if (jdbc == null) {
            return;
        }
        long now = clock.millis();
        ZonedDateTime zdt = Instant.ofEpochMilli(now).atZone(BUSINESS_ZONE);
        if (zdt.getHour() == 0 && zdt.getMinute() < 1) {
            return;
        }
        LocalDate today = zdt.toLocalDate();
        String todayStr = formatDate(today);
        LocalDate yesterday = today.minusDays(1);
        String yesterdayStr = formatDate(yesterday);
        if (yesterdayStr.equals(lastReconciledYesterday)) {
            return;
        }

        // Ensure any throttled previous-day observations are committed before finalizing yesterday.
        flushAndEvictPastDayEntriesIfDayChanged(todayStr);

        Set<String> datesToReconcile = new LinkedHashSet<>();
        String lookbackStart = formatDate(today.minusDays(MAX_RECONCILE_LOOKBACK_DAYS));
        List<String> openDates = jdbc.queryForList(
                "SELECT `stat_date` FROM `cowork_daily_online_stats` " +
                        "WHERE `stat_date` >= ? AND `stat_date` < ? AND `reconciled_at` IS NULL " +
                        "ORDER BY `stat_date` ASC",
                String.class,
                lookbackStart,
                todayStr
        );
        if (openDates != null) {
            for (String d : openDates) {
                if (!isBlank(d)) {
                    datesToReconcile.add(d.trim());
                }
            }
        }

        List<Long> yesterdayRec = jdbc.query(
                "SELECT `reconciled_at` FROM `cowork_daily_online_stats` WHERE `stat_date` = ?",
                new RowMapper<Long>() {
                    @Override
                    public Long mapRow(ResultSet rs, int rowNum) throws SQLException {
                        long v = rs.getLong("reconciled_at");
                        return rs.wasNull() ? null : Long.valueOf(v);
                    }
                },
                yesterdayStr
        );
        if (yesterdayRec == null || yesterdayRec.isEmpty() || yesterdayRec.get(0) == null) {
            datesToReconcile.add(yesterdayStr);
        }

        for (String targetDate : datesToReconcile) {
            AggregateSnapshot agg = aggregateDailyActiveUsers(targetDate);
            jdbc.update(
                    UPSERT_DAILY_STATS_RECONCILE_SQL,
                    targetDate,
                    Integer.valueOf(agg.dauUsers),
                    Integer.valueOf(agg.activeDevices),
                    writeJsonMap(agg.platformDist),
                    writeJsonMap(agg.versionDist),
                    Long.valueOf(now),
                    Long.valueOf(now)
            );
        }

        lastReconciledYesterday = yesterdayStr;
    }

    /**
     * Independent retention cleanup for {@code cowork_daily_active_users} only.
     * {@code cowork_daily_online_stats} is preserved permanently and never pruned.
     */
    @Scheduled(fixedDelay = 6L * 60L * 60L * 1000L, initialDelay = 20L * 60L * 1000L)
    public void pruneExpiredDailyActiveUsers() {
        if (jdbc == null || retentionDays <= 0) {
            return;
        }
        LocalDate cutoff = toBusinessDate(clock.millis()).minusDays(retentionDays);
        String cutoffStr = formatDate(cutoff);
        try {
            for (int batch = 0; batch < MAX_PRUNE_BATCHES; batch++) {
                int deleted = jdbc.update(
                        "DELETE FROM `cowork_daily_active_users` WHERE `stat_date` < ? LIMIT ?",
                        cutoffStr,
                        Integer.valueOf(PRUNE_BATCH_SIZE)
                );
                if (deleted < PRUNE_BATCH_SIZE) {
                    break;
                }
            }
        } catch (Exception e) {
            log.warn("Failed to prune expired cowork_daily_active_users rows before {}: {}", cutoffStr, e.getMessage());
        }
    }

    /**
     * Resolves today's peak concurrency and DAU for the real-time online dashboard card using only
     * today-eligible online users, and atomically persists observed new peaks so intraday maxima
     * never regress if users disconnect before the next 60-second tick.
     */
    public TodayPeakSnapshot resolveTodaySnapshot(long sessionTodayActiveUsers, long todayOnlineUsers,
                                                  long todayOnlineDevices, long nowMs) {
        if (jdbc == null) {
            return new TodayPeakSnapshot(
                    Math.max(sessionTodayActiveUsers, todayOnlineUsers),
                    todayOnlineUsers,
                    todayOnlineUsers > 0 ? Long.valueOf(nowMs) : null
            );
        }
        try {
            String todayStr = formatStatDate(nowMs);
            DailyStatsRow stored = findDailyStatsRow(todayStr);
            long storedDau = stored == null ? 0L : stored.dauUsers;
            long storedPeak = stored == null ? 0L : stored.peakOnlineUsers;
            Long storedPeakAt = stored == null ? null : stored.peakOnlineAt;
            long storedPeakDevices = stored == null ? 0L : stored.peakOnlineDevices;

            long peakUsers;
            Long peakAt;
            if (todayOnlineUsers > storedPeak) {
                peakUsers = todayOnlineUsers;
                peakAt = Long.valueOf(nowMs);
            } else {
                peakUsers = storedPeak;
                peakAt = peakUsers > 0 ? storedPeakAt : null;
            }
            long todayActive = Math.max(Math.max(sessionTodayActiveUsers, storedDau), peakUsers);

            if (todayOnlineUsers > storedPeak || todayOnlineDevices > storedPeakDevices) {
                persistObservedPeakSafely(todayStr, (int) todayActive, (int) Math.max(todayOnlineDevices, storedPeakDevices),
                        (int) todayOnlineUsers, (int) todayOnlineDevices, nowMs, stored);
            }
            return new TodayPeakSnapshot(todayActive, peakUsers, peakAt);
        } catch (Exception e) {
            log.warn("Failed to read today's archive peak snapshot: {}", e.getMessage());
            return new TodayPeakSnapshot(
                    Math.max(sessionTodayActiveUsers, todayOnlineUsers),
                    todayOnlineUsers,
                    todayOnlineUsers > 0 ? Long.valueOf(nowMs) : null
            );
        }
    }

    public HistoryResponse getHistory(String rawStartDate, String rawEndDate) {
        long now = clock.millis();
        LocalDate today = toBusinessDate(now);
        LocalDate[] range = resolveDateRange(rawStartDate, rawEndDate, today, DEFAULT_HISTORY_DAYS, MAX_HISTORY_SPAN_DAYS);
        LocalDate start = range[0];
        LocalDate end = range[1];
        String startStr = formatDate(start);
        String endStr = formatDate(end);
        int dayCount = (int) ChronoUnit.DAYS.between(start, end) + 1;

        Map<String, DailyStatsRow> storedByDate = loadStatsMap(startStr, endStr);
        DailyStatItem todayMerged = (!today.isBefore(start) && !today.isAfter(end))
                ? buildMergedTodayStat(today, storedByDate.get(formatDate(today)), now)
                : null;

        List<DailyStatItem> days = new ArrayList<>(dayCount);
        long sumDau = 0L;
        int maxDau = 0;
        String maxDauDate = null;
        int peakOnlineUsers = 0;
        String peakOnlineDate = null;
        Long peakOnlineAt = null;
        int peakOnlineDevices = 0;

        LocalDate cursor = start;
        String todayStr = formatDate(today);
        while (!cursor.isAfter(end)) {
            String dateStr = formatDate(cursor);
            DailyStatItem item;
            if (todayMerged != null && todayStr.equals(dateStr)) {
                item = todayMerged;
            } else {
                item = toDailyStatItem(dateStr, storedByDate.get(dateStr));
            }
            days.add(item);
            sumDau += item.getDauUsers();
            if (item.getDauUsers() > 0 && (maxDauDate == null || item.getDauUsers() >= maxDau)) {
                maxDau = item.getDauUsers();
                maxDauDate = dateStr;
            }
            if (item.getPeakOnlineUsers() > 0 && (peakOnlineDate == null || item.getPeakOnlineUsers() >= peakOnlineUsers)) {
                peakOnlineUsers = item.getPeakOnlineUsers();
                peakOnlineDate = dateStr;
                peakOnlineAt = item.getPeakOnlineAt();
            }
            if (item.getPeakOnlineDevices() > peakOnlineDevices) {
                peakOnlineDevices = item.getPeakOnlineDevices();
            }
            cursor = cursor.plusDays(1);
        }

        double avgDauRaw = dayCount > 0 ? ((double) sumDau) / dayCount : 0.0;
        double avgDau = round1(avgDauRaw);

        // Compare against the immediately preceding equal-length date range.
        LocalDate prevEnd = start.minusDays(1);
        LocalDate prevStart = prevEnd.minusDays(dayCount - 1L);
        Map<String, DailyStatsRow> prevByDate = loadStatsMap(formatDate(prevStart), formatDate(prevEnd));
        long prevSumDau = 0L;
        for (DailyStatsRow row : prevByDate.values()) {
            prevSumDau += row.dauUsers;
        }
        Double prevAvgDau = null;
        Double dauChangePct = null;
        if (prevSumDau > 0L) {
            double prevRaw = ((double) prevSumDau) / dayCount;
            prevAvgDau = Double.valueOf(round1(prevRaw));
            dauChangePct = Double.valueOf(round1(((avgDauRaw - prevRaw) / prevRaw) * 100.0));
        }

        boolean detailComplete = retentionDays <= 0 || !start.isBefore(today.minusDays(retentionDays));
        Long totalUniqueUsers = null;
        if (detailComplete) {
            Long distinctUsers = jdbc.queryForObject(
                    "SELECT COUNT(DISTINCT `user_id`) FROM `cowork_daily_active_users` WHERE `stat_date` >= ? AND `stat_date` <= ?",
                    Long.class,
                    startStr,
                    endStr
            );
            totalUniqueUsers = Long.valueOf(Math.max(distinctUsers == null ? 0L : distinctUsers.longValue(), maxDau));
        }

        HistorySummary summary = new HistorySummary(
                avgDau,
                prevAvgDau,
                dauChangePct,
                maxDau,
                maxDauDate,
                peakOnlineUsers,
                peakOnlineDate,
                peakOnlineAt,
                peakOnlineDevices,
                totalUniqueUsers,
                detailComplete
        );

        return new HistoryResponse(startStr, endStr, dayCount, retentionDays, summary, days);
    }

    public DailyUsersResponse getDailyUsers(String rawDate, String rawSearch, String rawDepartment,
                                            String rawPlatform, int page, int pageSize) {
        long now = clock.millis();
        LocalDate today = toBusinessDate(now);
        LocalDate targetDate = isBlank(rawDate) ? today : parseStrictDate(rawDate, "日期格式无效，应为 YYYY-MM-DD");
        String dateStr = formatDate(targetDate);

        String search = validateTextParam(rawSearch, 200, "搜索关键字过长");
        String department = validateTextParam(rawDepartment, 128, "部门筛选参数过长");
        String platform = normalizePlatformFilter(validateTextParam(rawPlatform, 64, "平台筛选参数过长"));
        if (page < 1) {
            throw new IllegalArgumentException("页码必须大于等于 1");
        }
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("每页条数必须在 1 到 100 之间");
        }

        StringBuilder where = new StringBuilder(" WHERE d.`stat_date` = ?");
        List<Object> params = new ArrayList<>();
        params.add(dateStr);
        appendDailyUserFilters(where, params, search, department, platform);

        String baseFrom = " FROM `cowork_daily_active_users` d LEFT JOIN `users` u ON u.`id` = d.`user_id`";
        Long totalObj = jdbc.queryForObject("SELECT COUNT(*)" + baseFrom + where, Long.class, params.toArray());
        long total = totalObj == null ? 0L : totalObj.longValue();
        int totalPages = total <= 0L ? 0 : (int) ((total + pageSize - 1L) / pageSize);

        long offset = ((long) page - 1L) * pageSize;
        List<JoinedDailyUserRow> rows;
        if (total == 0L || offset >= total) {
            rows = Collections.emptyList();
        } else {
            List<Object> pageParams = new ArrayList<>(params);
            pageParams.add(Integer.valueOf(pageSize));
            pageParams.add(Long.valueOf(offset));
            rows = jdbc.query(
                    "SELECT d.`stat_date`, d.`user_id`, d.`username`, d.`source`, d.`app_version`, d.`platform`, " +
                            "d.`arch`, d.`client_ip`, d.`device_ids_json`, d.`device_count`, d.`first_seen_at`, " +
                            "d.`last_seen_at`, d.`heartbeat_count`, u.`display_name`, u.`department`, u.`role`" +
                            baseFrom + where +
                            " ORDER BY d.`last_seen_at` DESC, d.`user_id` ASC LIMIT ? OFFSET ?",
                    JOINED_DAILY_USER_MAPPER,
                    pageParams.toArray()
            );
            if (rows == null) {
                rows = Collections.emptyList();
            }
        }

        List<String> recent7dDates = new ArrayList<>(7);
        for (int i = 6; i >= 0; i--) {
            recent7dDates.add(formatDate(targetDate.minusDays(i)));
        }
        Map<String, Set<String>> activeDatesByUser = loadRecentActiveDatesByUser(rows, recent7dDates.get(0), dateStr);

        List<DailyUserItem> items = new ArrayList<>(rows.size());
        for (JoinedDailyUserRow row : rows) {
            Set<String> hitDates = activeDatesByUser.getOrDefault(row.userId, Collections.<String>emptySet());
            List<Boolean> recent7d = new ArrayList<>(7);
            for (String d : recent7dDates) {
                recent7d.add(Boolean.valueOf(hitDates.contains(d)));
            }
            items.add(new DailyUserItem(
                    row.statDate,
                    row.userId,
                    row.username,
                    sanitizeText(row.displayName, 128),
                    sanitizeText(row.department, 128),
                    isBlank(row.role) ? "user" : row.role.trim(),
                    row.source,
                    ClientPresenceService.normalizeVersion(row.appVersion),
                    normalizeStoredPlatform(row.platform),
                    sanitizeText(row.arch, 32),
                    sanitizeText(row.clientIp, 64),
                    Math.max(1, row.deviceCount),
                    parseJsonList(row.deviceIdsJson),
                    row.firstSeenAt,
                    row.lastSeenAt,
                    Math.max(1, row.heartbeatCount),
                    recent7d
            ));
        }

        List<String> departments = jdbc.queryForList(
                "SELECT DISTINCT u.`department` FROM `cowork_daily_active_users` d " +
                        "LEFT JOIN `users` u ON u.`id` = d.`user_id` " +
                        "WHERE d.`stat_date` = ? AND u.`department` IS NOT NULL AND TRIM(u.`department`) <> '' " +
                        "ORDER BY u.`department` ASC",
                String.class,
                dateStr
        );
        if (departments == null) {
            departments = Collections.emptyList();
        }

        DailyStatsRow storedRow = findDailyStatsRow(dateStr);
        DailyStatItem daySummary;
        if (today.equals(targetDate)) {
            daySummary = buildMergedTodayStat(today, storedRow, now);
        } else if (storedRow != null) {
            daySummary = toDailyStatItem(dateStr, storedRow);
        } else {
            AggregateSnapshot fallbackAgg = aggregateDailyActiveUsers(dateStr);
            daySummary = new DailyStatItem(
                    dateStr,
                    fallbackAgg.dauUsers,
                    fallbackAgg.activeDevices,
                    0,
                    null,
                    0,
                    null,
                    fallbackAgg.platformDist,
                    fallbackAgg.versionDist,
                    false
            );
        }

        return new DailyUsersResponse(
                dateStr,
                page,
                pageSize,
                total,
                totalPages,
                daySummary,
                departments,
                recent7dDates,
                items
        );
    }

    /**
     * Validates all export parameters upfront before committing HTTP headers or streaming CSV rows.
     */
    public ExportPlan planCsvExport(String type, String rawStartDate, String rawEndDate, String rawDate,
                                    String rawSearch, String rawDepartment, String rawPlatform) {
        String cleanType = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        LocalDate today = toBusinessDate(clock.millis());

        if ("summary".equals(cleanType)) {
            LocalDate[] range = resolveDateRange(rawStartDate, rawEndDate, today, DEFAULT_HISTORY_DAYS, MAX_HISTORY_SPAN_DAYS);
            String suffix = formatDate(range[0]) + "_" + formatDate(range[1]);
            return new ExportPlan(
                    cleanType, range[0], range[1], null, "", "", "",
                    "online-users-summary-" + suffix + ".csv",
                    "skillhub-在线每日汇总_" + suffix + ".csv"
            );
        }
        if ("daily-users".equals(cleanType)) {
            LocalDate targetDate = isBlank(rawDate) ? today : parseStrictDate(rawDate, "日期格式无效，应为 YYYY-MM-DD");
            String search = validateTextParam(rawSearch, 200, "搜索关键字过长");
            String department = validateTextParam(rawDepartment, 128, "部门筛选参数过长");
            String platform = normalizePlatformFilter(validateTextParam(rawPlatform, 64, "平台筛选参数过长"));
            String dateStr = formatDate(targetDate);
            return new ExportPlan(
                    cleanType, null, null, targetDate, search, department, platform,
                    "online-users-" + dateStr + ".csv",
                    "skillhub-活跃名单_" + dateStr + ".csv"
            );
        }
        if ("range-users".equals(cleanType)) {
            LocalDate[] range = resolveDateRange(rawStartDate, rawEndDate, today, DEFAULT_HISTORY_DAYS, MAX_RANGE_EXPORT_DAYS);
            String search = validateTextParam(rawSearch, 200, "搜索关键字过长");
            String department = validateTextParam(rawDepartment, 128, "部门筛选参数过长");
            String platform = normalizePlatformFilter(validateTextParam(rawPlatform, 64, "平台筛选参数过长"));
            String suffix = formatDate(range[0]) + "_" + formatDate(range[1]);
            return new ExportPlan(
                    cleanType, range[0], range[1], null, search, department, platform,
                    "online-users-detail-" + suffix + ".csv",
                    "skillhub-区间活跃明细_" + suffix + ".csv"
            );
        }
        throw new IllegalArgumentException("导出类型无效，仅支持 summary、daily-users 或 range-users");
    }

    /**
     * Streams UTF-8 BOM CSV directly to {@code out} in bounded keyset batches so large 90-day
     * exports never buffer all rows in JVM heap.
     */
    public void writeCsvExport(ExportPlan plan, OutputStream out) throws IOException {
        // UTF-8 BOM so Microsoft Excel opens Chinese CSV cleanly without garbled characters.
        out.write(0xEF);
        out.write(0xBB);
        out.write(0xBF);
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), 8192);
        if ("summary".equals(plan.getType())) {
            streamSummaryCsv(plan, writer);
        } else {
            streamUsersCsv(plan, writer);
        }
        writer.flush();
    }

    private void streamSummaryCsv(ExportPlan plan, BufferedWriter writer) throws IOException {
        HistoryResponse history = getHistory(formatDate(plan.getStartDate()), formatDate(plan.getEndDate()));
        writeCsvRow(writer, Arrays.asList(
                "日期", "星期", "日活人数(DAU)", "最高同时在线人数", "峰值时刻",
                "最高在线终端数", "当日活跃终端数", "Windows占比", "macOS占比", "Linux占比", "其他/未知占比"
        ));
        for (DailyStatItem day : history.getDays()) {
            LocalDate date = LocalDate.parse(day.getDate(), DATE_FORMATTER);
            String peakTime = (day.getPeakOnlineAt() != null && day.getPeakOnlineUsers() > 0)
                    ? Instant.ofEpochMilli(day.getPeakOnlineAt().longValue()).atZone(BUSINESS_ZONE).format(TIME_HMS_FORMATTER)
                    : "";
            Map<String, Integer> dist = day.getPlatformDist() == null ? Collections.<String, Integer>emptyMap() : day.getPlatformDist();
            int win = dist.getOrDefault("windows", Integer.valueOf(0)).intValue();
            int mac = dist.getOrDefault("macos", Integer.valueOf(0)).intValue();
            int lin = dist.getOrDefault("linux", Integer.valueOf(0)).intValue();
            int knownTotal = win + mac + lin;
            int totalDist = 0;
            for (Integer count : dist.values()) {
                if (count != null && count.intValue() > 0) {
                    totalDist += count.intValue();
                }
            }
            int other = Math.max(0, totalDist - knownTotal);
            int denom = totalDist > 0 ? totalDist : day.getDauUsers();

            writeCsvRow(writer, Arrays.asList(
                    day.getDate(),
                    formatChineseWeekday(date.getDayOfWeek()),
                    String.valueOf(day.getDauUsers()),
                    String.valueOf(day.getPeakOnlineUsers()),
                    peakTime,
                    String.valueOf(day.getPeakOnlineDevices()),
                    String.valueOf(day.getActiveDevices()),
                    formatPercent(win, denom),
                    formatPercent(mac, denom),
                    formatPercent(lin, denom),
                    formatPercent(other, denom)
            ));
        }
    }

    private void streamUsersCsv(ExportPlan plan, BufferedWriter writer) throws IOException {
        writeCsvRow(writer, Arrays.asList(
                "日期", "账号", "姓名", "部门", "角色", "活跃终端数",
                "平台与架构", "客户端版本", "接入方式", "当日首次活跃", "当日最后活跃"
        ));

        StringBuilder baseWhere = new StringBuilder();
        List<Object> baseParams = new ArrayList<>();
        if ("daily-users".equals(plan.getType())) {
            baseWhere.append(" WHERE d.`stat_date` = ?");
            baseParams.add(formatDate(plan.getSingleDate()));
        } else {
            baseWhere.append(" WHERE d.`stat_date` >= ? AND d.`stat_date` <= ?");
            baseParams.add(formatDate(plan.getStartDate()));
            baseParams.add(formatDate(plan.getEndDate()));
        }
        appendDailyUserFilters(baseWhere, baseParams, plan.getSearch(), plan.getDepartment(), plan.getPlatform());

        String cursorDate = null;
        Long cursorLastSeen = null;
        String cursorUserId = null;

        while (true) {
            StringBuilder sql = new StringBuilder(
                    "SELECT d.`stat_date`, d.`user_id`, d.`username`, d.`source`, d.`app_version`, d.`platform`, " +
                            "d.`arch`, d.`client_ip`, d.`device_ids_json`, d.`device_count`, d.`first_seen_at`, " +
                            "d.`last_seen_at`, d.`heartbeat_count`, u.`display_name`, u.`department`, u.`role`" +
                            " FROM `cowork_daily_active_users` d LEFT JOIN `users` u ON u.`id` = d.`user_id`"
            );
            sql.append(baseWhere);
            List<Object> params = new ArrayList<>(baseParams);
            if (cursorDate != null) {
                sql.append(" AND (d.`stat_date` < ? OR (d.`stat_date` = ? AND d.`last_seen_at` < ?) " +
                        "OR (d.`stat_date` = ? AND d.`last_seen_at` = ? AND d.`user_id` > ?))");
                params.add(cursorDate);
                params.add(cursorDate);
                params.add(cursorLastSeen);
                params.add(cursorDate);
                params.add(cursorLastSeen);
                params.add(cursorUserId);
            }
            sql.append(" ORDER BY d.`stat_date` DESC, d.`last_seen_at` DESC, d.`user_id` ASC LIMIT ?");
            params.add(Integer.valueOf(EXPORT_BATCH_SIZE));

            List<JoinedDailyUserRow> batch = jdbc.query(sql.toString(), JOINED_DAILY_USER_MAPPER, params.toArray());
            if (batch == null || batch.isEmpty()) {
                break;
            }
            for (JoinedDailyUserRow r : batch) {
                writeCsvRow(writer, formatUserExportRow(r));
            }
            writer.flush();
            if (batch.size() < EXPORT_BATCH_SIZE) {
                break;
            }
            JoinedDailyUserRow last = batch.get(batch.size() - 1);
            cursorDate = last.statDate;
            cursorLastSeen = Long.valueOf(last.lastSeenAt);
            cursorUserId = last.userId;
        }
    }

    private List<String> formatUserExportRow(JoinedDailyUserRow r) {
        String displayName = isBlank(r.displayName) ? "" : r.displayName.trim();
        String department = isBlank(r.department) ? "" : r.department.trim();
        String roleLabel = "admin".equalsIgnoreCase(r.role) ? "管理员" : "普通用户";
        String platformArch = formatPlatformArchLabel(r.platform, r.arch);
        String ver = ClientPresenceService.normalizeVersion(r.appVersion);
        String versionLabel = ver == null ? "未上报" : "v" + ver;
        String sourceLabel = ClientPresenceService.SOURCE_HEARTBEAT.equals(r.source) ? "实时心跳" : "配置兼容";
        String firstSeen = Instant.ofEpochMilli(r.firstSeenAt).atZone(BUSINESS_ZONE).format(DATETIME_FORMATTER);
        String lastSeen = Instant.ofEpochMilli(r.lastSeenAt).atZone(BUSINESS_ZONE).format(DATETIME_FORMATTER);
        return Arrays.asList(
                r.statDate,
                r.username == null ? "" : r.username,
                displayName,
                department,
                roleLabel,
                String.valueOf(Math.max(1, r.deviceCount)),
                platformArch,
                versionLabel,
                sourceLabel,
                firstSeen,
                lastSeen
        );
    }

    private DailyStatItem buildMergedTodayStat(LocalDate today, DailyStatsRow stored, long now) {
        String todayStr = formatDate(today);
        long todayStartMs = dayStartMs(today);

        AggregateSnapshot agg = aggregateDailyActiveUsers(todayStr);
        List<CoworkClientSession> effectiveOnline = loadEffectiveTodayOnlineSessions(todayStartMs, now);
        Set<String> onlineUserIds = new HashSet<>();
        for (CoworkClientSession s : effectiveOnline) {
            if (!isBlank(s.getUserId())) {
                onlineUserIds.add(s.getUserId().trim());
            }
        }
        int liveOnlineUsers = onlineUserIds.size();
        int liveOnlineDevices = effectiveOnline.size();

        int storedPeakUsers = stored == null ? 0 : stored.peakOnlineUsers;
        Long storedPeakAt = stored == null ? null : stored.peakOnlineAt;
        int storedPeakDevices = stored == null ? 0 : stored.peakOnlineDevices;
        Long storedPeakDevicesAt = stored == null ? null : stored.peakDevicesAt;

        int peakUsers;
        Long peakOnlineAt;
        if (liveOnlineUsers > storedPeakUsers) {
            peakUsers = liveOnlineUsers;
            peakOnlineAt = Long.valueOf(now);
        } else {
            peakUsers = storedPeakUsers;
            peakOnlineAt = peakUsers > 0 ? storedPeakAt : null;
        }

        int peakDevices;
        Long peakDevicesAt;
        if (liveOnlineDevices > storedPeakDevices) {
            peakDevices = liveOnlineDevices;
            peakDevicesAt = Long.valueOf(now);
        } else {
            peakDevices = storedPeakDevices;
            peakDevicesAt = peakDevices > 0 ? storedPeakDevicesAt : null;
        }

        Set<String> todayUnionUsers = new HashSet<>(agg.userIds);
        todayUnionUsers.addAll(onlineUserIds);
        int storedDau = stored == null ? 0 : stored.dauUsers;
        int storedActiveDevices = stored == null ? 0 : stored.activeDevices;
        int dauUsers = Math.max(Math.max(todayUnionUsers.size(), storedDau), peakUsers);
        int activeDevices = Math.max(Math.max(agg.activeDevices, storedActiveDevices), peakDevices);

        Map<String, Integer> platformDist = !agg.platformDist.isEmpty()
                ? agg.platformDist
                : parseJsonIntMap(stored == null ? null : stored.platformDistJson);
        Map<String, Integer> versionDist = !agg.versionDist.isEmpty()
                ? agg.versionDist
                : parseJsonIntMap(stored == null ? null : stored.versionDistJson);

        if (liveOnlineUsers > storedPeakUsers || liveOnlineDevices > storedPeakDevices) {
            persistObservedPeakSafely(todayStr, dauUsers, activeDevices, liveOnlineUsers, liveOnlineDevices,
                    now, writeJsonMap(platformDist), writeJsonMap(versionDist));
        }

        return new DailyStatItem(
                todayStr,
                dauUsers,
                activeDevices,
                peakUsers,
                peakOnlineAt,
                peakDevices,
                peakDevicesAt,
                platformDist,
                versionDist,
                stored != null && stored.reconciledAt != null
        );
    }

    private void persistObservedPeakSafely(String statDate, int dauUsers, int activeDevices,
                                           int liveOnlineUsers, int liveOnlineDevices,
                                           long nowMs, DailyStatsRow stored) {
        String platJson = stored != null && !isBlank(stored.platformDistJson) ? stored.platformDistJson : "{}";
        String verJson = stored != null && !isBlank(stored.versionDistJson) ? stored.versionDistJson : "{}";
        persistObservedPeakSafely(statDate, dauUsers, activeDevices, liveOnlineUsers, liveOnlineDevices,
                nowMs, platJson, verJson);
    }

    private void persistObservedPeakSafely(String statDate, int dauUsers, int activeDevices,
                                           int liveOnlineUsers, int liveOnlineDevices,
                                           long nowMs, String platJson, String verJson) {
        try {
            jdbc.update(
                    UPSERT_DAILY_STATS_SAMPLE_SQL,
                    statDate,
                    Integer.valueOf(dauUsers),
                    Integer.valueOf(activeDevices),
                    Integer.valueOf(liveOnlineUsers),
                    liveOnlineUsers > 0 ? Long.valueOf(nowMs) : null,
                    Integer.valueOf(liveOnlineDevices),
                    liveOnlineDevices > 0 ? Long.valueOf(nowMs) : null,
                    platJson,
                    verJson,
                    Long.valueOf(nowMs)
            );
        } catch (Exception e) {
            log.warn("Failed to persist observed intraday peak for {}: {}", statDate, e.getMessage());
        }
    }

    private List<CoworkClientSession> loadEffectiveTodayOnlineSessions(long todayStartMs, long now) {
        if (sessionMapper == null) {
            return Collections.emptyList();
        }
        List<CoworkClientSession> recent = sessionMapper.selectList(Wrappers.<CoworkClientSession>lambdaQuery()
                .ge(CoworkClientSession::getLastSeenAt, todayStartMs));
        if (recent == null || recent.isEmpty()) {
            return Collections.emptyList();
        }
        List<CoworkClientSession> todayOnly = new ArrayList<>(recent.size());
        for (CoworkClientSession session : recent) {
            if (session != null && session.getLastSeenAt() != null && session.getLastSeenAt().longValue() >= todayStartMs) {
                todayOnly.add(session);
            }
        }
        return ClientPresenceService.filterEffectiveOnlineSessions(todayOnly, now);
    }

    private AggregateSnapshot aggregateDailyActiveUsers(String statDate) {
        List<DailyActiveAggregateRow> rows = jdbc.query(
                "SELECT `user_id`, `platform`, `app_version`, `device_count` " +
                        "FROM `cowork_daily_active_users` WHERE `stat_date` = ?",
                DAILY_ACTIVE_AGG_MAPPER,
                statDate
        );
        if (rows == null || rows.isEmpty()) {
            return new AggregateSnapshot(0, 0, Collections.<String, Integer>emptyMap(),
                    Collections.<String, Integer>emptyMap(), Collections.<String>emptySet());
        }
        int activeDevices = 0;
        Map<String, Integer> platformCounts = new HashMap<>();
        Map<String, Integer> versionCounts = new HashMap<>();
        Set<String> userIds = new HashSet<>(rows.size());

        for (DailyActiveAggregateRow row : rows) {
            if (!isBlank(row.userId)) {
                userIds.add(row.userId.trim());
            }
            activeDevices += Math.max(1, row.deviceCount);
            String plat = normalizeStoredPlatform(row.platform);
            platformCounts.put(plat, Integer.valueOf(platformCounts.getOrDefault(plat, Integer.valueOf(0)).intValue() + 1));
            String ver = ClientPresenceService.normalizeVersion(row.appVersion);
            String verKey = ver == null ? "unknown" : ver;
            versionCounts.put(verKey, Integer.valueOf(versionCounts.getOrDefault(verKey, Integer.valueOf(0)).intValue() + 1));
        }

        return new AggregateSnapshot(
                rows.size(),
                activeDevices,
                sortCountMapDescending(platformCounts),
                sortCountMapDescending(versionCounts),
                userIds
        );
    }

    private DailyStatsRow findDailyStatsRow(String statDate) {
        List<DailyStatsRow> rows = jdbc.query(
                "SELECT `stat_date`, `dau_users`, `active_devices`, `peak_online_users`, `peak_online_at`, " +
                        "`peak_online_devices`, `peak_devices_at`, `platform_dist_json`, `version_dist_json`, `reconciled_at` " +
                        "FROM `cowork_daily_online_stats` WHERE `stat_date` = ?",
                DAILY_STATS_ROW_MAPPER,
                statDate
        );
        return rows == null || rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, DailyStatsRow> loadStatsMap(String startDate, String endDate) {
        List<DailyStatsRow> rows = jdbc.query(
                "SELECT `stat_date`, `dau_users`, `active_devices`, `peak_online_users`, `peak_online_at`, " +
                        "`peak_online_devices`, `peak_devices_at`, `platform_dist_json`, `version_dist_json`, `reconciled_at` " +
                        "FROM `cowork_daily_online_stats` WHERE `stat_date` >= ? AND `stat_date` <= ? " +
                        "ORDER BY `stat_date` ASC",
                DAILY_STATS_ROW_MAPPER,
                startDate,
                endDate
        );
        Map<String, DailyStatsRow> map = new HashMap<>();
        if (rows != null) {
            for (DailyStatsRow row : rows) {
                map.put(row.statDate, row);
            }
        }
        return map;
    }

    private Map<String, Set<String>> loadRecentActiveDatesByUser(List<JoinedDailyUserRow> pageRows,
                                                                 String startDate, String endDate) {
        if (pageRows == null || pageRows.isEmpty()) {
            return Collections.emptyMap();
        }
        Set<String> userIds = new LinkedHashSet<>();
        for (JoinedDailyUserRow row : pageRows) {
            if (!isBlank(row.userId)) {
                userIds.add(row.userId.trim());
            }
        }
        if (userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        StringBuilder placeholders = new StringBuilder();
        List<Object> params = new ArrayList<>(userIds.size() + 2);
        params.add(startDate);
        params.add(endDate);
        for (String id : userIds) {
            if (placeholders.length() > 0) {
                placeholders.append(',');
            }
            placeholders.append('?');
            params.add(id);
        }
        final Map<String, Set<String>> result = new HashMap<>();
        jdbc.query(
                "SELECT `user_id`, `stat_date` FROM `cowork_daily_active_users` " +
                        "WHERE `stat_date` >= ? AND `stat_date` <= ? AND `user_id` IN (" + placeholders + ")",
                new RowMapper<Void>() {
                    @Override
                    public Void mapRow(ResultSet rs, int rowNum) throws SQLException {
                        String uid = rs.getString("user_id");
                        String d = rs.getString("stat_date");
                        if (uid != null && d != null) {
                            result.computeIfAbsent(uid, k -> new HashSet<>()).add(d);
                        }
                        return null;
                    }
                },
                params.toArray()
        );
        return result;
    }

    private ExistingDailyRow loadExistingDailyRow(String statDate, String userId) {
        List<ExistingDailyRow> rows = jdbc.query(
                "SELECT `device_ids_json`, `source`, `app_version`, `platform`, `arch` " +
                        "FROM `cowork_daily_active_users` WHERE `stat_date` = ? AND `user_id` = ?",
                new RowMapper<ExistingDailyRow>() {
                    @Override
                    public ExistingDailyRow mapRow(ResultSet rs, int rowNum) throws SQLException {
                        return new ExistingDailyRow(
                                new LinkedHashSet<>(parseJsonList(rs.getString("device_ids_json"))),
                                rs.getString("source"),
                                ClientPresenceService.normalizeVersion(rs.getString("app_version")),
                                normalizeStoredPlatform(rs.getString("platform")),
                                ClientPresenceService.normalizeArch(rs.getString("arch"))
                        );
                    }
                },
                statDate,
                userId
        );
        if (rows == null || rows.isEmpty()) {
            return new ExistingDailyRow(Collections.<String>emptySet(), null, null, "unknown", null);
        }
        return rows.get(0);
    }

    private void appendDailyUserFilters(StringBuilder where, List<Object> params,
                                        String search, String department, String platform) {
        if (!search.isEmpty()) {
            String escaped = escapeLike(search.toLowerCase(Locale.ROOT));
            String pattern = "%" + escaped + "%";
            where.append(" AND (LOWER(d.`username`) LIKE ? ESCAPE '!' " +
                    "OR LOWER(COALESCE(u.`display_name`, '')) LIKE ? ESCAPE '!' " +
                    "OR LOWER(COALESCE(u.`department`, '')) LIKE ? ESCAPE '!')");
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
        }
        if (!department.isEmpty()) {
            where.append(" AND u.`department` = ?");
            params.add(department);
        }
        if (!platform.isEmpty()) {
            if ("unknown".equals(platform)) {
                where.append(" AND (d.`platform` IS NULL OR d.`platform` = '' OR LOWER(d.`platform`) = 'unknown')");
            } else {
                where.append(" AND LOWER(d.`platform`) = ?");
                params.add(platform);
            }
        }
    }

    private DailyStatItem toDailyStatItem(String dateStr, DailyStatsRow row) {
        if (row == null) {
            return new DailyStatItem(
                    dateStr, 0, 0, 0, null, 0, null,
                    Collections.<String, Integer>emptyMap(),
                    Collections.<String, Integer>emptyMap(),
                    false
            );
        }
        return new DailyStatItem(
                dateStr,
                row.dauUsers,
                row.activeDevices,
                row.peakOnlineUsers,
                row.peakOnlineUsers > 0 ? row.peakOnlineAt : null,
                row.peakOnlineDevices,
                row.peakOnlineDevices > 0 ? row.peakDevicesAt : null,
                parseJsonIntMap(row.platformDistJson),
                parseJsonIntMap(row.versionDistJson),
                row.reconciledAt != null
        );
    }

    private void flushAndEvictPastDayEntriesIfDayChanged(String currentDate) {
        if (currentDate.equals(throttleDate)) {
            return;
        }
        synchronized (rolloverLock) {
            if (currentDate.equals(throttleDate)) {
                return;
            }
            String prefix = currentDate + "|";
            List<String> staleKeys = new ArrayList<>();
            for (String key : throttleCache.keySet()) {
                if (!key.startsWith(prefix)) {
                    staleKeys.add(key);
                }
            }
            for (String key : staleKeys) {
                ThrottleEntry snapshot = throttleCache.get(key);
                if (snapshot == null) {
                    continue;
                }
                synchronized (userLock(snapshot.userId)) {
                    ThrottleEntry current = throttleCache.get(key);
                    if (current != null && !current.statDate.equals(currentDate)) {
                        if (current.pendingHeartbeats > 0) {
                            try {
                                persistPendingEntry(key, current);
                            } catch (Exception e) {
                                log.warn("Failed to flush previous-day activity for {}: {}", current.userId, e.getMessage());
                            }
                        }
                        throttleCache.remove(key);
                    }
                }
            }
            throttleDate = currentDate;
        }
    }

    private void flushPendingEntries(boolean flushAll) {
        if (jdbc == null) {
            return;
        }
        long now = clock.millis();
        String todayStr = formatStatDate(now);
        for (String key : new ArrayList<>(throttleCache.keySet())) {
            ThrottleEntry snapshot = throttleCache.get(key);
            if (snapshot == null) {
                continue;
            }
            boolean isPastDay = !todayStr.equals(snapshot.statDate);
            if (!flushAll && !isPastDay && snapshot.pendingHeartbeats <= 0) {
                continue;
            }
            if (!flushAll && !isPastDay && now - snapshot.lastWriteMs < ACTIVITY_THROTTLE_MS) {
                continue;
            }
            synchronized (userLock(snapshot.userId)) {
                ThrottleEntry current = throttleCache.get(key);
                if (current == null) {
                    continue;
                }
                boolean currentPastDay = !todayStr.equals(current.statDate);
                if (current.pendingHeartbeats > 0
                        && (flushAll || currentPastDay || now - current.lastWriteMs >= ACTIVITY_THROTTLE_MS)) {
                    try {
                        persistPendingEntry(key, current);
                    } catch (Exception e) {
                        log.warn("Failed to flush pending daily activity for {}: {}", current.userId, e.getMessage());
                    }
                }
                if (currentPastDay) {
                    throttleCache.remove(key);
                }
            }
        }
    }

    /** Caller must hold {@code userLock(entry.userId)}. */
    private void persistPendingEntry(String cacheKey, ThrottleEntry entry) {
        if (entry.pendingHeartbeats <= 0) {
            return;
        }
        long flushSeenAt = entry.pendingLastSeenAt > 0L ? entry.pendingLastSeenAt : entry.lastWriteMs;
        int count = entry.pendingHeartbeats;
        jdbc.update(
                UPSERT_DAILY_ACTIVE_SQL,
                entry.statDate,
                entry.userId,
                entry.username,
                entry.source,
                entry.appVersion,
                entry.platform,
                entry.arch,
                entry.pendingClientIp,
                writeJsonList(entry.deviceIds),
                Integer.valueOf(Math.max(1, entry.deviceIds.size())),
                Long.valueOf(flushSeenAt),
                Long.valueOf(flushSeenAt),
                Long.valueOf(flushSeenAt),
                Integer.valueOf(count)
        );
        throttleCache.put(cacheKey, new ThrottleEntry(
                entry.statDate, entry.userId, entry.username, flushSeenAt,
                entry.source, entry.appVersion, entry.platform, entry.arch,
                entry.pendingClientIp, entry.deviceIds));
    }

    private Object userLock(String userId) {
        return userLocks[(userId.hashCode() & Integer.MAX_VALUE) % USER_LOCK_STRIPES];
    }

    int getThrottleCacheSize() {
        return throttleCache.size();
    }

    static Set<String> mergeDeviceIds(Collection<String> existing, String added) {
        return mergeDeviceIds(existing, Collections.singletonList(added));
    }

    static Set<String> mergeDeviceIds(Collection<String> existing, Collection<String> added) {
        LinkedHashSet<String> all = new LinkedHashSet<>();
        if (existing != null) {
            for (String id : existing) {
                if (!isBlank(id)) {
                    all.add(id.trim());
                }
            }
        }
        if (added != null) {
            for (String id : added) {
                if (!isBlank(id)) {
                    all.add(id.trim());
                }
            }
        }
        boolean hasRealDevice = false;
        for (String id : all) {
            if (!ClientPresenceService.LEGACY_DEVICE_ID.equalsIgnoreCase(id)) {
                hasRealDevice = true;
                break;
            }
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String id : all) {
            if (hasRealDevice && ClientPresenceService.LEGACY_DEVICE_ID.equalsIgnoreCase(id)) {
                continue;
            }
            result.add(id);
            if (result.size() >= MAX_DEVICES_PER_USER_DAY) {
                break;
            }
        }
        if (result.isEmpty()) {
            result.add(ClientPresenceService.LEGACY_DEVICE_ID);
        }
        return result;
    }

    private static void writeCsvRow(BufferedWriter writer, List<String> cells) throws IOException {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                writer.write(',');
            }
            writer.write(escapeCsvCell(cells.get(i)));
        }
        writer.write("\r\n");
    }

    /**
     * Neutralizes spreadsheet formula injection (DDE/CSV injection) and applies RFC 4180 quoting.
     */
    public static String escapeCsvCell(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw;
        if (needsFormulaNeutralization(value)) {
            value = "'" + value;
        }
        if (value.indexOf(',') >= 0 || value.indexOf('"') >= 0 || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    private static boolean needsFormulaNeutralization(String value) {
        if (value.isEmpty()) {
            return false;
        }
        char first = value.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r' || first == '\n') {
            return true;
        }
        int idx = 0;
        while (idx < value.length() && Character.isWhitespace(value.charAt(idx))) {
            idx++;
        }
        if (idx > 0 && idx < value.length()) {
            char firstNonSpace = value.charAt(idx);
            return firstNonSpace == '=' || firstNonSpace == '+' || firstNonSpace == '-' || firstNonSpace == '@';
        }
        return false;
    }

    /**
     * Builds a standards-compliant RFC 6266 / RFC 5987 Content-Disposition header carrying both
     * an ASCII fallback filename and a UTF-8 percent-encoded filename*.
     */
    public static String buildContentDisposition(String asciiFilename, String utf8Filename) {
        String safeAscii = asciiFilename.replaceAll("[^A-Za-z0-9._-]", "_");
        return "attachment; filename=\"" + safeAscii + "\"; filename*=UTF-8''" + encodeRfc5987(utf8Filename);
    }

    private static String encodeRfc5987(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int ch = b & 0xFF;
            if ((ch >= 'A' && ch <= 'Z')
                    || (ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9')
                    || ch == '-' || ch == '.' || ch == '_' || ch == '~') {
                sb.append((char) ch);
            } else {
                sb.append('%');
                sb.append(Character.toUpperCase(Character.forDigit((ch >> 4) & 0xF, 16)));
                sb.append(Character.toUpperCase(Character.forDigit(ch & 0xF, 16)));
            }
        }
        return sb.toString();
    }

    static LocalDate[] resolveDateRange(String rawStart, String rawEnd, LocalDate today,
                                        int defaultDays, int maxSpanDays) {
        LocalDate end;
        LocalDate start;
        if (isBlank(rawStart) && isBlank(rawEnd)) {
            end = today;
            start = today.minusDays(defaultDays - 1L);
        } else if (isBlank(rawStart)) {
            end = parseStrictDate(rawEnd, "结束日期格式无效，应为 YYYY-MM-DD");
            start = end.minusDays(defaultDays - 1L);
        } else if (isBlank(rawEnd)) {
            start = parseStrictDate(rawStart, "开始日期格式无效，应为 YYYY-MM-DD");
            end = today;
        } else {
            start = parseStrictDate(rawStart, "开始日期格式无效，应为 YYYY-MM-DD");
            end = parseStrictDate(rawEnd, "结束日期格式无效，应为 YYYY-MM-DD");
        }
        if (start.isAfter(end)) {
            throw new IllegalArgumentException("开始日期不能晚于结束日期");
        }
        long span = ChronoUnit.DAYS.between(start, end) + 1L;
        if (span > maxSpanDays) {
            throw new IllegalArgumentException("日期跨度不能超过 " + maxSpanDays + " 天");
        }
        return new LocalDate[]{start, end};
    }

    static LocalDate parseStrictDate(String raw, String errorMessage) {
        String trimmed = raw == null ? "" : raw.trim();
        if (!STRICT_DATE_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(errorMessage);
        }
        try {
            return LocalDate.parse(trimmed, DATE_FORMATTER);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(errorMessage);
        }
    }

    private static String normalizePlatformFilter(String raw) {
        if (raw.isEmpty()) {
            return "";
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if ("macos".equals(lower) || "windows".equals(lower) || "linux".equals(lower) || "unknown".equals(lower)) {
            return lower;
        }
        throw new IllegalArgumentException("平台筛选参数无效");
    }

    private static String normalizeStoredPlatform(String raw) {
        if (isBlank(raw)) {
            return "unknown";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if ("macos".equals(lower) || "windows".equals(lower) || "linux".equals(lower)) {
            return lower;
        }
        return ClientPresenceService.normalizePlatform(lower, null);
    }

    private static String formatPlatformArchLabel(String platform, String arch) {
        String p = normalizeStoredPlatform(platform);
        String label;
        if ("macos".equals(p)) {
            label = "macOS";
        } else if ("windows".equals(p)) {
            label = "Windows";
        } else if ("linux".equals(p)) {
            label = "Linux";
        } else {
            return "未知";
        }
        return isBlank(arch) ? label : label + " / " + arch.trim();
    }

    private static String formatChineseWeekday(DayOfWeek dow) {
        switch (dow) {
            case MONDAY: return "周一";
            case TUESDAY: return "周二";
            case WEDNESDAY: return "周三";
            case THURSDAY: return "周四";
            case FRIDAY: return "周五";
            case SATURDAY: return "周六";
            case SUNDAY: return "周日";
            default: return "";
        }
    }

    private static String formatPercent(int part, int total) {
        if (total <= 0 || part <= 0) {
            return "0.0%";
        }
        double pct = Math.round(((double) part * 1000.0) / total) / 10.0;
        return String.format(Locale.ROOT, "%.1f%%", Double.valueOf(pct));
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private static Map<String, Integer> sortCountMapDescending(Map<String, Integer> raw) {
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(raw.entrySet());
        entries.sort(Comparator.<Map.Entry<String, Integer>>comparingInt(e -> e.getValue().intValue()).reversed()
                .thenComparing(Map.Entry::getKey));
        Map<String, Integer> sorted = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : entries) {
            sorted.put(e.getKey(), e.getValue());
        }
        return sorted;
    }

    private String writeJsonList(Collection<String> values) {
        try {
            return objectMapper.writeValueAsString(values);
        } catch (Exception e) {
            return "[]";
        }
    }

    private String writeJsonMap(Map<String, Integer> values) {
        try {
            return objectMapper.writeValueAsString(values == null ? Collections.emptyMap() : values);
        } catch (Exception e) {
            return "{}";
        }
    }

    private List<String> parseJsonList(String json) {
        if (isBlank(json)) {
            return Collections.emptyList();
        }
        try {
            List<String> list = objectMapper.readValue(json, new TypeReference<List<String>>() {});
            return list == null ? Collections.<String>emptyList() : list;
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private Map<String, Integer> parseJsonIntMap(String json) {
        if (isBlank(json)) {
            return Collections.emptyMap();
        }
        try {
            Map<String, Integer> map = objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Integer>>() {});
            return map == null ? Collections.<String, Integer>emptyMap() : map;
        } catch (Exception e) {
            return Collections.emptyMap();
        }
    }

    private static String validateTextParam(String raw, int maxLen, String errorMsg) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.length() > maxLen) {
            throw new IllegalArgumentException(errorMsg);
        }
        return trimmed;
    }

    private static String escapeLike(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    static LocalDate toBusinessDate(long epochMs) {
        return Instant.ofEpochMilli(epochMs).atZone(BUSINESS_ZONE).toLocalDate();
    }

    static String formatStatDate(long epochMs) {
        return formatDate(toBusinessDate(epochMs));
    }

    static String formatDate(LocalDate date) {
        return date.format(DATE_FORMATTER);
    }

    static long dayStartMs(LocalDate date) {
        return date.atStartOfDay(BUSINESS_ZONE).toInstant().toEpochMilli();
    }

    private static String sanitizeText(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
