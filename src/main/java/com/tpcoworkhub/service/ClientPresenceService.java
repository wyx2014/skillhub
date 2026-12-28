package com.tpcoworkhub.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.entity.CoworkClientSession;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.mapper.CoworkClientSessionMapper;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import javax.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class ClientPresenceService {
    private static final Logger log = LoggerFactory.getLogger(ClientPresenceService.class);

    public static final String SOURCE_HEARTBEAT = "heartbeat";
    public static final String SOURCE_CLIENT_CONFIG = "client_config";
    public static final String STATUS_ONLINE = "online";
    public static final String STATUS_OFFLINE = "offline";
    public static final String LEGACY_DEVICE_ID = "legacy";
    public static final String HEADER_DEVICE_ID = "X-Cowork-Device-Id";
    public static final String HEADER_VERSION = "X-Cowork-Version";
    public static final String HEADER_APP_VERSION = "X-App-Version";
    public static final String HEADER_PLATFORM = "X-Cowork-Platform";
    public static final String HEADER_ARCH = "X-Cowork-Arch";
    public static final String HEADER_SEC_CH_UA_PLATFORM = "Sec-CH-UA-Platform";
    private static final String HEADER_USER_AGENT = "User-Agent";
    public static final int HEARTBEAT_INTERVAL_SEC = 60;
    public static final long HEARTBEAT_ONLINE_WINDOW_MS = 180_000L;
    public static final long CLIENT_CONFIG_ONLINE_WINDOW_MS = 420_000L;
    private static final long RETENTION_MS = 30L * 24 * 60 * 60 * 1000;
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Pattern DEVICE_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._:@-]{1,128}$");
    private static final Pattern LEADING_V_VERSION_PATTERN = Pattern.compile("^[vV](?=[0-9])");
    private static final Pattern UA_COWORK_VERSION_PATTERN = Pattern.compile(
            "(?i)(?:^|[\\s(])(?:tp[-_ ]?cowork|cowork)/v?([0-9][A-Za-z0-9._+-]{0,63})");
    private static final Pattern UA_ARM64_PATTERN = Pattern.compile(
            "(?i)(?:^|[^a-z0-9])(arm64|aarch64)(?:[^a-z0-9]|$)");
    private static final Pattern UA_X64_PATTERN = Pattern.compile(
            "(?i)(?:^|[^a-z0-9])(x86_64|amd64|x64|win64|wow64)(?:[^a-z0-9]|$)");
    private static final Pattern UA_IA32_PATTERN = Pattern.compile(
            "(?i)(?:^|[^a-z0-9])(ia32|i386|i686)(?:[^a-z0-9]|$)");

    private final CoworkClientSessionMapper sessionMapper;
    private final UsersService usersService;
    private final ClientReleaseService releaseService;
    private final OnlineUsersArchiveService archiveService;
    private final Clock clock;

    public ClientPresenceService(CoworkClientSessionMapper sessionMapper, UsersService usersService) {
        this(sessionMapper, usersService, null, null, Clock.system(BUSINESS_ZONE));
    }

    public ClientPresenceService(CoworkClientSessionMapper sessionMapper, UsersService usersService, Clock clock) {
        this(sessionMapper, usersService, null, null, clock);
    }

    @Autowired
    public ClientPresenceService(
            CoworkClientSessionMapper sessionMapper,
            UsersService usersService,
            @Autowired(required = false) ClientReleaseService releaseService,
            @Autowired(required = false) OnlineUsersArchiveService archiveService) {
        this(sessionMapper, usersService, releaseService, archiveService, Clock.system(BUSINESS_ZONE));
    }

    public ClientPresenceService(
            CoworkClientSessionMapper sessionMapper,
            UsersService usersService,
            ClientReleaseService releaseService,
            Clock clock) {
        this(sessionMapper, usersService, releaseService, null, clock);
    }

    public ClientPresenceService(
            CoworkClientSessionMapper sessionMapper,
            UsersService usersService,
            ClientReleaseService releaseService,
            OnlineUsersArchiveService archiveService,
            Clock clock) {
        this.sessionMapper = sessionMapper;
        this.usersService = usersService;
        this.releaseService = releaseService;
        this.archiveService = archiveService;
        this.clock = clock == null ? Clock.system(BUSINESS_ZONE) : clock;
    }

    @Data
    public static class HeartbeatRequest {
        private String deviceId;
        private String appVersion;
        private String platform;
        private String arch;
    }

    @Data
    public static class OfflineRequest {
        private String deviceId;
    }

    @Value
    public static class UpdateSignal {
        boolean hasUpdate;
        @JsonInclude(JsonInclude.Include.ALWAYS)
        String version;
        boolean forceUpdate;
        @JsonProperty("isGray")
        boolean isGray;

        @JsonProperty("isGray")
        public boolean isGray() {
            return isGray;
        }
    }

    @Value
    @AllArgsConstructor
    public static class HeartbeatAck {
        long serverTime;
        int nextIntervalSec;
        @JsonInclude(JsonInclude.Include.ALWAYS)
        UpdateSignal updateSignal;

        public HeartbeatAck(long serverTime, int nextIntervalSec) {
            this(serverTime, nextIntervalSec, null);
        }
    }

    @Value
    public static class CountBucket {
        String key;
        long count;
    }

    @Value
    public static class Summary {
        long onlineUsers;
        long onlineDevices;
        long todayActiveUsers;
        long todayPeakOnlineUsers;
        @JsonInclude(JsonInclude.Include.ALWAYS)
        Long todayPeakOnlineAt;
        List<CountBucket> platforms;
        List<CountBucket> versions;
    }

    @Value
    public static class DeviceInfo {
        String deviceId;
        String source;
        String appVersion;
        String platform;
        String arch;
        String clientIp;
        long onlineSince;
        long lastSeenAt;
    }

    @Value
    public static class OnlineUserRow {
        String userId;
        String username;
        String role;
        long onlineSince;
        long lastSeenAt;
        int deviceCount;
        String primaryPlatform;
        String primaryVersion;
        boolean legacyOnly;
        List<DeviceInfo> devices;
    }

    @Value
    public static class OnlineDashboard {
        long serverTime;
        int heartbeatWindowSec;
        int legacyWindowSec;
        Summary summary;
        List<OnlineUserRow> items;
    }

    public HeartbeatAck heartbeat(AuthUser principal, HeartbeatRequest payload, HttpServletRequest request) {
        String deviceId = validateDeviceId(payload == null ? null : payload.getDeviceId(), false);
        long now = clock.millis();
        String rawUserAgent = request == null ? null : request.getHeader(HEADER_USER_AGENT);
        String userAgent = sanitizeText(rawUserAgent, 255);
        String appVersion = normalizeVersion(payload == null ? null : payload.getAppVersion());
        String platform = normalizePlatform(payload == null ? null : payload.getPlatform(),
                request == null ? null : request.getHeader(HEADER_SEC_CH_UA_PLATFORM),
                rawUserAgent);
        String arch = normalizeArch(firstNonBlank(
                payload == null ? null : payload.getArch(),
                extractArchFromUserAgent(rawUserAgent)));
        String clientIp = extractClientIp(request);

        upsertOnline(principal.getId(), principal.getUsername(), deviceId, SOURCE_HEARTBEAT,
                appVersion, platform, arch, clientIp, userAgent, now);
        markLegacyOffline(principal.getId(), now);
        recordDailyArchiveSafely(principal.getId(), principal.getUsername(), deviceId, SOURCE_HEARTBEAT,
                appVersion, platform, arch, clientIp, now);
        UpdateSignal updateSignal = null;
        if (releaseService != null) {
            try {
                updateSignal = releaseService.resolveHeartbeatUpdateSignal(
                        platform, arch, appVersion, principal.getId());
            } catch (Exception e) {
                log.warn("Failed to resolve heartbeat update signal for user {}: {}",
                        principal.getId(), e.getMessage());
                updateSignal = null;
            }
        }
        return new HeartbeatAck(now, HEARTBEAT_INTERVAL_SEC, updateSignal);
    }

    public void markOffline(AuthUser principal, OfflineRequest payload) {
        String deviceId = validateDeviceId(payload == null ? null : payload.getDeviceId(), true);
        long now = clock.millis();
        sessionMapper.update(null, Wrappers.<CoworkClientSession>lambdaUpdate()
                .eq(CoworkClientSession::getUserId, principal.getId())
                .eq(CoworkClientSession::getDeviceId, deviceId)
                .set(CoworkClientSession::getStatus, STATUS_OFFLINE)
                .set(CoworkClientSession::getOfflineAt, now)
                .set(CoworkClientSession::getUpdatedAt, now));
        if (!LEGACY_DEVICE_ID.equalsIgnoreCase(deviceId) && !hasActiveHeartbeat(principal.getId(), now)) {
            markLegacyOffline(principal.getId(), now);
        }
        if (archiveService != null) {
            try {
                archiveService.flushPendingUserActivity(principal.getId());
            } catch (Exception e) {
                log.warn("Failed to flush daily archive activity on offline for user {}: {}",
                        principal.getId(), e.getMessage());
            }
        }
    }

    public void touchFromClientConfig(Users user, HttpServletRequest request) {
        if (user == null || user.getId() == null) {
            return;
        }
        try {
            String headerDeviceId = request == null ? null : request.getHeader(HEADER_DEVICE_ID);
            if (isValidModernDeviceId(headerDeviceId)) {
                return;
            }
            long now = clock.millis();
            String rawUserAgent = request == null ? null : request.getHeader(HEADER_USER_AGENT);
            String userAgent = sanitizeText(rawUserAgent, 255);
            String appVersion = normalizeVersion(firstNonBlank(
                    request == null ? null : request.getHeader(HEADER_VERSION),
                    request == null ? null : request.getHeader(HEADER_APP_VERSION),
                    extractVersionFromUserAgent(rawUserAgent)));
            String platform = normalizePlatform(
                    request == null ? null : request.getHeader(HEADER_PLATFORM),
                    request == null ? null : request.getHeader(HEADER_SEC_CH_UA_PLATFORM),
                    rawUserAgent);
            String arch = normalizeArch(firstNonBlank(
                    request == null ? null : request.getHeader(HEADER_ARCH),
                    extractArchFromUserAgent(rawUserAgent)));
            String clientIp = extractClientIp(request);
            upsertOnline(user.getId(), user.getUsername(), LEGACY_DEVICE_ID, SOURCE_CLIENT_CONFIG,
                    appVersion, platform, arch, clientIp, userAgent, now);
            recordDailyArchiveSafely(user.getId(), user.getUsername(), LEGACY_DEVICE_ID, SOURCE_CLIENT_CONFIG,
                    appVersion, platform, arch, clientIp, now);
        } catch (Exception e) {
            log.warn("Failed to record cowork presence from client-config for user {}: {}", user.getId(), e.getMessage());
        }
    }

    public OnlineDashboard dashboard(String search, String platformFilter, String versionFilter) {
        long now = clock.millis();
        long todayStartMs = Instant.ofEpochMilli(now)
                .atZone(BUSINESS_ZONE)
                .toLocalDate()
                .atStartOfDay(BUSINESS_ZONE)
                .toInstant()
                .toEpochMilli();
        long querySince = Math.min(todayStartMs, now - CLIENT_CONFIG_ONLINE_WINDOW_MS);

        List<CoworkClientSession> recent = sessionMapper.selectList(Wrappers.<CoworkClientSession>lambdaQuery()
                .ge(CoworkClientSession::getLastSeenAt, querySince));
        if (recent == null) {
            recent = Collections.emptyList();
        }

        long todayActiveUsers = recent.stream()
                .filter(s -> s.getLastSeenAt() != null && s.getLastSeenAt() >= todayStartMs)
                .map(CoworkClientSession::getUserId)
                .filter(Objects::nonNull)
                .distinct()
                .count();

        List<CoworkClientSession> effectiveOnline = filterEffectiveOnlineSessions(recent, now);

        Map<String, List<CoworkClientSession>> byUser = effectiveOnline.stream()
                .collect(Collectors.groupingBy(CoworkClientSession::getUserId));

        Map<String, Users> userLookup = loadUsers(byUser.keySet());

        List<CountBucket> platforms = countBuckets(effectiveOnline,
                s -> normalizePlatform(s.getPlatform(), s.getUserAgent()));
        List<CountBucket> versions = countBuckets(effectiveOnline,
                s -> {
                    String normalized = normalizeVersion(s.getAppVersion());
                    return normalized == null ? "unknown" : normalized;
                });

        List<CoworkClientSession> todayOnlineSessions = effectiveOnline.stream()
                .filter(s -> s.getLastSeenAt() != null && s.getLastSeenAt().longValue() >= todayStartMs)
                .collect(Collectors.toList());
        long todayOnlineUsers = todayOnlineSessions.stream()
                .map(CoworkClientSession::getUserId)
                .filter(Objects::nonNull)
                .distinct()
                .count();
        long todayOnlineDevices = todayOnlineSessions.size();

        long effectiveTodayActive = todayActiveUsers;
        long todayPeakOnlineUsers = todayOnlineUsers;
        Long todayPeakOnlineAt = todayPeakOnlineUsers > 0 ? Long.valueOf(now) : null;
        if (archiveService != null) {
            OnlineUsersArchiveService.TodayPeakSnapshot snap =
                    archiveService.resolveTodaySnapshot(todayActiveUsers, todayOnlineUsers, todayOnlineDevices, now);
            effectiveTodayActive = snap.getTodayActiveUsers();
            todayPeakOnlineUsers = snap.getTodayPeakOnlineUsers();
            todayPeakOnlineAt = snap.getTodayPeakOnlineAt();
        }

        Summary summary = new Summary(
                byUser.size(),
                effectiveOnline.size(),
                effectiveTodayActive,
                todayPeakOnlineUsers,
                todayPeakOnlineAt,
                platforms,
                versions
        );

        List<OnlineUserRow> allRows = new ArrayList<>();
        for (Map.Entry<String, List<CoworkClientSession>> entry : byUser.entrySet()) {
            String userId = entry.getKey();
            List<CoworkClientSession> sessions = entry.getValue();
            sessions.sort(Comparator
                    .comparing((CoworkClientSession s) -> SOURCE_HEARTBEAT.equals(s.getSource()) ? 0 : 1)
                    .thenComparing(CoworkClientSession::getLastSeenAt, Comparator.reverseOrder())
                    .thenComparing(CoworkClientSession::getDeviceId));

            Users currentUser = userLookup.get(userId);
            CoworkClientSession primary = sessions.get(0);
            String username = currentUser != null && !isBlank(currentUser.getUsername())
                    ? currentUser.getUsername() : primary.getUsername();
            String role = currentUser != null && !isBlank(currentUser.getRole())
                    ? currentUser.getRole() : "user";

            long earliestOnlineSince = sessions.stream()
                    .mapToLong(s -> s.getOnlineSince() != null ? s.getOnlineSince() : s.getLastSeenAt())
                    .min().orElse(now);
            long latestSeenAt = sessions.stream()
                    .mapToLong(CoworkClientSession::getLastSeenAt)
                    .max().orElse(now);
            boolean legacyOnly = sessions.stream().allMatch(s -> SOURCE_CLIENT_CONFIG.equals(s.getSource()));

            List<DeviceInfo> devices = sessions.stream()
                    .map(s -> new DeviceInfo(
                            s.getDeviceId(),
                            s.getSource(),
                            normalizeVersion(s.getAppVersion()),
                            normalizePlatform(s.getPlatform(), s.getUserAgent()),
                            isBlank(s.getArch()) ? null : s.getArch().trim(),
                            isBlank(s.getClientIp()) ? null : s.getClientIp().trim(),
                            s.getOnlineSince() != null ? s.getOnlineSince() : s.getLastSeenAt(),
                            s.getLastSeenAt()
                    ))
                    .collect(Collectors.toList());

            allRows.add(new OnlineUserRow(
                    userId,
                    username,
                    role,
                    earliestOnlineSince,
                    latestSeenAt,
                    devices.size(),
                    normalizePlatform(primary.getPlatform(), primary.getUserAgent()),
                    normalizeVersion(primary.getAppVersion()),
                    legacyOnly,
                    devices
            ));
        }

        // Stable seating order in the study room: earliest arrived stays in front.
        allRows.sort(Comparator.comparingLong(OnlineUserRow::getOnlineSince)
                .thenComparing(OnlineUserRow::getUserId));

        String normalizedSearch = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        String normalizedPlatform = platformFilter == null ? "" : platformFilter.trim().toLowerCase(Locale.ROOT);
        String normalizedVersion = versionFilter == null ? "" : versionFilter.trim();

        List<OnlineUserRow> filtered = allRows.stream()
                .filter(row -> matchesFilters(row, normalizedSearch, normalizedPlatform, normalizedVersion))
                .collect(Collectors.toList());

        return new OnlineDashboard(
                now,
                (int) (HEARTBEAT_ONLINE_WINDOW_MS / 1000L),
                (int) (CLIENT_CONFIG_ONLINE_WINDOW_MS / 1000L),
                summary,
                filtered
        );
    }

    @Scheduled(fixedDelay = 6L * 60 * 60 * 1000L, initialDelay = 10L * 60 * 1000L)
    public void pruneExpiredSessions() {
        try {
            long cutoff = clock.millis() - RETENTION_MS;
            sessionMapper.delete(Wrappers.<CoworkClientSession>lambdaQuery()
                    .lt(CoworkClientSession::getLastSeenAt, cutoff));
        } catch (Exception e) {
            log.warn("Failed to prune old cowork sessions: {}", e.getMessage());
        }
    }

    private void upsertOnline(String userId, String username, String deviceId, String source,
                              String appVersion, String platform, String arch, String clientIp,
                              String userAgent, long now) {
        CoworkClientSession existing = findSession(userId, deviceId);
        if (existing == null) {
            CoworkClientSession created = new CoworkClientSession();
            created.setId(sessionId(userId, deviceId));
            created.setUserId(userId);
            created.setUsername(username);
            created.setDeviceId(deviceId);
            created.setSource(source);
            created.setStatus(STATUS_ONLINE);
            created.setAppVersion(appVersion);
            created.setPlatform(platform);
            created.setArch(arch);
            created.setClientIp(clientIp);
            created.setUserAgent(userAgent);
            created.setOnlineSince(now);
            created.setLastSeenAt(now);
            created.setOfflineAt(null);
            created.setCreatedAt(now);
            created.setUpdatedAt(now);
            try {
                sessionMapper.insert(created);
                return;
            } catch (DuplicateKeyException duplicate) {
                existing = findSession(userId, deviceId);
                if (existing == null) {
                    throw duplicate;
                }
            }
        }

        boolean continuous = isCurrentlyOnline(existing, now);
        long onlineSince = continuous && existing.getOnlineSince() != null ? existing.getOnlineSince() : now;
        String mergedVersion = !isBlank(appVersion) ? appVersion : normalizeVersion(existing.getAppVersion());
        String mergedPlatform = !"unknown".equals(platform) ? platform
                : (isBlank(existing.getPlatform()) ? "unknown" : existing.getPlatform());
        String mergedArch = !isBlank(arch) ? arch : existing.getArch();
        String mergedIp = !isBlank(clientIp) ? clientIp : existing.getClientIp();
        String mergedUa = !isBlank(userAgent) ? userAgent : existing.getUserAgent();

        sessionMapper.update(null, Wrappers.<CoworkClientSession>lambdaUpdate()
                .eq(CoworkClientSession::getUserId, userId)
                .eq(CoworkClientSession::getDeviceId, deviceId)
                .set(CoworkClientSession::getUsername, username)
                .set(CoworkClientSession::getSource, source)
                .set(CoworkClientSession::getStatus, STATUS_ONLINE)
                .set(CoworkClientSession::getAppVersion, mergedVersion)
                .set(CoworkClientSession::getPlatform, mergedPlatform)
                .set(CoworkClientSession::getArch, mergedArch)
                .set(CoworkClientSession::getClientIp, mergedIp)
                .set(CoworkClientSession::getUserAgent, mergedUa)
                .set(CoworkClientSession::getOnlineSince, onlineSince)
                .set(CoworkClientSession::getLastSeenAt, now)
                .set(CoworkClientSession::getOfflineAt, null)
                .set(CoworkClientSession::getUpdatedAt, now));
    }

    private boolean hasActiveHeartbeat(String userId, long now) {
        long cutoff = now - HEARTBEAT_ONLINE_WINDOW_MS;
        List<CoworkClientSession> sessions = sessionMapper.selectList(Wrappers.<CoworkClientSession>lambdaQuery()
                .eq(CoworkClientSession::getUserId, userId)
                .eq(CoworkClientSession::getSource, SOURCE_HEARTBEAT)
                .eq(CoworkClientSession::getStatus, STATUS_ONLINE)
                .ge(CoworkClientSession::getLastSeenAt, cutoff));
        if (sessions == null || sessions.isEmpty()) {
            return false;
        }
        return sessions.stream().anyMatch(s ->
                userId.equals(s.getUserId())
                        && SOURCE_HEARTBEAT.equals(s.getSource())
                        && isCurrentlyOnline(s, now));
    }

    private void markLegacyOffline(String userId, long now) {
        sessionMapper.update(null, Wrappers.<CoworkClientSession>lambdaUpdate()
                .eq(CoworkClientSession::getUserId, userId)
                .eq(CoworkClientSession::getDeviceId, LEGACY_DEVICE_ID)
                .eq(CoworkClientSession::getStatus, STATUS_ONLINE)
                .set(CoworkClientSession::getStatus, STATUS_OFFLINE)
                .set(CoworkClientSession::getOfflineAt, now)
                .set(CoworkClientSession::getUpdatedAt, now));
    }

    private CoworkClientSession findSession(String userId, String deviceId) {
        return sessionMapper.selectOne(Wrappers.<CoworkClientSession>lambdaQuery()
                .eq(CoworkClientSession::getUserId, userId)
                .eq(CoworkClientSession::getDeviceId, deviceId));
    }

    private Map<String, Users> loadUsers(Collection<String> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<Users> list = usersService.listByIds(userIds);
        if (list == null) {
            return Collections.emptyMap();
        }
        return list.stream().filter(Objects::nonNull)
                .collect(Collectors.toMap(Users::getId, Function.identity(), (a, b) -> a));
    }

    private static boolean matchesFilters(OnlineUserRow row, String search, String platform, String version) {
        if (!platform.isEmpty()) {
            boolean platformHit = row.getDevices().stream()
                    .anyMatch(d -> platform.equalsIgnoreCase(d.getPlatform()));
            if (!platformHit) return false;
        }
        if (!version.isEmpty()) {
            String normalizedFilter = "unknown".equalsIgnoreCase(version) ? "unknown" : normalizeVersion(version);
            boolean versionHit = row.getDevices().stream()
                    .anyMatch(d -> "unknown".equalsIgnoreCase(version)
                            ? isBlank(d.getAppVersion())
                            : (normalizedFilter != null && normalizedFilter.equalsIgnoreCase(
                                    d.getAppVersion() == null ? "" : d.getAppVersion())));
            if (!versionHit) return false;
        }
        if (!search.isEmpty()) {
            if (containsIgnoreCase(row.getUsername(), search) || containsIgnoreCase(row.getUserId(), search)) {
                return true;
            }
            return row.getDevices().stream().anyMatch(d ->
                    containsIgnoreCase(d.getDeviceId(), search)
                            || containsIgnoreCase(d.getClientIp(), search)
                            || containsIgnoreCase(d.getAppVersion(), search));
        }
        return true;
    }

    private void recordDailyArchiveSafely(String userId, String username, String deviceId, String source,
                                          String appVersion, String platform, String arch, String clientIp, long now) {
        if (archiveService == null) {
            return;
        }
        try {
            archiveService.recordActivity(userId, username, deviceId, source, appVersion, platform, arch, clientIp, now);
        } catch (Exception e) {
            log.warn("Failed to archive daily activity for user {}: {}", userId, e.getMessage());
        }
    }

    public static List<CoworkClientSession> filterEffectiveOnlineSessions(List<CoworkClientSession> sessions, long now) {
        if (sessions == null || sessions.isEmpty()) {
            return Collections.emptyList();
        }
        List<CoworkClientSession> activeRaw = sessions.stream()
                .filter(s -> isCurrentlyOnline(s, now))
                .collect(Collectors.toList());
        if (activeRaw.isEmpty()) {
            return Collections.emptyList();
        }
        // When a user already sends modern heartbeat signals, suppress the legacy client-config placeholder.
        Set<String> usersWithHeartbeat = activeRaw.stream()
                .filter(s -> SOURCE_HEARTBEAT.equals(s.getSource()))
                .map(CoworkClientSession::getUserId)
                .collect(Collectors.toSet());
        return activeRaw.stream()
                .filter(s -> !(SOURCE_CLIENT_CONFIG.equals(s.getSource()) && usersWithHeartbeat.contains(s.getUserId())))
                .collect(Collectors.toList());
    }

    public static boolean isCurrentlyOnline(CoworkClientSession session, long now) {
        if (session == null || !STATUS_ONLINE.equals(session.getStatus()) || session.getLastSeenAt() == null) {
            return false;
        }
        return now - session.getLastSeenAt() <= windowMs(session.getSource());
    }

    public static long windowMs(String source) {
        return SOURCE_CLIENT_CONFIG.equals(source) ? CLIENT_CONFIG_ONLINE_WINDOW_MS : HEARTBEAT_ONLINE_WINDOW_MS;
    }

    private static List<CountBucket> countBuckets(List<CoworkClientSession> sessions,
                                                  Function<CoworkClientSession, String> extractor) {
        Map<String, Long> counts = sessions.stream()
                .collect(Collectors.groupingBy(extractor, Collectors.counting()));
        return counts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Long>>comparingLong(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .map(e -> new CountBucket(e.getKey(), e.getValue()))
                .collect(Collectors.toList());
    }

    public static String validateDeviceId(String raw, boolean allowLegacy) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty() || !DEVICE_ID_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("设备标识无效");
        }
        if (!allowLegacy && LEGACY_DEVICE_ID.equalsIgnoreCase(trimmed)) {
            throw new IllegalArgumentException("设备标识无效");
        }
        return trimmed;
    }

    static boolean isValidModernDeviceId(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        return !trimmed.isEmpty()
                && DEVICE_ID_PATTERN.matcher(trimmed).matches()
                && !LEGACY_DEVICE_ID.equalsIgnoreCase(trimmed);
    }

    public static String normalizeVersion(String rawVersion) {
        String cleaned = sanitizeText(rawVersion, 64);
        if (cleaned == null) {
            return null;
        }
        String stripped = LEADING_V_VERSION_PATTERN.matcher(cleaned).replaceFirst("");
        return sanitizeText(stripped, 64);
    }

    public static String extractVersionFromUserAgent(String userAgent) {
        if (isBlank(userAgent)) {
            return null;
        }
        Matcher matcher = UA_COWORK_VERSION_PATTERN.matcher(userAgent);
        if (!matcher.find()) {
            return null;
        }
        return normalizeVersion(matcher.group(1));
    }

    public static String extractArchFromUserAgent(String userAgent) {
        if (isBlank(userAgent)) {
            return null;
        }
        if (UA_ARM64_PATTERN.matcher(userAgent).find()) {
            return "arm64";
        }
        if (UA_X64_PATTERN.matcher(userAgent).find()) {
            return "x64";
        }
        if (UA_IA32_PATTERN.matcher(userAgent).find()) {
            return "ia32";
        }
        return null;
    }

    static String normalizePlatform(String rawPlatform, String userAgent) {
        return normalizePlatform(rawPlatform, null, userAgent);
    }

    public static String normalizePlatform(String rawPlatform, String secChUaPlatform, String userAgent) {
        String fromPlatform = matchPlatformToken(rawPlatform);
        if (fromPlatform != null) {
            return fromPlatform;
        }
        String fromClientHint = matchPlatformToken(stripSurroundingQuotes(secChUaPlatform));
        if (fromClientHint != null) {
            return fromClientHint;
        }
        String fromUa = matchPlatformFromUserAgent(userAgent);
        return fromUa != null ? fromUa : "unknown";
    }

    private static String matchPlatformToken(String raw) {
        String candidate = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (candidate.isEmpty()) {
            return null;
        }
        if (candidate.contains("mac") || candidate.contains("darwin") || candidate.contains("osx")) return "macos";
        if (candidate.contains("win")) return "windows";
        if (candidate.contains("linux") || candidate.contains("ubuntu") || candidate.contains("debian")) return "linux";
        return null;
    }

    private static String matchPlatformFromUserAgent(String userAgent) {
        String ua = userAgent == null ? "" : userAgent.toLowerCase(Locale.ROOT);
        if (ua.isEmpty()) {
            return null;
        }
        if (ua.contains("macintosh") || ua.contains("mac os") || ua.contains("macos")
                || ua.contains("darwin") || ua.contains("osx")) return "macos";
        if (ua.contains("windows") || ua.contains("win64") || ua.contains("win32")) return "windows";
        if (ua.contains("linux") || ua.contains("x11") || ua.contains("ubuntu") || ua.contains("debian")) return "linux";
        return null;
    }

    private static String stripSurroundingQuotes(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.length() >= 2 && ((trimmed.startsWith("\"") && trimmed.endsWith("\""))
                || (trimmed.startsWith("'") && trimmed.endsWith("'")))) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    public static String normalizeArch(String rawArch) {
        String candidate = sanitizeText(rawArch, 32);
        if (candidate == null) return null;
        String lower = candidate.toLowerCase(Locale.ROOT);
        if ("aarch64".equals(lower)) return "arm64";
        if ("x86_64".equals(lower) || "amd64".equals(lower)) return "x64";
        return lower;
    }

    public static String extractClientIp(HttpServletRequest request) {
        if (request == null) return null;
        String forwarded = request.getHeader("X-Forwarded-For");
        if (!isBlank(forwarded)) {
            int comma = forwarded.indexOf(',');
            String first = (comma >= 0 ? forwarded.substring(0, comma) : forwarded).trim();
            if (!first.isEmpty()) return sanitizeText(first, 64);
        }
        String realIp = request.getHeader("X-Real-IP");
        if (!isBlank(realIp)) {
            return sanitizeText(realIp, 64);
        }
        return sanitizeText(request.getRemoteAddr(), 64);
    }

    private static String sessionId(String userId, String deviceId) {
        return UUID.nameUUIDFromBytes((userId + "\0" + deviceId).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String sanitizeText(String value, int maxLength) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        return trimmed.length() > maxLength ? trimmed.substring(0, maxLength) : trimmed;
    }

    public static String firstNonBlank(String... values) {
        if (values == null) return null;
        for (String value : values) {
            if (!isBlank(value)) return value;
        }
        return null;
    }

    private static boolean containsIgnoreCase(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
