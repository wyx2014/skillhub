package com.tpcoworkhub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Light-parses TP Cowork diagnostic ZIP archives (schema v2 structured JSONL + v4 sessions,
 * with backward-compatible fallback for v1 plain-text logs) without loading full archives into heap.
 */
@Service
public class FeedbackLogParserService {
    private static final int MAX_JSON_FILE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_TOP_ERRORS = 20;
    private static final int MAX_ERROR_BUCKETS = 500;
    private static final int MAX_TIMELINE_BUFFERED = 20_000;
    private static final int MAX_SESSION_TURNS = 100;
    private static final int MAX_SESSION_TEXT_CHARS = 12_000;
    private static final int MAX_TIMELINE_FIELD_CHARS = 8_000;
    private static final int MAX_ENTRY_LINE_CHARS = 8_000;
    private static final int MAX_LINE_COUNT_BYTES = 16 * 1024 * 1024;

    private static final List<String> CANONICAL_LEVELS = Arrays.asList("error", "warn", "info", "debug");

    // Legacy plain-text patterns, e.g.:
    // [2026-11-03T12:34:56.789Z] [ERROR] [llm] message
    // 2026-11-03 12:34:56.789 ERROR [llm] message
    private static final Pattern LEGACY_LINE_PATTERN = Pattern.compile(
            "^\\[?(\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,6})?(?:Z|[+-]\\d{2}:?\\d{2})?)\\]?\\s+"
                    + "\\[?(FATAL|CRITICAL|ERROR|WARN|WARNING|INFO|DEBUG|TRACE)\\]?\\s*"
                    + "(?:\\[([A-Za-z0-9._:/-]+)\\]\\s*)?(?:[:-]\\s*)?(.*)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LEGACY_LEVEL_FALLBACK = Pattern.compile(
            "\\b(FATAL|CRITICAL|ERROR|WARN|WARNING|DEBUG)\\b", Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter SPACE_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss[.SSS][.SS][.S]");

    private final ObjectMapper objectMapper;

    @Autowired
    public FeedbackLogParserService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TopError {
        private String ts;
        private String level;
        private String process;
        private String module;
        private String event;
        private String msg;
        private String sessionId;
        private String requestId;
        private int count;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ErrorSummary {
        private int errorCount;
        private int warnCount;
        private int infoCount;
        private int debugCount;
        private int crashCount;
        private List<String> crashFiles;
        private List<String> modules;
        private List<String> processes;
        private List<TopError> topErrors;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionSummary {
        private boolean hasSession;
        private String sessionId;
        private String title;
        private int turnCount;
        private int failedTurnCount;
        private String lastError;
        private int subagentCount;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ArchiveEntry {
        private String path;
        private long bytes;
        private int lines;
        private String category;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DiagnosticsSummary {
        private int schemaVersion;
        private Map<String, Object> environmentSummary;
        private ErrorSummary errorSummary;
        private SessionSummary sessionSummary;
        private List<ArchiveEntry> entries;
        private Map<String, Object> manifestMeta;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LogTimelineItem {
        private String ts;
        private long tsMillis;
        private String level;
        private String process;
        private String module;
        private String event;
        private String msg;
        private String sessionId;
        private String turnId;
        private String requestId;
        private String traceId;
        private Long durationMs;
        private Object data;
        private Map<String, Object> error;
        private String sourceFile;
        private int lineNumber;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TimelinePage {
        private List<LogTimelineItem> items;
        private int total;
        private int page;
        private int pageSize;
        private List<String> availableLevels;
        private List<String> availableModules;
        private List<String> availableProcesses;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionToolCall {
        private String callId;
        private String name;
        private String arguments;
        private String output;
        private boolean isError;
        private String errorMessage;
        private Integer step;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionMessage {
        private int step;
        private String provider;
        private String model;
        private String reasoning;
        private String text;
        private Map<String, Object> usage;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionEventError {
        private String type;
        private String code;
        private String message;
        private String detail;
        private Integer step;
        private String ts;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionTurn {
        private int turn;
        private String status;
        private String userPrompt;
        private List<String> notices;
        private List<SessionMessage> assistantMessages;
        private List<SessionToolCall> toolCalls;
        private List<SessionEventError> retries;
        private List<SessionEventError> errors;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SubagentSession {
        private String subagentId;
        private String path;
        private Map<String, Object> meta;
        private List<SessionTurn> turns;
        private boolean truncated;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionView {
        private boolean hasSession;
        private Map<String, Object> meta;
        private List<SessionTurn> turns;
        private List<SubagentSession> subagents;
        private boolean truncated;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EntryContent {
        private String path;
        private long bytes;
        private int offset;
        private int limit;
        private int totalLines;
        private boolean hasMore;
        private List<String> lines;
    }

    private static class ZipHandle implements Closeable {
        final ZipFile zipFile;
        final Path tempFile;

        ZipHandle(ZipFile zipFile, Path tempFile) {
            this.zipFile = zipFile;
            this.tempFile = tempFile;
        }

        @Override
        public void close() throws IOException {
            try {
                zipFile.close();
            } finally {
                if (tempFile != null) {
                    Files.deleteIfExists(tempFile);
                }
            }
        }
    }

    private static class ErrorBucket {
        String ts;
        long tsMillis;
        String level;
        String process;
        String module;
        String event;
        String msg;
        String sessionId;
        String requestId;
        int count;
    }

    private static class ParsedSessionStream {
        final Map<String, Object> meta = new LinkedHashMap<>();
        final List<SessionTurn> turns = new ArrayList<>();
        boolean truncated;
        int totalTurns;
        int failedTurns;
        String lastError;
    }

    public Map<String, Object> buildEnvironmentOnlySummary(String serverContextJson) {
        Map<String, Object> env = new LinkedHashMap<>();
        Map<String, Object> serverCtx = parseJsonMap(serverContextJson);
        if (serverCtx != null && !serverCtx.isEmpty()) {
            env.put("serverContext", serverCtx);
        }
        return env;
    }

    public DiagnosticsSummary parseSummary(Path zipPath, String serverContextJson) throws IOException {
        try (ZipHandle handle = openZip(zipPath, null)) {
            return parseSummaryInternal(handle.zipFile, serverContextJson);
        }
    }

    public DiagnosticsSummary parseSummaryFromBytes(byte[] zipBytes, String serverContextJson) throws IOException {
        try (ZipHandle handle = openZip(null, zipBytes)) {
            return parseSummaryInternal(handle.zipFile, serverContextJson);
        }
    }

    public DiagnosticsSummary parseCachedSummary(String diagnosticsSummaryJson, String serverContextJson) {
        if (diagnosticsSummaryJson != null && !diagnosticsSummaryJson.trim().isEmpty()) {
            try {
                DiagnosticsSummary summary = objectMapper.readValue(diagnosticsSummaryJson, DiagnosticsSummary.class);
                if (summary != null) {
                    mergeServerContext(summary, serverContextJson);
                    return summary;
                }
            } catch (JsonProcessingException ignored) {
                // Fall back to empty summary if cached JSON is malformed.
            }
        }
        Map<String, Object> env = buildEnvironmentOnlySummary(serverContextJson);
        return new DiagnosticsSummary(
                0,
                env,
                new ErrorSummary(0, 0, 0, 0, 0, Collections.<String>emptyList(),
                        Collections.<String>emptyList(), Collections.<String>emptyList(), Collections.<TopError>emptyList()),
                new SessionSummary(false, null, null, 0, 0, null, 0),
                Collections.<ArchiveEntry>emptyList(),
                Collections.<String, Object>emptyMap()
        );
    }

    public TimelinePage queryTimeline(Path zipPath, byte[] legacyBytes,
                                      Set<String> levels, Set<String> modules, Set<String> processes,
                                      String query, int page, int pageSize) throws IOException {
        int safePage = Math.max(1, page);
        int safePageSize = Math.max(1, Math.min(500, pageSize));
        Set<String> levelFilter = normalizeLowerSet(levels);
        Set<String> moduleFilter = normalizeLowerSet(modules);
        Set<String> processFilter = normalizeLowerSet(processes);
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);

        try (ZipHandle handle = openZip(zipPath, legacyBytes)) {
            List<ZipEntry> logEntries = selectLogEntries(handle.zipFile);
            boolean structured = hasStructuredLogs(logEntries);

            Set<String> availableLevels = new LinkedHashSet<>();
            Set<String> availableModules = new TreeSet<>();
            Set<String> availableProcesses = new TreeSet<>();
            List<LogTimelineItem> matched = new ArrayList<>();
            int totalMatched = 0;

            for (int fileIdx = 0; fileIdx < logEntries.size(); fileIdx++) {
                ZipEntry entry = logEntries.get(fileIdx);
                final int fileOrder = fileIdx;
                List<LogTimelineItem> fileItems = new ArrayList<>();
                streamLogFile(handle.zipFile, entry, structured, new LogItemConsumer() {
                    @Override
                    public void accept(LogTimelineItem item) {
                        availableLevels.add(item.getLevel());
                        if (item.getModule() != null && !item.getModule().isEmpty()) {
                            availableModules.add(item.getModule());
                        }
                        if (item.getProcess() != null && !item.getProcess().isEmpty()) {
                            availableProcesses.add(item.getProcess());
                        }
                        if (matchesTimelineFilter(item, levelFilter, moduleFilter, processFilter, needle)) {
                            // Encode file order into unused bits only during sorting via wrapper; here store directly.
                            fileItems.add(item);
                        }
                    }
                });
                totalMatched += fileItems.size();
                if (matched.size() < MAX_TIMELINE_BUFFERED) {
                    int remaining = MAX_TIMELINE_BUFFERED - matched.size();
                    if (fileItems.size() <= remaining) {
                        matched.addAll(fileItems);
                    } else {
                        matched.addAll(fileItems.subList(fileItems.size() - remaining, fileItems.size()));
                    }
                }
                // Keep unused variable referenced cleanly for ordering fallback.
                if (fileOrder < 0) {
                    break;
                }
            }

            matched.sort(Comparator.comparingLong(LogTimelineItem::getTsMillis)
                    .thenComparing(item -> item.getSourceFile() == null ? "" : item.getSourceFile())
                    .thenComparingInt(LogTimelineItem::getLineNumber));

            int fromIndex = (safePage - 1) * safePageSize;
            List<LogTimelineItem> pageItems;
            if (fromIndex >= matched.size()) {
                pageItems = Collections.emptyList();
            } else {
                int toIndex = Math.min(matched.size(), fromIndex + safePageSize);
                pageItems = new ArrayList<>(matched.subList(fromIndex, toIndex));
            }

            List<String> orderedLevels = new ArrayList<>();
            for (String lvl : CANONICAL_LEVELS) {
                if (availableLevels.contains(lvl)) {
                    orderedLevels.add(lvl);
                }
            }

            return new TimelinePage(
                    pageItems,
                    totalMatched,
                    safePage,
                    safePageSize,
                    orderedLevels,
                    new ArrayList<>(availableModules),
                    new ArrayList<>(availableProcesses)
            );
        }
    }

    public SessionView parseSession(Path zipPath, byte[] legacyBytes) throws IOException {
        try (ZipHandle handle = openZip(zipPath, legacyBytes)) {
            ZipEntry metaEntry = handle.zipFile.getEntry("session/session-meta.json");
            ZipEntry mainEntry = handle.zipFile.getEntry("session/session.v4.jsonl");
            List<ZipEntry> subagentEntries = findSubagentEntries(handle.zipFile);

            if (metaEntry == null && mainEntry == null && subagentEntries.isEmpty()) {
                return new SessionView(false, Collections.<String, Object>emptyMap(),
                        Collections.<SessionTurn>emptyList(), Collections.<SubagentSession>emptyList(), false);
            }

            Map<String, Object> meta = new LinkedHashMap<>();
            if (metaEntry != null && !metaEntry.isDirectory()) {
                Map<String, Object> parsedMeta = parseJsonMap(readEntryTextBounded(handle.zipFile, metaEntry, MAX_JSON_FILE_BYTES));
                if (parsedMeta != null) {
                    meta.putAll(parsedMeta);
                }
            }

            boolean truncated = false;
            List<SessionTurn> turns = Collections.emptyList();
            if (mainEntry != null && !mainEntry.isDirectory()) {
                ParsedSessionStream parsed = parseSessionJsonl(handle.zipFile, mainEntry, true);
                for (Map.Entry<String, Object> e : parsed.meta.entrySet()) {
                    meta.putIfAbsent(e.getKey(), e.getValue());
                }
                turns = parsed.turns;
                truncated = parsed.truncated;
            }

            List<SubagentSession> subagents = new ArrayList<>();
            for (ZipEntry subEntry : subagentEntries) {
                String subId = extractSubagentId(subEntry.getName());
                ParsedSessionStream subParsed = parseSessionJsonl(handle.zipFile, subEntry, true);
                if (subParsed.truncated) {
                    truncated = true;
                }
                subagents.add(new SubagentSession(subId, subEntry.getName(), subParsed.meta, subParsed.turns, subParsed.truncated));
            }

            return new SessionView(true, meta, turns, subagents, truncated);
        }
    }

    public EntryContent readEntry(Path zipPath, byte[] legacyBytes, String entryPath, int offset, int limit) throws IOException {
        if (!FeedbackStorageService.isSafeZipEntryPath(entryPath)) {
            throw new FeedbackStorageService.AttachmentException(400, "文件路径无效");
        }
        int safeOffset = Math.max(0, offset);
        int safeLimit = Math.max(1, Math.min(1000, limit));

        try (ZipHandle handle = openZip(zipPath, legacyBytes)) {
            ZipEntry entry = handle.zipFile.getEntry(entryPath);
            if (entry == null || entry.isDirectory()) {
                return null;
            }
            List<String> lines = new ArrayList<>();
            int totalLines = 0;
            boolean hasMore = false;
            long byteSize = Math.max(0L, entry.getSize());

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(handle.zipFile.getInputStream(entry), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (totalLines >= safeOffset && lines.size() < safeLimit) {
                        lines.add(truncateSafe(line, MAX_ENTRY_LINE_CHARS));
                    } else if (totalLines >= safeOffset + safeLimit) {
                        hasMore = true;
                    }
                    totalLines++;
                }
            }
            return new EntryContent(entryPath, byteSize, safeOffset, safeLimit, totalLines, hasMore, lines);
        }
    }

    private DiagnosticsSummary parseSummaryInternal(ZipFile zipFile, String serverContextJson) throws IOException {
        Map<String, Object> manifestMap = readOptionalJsonMap(zipFile, "manifest.json");
        Map<String, Object> envMap = readOptionalJsonMap(zipFile, "environment.json");

        Map<String, Object> environmentSummary = new LinkedHashMap<>();
        if (envMap != null) {
            environmentSummary.putAll(envMap);
        }
        Map<String, Object> serverCtx = parseJsonMap(serverContextJson);
        if (serverCtx != null && !serverCtx.isEmpty()) {
            environmentSummary.put("serverContext", serverCtx);
        }

        List<ArchiveEntry> entries = new ArrayList<>();
        List<String> crashFiles = new ArrayList<>();
        List<ZipEntry> logEntries = new ArrayList<>();
        List<ZipEntry> subagentEntries = new ArrayList<>();
        ZipEntry sessionMetaEntry = null;
        ZipEntry sessionMainEntry = null;

        Enumeration<? extends ZipEntry> allEntries = zipFile.entries();
        while (allEntries.hasMoreElements()) {
            ZipEntry entry = allEntries.nextElement();
            String name = entry.getName();
            if (entry.isDirectory() || !FeedbackStorageService.isSafeZipEntryPath(name)) {
                continue;
            }
            String category = classifyEntry(name);
            long size = entry.getSize();
            int lineCount = countEntryLines(zipFile, entry);
            long effectiveBytes = size >= 0 ? size : measureEntryBytes(zipFile, entry);
            entries.add(new ArchiveEntry(name, effectiveBytes, lineCount, category));

            if ("crash".equals(category)) {
                crashFiles.add(name);
            } else if ("log".equals(category)) {
                logEntries.add(entry);
            } else if ("session/session-meta.json".equals(name)) {
                sessionMetaEntry = entry;
            } else if ("session/session.v4.jsonl".equals(name)) {
                sessionMainEntry = entry;
            } else if (isSubagentSessionPath(name)) {
                subagentEntries.add(entry);
            }
        }

        entries.sort(Comparator.comparingInt((ArchiveEntry e) -> categorySortRank(e.getCategory()))
                .thenComparing(ArchiveEntry::getPath));
        Collections.sort(crashFiles);

        boolean structured = hasStructuredLogs(logEntries);
        List<ZipEntry> effectiveLogs = selectLogEntries(zipFile);

        final int[] counts = new int[4]; // 0=error, 1=warn, 2=info, 3=debug
        final Set<String> modules = new TreeSet<>();
        final Set<String> processes = new TreeSet<>();
        final Map<String, ErrorBucket> errorBuckets = new LinkedHashMap<>();

        for (ZipEntry logEntry : effectiveLogs) {
            streamLogFile(zipFile, logEntry, structured, new LogItemConsumer() {
                @Override
                public void accept(LogTimelineItem item) {
                    String lvl = item.getLevel();
                    if ("error".equals(lvl)) counts[0]++;
                    else if ("warn".equals(lvl)) counts[1]++;
                    else if ("debug".equals(lvl)) counts[3]++;
                    else counts[2]++;

                    if (item.getModule() != null && !item.getModule().isEmpty()) {
                        modules.add(item.getModule());
                    }
                    if (item.getProcess() != null && !item.getProcess().isEmpty()) {
                        processes.add(item.getProcess());
                    }
                    if ("error".equals(lvl)) {
                        String key = (item.getProcess() == null ? "" : item.getProcess()) + "|"
                                + (item.getModule() == null ? "" : item.getModule()) + "|"
                                + (item.getEvent() == null ? "" : item.getEvent()) + "|"
                                + normalizeErrorKey(item.getMsg());
                        ErrorBucket bucket = errorBuckets.get(key);
                        if (bucket == null) {
                            if (errorBuckets.size() >= MAX_ERROR_BUCKETS) {
                                return;
                            }
                            bucket = new ErrorBucket();
                            bucket.ts = item.getTs();
                            bucket.tsMillis = item.getTsMillis();
                            bucket.level = lvl;
                            bucket.process = item.getProcess();
                            bucket.module = item.getModule();
                            bucket.event = item.getEvent();
                            bucket.msg = truncateSafe(item.getMsg(), 500);
                            bucket.sessionId = item.getSessionId();
                            bucket.requestId = item.getRequestId();
                            bucket.count = 1;
                            errorBuckets.put(key, bucket);
                        } else {
                            bucket.count++;
                            if (item.getTsMillis() >= bucket.tsMillis) {
                                bucket.ts = item.getTs();
                                bucket.tsMillis = item.getTsMillis();
                                if (item.getSessionId() != null) bucket.sessionId = item.getSessionId();
                                if (item.getRequestId() != null) bucket.requestId = item.getRequestId();
                            }
                        }
                    }
                }
            });
        }

        List<TopError> topErrors = new ArrayList<>();
        List<ErrorBucket> sortedBuckets = new ArrayList<>(errorBuckets.values());
        sortedBuckets.sort(Comparator.comparingInt((ErrorBucket b) -> b.count).reversed()
                .thenComparingLong((ErrorBucket b) -> b.tsMillis).reversed());
        for (int i = 0; i < Math.min(MAX_TOP_ERRORS, sortedBuckets.size()); i++) {
            ErrorBucket b = sortedBuckets.get(i);
            topErrors.add(new TopError(b.ts, b.level, b.process, b.module, b.event, b.msg,
                    b.sessionId, b.requestId, b.count));
        }

        // Fall back to manifest counts/topErrors only when log streams yielded nothing.
        if (counts[0] == 0 && counts[1] == 0 && counts[2] == 0 && counts[3] == 0 && manifestMap != null) {
            applyManifestErrorFallback(manifestMap, counts, modules, processes, topErrors);
        }

        ErrorSummary errorSummary = new ErrorSummary(
                counts[0],
                counts[1],
                counts[2],
                counts[3],
                crashFiles.size(),
                crashFiles,
                new ArrayList<>(modules),
                new ArrayList<>(processes),
                topErrors
        );

        SessionSummary sessionSummary = buildSessionSummary(zipFile, manifestMap, sessionMetaEntry, sessionMainEntry, subagentEntries);

        int schemaVersion = structured ? 2 : 1;
        Map<String, Object> manifestMeta = new LinkedHashMap<>();
        if (manifestMap != null) {
            Object sv = manifestMap.get("schemaVersion");
            if (sv instanceof Number) {
                schemaVersion = ((Number) sv).intValue();
            }
            copyIfPresent(manifestMap, manifestMeta, "generatedAt");
            copyIfPresent(manifestMap, manifestMeta, "windowHours");
            copyIfPresent(manifestMap, manifestMeta, "profile");
            copyIfPresent(manifestMap, manifestMeta, "redactionVersion");
            copyIfPresent(manifestMap, manifestMeta, "omitted");
        }

        return new DiagnosticsSummary(
                schemaVersion,
                environmentSummary,
                errorSummary,
                sessionSummary,
                entries,
                manifestMeta
        );
    }

    private SessionSummary buildSessionSummary(ZipFile zipFile, Map<String, Object> manifestMap,
                                               ZipEntry sessionMetaEntry, ZipEntry sessionMainEntry,
                                               List<ZipEntry> subagentEntries) throws IOException {
        boolean hasSession = sessionMainEntry != null || sessionMetaEntry != null || !subagentEntries.isEmpty();
        if (!hasSession) {
            return new SessionSummary(false, null, null, 0, 0, null, 0);
        }
        String sessionId = null;
        String title = null;
        if (sessionMetaEntry != null) {
            Map<String, Object> meta = parseJsonMap(readEntryTextBounded(zipFile, sessionMetaEntry, MAX_JSON_FILE_BYTES));
            if (meta != null) {
                sessionId = asString(meta.get("sessionId"));
                if (sessionId == null) sessionId = asString(meta.get("id"));
                title = asString(meta.get("title"));
            }
        }
        if (sessionId == null && manifestMap != null) {
            sessionId = asString(manifestMap.get("sessionId"));
        }

        int turnCount = 0;
        int failedTurnCount = 0;
        String lastError = null;
        if (sessionMainEntry != null) {
            ParsedSessionStream parsed = parseSessionJsonl(zipFile, sessionMainEntry, false);
            turnCount = parsed.totalTurns;
            failedTurnCount = parsed.failedTurns;
            lastError = parsed.lastError;
            if (sessionId == null) sessionId = asString(parsed.meta.get("sessionId"));
            if (title == null) title = asString(parsed.meta.get("title"));
        }

        return new SessionSummary(true, sessionId, title, turnCount, failedTurnCount,
                truncateSafe(lastError, 500), subagentEntries.size());
    }

    private ParsedSessionStream parseSessionJsonl(ZipFile zipFile, ZipEntry entry, boolean retainTurns) throws IOException {
        ParsedSessionStream result = new ParsedSessionStream();
        Map<Integer, SessionTurn> turnMap = new LinkedHashMap<>();
        Map<String, SessionToolCall> callsById = new HashMap<>();
        int activeTurnNumber = 0;

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(zipFile.getInputStream(entry), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || !trimmed.startsWith("{")) {
                    continue;
                }
                JsonNode root;
                try {
                    root = objectMapper.readTree(trimmed);
                } catch (JsonProcessingException ignored) {
                    continue;
                }
                if (root == null || !root.isObject()) {
                    continue;
                }
                String type = textOrNull(root.get("type"));
                if (type == null) {
                    continue;
                }
                JsonNode data = root.get("data");
                String eventTs = textOrNull(root.get("ts"));
                if (eventTs == null && root.has("time") && root.get("time").isNumber()) {
                    eventTs = Instant.ofEpochMilli(root.get("time").asLong()).toString();
                }

                if ("session".equals(type)) {
                    putIfNotNull(result.meta, "sessionId", textOrNull(root.get("id")));
                    if (root.has("version") && root.get("version").isNumber()) {
                        result.meta.put("version", root.get("version").asInt());
                    }
                    if (root.has("createdAt") && root.get("createdAt").isNumber()) {
                        result.meta.put("createdAt", root.get("createdAt").asLong());
                    }
                    putIfNotNull(result.meta, "cwd", textOrNull(root.get("cwd")));
                    putIfNotNull(result.meta, "agentPreset", textOrNull(root.get("agentPreset")));
                    continue;
                }
                if ("session/title".equals(type) && data != null) {
                    putIfNotNull(result.meta, "title", textOrNull(data.get("title")));
                    continue;
                }
                if ("request/context".equals(type) && data != null) {
                    putIfNotNull(result.meta, "provider", textOrNull(data.get("provider")));
                    putIfNotNull(result.meta, "model", textOrNull(data.get("model")));
                    continue;
                }
                if ("turn/start".equals(type)) {
                    int turnNo = extractInt(data, "turn", activeTurnNumber + 1);
                    activeTurnNumber = turnNo;
                    result.totalTurns++;
                    getOrCreateTurn(turnMap, turnNo, retainTurns, result);
                    continue;
                }
                if ("turn/end".equals(type)) {
                    int turnNo = extractInt(data, "turn", Math.max(1, activeTurnNumber));
                    activeTurnNumber = turnNo;
                    SessionTurn turn = getOrCreateTurn(turnMap, turnNo, retainTurns, result);
                    JsonNode reason = data == null ? null : data.get("reason");
                    String kind = reason == null ? null : textOrNull(reason.get("kind"));
                    if (kind == null && data != null) {
                        kind = textOrNull(data.get("status"));
                    }
                    String normalizedStatus = kind == null ? "completed" : kind.toLowerCase(Locale.ROOT);
                    if (turn != null) {
                        turn.setStatus(normalizedStatus);
                    }
                    if ("error".equals(normalizedStatus) || "failed".equals(normalizedStatus)) {
                        result.failedTurns++;
                        SessionEventError err = extractTurnEndError(reason, eventTs);
                        if (err != null) {
                            result.lastError = err.getMessage() != null ? err.getMessage() : err.getCode();
                            if (turn != null) {
                                turn.getErrors().add(err);
                            }
                        }
                    }
                    continue;
                }
                if ("user/message".equals(type) && data != null) {
                    String sourceKind = null;
                    JsonNode source = data.get("source");
                    if (source != null && source.isObject()) {
                        sourceKind = textOrNull(source.get("kind"));
                    }
                    if ("runtime-context".equals(sourceKind) || "time-context".equals(sourceKind)) {
                        continue;
                    }
                    int turnNo = Math.max(1, activeTurnNumber);
                    if (activeTurnNumber == 0) {
                        activeTurnNumber = 1;
                        result.totalTurns = Math.max(result.totalTurns, 1);
                    }
                    SessionTurn turn = getOrCreateTurn(turnMap, turnNo, retainTurns, result);
                    String text = extractContentText(data.has("content") ? data.get("content")
                            : (data.has("message") ? data.get("message").get("content") : null));
                    if (text != null && !text.isEmpty() && turn != null) {
                        String bounded = boundSessionText(text, result);
                        if ("subagent-settled".equals(sourceKind)) {
                            turn.getNotices().add(bounded);
                        } else if (turn.getUserPrompt() == null || turn.getUserPrompt().isEmpty()) {
                            turn.setUserPrompt(bounded);
                        } else {
                            turn.setUserPrompt(boundSessionText(turn.getUserPrompt() + "\n" + bounded, result));
                        }
                    }
                    continue;
                }
                if ("assistant/message".equals(type) && data != null) {
                    int turnNo = extractInt(data, "turn", Math.max(1, activeTurnNumber));
                    int step = extractInt(data, "step", 1);
                    if (activeTurnNumber == 0) {
                        activeTurnNumber = turnNo;
                        result.totalTurns = Math.max(result.totalTurns, 1);
                    }
                    SessionTurn turn = getOrCreateTurn(turnMap, turnNo, retainTurns, result);
                    JsonNode msg = data.get("message");
                    if (msg != null && msg.isObject()) {
                        JsonNode src = msg.get("source");
                        String provider = src == null ? null : textOrNull(src.get("provider"));
                        String model = src == null ? null : textOrNull(src.get("model"));
                        StringBuilder reasoning = new StringBuilder();
                        StringBuilder text = new StringBuilder();
                        JsonNode content = msg.get("content");
                        if (content != null && content.isArray()) {
                            for (JsonNode block : content) {
                                String blockType = textOrNull(block.get("type"));
                                if ("reasoning".equals(blockType) || "thinking".equals(blockType)) {
                                    appendLine(reasoning, textOrNull(block.get("text")));
                                } else if ("text".equals(blockType)) {
                                    appendLine(text, textOrNull(block.get("text")));
                                } else if ("tool-call".equals(blockType) || "tool_call".equals(blockType)) {
                                    String callId = textOrNull(block.get("id"));
                                    String name = textOrNull(block.get("name"));
                                    String args = stringifyJsonNode(block.get("arguments"));
                                    if (turn != null) {
                                        registerToolCall(turn, callsById, callId, name, boundSessionText(args, result), step);
                                    }
                                }
                            }
                        }
                        if (turn != null && (reasoning.length() > 0 || text.length() > 0)) {
                            Map<String, Object> usageMap = convertNodeToMap(data.get("usage"));
                            turn.getAssistantMessages().add(new SessionMessage(
                                    step,
                                    provider,
                                    model,
                                    reasoning.length() == 0 ? null : boundSessionText(reasoning.toString(), result),
                                    text.length() == 0 ? null : boundSessionText(text.toString(), result),
                                    usageMap
                            ));
                        }
                    }
                    // Inspect finish stream chunks for LLM failures without retaining token chunks.
                    JsonNode stream = data.get("stream");
                    if (stream != null && stream.isArray()) {
                        for (JsonNode item : stream) {
                            JsonNode chunk = item.get("chunk");
                            if (chunk != null && "finish".equals(textOrNull(chunk.get("type")))) {
                                JsonNode finishReason = chunk.get("reason");
                                if (finishReason != null && "error".equals(textOrNull(finishReason.get("kind")))) {
                                    SessionEventError err = extractTurnEndError(finishReason, eventTs);
                                    if (err != null) {
                                        err.setStep(step);
                                        result.lastError = err.getMessage() != null ? err.getMessage() : err.getCode();
                                        if (turn != null) {
                                            turn.getErrors().add(err);
                                        }
                                    }
                                }
                            }
                        }
                    }
                    continue;
                }
                if ("tool/call".equals(type) && data != null) {
                    int turnNo = extractInt(data, "turn", Math.max(1, activeTurnNumber));
                    int step = extractInt(data, "step", 1);
                    SessionTurn turn = getOrCreateTurn(turnMap, turnNo, retainTurns, result);
                    if (turn != null) {
                        String callId = firstNonNull(textOrNull(data.get("callId")), textOrNull(data.get("id")));
                        String name = textOrNull(data.get("name"));
                        String args = stringifyJsonNode(data.get("arguments"));
                        registerToolCall(turn, callsById, callId, name, boundSessionText(args, result), step);
                    }
                    continue;
                }
                if ("tool/ptc-dispatch".equals(type) && data != null) {
                    int turnNo = Math.max(1, activeTurnNumber);
                    SessionTurn turn = getOrCreateTurn(turnMap, turnNo, retainTurns, result);
                    if (turn != null) {
                        String callId = firstNonNull(textOrNull(data.get("subCallId")), textOrNull(data.get("callId")));
                        String name = textOrNull(data.get("name"));
                        String args = stringifyJsonNode(data.get("arguments"));
                        boolean isError = data.has("isError") && data.get("isError").asBoolean(false);
                        String output = extractContentText(data.get("content"));
                        SessionToolCall call = registerToolCall(turn, callsById, callId, name, boundSessionText(args, result), null);
                        call.setOutput(boundSessionText(output, result));
                        call.setError(isError);
                        if (isError) {
                            String errMsg = extractErrorMessage(data.get("error"), output);
                            call.setErrorMessage(truncateSafe(errMsg, 500));
                            result.lastError = call.getErrorMessage();
                        }
                    }
                    continue;
                }
                if ("tool/result".equals(type) && data != null) {
                    int turnNo = extractInt(data, "turn", Math.max(1, activeTurnNumber));
                    int step = extractInt(data, "step", 1);
                    SessionTurn turn = getOrCreateTurn(turnMap, turnNo, retainTurns, result);
                    JsonNode msg = data.get("message");
                    String callId = firstNonNull(
                            msg == null ? null : textOrNull(msg.get("toolCallId")),
                            textOrNull(data.get("callId")));
                    boolean isError = (msg != null && msg.has("isError") && msg.get("isError").asBoolean(false))
                            || (data.has("isError") && data.get("isError").asBoolean(false));
                    String output = extractContentText(msg != null && msg.has("content") ? msg.get("content") : data.get("content"));
                    String errMsg = isError ? extractErrorMessage(data.get("error"), output) : null;
                    if (isError && errMsg != null) {
                        result.lastError = truncateSafe(errMsg, 500);
                    }
                    if (turn != null) {
                        SessionToolCall call = callId != null ? callsById.get(callId) : null;
                        if (call == null) {
                            call = registerToolCall(turn, callsById, callId,
                                    firstNonNull(textOrNull(data.get("name")), "tool"), null, step);
                        }
                        call.setOutput(boundSessionText(output, result));
                        call.setError(isError);
                        if (errMsg != null) {
                            call.setErrorMessage(truncateSafe(errMsg, 500));
                        }
                    }
                    continue;
                }
                // Capture LLM retry or failure events regardless of exact event naming.
                String lowerType = type.toLowerCase(Locale.ROOT);
                if (lowerType.contains("retry") || lowerType.contains("error") || lowerType.contains("fail")) {
                    int turnNo = extractInt(data, "turn", Math.max(1, activeTurnNumber));
                    Integer step = data != null && data.has("step") && data.get("step").isNumber()
                            ? Integer.valueOf(data.get("step").asInt()) : null;
                    SessionTurn turn = getOrCreateTurn(turnMap, turnNo, retainTurns, result);
                    SessionEventError err = extractGenericEventError(type, data, step, eventTs);
                    if (err != null) {
                        if (!lowerType.contains("retry")) {
                            result.lastError = err.getMessage() != null ? err.getMessage() : err.getCode();
                        }
                        if (turn != null) {
                            if (lowerType.contains("retry")) {
                                turn.getRetries().add(err);
                            } else {
                                turn.getErrors().add(err);
                            }
                        }
                    }
                }
            }
        }

        if (retainTurns) {
            result.turns.addAll(turnMap.values());
        }
        return result;
    }

    private SessionTurn getOrCreateTurn(Map<Integer, SessionTurn> turnMap, int turnNo,
                                        boolean retainTurns, ParsedSessionStream state) {
        if (!retainTurns) {
            return null;
        }
        SessionTurn existing = turnMap.get(turnNo);
        if (existing != null) {
            return existing;
        }
        if (turnMap.size() >= MAX_SESSION_TURNS) {
            state.truncated = true;
            return null;
        }
        SessionTurn created = new SessionTurn(
                turnNo,
                "running",
                null,
                new ArrayList<String>(),
                new ArrayList<SessionMessage>(),
                new ArrayList<SessionToolCall>(),
                new ArrayList<SessionEventError>(),
                new ArrayList<SessionEventError>()
        );
        turnMap.put(turnNo, created);
        return created;
    }

    private SessionToolCall registerToolCall(SessionTurn turn, Map<String, SessionToolCall> callsById,
                                             String callId, String name, String arguments, Integer step) {
        if (callId != null && callsById.containsKey(callId)) {
            SessionToolCall existing = callsById.get(callId);
            if (existing.getName() == null && name != null) existing.setName(name);
            if (existing.getArguments() == null && arguments != null) existing.setArguments(arguments);
            if (existing.getStep() == null && step != null) existing.setStep(step);
            return existing;
        }
        SessionToolCall call = new SessionToolCall(callId, name, arguments, null, false, null, step);
        turn.getToolCalls().add(call);
        if (callId != null) {
            callsById.put(callId, call);
        }
        return call;
    }

    private interface LogItemConsumer {
        void accept(LogTimelineItem item);
    }

    private void streamLogFile(ZipFile zipFile, ZipEntry entry, boolean structured, LogItemConsumer consumer) throws IOException {
        String path = entry.getName();
        String inferredProcess = inferProcessFromPath(path);
        boolean isJsonl = path.toLowerCase(Locale.ROOT).endsWith(".jsonl");

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(zipFile.getInputStream(entry), StandardCharsets.UTF_8))) {
            String line;
            int lineNo = 0;
            LogTimelineItem pendingLegacy = null;
            StringBuilder pendingStack = null;

            while ((line = reader.readLine()) != null) {
                lineNo++;
                if (line.trim().isEmpty()) {
                    continue;
                }
                if (isJsonl || (structured && line.trim().startsWith("{"))) {
                    LogTimelineItem item = parseJsonlLine(line, inferredProcess, path, lineNo);
                    if (item != null) {
                        consumer.accept(item);
                    }
                } else {
                    if (pendingLegacy != null && isStackContinuation(line)) {
                        if (pendingStack == null) {
                            pendingStack = new StringBuilder();
                        }
                        if (pendingStack.length() < MAX_TIMELINE_FIELD_CHARS) {
                            if (pendingStack.length() > 0) pendingStack.append('\n');
                            pendingStack.append(line);
                        }
                        continue;
                    }
                    if (pendingLegacy != null) {
                        finalizeLegacyItem(pendingLegacy, pendingStack);
                        consumer.accept(pendingLegacy);
                        pendingStack = null;
                    }
                    pendingLegacy = parseLegacyTextLine(line, inferredProcess, path, lineNo);
                }
            }
            if (pendingLegacy != null) {
                finalizeLegacyItem(pendingLegacy, pendingStack);
                consumer.accept(pendingLegacy);
            }
        }
    }

    private LogTimelineItem parseJsonlLine(String line, String inferredProcess, String sourceFile, int lineNo) {
        JsonNode node;
        try {
            node = objectMapper.readTree(line);
        } catch (JsonProcessingException error) {
            return parseLegacyTextLine(line, inferredProcess, sourceFile, lineNo);
        }
        if (node == null || !node.isObject()) {
            return null;
        }
        String ts = firstNonNull(textOrNull(node.get("ts")), textOrNull(node.get("timestamp")));
        long tsMillis = parseTimestampMillis(ts);
        String level = normalizeLevel(textOrNull(node.get("level")));
        String process = firstNonNull(textOrNull(node.get("process")), inferredProcess);
        String module = firstNonNull(textOrNull(node.get("module")), "general");
        String event = textOrNull(node.get("event"));
        String msg = firstNonNull(textOrNull(node.get("msg")), textOrNull(node.get("message")), event, "");
        String sessionId = textOrNull(node.get("sessionId"));
        String turnId = textOrNull(node.get("turnId"));
        String requestId = textOrNull(node.get("requestId"));
        String traceId = textOrNull(node.get("traceId"));
        Long durationMs = node.has("durationMs") && node.get("durationMs").isNumber()
                ? Long.valueOf(node.get("durationMs").asLong()) : null;
        Object data = boundJsonValue(node.get("data"));
        Map<String, Object> err = extractBoundedErrorMap(node.get("error"));

        return new LogTimelineItem(
                ts,
                tsMillis,
                level,
                process,
                module,
                event,
                truncateSafe(msg, MAX_TIMELINE_FIELD_CHARS),
                sessionId,
                turnId,
                requestId,
                traceId,
                durationMs,
                data,
                err,
                sourceFile,
                lineNo
        );
    }

    private LogTimelineItem parseLegacyTextLine(String line, String inferredProcess, String sourceFile, int lineNo) {
        Matcher matcher = LEGACY_LINE_PATTERN.matcher(line);
        String ts = null;
        String level = "info";
        String module = "legacy";
        String msg = line;
        if (matcher.matches()) {
            ts = matcher.group(1);
            level = normalizeLevel(matcher.group(2));
            String parsedModule = matcher.group(3);
            if (parsedModule != null && !parsedModule.trim().isEmpty()) {
                module = parsedModule.trim().toLowerCase(Locale.ROOT);
            }
            msg = matcher.group(4);
        } else {
            Matcher levelMatch = LEGACY_LEVEL_FALLBACK.matcher(line);
            if (levelMatch.find()) {
                level = normalizeLevel(levelMatch.group(1));
            }
        }
        return new LogTimelineItem(
                ts,
                parseTimestampMillis(ts),
                level,
                inferredProcess,
                module,
                null,
                truncateSafe(msg, MAX_TIMELINE_FIELD_CHARS),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                sourceFile,
                lineNo
        );
    }

    private void finalizeLegacyItem(LogTimelineItem item, StringBuilder stack) {
        if (stack != null && stack.length() > 0) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("stack", truncateSafe(stack.toString(), MAX_TIMELINE_FIELD_CHARS));
            item.setError(err);
        }
    }

    private boolean matchesTimelineFilter(LogTimelineItem item, Set<String> levels, Set<String> modules,
                                          Set<String> processes, String needle) {
        if (!levels.isEmpty() && !levels.contains(item.getLevel().toLowerCase(Locale.ROOT))) {
            return false;
        }
        if (!modules.isEmpty() && (item.getModule() == null
                || !modules.contains(item.getModule().toLowerCase(Locale.ROOT)))) {
            return false;
        }
        if (!processes.isEmpty() && (item.getProcess() == null
                || !processes.contains(item.getProcess().toLowerCase(Locale.ROOT)))) {
            return false;
        }
        if (needle.isEmpty()) {
            return true;
        }
        if (containsIgnoreCase(item.getMsg(), needle)
                || containsIgnoreCase(item.getEvent(), needle)
                || containsIgnoreCase(item.getModule(), needle)
                || containsIgnoreCase(item.getProcess(), needle)
                || containsIgnoreCase(item.getSessionId(), needle)
                || containsIgnoreCase(item.getRequestId(), needle)
                || containsIgnoreCase(item.getTraceId(), needle)) {
            return true;
        }
        if (item.getData() != null && containsIgnoreCase(toCompactJson(item.getData()), needle)) {
            return true;
        }
        return item.getError() != null && containsIgnoreCase(toCompactJson(item.getError()), needle);
    }

    private List<ZipEntry> selectLogEntries(ZipFile zipFile) {
        List<ZipEntry> v2 = new ArrayList<>();
        List<ZipEntry> legacy = new ArrayList<>();
        Enumeration<? extends ZipEntry> entries = zipFile.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (entry.isDirectory() || !FeedbackStorageService.isSafeZipEntryPath(entry.getName())) {
                continue;
            }
            String lower = entry.getName().toLowerCase(Locale.ROOT);
            if (lower.startsWith("logs/") && lower.endsWith(".jsonl")) {
                v2.add(entry);
            } else if (!lower.startsWith("crashes/") && !lower.startsWith("session/")
                    && (lower.endsWith(".log") || lower.endsWith(".txt") || lower.endsWith(".jsonl"))) {
                legacy.add(entry);
            }
        }
        Comparator<ZipEntry> byName = Comparator.comparing(ZipEntry::getName);
        v2.sort(byName);
        legacy.sort(byName);
        return !v2.isEmpty() ? v2 : legacy;
    }

    private List<ZipEntry> findSubagentEntries(ZipFile zipFile) {
        List<ZipEntry> list = new ArrayList<>();
        Enumeration<? extends ZipEntry> entries = zipFile.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (!entry.isDirectory() && isSubagentSessionPath(entry.getName())) {
                list.add(entry);
            }
        }
        list.sort(Comparator.comparing(ZipEntry::getName));
        return list;
    }

    private boolean hasStructuredLogs(List<ZipEntry> logEntries) {
        for (ZipEntry entry : logEntries) {
            String lower = entry.getName().toLowerCase(Locale.ROOT);
            if (lower.startsWith("logs/") && lower.endsWith(".jsonl")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSubagentSessionPath(String path) {
        return path != null && path.startsWith("session/subagents/") && path.endsWith("/session.v4.jsonl");
    }

    private static String extractSubagentId(String path) {
        String prefix = "session/subagents/";
        String suffix = "/session.v4.jsonl";
        if (path != null && path.startsWith(prefix) && path.endsWith(suffix)
                && path.length() > prefix.length() + suffix.length()) {
            return path.substring(prefix.length(), path.length() - suffix.length());
        }
        return path;
    }

    private static String classifyEntry(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if ("manifest.json".equals(lower)) return "manifest";
        if ("environment.json".equals(lower)) return "environment";
        if (lower.startsWith("crashes/")) return "crash";
        if (lower.startsWith("session/")) return "session";
        if (lower.startsWith("logs/") || lower.endsWith(".log") || lower.endsWith(".jsonl")) return "log";
        return "other";
    }

    private static int categorySortRank(String category) {
        if ("manifest".equals(category)) return 0;
        if ("environment".equals(category)) return 1;
        if ("crash".equals(category)) return 2;
        if ("log".equals(category)) return 3;
        if ("session".equals(category)) return 4;
        return 5;
    }

    private static String inferProcessFromPath(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.startsWith("logs/")) {
            String name = lower.substring(5);
            int dot = name.indexOf('.');
            String stem = dot > 0 ? name.substring(0, dot) : name;
            if ("main".equals(stem) || "host".equals(stem) || "renderer".equals(stem) || "mcp".equals(stem)) {
                return stem;
            }
            return stem.isEmpty() ? "host" : stem;
        }
        int slash = lower.indexOf('/');
        if (slash > 0) {
            String dir = lower.substring(0, slash);
            if ("main".equals(dir) || "host".equals(dir) || "renderer".equals(dir) || "mcp".equals(dir)) {
                return dir;
            }
        }
        return "legacy";
    }

    private int countEntryLines(ZipFile zipFile, ZipEntry entry) throws IOException {
        if (entry.getSize() > MAX_LINE_COUNT_BYTES) {
            return -1;
        }
        int lines = 0;
        byte[] buffer = new byte[8192];
        int totalRead = 0;
        boolean hasBytes = false;
        byte lastByte = 0;
        try (InputStream in = zipFile.getInputStream(entry)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                hasBytes = true;
                totalRead += read;
                if (totalRead > MAX_LINE_COUNT_BYTES) {
                    return -1;
                }
                for (int i = 0; i < read; i++) {
                    if (buffer[i] == '\n') {
                        lines++;
                    }
                }
                lastByte = buffer[read - 1];
            }
        }
        if (hasBytes && lastByte != '\n') {
            lines++;
        }
        return lines;
    }

    private long measureEntryBytes(ZipFile zipFile, ZipEntry entry) throws IOException {
        long total = 0L;
        byte[] buffer = new byte[8192];
        try (InputStream in = zipFile.getInputStream(entry)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
            }
        }
        return total;
    }

    private Map<String, Object> readOptionalJsonMap(ZipFile zipFile, String name) throws IOException {
        ZipEntry entry = zipFile.getEntry(name);
        if (entry == null || entry.isDirectory()) {
            return null;
        }
        String text = readEntryTextBounded(zipFile, entry, MAX_JSON_FILE_BYTES);
        return parseJsonMap(text);
    }

    private String readEntryTextBounded(ZipFile zipFile, ZipEntry entry, int maxBytes) throws IOException {
        byte[] buffer = new byte[8192];
        StringBuilder out = new StringBuilder();
        int total = 0;
        try (InputStream in = zipFile.getInputStream(entry)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                int take = Math.min(read, maxBytes - total);
                if (take <= 0) {
                    break;
                }
                out.append(new String(buffer, 0, take, StandardCharsets.UTF_8));
                total += take;
            }
        }
        return out.toString();
    }

    private Map<String, Object> parseJsonMap(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (JsonProcessingException ignored) {
            return null;
        }
    }

    private void mergeServerContext(DiagnosticsSummary summary, String serverContextJson) {
        Map<String, Object> serverCtx = parseJsonMap(serverContextJson);
        if (serverCtx == null || serverCtx.isEmpty()) {
            return;
        }
        Map<String, Object> env = summary.getEnvironmentSummary();
        if (env == null) {
            env = new LinkedHashMap<>();
            summary.setEnvironmentSummary(env);
        }
        if (!env.containsKey("serverContext")) {
            env.put("serverContext", serverCtx);
        }
    }

    @SuppressWarnings("unchecked")
    private void applyManifestErrorFallback(Map<String, Object> manifestMap, int[] counts,
                                            Set<String> modules, Set<String> processes, List<TopError> topErrors) {
        Object countsObj = manifestMap.get("counts");
        if (countsObj instanceof Map) {
            Map<String, Object> map = (Map<String, Object>) countsObj;
            counts[0] = asInt(map.get("error"));
            counts[1] = asInt(map.get("warn"));
            counts[2] = asInt(map.get("info"));
            counts[3] = asInt(map.get("debug"));
        }
        Object modsObj = manifestMap.get("modules");
        if (modsObj instanceof List) {
            for (Object item : (List<Object>) modsObj) {
                if (item != null) modules.add(String.valueOf(item));
            }
        }
        Object procsObj = manifestMap.get("processes");
        if (procsObj instanceof List) {
            for (Object item : (List<Object>) procsObj) {
                if (item != null) processes.add(String.valueOf(item));
            }
        }
        Object topObj = manifestMap.get("topErrors");
        if (topObj instanceof List && topErrors.isEmpty()) {
            for (Object item : (List<Object>) topObj) {
                if (topErrors.size() >= MAX_TOP_ERRORS) break;
                if (item instanceof Map) {
                    Map<String, Object> m = (Map<String, Object>) item;
                    topErrors.add(new TopError(
                            asString(m.get("ts")),
                            normalizeLevel(asString(m.get("level"))),
                            asString(m.get("process")),
                            asString(m.get("module")),
                            asString(m.get("event")),
                            truncateSafe(asString(m.get("msg")), 500),
                            asString(m.get("sessionId")),
                            asString(m.get("requestId")),
                            Math.max(1, asInt(m.get("count")))
                    ));
                }
            }
        }
    }

    private ZipHandle openZip(Path zipPath, byte[] legacyBytes) throws IOException {
        if (zipPath != null && Files.isRegularFile(zipPath)) {
            return new ZipHandle(new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8), null);
        }
        if (legacyBytes != null && legacyBytes.length > 0) {
            Path temp = Files.createTempFile("feedback-legacy-", ".zip");
            try {
                Files.write(temp, legacyBytes);
                return new ZipHandle(new ZipFile(temp.toFile(), StandardCharsets.UTF_8), temp);
            } catch (IOException | RuntimeException error) {
                Files.deleteIfExists(temp);
                throw error;
            }
        }
        throw new IOException("Diagnostic archive not available");
    }

    private SessionEventError extractTurnEndError(JsonNode reason, String ts) {
        if (reason == null || !reason.isObject()) {
            return new SessionEventError("turn/end", "ERROR", "Turn ended with error", null, null, ts);
        }
        JsonNode errNode = reason.has("error") ? reason.get("error") : reason.get("failure");
        if (errNode != null && errNode.isObject()) {
            return new SessionEventError(
                    "turn/end",
                    textOrNull(errNode.get("code")),
                    truncateSafe(firstNonNull(textOrNull(errNode.get("message")), textOrNull(errNode.get("name")), "Turn error"), 500),
                    truncateSafe(firstNonNull(textOrNull(errNode.get("stack")), textOrNull(errNode.get("cause"))), 2000),
                    null,
                    ts
            );
        }
        return new SessionEventError(
                "turn/end",
                textOrNull(reason.get("code")),
                truncateSafe(firstNonNull(textOrNull(reason.get("message")), stringifyJsonNode(reason)), 500),
                null,
                null,
                ts
        );
    }

    private SessionEventError extractGenericEventError(String type, JsonNode data, Integer step, String ts) {
        if (data == null || !data.isObject()) {
            return new SessionEventError(type, null, type, null, step, ts);
        }
        JsonNode inner = data.has("error") ? data.get("error") : data.get("failure");
        String code = firstNonNull(
                inner != null && inner.isObject() ? textOrNull(inner.get("code")) : null,
                textOrNull(data.get("code")));
        String message = firstNonNull(
                inner != null && inner.isObject() ? textOrNull(inner.get("message")) : null,
                textOrNull(data.get("message")),
                textOrNull(data.get("msg")),
                textOrNull(data.get("reason")),
                type);
        String detail = firstNonNull(
                inner != null && inner.isObject() ? textOrNull(inner.get("stack")) : null,
                stringifyJsonNode(data));
        return new SessionEventError(type, code, truncateSafe(message, 500), truncateSafe(detail, 2000), step, ts);
    }

    private String extractContentText(JsonNode content) {
        if (content == null || content.isNull()) {
            return null;
        }
        if (content.isTextual()) {
            return content.asText();
        }
        if (content.isArray()) {
            StringBuilder out = new StringBuilder();
            for (JsonNode item : content) {
                if (item.isTextual()) {
                    appendLine(out, item.asText());
                } else if (item.isObject()) {
                    String type = textOrNull(item.get("type"));
                    if ("text".equals(type) || item.has("text")) {
                        appendLine(out, textOrNull(item.get("text")));
                    } else if (type != null) {
                        String name = firstNonNull(textOrNull(item.get("filename")), textOrNull(item.get("name")), textOrNull(item.get("mimeType")));
                        appendLine(out, name == null ? "[" + type + "]" : "[" + type + ": " + name + "]");
                    }
                }
            }
            return out.toString();
        }
        return stringifyJsonNode(content);
    }

    private String extractErrorMessage(JsonNode errorNode, String fallback) {
        if (errorNode != null && errorNode.isObject()) {
            String msg = firstNonNull(textOrNull(errorNode.get("message")), textOrNull(errorNode.get("code")));
            if (msg != null) return msg;
        } else if (errorNode != null && errorNode.isTextual()) {
            return errorNode.asText();
        }
        return fallback;
    }

    private Object boundJsonValue(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String serialized = stringifyJsonNode(node);
        if (serialized == null) {
            return null;
        }
        if (serialized.length() > MAX_TIMELINE_FIELD_CHARS) {
            Map<String, Object> truncated = new LinkedHashMap<>();
            truncated.put("preview", truncateSafe(serialized, MAX_TIMELINE_FIELD_CHARS));
            truncated.put("truncated", true);
            return truncated;
        }
        try {
            return objectMapper.treeToValue(node, Object.class);
        } catch (JsonProcessingException ignored) {
            return truncateSafe(serialized, MAX_TIMELINE_FIELD_CHARS);
        }
    }

    private Map<String, Object> extractBoundedErrorMap(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (node.isObject()) {
            putIfNotNull(out, "name", truncateSafe(textOrNull(node.get("name")), 256));
            putIfNotNull(out, "message", truncateSafe(textOrNull(node.get("message")), 2000));
            putIfNotNull(out, "code", truncateSafe(textOrNull(node.get("code")), 128));
            putIfNotNull(out, "cause", truncateSafe(textOrNull(node.get("cause")), 1000));
            putIfNotNull(out, "stack", truncateSafe(textOrNull(node.get("stack")), MAX_TIMELINE_FIELD_CHARS));
            return out.isEmpty() ? null : out;
        }
        out.put("message", truncateSafe(node.asText(), 2000));
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> convertNodeToMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        try {
            return objectMapper.convertValue(node, LinkedHashMap.class);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private String boundSessionText(String value, ParsedSessionStream state) {
        if (value == null) return null;
        if (value.length() > MAX_SESSION_TEXT_CHARS) {
            state.truncated = true;
            return truncateSafe(value, MAX_SESSION_TEXT_CHARS);
        }
        return value;
    }

    private String stringifyJsonNode(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (node.isTextual()) return node.asText();
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException ignored) {
            return node.toString();
        }
    }

    private String toCompactJson(Object value) {
        if (value == null) return "";
        if (value instanceof String) return (String) value;
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ignored) {
            return String.valueOf(value);
        }
    }

    private static boolean isStackContinuation(String line) {
        return line.startsWith("\t") || line.startsWith("    at ") || line.startsWith("  at ")
                || line.startsWith("Caused by:") || line.startsWith("... ");
    }

    private static String normalizeLevel(String raw) {
        if (raw == null) return "info";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if ("error".equals(lower) || "fatal".equals(lower) || "critical".equals(lower) || "err".equals(lower)) {
            return "error";
        }
        if ("warn".equals(lower) || "warning".equals(lower)) {
            return "warn";
        }
        if ("debug".equals(lower) || "trace".equals(lower)) {
            return "debug";
        }
        return "info";
    }

    private static long parseTimestampMillis(String ts) {
        if (ts == null || ts.trim().isEmpty()) {
            return 0L;
        }
        String trimmed = ts.trim();
        try {
            return OffsetDateTime.parse(trimmed).toInstant().toEpochMilli();
        } catch (DateTimeParseException ignored) {
            // Try Instant or local datetime below.
        }
        try {
            return Instant.parse(trimmed).toEpochMilli();
        } catch (DateTimeParseException ignored) {
            // Try space-separated local timestamp.
        }
        try {
            LocalDateTime dt = LocalDateTime.parse(trimmed.replace('T', ' '), SPACE_TIMESTAMP);
            return dt.toInstant(ZoneOffset.ofHours(8)).toEpochMilli();
        } catch (DateTimeParseException ignored) {
            return 0L;
        }
    }

    private static String normalizeErrorKey(String msg) {
        if (msg == null) return "";
        String cleaned = msg.trim();
        if (cleaned.length() > 160) {
            cleaned = cleaned.substring(0, 160);
        }
        return cleaned;
    }

    private static Set<String> normalizeLowerSet(Set<String> input) {
        if (input == null || input.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String item : input) {
            if (item != null && !item.trim().isEmpty()) {
                out.add(item.trim().toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    private static boolean containsIgnoreCase(String text, String needle) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static String truncateSafe(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text;
        }
        int end = maxChars;
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "...[truncated]";
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull()) return null;
        String value = node.asText(null);
        return value == null || value.isEmpty() ? null : value;
    }

    private static String firstNonNull(String... values) {
        for (String v : values) {
            if (v != null && !v.isEmpty()) {
                return v;
            }
        }
        return null;
    }

    private static int extractInt(JsonNode data, String field, int fallback) {
        if (data != null && data.has(field) && data.get(field).isNumber()) {
            return data.get(field).asInt();
        }
        return fallback;
    }

    private static void appendLine(StringBuilder sb, String value) {
        if (value == null || value.isEmpty()) return;
        if (sb.length() > 0) sb.append('\n');
        sb.append(value);
    }

    private static void putIfNotNull(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private static void copyIfPresent(Map<String, Object> from, Map<String, Object> to, String key) {
        if (from.containsKey(key) && from.get(key) != null) {
            to.put(key, from.get(key));
        }
    }

    private static String asString(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static int asInt(Object value) {
        if (value instanceof Number) return ((Number) value).intValue();
        if (value instanceof String) {
            try {
                return Integer.parseInt(((String) value).trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }
}
