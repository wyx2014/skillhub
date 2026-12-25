package com.tpcoworkhub.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Validates diagnostic ZIP entry safety (<= 200 entries, <= 64 MiB uncompressed, safe paths)
 * and extracts a lightweight summary exclusively from manifest.json (strictly <= 1 MiB byte-bounded).
 */
@Service
public class FeedbackManifestSummaryService {
    public static final int MAX_MANIFEST_BYTES = 1024 * 1024;
    public static final int MAX_TOP_ERRORS = 20;
    private static final int BUFFER_SIZE = 8192;

    private final ObjectMapper objectMapper;

    @Autowired
    public FeedbackManifestSummaryService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Data @NoArgsConstructor @AllArgsConstructor @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TopError {
        private String ts, level, process, module, event, msg;
        private int count;
        private String requestId;

        public TopError(String ts, String level, String process, String module, String event, String msg, int count) {
            this(ts, level, process, module, event, msg, count, null);
        }
    }

    @Data @NoArgsConstructor @AllArgsConstructor @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ErrorSummary {
        private int errorCount, warnCount, infoCount, debugCount, totalLines, crashCount;
        private List<String> crashFiles, modules, processes;
        private List<TopError> topErrors;
    }

    @Data @NoArgsConstructor @AllArgsConstructor @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DiagnosticsSummary {
        private int schemaVersion, omittedLines, fileCount;
        private boolean hasSession, truncated;
        private String sessionId;
        private long totalUncompressedBytes;
        private Map<String, String> omittedTimeRange;
        private Map<String, Object> environmentSummary, manifestMeta;
        private ErrorSummary errorSummary;
    }

