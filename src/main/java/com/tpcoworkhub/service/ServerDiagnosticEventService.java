package com.tpcoworkhub.service;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.tpcoworkhub.config.RequestTraceFilter;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.servlet.http.HttpServletRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Persists lightweight, redacted server diagnostic events (4xx/5xx, upstream errors, slow requests,
 * and non-active client-config anomalies) with storm protection and scheduled retention cleanup.
 * Normal 2xx heartbeats and polling traffic are never persisted.
 */
@Service
public class ServerDiagnosticEventService {

    private static final Logger log = LoggerFactory.getLogger(ServerDiagnosticEventService.class);

    public static final String LEVEL_WARN = "WARN";
    public static final String LEVEL_ERROR = "ERROR";

    public static final String CATEGORY_HTTP_ERROR = "http_error";
    public static final String CATEGORY_UPSTREAM_ERROR = "upstream_error";
    public static final String CATEGORY_SLOW_REQUEST = "slow_request";
    public static final String CATEGORY_CLIENT_CONFIG = "client_config";

    public static final int DEFAULT_RETENTION_DAYS = 14;
    public static final long FEEDBACK_WINDOW_BEFORE_MS = 30L * 60L * 1000L;
    public static final long FEEDBACK_WINDOW_AFTER_MS = 2L * 60L * 1000L;
    public static final int MAX_SNAPSHOT_EVENTS = 20;
    public static final int MAX_DETAIL_EVENTS = 50;

    static final int DEFAULT_MAX_EVENTS_PER_MINUTE = 500;
    static final long DEFAULT_DEDUP_WINDOW_MS = 30_000L;
    private static final long RATE_WINDOW_MS = 60_000L;
    private static final int MAX_DEDUP_CACHE_SIZE = 2048;
    private static final int PRUNE_BATCH_SIZE = 5000;
    private static final int MAX_PRUNE_BATCHES = 20;