    public DiagnosticsSummary parseSummary(Path zipPath, String serverContextJson) throws IOException {
        if (zipPath == null || !Files.isRegularFile(zipPath)) {
            throw new FeedbackStorageService.AttachmentException(400, "日志压缩包无效");
        }
        int entryCount = 0, fileCount = 0;
        long totalUncompressed = 0L;
        boolean hasSessionEntry = false;
        List<String> crashFiles = new ArrayList<>();
        byte[] manifestBytes = null;
        byte[] scratch = new byte[BUFFER_SIZE];

        try (ZipFile zip = new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (++entryCount > FeedbackStorageService.MAX_ZIP_ENTRIES) {
                    throw new FeedbackStorageService.AttachmentException(413, "日志压缩包内文件数量超过限制");
                }
                String name = entry.getName();
                if (!FeedbackStorageService.isSafeZipEntryPath(name)) {
                    throw new FeedbackStorageService.AttachmentException(400, "日志压缩包包含非法路径");
                }
                if (entry.isDirectory()) continue;
                fileCount++;
                if (name.startsWith("session/")) hasSessionEntry = true;
                String lower = name.toLowerCase(Locale.ROOT);
                String base = lower.substring(lower.lastIndexOf('/') + 1);
                if ((base.startsWith("crash-") || (lower.startsWith("crashes/") && !base.isEmpty())) && crashFiles.size() < 50) {
                    crashFiles.add(name);
                }
                try (InputStream in = new BufferedInputStream(zip.getInputStream(entry), BUFFER_SIZE)) {
                    if ("manifest.json".equals(name)) {
                        manifestBytes = readEntryBytesBounded(in, MAX_MANIFEST_BYTES);
                        if (manifestBytes == null) {
                            throw new FeedbackStorageService.AttachmentException(413, "诊断清单 manifest.json 超过 1 MB 限制");
                        }
                        totalUncompressed += manifestBytes.length;
                    } else {
                        int read;
                        while ((read = in.read(scratch)) != -1) {
                            totalUncompressed += read;
                            if (totalUncompressed > FeedbackStorageService.MAX_ZIP_UNCOMPRESSED_BYTES) {
                                throw new FeedbackStorageService.AttachmentException(413, "日志压缩包解压后不能超过 64 MB");
                            }
                        }
                    }
                    if (totalUncompressed > FeedbackStorageService.MAX_ZIP_UNCOMPRESSED_BYTES) {
                        throw new FeedbackStorageService.AttachmentException(413, "日志压缩包解压后不能超过 64 MB");
                    }
                }
            }
        } catch (FeedbackStorageService.AttachmentException error) {
            throw error;
        } catch (ZipException | IllegalArgumentException error) {
            throw new FeedbackStorageService.AttachmentException(400, "日志压缩包无效");
        }
        if (entryCount == 0) throw new FeedbackStorageService.AttachmentException(400, "日志压缩包无效");
        return buildSummary(manifestBytes, fileCount, totalUncompressed, hasSessionEntry, crashFiles, serverContextJson);
    }

    public DiagnosticsSummary parseSummaryFromBytes(byte[] zipBytes, String serverContextJson) throws IOException {
        if (zipBytes == null || zipBytes.length < 22) return parseCachedSummary(null, serverContextJson);
        Path temp = Files.createTempFile("feedback-summary-", ".zip");
        try {
            Files.write(temp, zipBytes);
            return parseSummary(temp, serverContextJson);
        } finally {
            try { Files.deleteIfExists(temp); } catch (IOException ignored) { /* best-effort cleanup */ }
        }
    }

    public DiagnosticsSummary parseCachedSummary(String diagnosticsSummaryJson, String serverContextJson) {
        DiagnosticsSummary summary = null;
        if (diagnosticsSummaryJson != null && !diagnosticsSummaryJson.trim().isEmpty()) {
            try { summary = objectMapper.readValue(diagnosticsSummaryJson, DiagnosticsSummary.class); } catch (IOException ignored) { /* fallback below */ }
        }
        if (summary == null) {
            summary = new DiagnosticsSummary(0, 0, 0, false, false, null, 0L, null,
                    new LinkedHashMap<String, Object>(), new LinkedHashMap<String, Object>(), emptyErrors());
        }
        if (summary.getEnvironmentSummary() == null) summary.setEnvironmentSummary(new LinkedHashMap<String, Object>());
        if (summary.getManifestMeta() == null) summary.setManifestMeta(new LinkedHashMap<String, Object>());
        if (summary.getErrorSummary() == null) summary.setErrorSummary(emptyErrors());
        attachServerContext(summary.getEnvironmentSummary(), serverContextJson);
        return summary;
    }

    private DiagnosticsSummary buildSummary(byte[] manifestBytes, int fileCount, long totalUncompressed,
                                            boolean hasSessionEntry, List<String> crashFiles, String serverContextJson) {
        Map<String, Object> env = new LinkedHashMap<>(), meta = new LinkedHashMap<>();
        meta.put("fileCount", fileCount);
        meta.put("totalUncompressedBytes", totalUncompressed);
        meta.put("hasManifest", manifestBytes != null);

        JsonNode root = null;
        if (manifestBytes != null && manifestBytes.length > 0) {
            try {
                JsonNode parsed = objectMapper.readTree(new String(manifestBytes, StandardCharsets.UTF_8));
                if (parsed != null && parsed.isObject()) root = parsed;
            } catch (IOException ignored) { /* treat malformed manifest as missing */ }
        }
        if (root == null) {
            attachServerContext(env, serverContextJson);
            ErrorSummary err = new ErrorSummary(0, 0, 0, 0, 0, crashFiles.size(), crashFiles,
                    Collections.<String>emptyList(), Collections.<String>emptyList(), Collections.<TopError>emptyList());
            return new DiagnosticsSummary(1, 0, fileCount, hasSessionEntry, false, null, totalUncompressed, null, env, meta, err);
        }

        int schemaVersion = Math.max(2, root.path("schemaVersion").asInt(2));
        boolean hasSession = root.path("hasSession").asBoolean(false) || hasSessionEntry;
        String sessionId = text(root.get("sessionId"), 128);
        boolean truncated = root.path("truncated").asBoolean(false);
        int omittedLines = Math.max(0, root.path("omittedLines").asInt(0));
        Map<String, String> omittedRange = parseRange(root.get("omittedTimeRange"));
        JsonNode counts = root.path("counts");
        ErrorSummary err = new ErrorSummary(
                Math.max(0, counts.path("error").asInt(0)), Math.max(0, counts.path("warn").asInt(0)),
                Math.max(0, counts.path("info").asInt(0)), Math.max(0, counts.path("debug").asInt(0)),
                Math.max(0, counts.path("totalLines").asInt(0)),
                Math.max(crashFiles.size(), Math.max(0, counts.path("crashes").asInt(0))),
                crashFiles, readStrings(root.get("modules")), readStrings(root.get("processes")),
                parseTopErrors(root.get("topErrors")));

        JsonNode envNode = root.get("environment");
        if (envNode != null && envNode.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = envNode.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> f = it.next();
                env.put(f.getKey(), objectMapper.convertValue(f.getValue(), Object.class));
            }
        }
        attachServerContext(env, serverContextJson);
        String generatedAt = text(root.get("generatedAt"), 64);
        if (generatedAt != null) meta.put("generatedAt", generatedAt);
        if (root.has("windowHours")) meta.put("windowHours", root.path("windowHours").asInt(24));
        if (root.has("redactionVersion")) meta.put("redactionVersion", root.path("redactionVersion").asInt(0));
        return new DiagnosticsSummary(schemaVersion, omittedLines, fileCount, hasSession, truncated,
                sessionId, totalUncompressed, omittedRange, env, meta, err);
    }

    private List<TopError> parseTopErrors(JsonNode node) {
        if (node == null || !node.isArray()) return Collections.emptyList();
        List<TopError> items = new ArrayList<>();
        for (JsonNode item : node) {
            if (item == null || !item.isObject()) continue;
            String level = text(item.get("level"), 16);
            String rawReqId = text(item.get("requestId"), 64);
            if (rawReqId == null) rawReqId = text(item.get("request_id"), 64);
            if (rawReqId == null) rawReqId = text(item.get("xRequestId"), 64);
            String requestId = ServerDiagnosticEventService.sanitizeRequestId(rawReqId);
            items.add(new TopError(text(item.get("ts"), 64), level == null ? "error" : level,
                    text(item.get("process"), 32), text(item.get("module"), 64),
                    text(item.get("event"), 128), text(item.get("msg"), 500),
                    Math.max(1, item.path("count").asInt(1)), requestId));
        }
        // Sort by count DESC, then ts DESC so the most frequent recent errors appear first.
        Collections.sort(items, (a, b) -> {
            int cmp = Integer.compare(b.getCount(), a.getCount());
            return cmp != 0 ? cmp : (b.getTs() == null ? "" : b.getTs()).compareTo(a.getTs() == null ? "" : a.getTs());
        });
        return items.size() > MAX_TOP_ERRORS ? new ArrayList<>(items.subList(0, MAX_TOP_ERRORS)) : items;
    }

    /** Extracts validated X-Request-Id values surfaced by client topErrors for exact server event correlation. */
    public static Set<String> extractClientRequestIds(DiagnosticsSummary summary) {
        if (summary == null || summary.getErrorSummary() == null || summary.getErrorSummary().getTopErrors() == null) {
            return Collections.emptySet();
        }
        Set<String> ids = new LinkedHashSet<>();
        for (TopError err : summary.getErrorSummary().getTopErrors()) {
            if (err == null) continue;
            String clean = ServerDiagnosticEventService.sanitizeRequestId(err.getRequestId());
            if (clean != null) {
                ids.add(clean);
                if (ids.size() >= ServerDiagnosticEventService.MAX_DETAIL_EVENTS) break;
            }
        }
        return ids;
    }

    private void attachServerContext(Map<String, Object> env, String serverContextJson) {
        if (serverContextJson == null || serverContextJson.trim().isEmpty() || env.containsKey("serverContext")) return;
        try {
            JsonNode node = objectMapper.readTree(serverContextJson);
            if (node != null && node.isObject()) env.put("serverContext", objectMapper.convertValue(node, Map.class));
        } catch (IOException ignored) { /* ignore malformed snapshot */ }
    }

    static byte[] readEntryBytesBounded(InputStream input, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[BUFFER_SIZE];
        int total = 0, read;
        while ((read = input.read(buf)) != -1) {
            if ((total += read) > maxBytes) return null;
            out.write(buf, 0, read);
        }
        return out.toByteArray();
    }

    private static Map<String, String> parseRange(JsonNode node) {
        if (node == null || !node.isObject()) return null;
        String from = text(node.get("from"), 64), to = text(node.get("to"), 64);
        if (from == null && to == null) return null;
        Map<String, String> m = new LinkedHashMap<>();
        if (from != null) m.put("from", from);
        if (to != null) m.put("to", to);
        return m;
    }

    private static List<String> readStrings(JsonNode node) {
        if (node == null || !node.isArray()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (JsonNode item : node) {
            if (out.size() >= 50) break;
            String v = text(item, 64);
            if (v != null) out.add(v);
        }
        return out;
    }

    private static ErrorSummary emptyErrors() {
        return new ErrorSummary(0, 0, 0, 0, 0, 0, Collections.<String>emptyList(),
                Collections.<String>emptyList(), Collections.<String>emptyList(), Collections.<TopError>emptyList());
    }

    private static String text(JsonNode node, int max) {
        if (node == null || node.isNull() || !node.isValueNode()) return null;
        String v = node.asText().trim();
        return v.isEmpty() ? null : (v.length() <= max ? v : v.substring(0, max));
    }
}