    private static final ZoneId EVENT_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter ISO_FORMATTER = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private static final Pattern SAFE_REQUEST_ID = Pattern.compile("^[A-Za-z0-9._-]{8,64}$");
    private static final Pattern SAFE_DEVICE_ID = Pattern.compile("^[A-Za-z0-9._:@-]{1,128}$");
    private static final Pattern BEARER_SECRET = Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]{6,}");
    private static final Pattern SK_SECRET = Pattern.compile("\\bsk-[A-Za-z0-9_-]{8,}");
    private static final Pattern PAT_SECRET = Pattern.compile("(?i)\\b(?:pat|token|apikey|api_key|password|secret)[=:]\\s*[^\\s,;\"'&]{4,}");

    private static final RowMapper<DiagnosticEvent> ROW_MAPPER = new RowMapper<DiagnosticEvent>() {
        @Override
        public DiagnosticEvent mapRow(ResultSet rs, int rowNum) throws SQLException {
            long createdAt = rs.getLong("created_at");
            int rawStatus = rs.getInt("http_status");
            Integer status = rs.wasNull() ? null : Integer.valueOf(rawStatus);
            int rawDuration = rs.getInt("duration_ms");
            Integer duration = rs.wasNull() ? null : Integer.valueOf(rawDuration);
            DiagnosticEvent event = new DiagnosticEvent();
            event.setId(Long.valueOf(rs.getLong("id")));
            event.setCreatedAt(createdAt);
            event.setTs(formatTimestamp(createdAt));
            event.setRequestId(rs.getString("request_id"));
            event.setLevel(rs.getString("level"));
            event.setCategory(rs.getString("category"));
            event.setMethod(rs.getString("http_method"));
            event.setPath(rs.getString("path"));
            event.setStatus(status);
            event.setDurationMs(duration);
            event.setErrorCode(rs.getString("error_code"));
            event.setSummary(rs.getString("summary"));
            return event;
        }
    };

    private final JdbcTemplate jdbc;
    private final int retentionDays;
    private final int maxEventsPerMinute;
    private final long dedupWindowMs;
    private final Clock clock;

    private final Object rateLock = new Object();
    private long rateWindowStartMs = 0L;
    private int rateWindowCount = 0;
    private final ConcurrentHashMap<String, Long> recentDedup = new ConcurrentHashMap<>();

    @Autowired
    public ServerDiagnosticEventService(
            JdbcTemplate jdbc,
            @Value("${tpcoworkhub.diagnostics.retention-days:" + DEFAULT_RETENTION_DAYS + "}") int retentionDays) {
        this(jdbc, retentionDays, DEFAULT_MAX_EVENTS_PER_MINUTE, DEFAULT_DEDUP_WINDOW_MS, Clock.systemUTC());
    }

    public ServerDiagnosticEventService(
            JdbcTemplate jdbc,
            int retentionDays,
            int maxEventsPerMinute,
            long dedupWindowMs,
            Clock clock) {
        this.jdbc = jdbc;
        this.retentionDays = Math.max(1, retentionDays);
        this.maxEventsPerMinute = Math.max(1, maxEventsPerMinute);
        this.dedupWindowMs = Math.max(0L, dedupWindowMs);
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DiagnosticEvent {
        @JsonIgnore
        private Long id;
        private long createdAt;
        private String ts;
        private String requestId;
        private String level;
        private String category;
        private String method;
        private String path;
        private Integer status;
        private Integer durationMs;
        private String errorCode;
        private String summary;
        private Boolean matchedByRequestId;

        public Map<String, Object> toJsonlEntry() {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("ts", ts != null ? ts : formatTimestamp(createdAt));
            entry.put("requestId", requestId);
            entry.put("level", level);
            entry.put("category", category);
            entry.put("method", method);
            entry.put("path", path);
            entry.put("status", status);
            entry.put("durationMs", durationMs);
            entry.put("errorCode", errorCode);
            entry.put("summary", summary);
            return entry;
        }
    }

    /**
     * Records a service-level diagnostic event using the active HTTP request context (if any) and marks
     * the request so {@link RequestTraceFilter} does not emit a duplicate generic {@code http_error}.
     */
    public boolean recordServiceEvent(String level,
                                      String category,
                                      String errorCode,
                                      Integer httpStatus,
                                      Integer durationMs,
                                      String explicitUserId,
                                      String summary) {
        HttpServletRequest request = currentHttpRequest();
        if (request != null) {
            request.setAttribute(RequestTraceFilter.ATTR_EVENT_RECORDED, Boolean.TRUE);
        }
        String requestId = resolveRequestId(request);
        String method = request == null ? null : request.getMethod();
        String path = request == null ? null : request.getRequestURI();
        String userId = firstNonBlank(explicitUserId, resolveUserId(request));
        String deviceId = resolveDeviceId(request);
        return record(requestId, level, category, method, path, httpStatus, durationMs, userId, deviceId, errorCode, summary);
    }

    /**
     * Persists a single diagnostic event with rate-limiting, short-window folding, redaction, and fail-safe DB writes.
     */
    public boolean record(String requestId,
                          String level,
                          String category,
                          String httpMethod,
                          String rawPath,
                          Integer httpStatus,
                          Integer durationMs,
                          String userId,
                          String deviceId,
                          String errorCode,
                          String summary) {
        if (jdbc == null) {
            return false;
        }
        long now = clock.millis();
        String cleanRequestId = sanitizeRequestId(requestId);
        if (cleanRequestId == null) {
            cleanRequestId = RequestTraceFilter.generateRequestId();
        }
        String cleanLevel = LEVEL_ERROR.equalsIgnoreCase(level) ? LEVEL_ERROR : LEVEL_WARN;
        String cleanCategory = sanitizeToken(category, 32, CATEGORY_HTTP_ERROR);
        String cleanMethod = sanitizeMethod(httpMethod);
        String cleanPath = sanitizePath(rawPath);
        String cleanUserId = sanitizeToken(userId, 64, null);
        String cleanDeviceId = sanitizeDeviceId(deviceId);
        String cleanErrorCode = sanitizeToken(errorCode, 64, null);
        String cleanSummary = sanitizeSummary(summary);
        Integer cleanDuration = durationMs == null ? null : Integer.valueOf(Math.max(0, durationMs.intValue()));

        if (!allowRecord(now, cleanUserId, cleanCategory, cleanErrorCode, cleanPath)) {
            return false;
        }
        try {
            jdbc.update(
                    "INSERT INTO `server_diagnostic_events` " +
                            "(`created_at`, `request_id`, `level`, `category`, `http_method`, `path`, " +
                            "`http_status`, `duration_ms`, `user_id`, `device_id`, `error_code`, `summary`) " +
                            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    Long.valueOf(now),
                    cleanRequestId,
                    cleanLevel,
                    cleanCategory,
                    cleanMethod,
                    cleanPath,
                    httpStatus,
                    cleanDuration,
                    cleanUserId,
                    cleanDeviceId,
                    cleanErrorCode,
                    cleanSummary
            );
            return true;
        } catch (Exception e) {
            log.warn("Failed to persist server diagnostic event: {}", e.getMessage());
            return false;
        }
    }

    /**
     * Queries events for a user (falling back to deviceId when userId is absent) in [fromMs, toMs],
     * ordered by created_at DESC.
     */
    public List<DiagnosticEvent> findRecentForFeedback(String userId,
                                                       String deviceId,
                                                       long fromMs,
                                                       long toMs,
                                                       int limit) {
        if (jdbc == null || limit <= 0) {
            return Collections.emptyList();
        }
        int capped = Math.min(limit, MAX_DETAIL_EVENTS);
        String cleanUserId = sanitizeToken(userId, 64, null);
        String cleanDeviceId = sanitizeDeviceId(deviceId);
        if (cleanUserId == null && cleanDeviceId == null) {
            return Collections.emptyList();
        }
        try {
            if (cleanUserId != null) {
                List<DiagnosticEvent> rows = jdbc.query(
                        "SELECT `id`, `created_at`, `request_id`, `level`, `category`, `http_method`, `path`, " +
                                "`http_status`, `duration_ms`, `error_code`, `summary` " +
                                "FROM `server_diagnostic_events` " +
                                "WHERE `user_id` = ? AND `created_at` >= ? AND `created_at` <= ? " +
                                "ORDER BY `created_at` DESC, `id` DESC LIMIT ?",
                        ROW_MAPPER,
                        cleanUserId, Long.valueOf(fromMs), Long.valueOf(toMs), Integer.valueOf(capped)
                );
                return rows == null ? Collections.<DiagnosticEvent>emptyList() : rows;
            }
            List<DiagnosticEvent> rows = jdbc.query(
                    "SELECT `id`, `created_at`, `request_id`, `level`, `category`, `http_method`, `path`, " +
                            "`http_status`, `duration_ms`, `error_code`, `summary` " +
                            "FROM `server_diagnostic_events` " +
                            "WHERE `device_id` = ? AND `created_at` >= ? AND `created_at` <= ? " +
                            "ORDER BY `created_at` DESC, `id` DESC LIMIT ?",
                    ROW_MAPPER,
                    cleanDeviceId, Long.valueOf(fromMs), Long.valueOf(toMs), Integer.valueOf(capped)
            );
            return rows == null ? Collections.<DiagnosticEvent>emptyList() : rows;
        } catch (Exception e) {
            log.warn("Failed to query server diagnostic events for feedback: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * Looks up events matching any of the supplied validated {@code X-Request-Id} values, ordered newest first.
     */
    public List<DiagnosticEvent> findByRequestIds(Collection<String> rawRequestIds, int limit) {
        if (jdbc == null || rawRequestIds == null || rawRequestIds.isEmpty() || limit <= 0) {
            return Collections.emptyList();
        }
        Set<String> valid = new LinkedHashSet<>();
        for (String raw : rawRequestIds) {
            String clean = sanitizeRequestId(raw);
            if (clean != null) {
                valid.add(clean);
                if (valid.size() >= MAX_DETAIL_EVENTS) {
                    break;
                }
            }
        }
        if (valid.isEmpty()) {
            return Collections.emptyList();
        }
        int capped = Math.min(limit, MAX_DETAIL_EVENTS);
        StringBuilder placeholders = new StringBuilder();
        List<Object> params = new ArrayList<>(valid.size() + 1);
        for (String id : valid) {
            if (placeholders.length() > 0) {
                placeholders.append(',');
            }
            placeholders.append('?');
            params.add(id);
        }
        params.add(Integer.valueOf(capped));
        try {
            List<DiagnosticEvent> rows = jdbc.query(
                    "SELECT `id`, `created_at`, `request_id`, `level`, `category`, `http_method`, `path`, " +
                            "`http_status`, `duration_ms`, `error_code`, `summary` " +
                            "FROM `server_diagnostic_events` " +
                            "WHERE `request_id` IN (" + placeholders + ") " +
                            "ORDER BY `created_at` DESC, `id` DESC LIMIT ?",
                    ROW_MAPPER,
                    params.toArray()
            );
            return rows == null ? Collections.<DiagnosticEvent>emptyList() : rows;
        } catch (Exception e) {
            log.warn("Failed to query server diagnostic events by requestIds: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * Merges live DB events, exact requestId matches, and historical snapshot events without duplicates.
     */
    public static List<DiagnosticEvent> mergeEvents(List<DiagnosticEvent> windowEvents,
                                                    List<DiagnosticEvent> requestIdMatches,
                                                    List<DiagnosticEvent> snapshotEvents,
                                                    Set<String> clientRequestIds,
                                                    int limit) {
        Map<String, DiagnosticEvent> merged = new LinkedHashMap<>();
        Set<String> matchSet = clientRequestIds == null ? Collections.<String>emptySet() : clientRequestIds;
        addAllToMap(merged, requestIdMatches, matchSet, true);
        addAllToMap(merged, windowEvents, matchSet, false);
        addAllToMap(merged, snapshotEvents, matchSet, false);
        List<DiagnosticEvent> list = new ArrayList<>(merged.values());
        list.sort((a, b) -> Long.compare(b.getCreatedAt(), a.getCreatedAt()));
        if (list.size() > limit) {
            return new ArrayList<>(list.subList(0, limit));
        }
        return list;
    }

    private static void addAllToMap(Map<String, DiagnosticEvent> target,
                                    List<DiagnosticEvent> source,
                                    Set<String> clientRequestIds,
                                    boolean forceMatched) {
        if (source == null || source.isEmpty()) {
            return;
        }
        for (DiagnosticEvent item : source) {
            if (item == null) {
                continue;
            }
            String key = dedupEventKey(item);
            DiagnosticEvent existing = target.get(key);
            boolean matched = forceMatched || (item.getRequestId() != null && clientRequestIds.contains(item.getRequestId()));
            if (existing == null) {
                DiagnosticEvent copy = copyEvent(item);
                if (matched) {
                    copy.setMatchedByRequestId(Boolean.TRUE);
                }
                target.put(key, copy);
            } else if (matched) {
                existing.setMatchedByRequestId(Boolean.TRUE);
            }
        }
    }

    private static DiagnosticEvent copyEvent(DiagnosticEvent src) {
        DiagnosticEvent copy = new DiagnosticEvent();
        copy.setId(src.getId());
        copy.setCreatedAt(src.getCreatedAt());
        copy.setTs(src.getTs() != null ? src.getTs() : formatTimestamp(src.getCreatedAt()));
        copy.setRequestId(src.getRequestId());
        copy.setLevel(src.getLevel());
        copy.setCategory(src.getCategory());
        copy.setMethod(src.getMethod());
        copy.setPath(src.getPath());
        copy.setStatus(src.getStatus());
        copy.setDurationMs(src.getDurationMs());
        copy.setErrorCode(src.getErrorCode());
        copy.setSummary(src.getSummary());
        copy.setMatchedByRequestId(src.getMatchedByRequestId());
        return copy;
    }

    private static String dedupEventKey(DiagnosticEvent item) {
        return safePart(item.getRequestId()) + "|"
                + item.getCreatedAt() + "|"
                + safePart(item.getCategory()) + "|"
                + safePart(item.getErrorCode()) + "|"
                + safePart(item.getPath());
    }

    private static String safePart(String value) {
        return value == null ? "" : value;
    }

    @Scheduled(fixedDelay = 6L * 60L * 60L * 1000L, initialDelay = 15L * 60L * 1000L)
    public void pruneExpiredEvents() {
        if (jdbc == null) {
            return;
        }
        long cutoff = clock.millis() - retentionDays * 24L * 60L * 60L * 1000L;
        try {
            for (int batch = 0; batch < MAX_PRUNE_BATCHES; batch++) {
                int deleted = jdbc.update(
                        "DELETE FROM `server_diagnostic_events` WHERE `created_at` < ? LIMIT ?",
                        Long.valueOf(cutoff),
                        Integer.valueOf(PRUNE_BATCH_SIZE)
                );
                if (deleted < PRUNE_BATCH_SIZE) {
                    break;
                }
            }
        } catch (Exception e) {
            log.warn("Failed to prune expired server diagnostic events: {}", e.getMessage());
        }
    }

    private boolean allowRecord(long now, String userId, String category, String errorCode, String path) {
        if (dedupWindowMs > 0L) {
            String dedupKey = (userId == null ? "-" : userId) + "|" + category + "|"
                    + (errorCode == null ? "-" : errorCode) + "|" + (path == null ? "-" : path);
            if (recentDedup.size() > MAX_DEDUP_CACHE_SIZE) {
                pruneDedupMap(now);
            }
            Long previous = recentDedup.get(dedupKey);
            if (previous != null && now - previous.longValue() < dedupWindowMs) {
                return false;
            }
            recentDedup.put(dedupKey, Long.valueOf(now));
        }
        synchronized (rateLock) {
            if (rateWindowStartMs == 0L || now - rateWindowStartMs >= RATE_WINDOW_MS) {
                rateWindowStartMs = now;
                rateWindowCount = 0;
            }
            if (rateWindowCount >= maxEventsPerMinute) {
                return false;
            }
            rateWindowCount++;
            return true;
        }
    }

    private void pruneDedupMap(long now) {
        Iterator<Map.Entry<String, Long>> it = recentDedup.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> entry = it.next();
            if (now - entry.getValue().longValue() >= dedupWindowMs) {
                it.remove();
            }
        }
        if (recentDedup.size() > MAX_DEDUP_CACHE_SIZE) {
            recentDedup.clear();
        }
    }

    private static HttpServletRequest currentHttpRequest() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes) {
            return ((ServletRequestAttributes) attrs).getRequest();
        }
        return null;
    }

    private static String resolveRequestId(HttpServletRequest request) {
        if (request != null) {
            Object attr = request.getAttribute(RequestTraceFilter.ATTR_REQUEST_ID);
            if (attr instanceof String) {
                String clean = sanitizeRequestId((String) attr);
                if (clean != null) {
                    return clean;
                }
            }
        }
        return sanitizeRequestId(MDC.get(RequestTraceFilter.MDC_REQUEST_ID));
    }

    private static String resolveUserId(HttpServletRequest request) {
        if (request != null) {
            Object attr = request.getAttribute(RequestTraceFilter.ATTR_USER_ID);
            if (attr instanceof String && !((String) attr).trim().isEmpty()) {
                return ((String) attr).trim();
            }
        }
        return MDC.get(RequestTraceFilter.MDC_USER_ID);
    }

    private static String resolveDeviceId(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        Object attr = request.getAttribute(RequestTraceFilter.ATTR_DEVICE_ID);
        if (attr instanceof String) {
            String clean = sanitizeDeviceId((String) attr);
            if (clean != null) {
                return clean;
            }
        }
        return sanitizeDeviceId(request.getHeader(ClientPresenceService.HEADER_DEVICE_ID));
    }

    public static String formatTimestamp(long epochMs) {
        return Instant.ofEpochMilli(epochMs).atZone(EVENT_ZONE).format(ISO_FORMATTER);
    }

    public static String sanitizeRequestId(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return SAFE_REQUEST_ID.matcher(trimmed).matches() ? trimmed : null;
    }

    public static String sanitizeDeviceId(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return SAFE_DEVICE_ID.matcher(trimmed).matches() ? trimmed : null;
    }

    public static String sanitizePath(String rawPath) {
        if (rawPath == null) {
            return null;
        }
        String cleaned = rawPath.trim();
        int queryIdx = cleaned.indexOf('?');
        if (queryIdx >= 0) {
            cleaned = cleaned.substring(0, queryIdx);
        }
        int fragIdx = cleaned.indexOf('#');
        if (fragIdx >= 0) {
            cleaned = cleaned.substring(0, fragIdx);
        }
        cleaned = stripControls(cleaned);
        if (cleaned.isEmpty()) {
            return null;
        }
        return cleaned.length() > 160 ? cleaned.substring(0, 160) : cleaned;
    }

    public static String sanitizeSummary(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = stripControls(raw).trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        cleaned = BEARER_SECRET.matcher(cleaned).replaceAll("Bearer [REDACTED]");
        cleaned = SK_SECRET.matcher(cleaned).replaceAll("[REDACTED]");
        cleaned = PAT_SECRET.matcher(cleaned).replaceAll("[REDACTED]");
        return cleaned.length() > 512 ? cleaned.substring(0, 512) : cleaned;
    }

    private static String sanitizeMethod(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = stripControls(raw).trim().toUpperCase(java.util.Locale.ROOT);
        if (cleaned.isEmpty()) {
            return null;
        }
        return cleaned.length() > 8 ? cleaned.substring(0, 8) : cleaned;
    }

    private static String sanitizeToken(String raw, int maxLen, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String cleaned = stripControls(raw).trim();
        if (cleaned.isEmpty()) {
            return fallback;
        }
        return cleaned.length() > maxLen ? cleaned.substring(0, maxLen) : cleaned;
    }

    private static String stripControls(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\t') {
                sb.append(' ');
            } else if (!Character.isISOControl(ch)) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.trim().isEmpty()) {
            return a.trim();
        }
        if (b != null && !b.trim().isEmpty()) {
            return b.trim();
        }
        return null;
    }
}
