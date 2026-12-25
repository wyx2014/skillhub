package com.tpcoworkhub.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.entity.Feedback;
import com.tpcoworkhub.entity.FeedbackAttachment;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.mapper.FeedbackAttachmentMapper;
import com.tpcoworkhub.mapper.FeedbackMapper;
import com.tpcoworkhub.service.ClientPresenceService;
import com.tpcoworkhub.service.FeedbackManifestSummaryService;
import com.tpcoworkhub.service.FeedbackStorageService;
import com.tpcoworkhub.service.ServerDiagnosticEventService;
import com.tpcoworkhub.service.UsersService;
import lombok.Data;
import lombok.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletResponse;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

@RestController
@RequestMapping("/tpcoworkapi/admin/feedback")
public class FeedbackAdminController {
    private static final Logger log = LoggerFactory.getLogger(FeedbackAdminController.class);
    public static final String SERVER_CONTEXT_ENTRY = "server/skillhub-context.json";
    public static final String SERVER_EVENTS_ENTRY = "server/skillhub-events.jsonl";
    private static final int STREAM_BUFFER_SIZE = 8192;

    private final FeedbackMapper feedback;
    private final FeedbackAttachmentMapper attachments;
    private final UsersService users;
    private final FeedbackStorageService storage;
    private final FeedbackManifestSummaryService summaryService;
    private final ObjectMapper json;
    private final ServerDiagnosticEventService diagnosticEvents;

    @Autowired
    public FeedbackAdminController(FeedbackMapper feedback,
                                   @Autowired(required = false) FeedbackAttachmentMapper attachments,
                                   UsersService users,
                                   @Autowired(required = false) FeedbackStorageService storage,
                                   @Autowired(required = false) FeedbackManifestSummaryService summaryService,
                                   ObjectMapper json,
                                   @Autowired(required = false) ServerDiagnosticEventService diagnosticEvents) {
        this.feedback = feedback;
        this.attachments = attachments;
        this.users = users;
        this.storage = storage;
        this.summaryService = summaryService != null ? summaryService : new FeedbackManifestSummaryService(json);
        this.json = json;
        this.diagnosticEvents = diagnosticEvents;
    }

    public FeedbackAdminController(FeedbackMapper feedback,
                                   FeedbackAttachmentMapper attachments,
                                   UsersService users,
                                   FeedbackStorageService storage,
                                   FeedbackManifestSummaryService summaryService,
                                   ObjectMapper json) {
        this(feedback, attachments, users, storage, summaryService, json, null);
    }

    public FeedbackAdminController(FeedbackMapper feedback, UsersService users, ObjectMapper json) {
        this(feedback, null, users, null, new FeedbackManifestSummaryService(json), json, null);
    }

    @ModelAttribute
    public void preventCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @GetMapping
    public Result<FeedbackPage> list(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                     @RequestParam String type, @RequestParam(defaultValue = "") String status,
                                     @RequestParam(defaultValue = "") String search, @RequestParam(defaultValue = "") String version,
                                     @RequestParam(defaultValue = "") String platform, @RequestParam(required = false) Boolean hasLogs,
                                     @RequestParam(required = false) Boolean hasErrors, @RequestParam(defaultValue = "1") int page) {
        requireAdmin(principal);
        String query = search.trim(), normPlatform = platform.trim().toLowerCase(Locale.ROOT);
        String normVer = version.trim().isEmpty() ? "" : Optional.ofNullable(ClientPresenceService.normalizeVersion(version)).orElse(version.trim());
        if (!"issue".equals(type) && !"feature".equals(type) || !status.isEmpty() && !validStatus(status)
                || !normPlatform.isEmpty() && !validPlatform(normPlatform) || query.length() > 200 || normVer.length() > 64 || page < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        LambdaQueryWrapper<Feedback> wrapper = Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getId, Feedback::getUsername, Feedback::getFeedbackType, Feedback::getContent,
                        Feedback::getStatus, Feedback::getCreatedAt, Feedback::getAppVersion, Feedback::getPlatform,
                        Feedback::getIncludeLogs, Feedback::getLogStatus, Feedback::getLogError, Feedback::getLogSizeBytes,
                        Feedback::getErrorCount, Feedback::getWarnCount, Feedback::getHasSessionLog, Feedback::getImageCount)
                .eq(Feedback::getFeedbackType, type)
                .eq(!status.isEmpty(), Feedback::getStatus, status)
                .eq(!normVer.isEmpty(), Feedback::getAppVersion, normVer)
                .eq(!normPlatform.isEmpty(), Feedback::getPlatform, normPlatform)
                .and(!query.isEmpty(), f -> f.like(Feedback::getContent, query).or().like(Feedback::getUsername, query).or().like(Feedback::getId, query));
        if (Boolean.TRUE.equals(hasLogs)) {
            wrapper.and(f -> f.eq(Feedback::getLogStatus, FeedbackController.LOG_STATUS_UPLOADED)
                    .or().gt(Feedback::getLogSizeBytes, 0L)
                    .or(legacy -> legacy.isNull(Feedback::getLogStatus).eq(Feedback::getIncludeLogs, 1L)));
        } else if (Boolean.FALSE.equals(hasLogs)) {
            wrapper.and(f -> f.ne(Feedback::getLogStatus, FeedbackController.LOG_STATUS_UPLOADED).or().isNull(Feedback::getLogStatus))
                    .and(f -> f.isNull(Feedback::getLogSizeBytes).or().le(Feedback::getLogSizeBytes, 0L));
        }
        if (Boolean.TRUE.equals(hasErrors)) wrapper.gt(Feedback::getErrorCount, 0);
        else if (Boolean.FALSE.equals(hasErrors)) wrapper.and(f -> f.isNull(Feedback::getErrorCount).or().eq(Feedback::getErrorCount, 0));
        wrapper.orderByDesc(Feedback::getCreatedAt, Feedback::getId);

        Page<Feedback> results = feedback.selectPage(new Page<>(page, 20), wrapper);
        List<Summary> rows = results.getRecords().stream().map(this::toSummary).collect(Collectors.toList());
        return Result.success(new FeedbackPage(rows, results.getTotal()));
    }

    @GetMapping("/{id}")
    public Result<Detail> detail(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal, @PathVariable String id) {
        requireAdmin(principal);
        Feedback row = loadFeedbackWithoutLogLob(id);
        if (row == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);

        List<FeedbackAttachment> diskAtts = loadAttachmentsLatestFirst(id);
        FeedbackAttachment logAtt = diskAtts.stream().filter(a -> FeedbackStorageService.KIND_LOG_ARCHIVE.equals(a.getKind())).findFirst().orElse(null);
        List<FeedbackAttachment> imgAtts = diskAtts.stream().filter(a -> FeedbackStorageService.KIND_IMAGE.equals(a.getKind())).collect(Collectors.toList());
        List<String> imageUrls = !imgAtts.isEmpty()
                ? imgAtts.stream().map(a -> "/tpcoworkapi/admin/feedback/" + id + "/attachments/" + a.getId()).collect(Collectors.toList())
                : legacyImages(row);

        boolean hasLogs = false;
        Long logSize = row.getLogSizeBytes();
        String logStatus = row.getLogStatus();
        byte[] legacyZip = null;
        if (logAtt != null) {
            hasLogs = true;
            logSize = logAtt.getByteSize();
            if (logStatus == null) logStatus = FeedbackController.LOG_STATUS_UPLOADED;
        } else if (FeedbackController.LOG_STATUS_UPLOADED.equals(logStatus) || (logSize != null && logSize > 0L)) {
            hasLogs = true;
        } else if (logStatus == null && Long.valueOf(1L).equals(row.getIncludeLogs())) {
            legacyZip = loadLegacyArchiveBytes(id);
            if (legacyZip != null) {
                hasLogs = true;
                logSize = (long) legacyZip.length;
                logStatus = FeedbackController.LOG_STATUS_UPLOADED;
            }
        }

        FeedbackManifestSummaryService.DiagnosticsSummary summary = resolveSummary(row, logAtt, legacyZip);
        List<ServerDiagnosticEventService.DiagnosticEvent> serverEvents = resolveServerEvents(row, summary);
        boolean hasSession = Boolean.TRUE.equals(row.getHasSessionLog()) || summary.isHasSession();
        int errors = row.getErrorCount() != null && row.getErrorCount() > 0 ? row.getErrorCount() : summary.getErrorSummary().getErrorCount();
        int warns = row.getWarnCount() != null && row.getWarnCount() > 0 ? row.getWarnCount() : summary.getErrorSummary().getWarnCount();
        int imageCount = !imageUrls.isEmpty() ? imageUrls.size() : (row.getImageCount() == null ? 0 : row.getImageCount());

        Summary entry = new Summary(row.getId(), row.getUsername(), row.getContent(), row.getStatus(), row.getCreatedAt(),
                row.getAppVersion(), row.getPlatform(), hasLogs, logStatus, row.getLogError(), logSize, errors, warns, hasSession, imageCount);
        return Result.success(new Detail(entry, row.getUserId(), row.getSolution(), row.getContact(), row.getAppVersion(),
                row.getPlatform(), row.getArch(), row.getOsVersion(), row.getDeviceId(), row.getClientIp(), row.getUserAgent(),
                logStatus, row.getLogError(), logSize, hasLogs, hasSession, summary.getSessionId(), summary.isTruncated(),
                summary.getOmittedLines(), summary.getOmittedTimeRange(), imageUrls, summary.getEnvironmentSummary(),
                summary.getErrorSummary(), summary.getManifestMeta(), serverEvents));
    }

    @GetMapping("/{id}/attachments/{attachmentId}")
    public ResponseEntity<Resource> downloadImageAttachment(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                                            @PathVariable String id, @PathVariable String attachmentId) {
        requireAdmin(principal);
        if (attachments == null || storage == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        FeedbackAttachment att = attachments.selectOne(Wrappers.<FeedbackAttachment>lambdaQuery()
                .eq(FeedbackAttachment::getId, attachmentId).eq(FeedbackAttachment::getFeedbackId, id)
                .eq(FeedbackAttachment::getKind, FeedbackStorageService.KIND_IMAGE));
        if (att == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Path path;
        try { path = storage.resolveSafePath(att.getStoragePath()); } catch (FeedbackStorageService.AttachmentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        if (!Files.isRegularFile(path)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        MediaType mediaType = MediaType.APPLICATION_OCTET_STREAM;
        try {
            if (att.getContentType() != null && !att.getContentType().trim().isEmpty()) mediaType = MediaType.parseMediaType(att.getContentType());
        } catch (IllegalArgumentException ignored) { /* fallback to octet-stream */ }
        return ResponseEntity.ok().contentType(mediaType)
                .header(HttpHeaders.CACHE_CONTROL, "no-store").header("X-Content-Type-Options", "nosniff")
                .body(new FileSystemResource(path.toFile()));
    }

    /**
     * Streams an enriched diagnostic ZIP synchronously via a temp file + Content-Length (no heap buffering
     * and no async timeout), appending server/skillhub-context.json and server/skillhub-events.jsonl while
     * leaving the stored original archive on disk untouched.
     */
    @GetMapping("/{id}/logs")
    public ResponseEntity<Resource> downloadLogs(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                                 @PathVariable String id) {
        requireAdmin(principal);
        FeedbackAttachment logAtt = resolveLatestLogAttachment(id);
        Path diskPath = resolveAttachmentDiskPath(logAtt);
        byte[] legacyZip = null;
        if (diskPath == null) {
            legacyZip = loadLegacyArchiveBytes(id);
            if (legacyZip == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        Feedback row = loadFeedbackWithoutLogLob(id);
        FeedbackManifestSummaryService.DiagnosticsSummary summary = row != null
                ? resolveSummary(row, logAtt, legacyZip)
                : summaryService.parseCachedSummary(null, null);
        List<ServerDiagnosticEventService.DiagnosticEvent> serverEvents = row != null
                ? resolveServerEvents(row, summary)
                : Collections.<ServerDiagnosticEventService.DiagnosticEvent>emptyList();
        String serverContextJson = row == null ? null : row.getServerContextJson();

        Path enrichedTemp = null;
        try {
            enrichedTemp = buildEnrichedDownloadZip(id, diskPath, legacyZip, serverContextJson, serverEvents);
            long contentLength = Files.size(enrichedTemp);
            Resource resource = new DeleteOnCloseFileResource(enrichedTemp, "feedback-logs.zip");
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("application/zip"))
                    .contentLength(contentLength)
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"feedback-logs.zip\"")
                    .header("X-Content-Type-Options", "nosniff")
                    .body(resource);
        } catch (IOException e) {
            deleteQuietly(enrichedTemp);
            log.warn("Failed to assemble enriched feedback log zip for {}: {}", id, e.getMessage());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "导出诊断日志包失败");
        } catch (RuntimeException e) {
            deleteQuietly(enrichedTemp);
            throw e;
        }
    }

    @PutMapping("/{id}/status")
    public Result<Void> updateStatus(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                     @PathVariable String id, @RequestBody StatusUpdate change) {
        requireAdmin(principal);
        if (change == null || !validStatus(change.getStatus())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        int updated = feedback.update(null, Wrappers.<Feedback>lambdaUpdate()
                .eq(Feedback::getId, id).set(Feedback::getStatus, change.getStatus()));
        if (updated == 0 && feedback.selectOne(Wrappers.<Feedback>lambdaQuery().select(Feedback::getId).eq(Feedback::getId, id)) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return Result.success();
    }

    private Feedback loadFeedbackWithoutLogLob(String id) {
        return feedback.selectOne(Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getId, Feedback::getUsername, Feedback::getUserId, Feedback::getFeedbackType,
                        Feedback::getStatus, Feedback::getContent, Feedback::getSolution, Feedback::getContact,
                        Feedback::getImagesJson, Feedback::getIncludeLogs, Feedback::getAppVersion, Feedback::getPlatform,
                        Feedback::getDeviceId, Feedback::getArch, Feedback::getOsVersion, Feedback::getClientIp,
                        Feedback::getUserAgent, Feedback::getLogStatus, Feedback::getLogError, Feedback::getLogSizeBytes,
                        Feedback::getHasSessionLog, Feedback::getErrorCount, Feedback::getWarnCount, Feedback::getImageCount,
                        Feedback::getDiagnosticsSummaryJson, Feedback::getServerContextJson, Feedback::getCreatedAt)
                .eq(Feedback::getId, id));
    }

    private List<ServerDiagnosticEventService.DiagnosticEvent> resolveServerEvents(
            Feedback row, FeedbackManifestSummaryService.DiagnosticsSummary summary) {
        Set<String> clientRequestIds = FeedbackManifestSummaryService.extractClientRequestIds(summary);
        List<ServerDiagnosticEventService.DiagnosticEvent> snapshotEvents = parseSnapshotEvents(row.getServerContextJson());
        List<ServerDiagnosticEventService.DiagnosticEvent> windowEvents = Collections.emptyList();
        List<ServerDiagnosticEventService.DiagnosticEvent> matchedById = Collections.emptyList();
        if (diagnosticEvents != null) {
            long anchor = row.getCreatedAt() != null ? row.getCreatedAt().longValue() : System.currentTimeMillis();
            long fromMs = anchor - ServerDiagnosticEventService.FEEDBACK_WINDOW_BEFORE_MS;
            long toMs = anchor + ServerDiagnosticEventService.FEEDBACK_WINDOW_AFTER_MS;
            windowEvents = diagnosticEvents.findRecentForFeedback(
                    row.getUserId(), row.getDeviceId(), fromMs, toMs, ServerDiagnosticEventService.MAX_DETAIL_EVENTS);
            if (!clientRequestIds.isEmpty()) {
                matchedById = diagnosticEvents.findByRequestIds(
                        clientRequestIds, ServerDiagnosticEventService.MAX_DETAIL_EVENTS);
            }
        }
        return ServerDiagnosticEventService.mergeEvents(
                windowEvents, matchedById, snapshotEvents, clientRequestIds, ServerDiagnosticEventService.MAX_DETAIL_EVENTS);
    }

    private List<ServerDiagnosticEventService.DiagnosticEvent> parseSnapshotEvents(String serverContextJson) {
        if (serverContextJson == null || serverContextJson.trim().isEmpty()) {
            return Collections.emptyList();
        }
        try {
            JsonNode root = json.readTree(serverContextJson);
            JsonNode recentNode = root == null ? null : root.get("recentEvents");
            if (recentNode == null || !recentNode.isArray()) {
                return Collections.emptyList();
            }
            List<ServerDiagnosticEventService.DiagnosticEvent> events = json.convertValue(
                    recentNode, new TypeReference<List<ServerDiagnosticEventService.DiagnosticEvent>>() {});
            return events == null ? Collections.<ServerDiagnosticEventService.DiagnosticEvent>emptyList() : events;
        } catch (RuntimeException | IOException ignored) {
            return Collections.emptyList();
        }
    }

    private Map<String, Object> buildRedactedServerContextForExport(String serverContextJson) {
        if (serverContextJson == null || serverContextJson.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        try {
            JsonNode root = json.readTree(serverContextJson);
            if (root == null || !root.isObject()) {
                return Collections.emptyMap();
            }
            Map<String, Object> converted = json.convertValue(root, new TypeReference<LinkedHashMap<String, Object>>() {});
            if (converted == null) {
                return Collections.emptyMap();
            }
            // Events are exported separately in server/skillhub-events.jsonl to avoid duplication.
            converted.remove("recentEvents");
            return converted;
        } catch (RuntimeException | IOException ignored) {
            return Collections.emptyMap();
        }
    }

    private Path buildEnrichedDownloadZip(String feedbackId,
                                          Path diskSource,
                                          byte[] legacySource,
                                          String serverContextJson,
                                          List<ServerDiagnosticEventService.DiagnosticEvent> serverEvents) throws IOException {
        Path tempZip = Files.createTempFile("feedback-download-", ".zip");
        Set<String> seenEntries = new HashSet<>();
        byte[] buffer = new byte[STREAM_BUFFER_SIZE];
        try (ZipOutputStream zos = new ZipOutputStream(
                new BufferedOutputStream(Files.newOutputStream(tempZip), STREAM_BUFFER_SIZE), StandardCharsets.UTF_8)) {
            if (diskSource != null) {
                try (ZipFile sourceZip = new ZipFile(diskSource.toFile(), StandardCharsets.UTF_8)) {
                    if (sourceZip.getComment() != null) {
                        zos.setComment(sourceZip.getComment());
                    }
                    Enumeration<? extends ZipEntry> entries = sourceZip.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry entry = entries.nextElement();
                        String name = entry.getName();
                        if (shouldSkipSourceEntry(name, seenEntries)) continue;
                        seenEntries.add(name);
                        ZipEntry outEntry = new ZipEntry(name);
                        if (entry.getTime() > 0L) outEntry.setTime(entry.getTime());
                        zos.putNextEntry(outEntry);
                        if (!entry.isDirectory()) {
                            try (InputStream in = new BufferedInputStream(sourceZip.getInputStream(entry), STREAM_BUFFER_SIZE)) {
                                copyStream(in, zos, buffer);
                            }
                        }
                        zos.closeEntry();
                    }
                }
            } else if (legacySource != null) {
                try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(legacySource), StandardCharsets.UTF_8)) {
                    ZipEntry entry;
                    while ((entry = zis.getNextEntry()) != null) {
                        String name = entry.getName();
                        if (shouldSkipSourceEntry(name, seenEntries)) {
                            zis.closeEntry();
                            continue;
                        }
                        seenEntries.add(name);
                        ZipEntry outEntry = new ZipEntry(name);
                        if (entry.getTime() > 0L) outEntry.setTime(entry.getTime());
                        zos.putNextEntry(outEntry);
                        if (!entry.isDirectory()) {
                            copyStream(zis, zos, buffer);
                        }
                        zos.closeEntry();
                        zis.closeEntry();
                    }
                }
            }

            Map<String, Object> contextDoc = new LinkedHashMap<>();
            contextDoc.put("feedbackId", feedbackId);
            contextDoc.put("generatedAt", ServerDiagnosticEventService.formatTimestamp(System.currentTimeMillis()));
            contextDoc.put("windowMinutes", Integer.valueOf(30));
            contextDoc.put("eventCount", Integer.valueOf(serverEvents.size()));
            contextDoc.put("serverContext", buildRedactedServerContextForExport(serverContextJson));

            zos.putNextEntry(new ZipEntry(SERVER_CONTEXT_ENTRY));
            zos.write(json.writerWithDefaultPrettyPrinter().writeValueAsBytes(contextDoc));
            zos.closeEntry();

            if (!serverEvents.isEmpty()) {
                zos.putNextEntry(new ZipEntry(SERVER_EVENTS_ENTRY));
                for (ServerDiagnosticEventService.DiagnosticEvent event : serverEvents) {
                    byte[] line = json.writeValueAsBytes(event.toJsonlEntry());
                    zos.write(line);
                    zos.write('\n');
                }
                zos.closeEntry();
            }
            return tempZip;
        } catch (IOException | RuntimeException e) {
            deleteQuietly(tempZip);
            throw e;
        }
    }

    private static boolean shouldSkipSourceEntry(String name, Set<String> seenEntries) {
        if (name == null || name.isEmpty()) return true;
        if (SERVER_CONTEXT_ENTRY.equals(name) || SERVER_EVENTS_ENTRY.equals(name)) return true;
        return seenEntries.contains(name);
    }

    private static void copyStream(InputStream in, ZipOutputStream out, byte[] buffer) throws IOException {
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) return;
        try { Files.deleteIfExists(path); } catch (IOException ignored) { /* best-effort cleanup */ }
    }

    private static final class DeleteOnCloseFileResource extends AbstractResource {
        private final Path file;
        private final String filename;

        private DeleteOnCloseFileResource(Path file, String filename) {
            this.file = file;
            this.filename = filename;
        }

        @Override
        public String getDescription() {
            return "Temporary feedback archive [" + filename + "]";
        }

        @Override
        public String getFilename() {
            return filename;
        }

        @Override
        public boolean exists() {
            return Files.isRegularFile(file);
        }

        @Override
        public long contentLength() throws IOException {
            return Files.size(file);
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return new FilterInputStream(Files.newInputStream(file)) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        deleteQuietly(file);
                    }
                }
            };
        }
    }

    private void requireAdmin(AuthUser principal) {
        Users current = users.getById(principal.getId());
        if (current == null || !"admin".equalsIgnoreCase(current.getRole())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    private List<FeedbackAttachment> loadAttachmentsLatestFirst(String feedbackId) {
        if (attachments == null) return Collections.emptyList();
        List<FeedbackAttachment> rows = attachments.selectList(Wrappers.<FeedbackAttachment>lambdaQuery()
                .eq(FeedbackAttachment::getFeedbackId, feedbackId)
                .orderByDesc(FeedbackAttachment::getCreatedAt, FeedbackAttachment::getId));
        return rows == null ? Collections.emptyList() : rows;
    }

    private FeedbackAttachment resolveLatestLogAttachment(String feedbackId) {
        if (attachments == null || storage == null) return null;
        List<FeedbackAttachment> rows = attachments.selectList(Wrappers.<FeedbackAttachment>lambdaQuery()
                .eq(FeedbackAttachment::getFeedbackId, feedbackId)
                .eq(FeedbackAttachment::getKind, FeedbackStorageService.KIND_LOG_ARCHIVE)
                .orderByDesc(FeedbackAttachment::getCreatedAt, FeedbackAttachment::getId).last("LIMIT 1"));
        return rows == null || rows.isEmpty() ? null : rows.get(0);
    }

    private Path resolveAttachmentDiskPath(FeedbackAttachment att) {
        if (att == null || storage == null) return null;
        try {
            Path p = storage.resolveSafePath(att.getStoragePath());
            return Files.isRegularFile(p) ? p : null;
        } catch (FeedbackStorageService.AttachmentException ignored) {
            return null;
        }
    }

    private byte[] loadLegacyArchiveBytes(String feedbackId) {
        Feedback row = feedback.selectOne(Wrappers.<Feedback>lambdaQuery().select(Feedback::getLogArchive).eq(Feedback::getId, feedbackId));
        return row == null ? null : FeedbackController.decodeLogArchive(row.getLogArchive());
    }

    private FeedbackManifestSummaryService.DiagnosticsSummary resolveSummary(Feedback row, FeedbackAttachment logAtt, byte[] legacyZip) {
        if (row.getDiagnosticsSummaryJson() != null && !row.getDiagnosticsSummaryJson().trim().isEmpty()) {
            return summaryService.parseCachedSummary(row.getDiagnosticsSummaryJson(), row.getServerContextJson());
        }
        if (logAtt != null && storage != null) {
            try {
                Path p = storage.resolveSafePath(logAtt.getStoragePath());
                if (Files.isRegularFile(p)) return summaryService.parseSummary(p, row.getServerContextJson());
            } catch (RuntimeException | IOException ignored) { /* fallback */ }
        }
        if (legacyZip != null) {
            try { return summaryService.parseSummaryFromBytes(legacyZip, row.getServerContextJson()); } catch (RuntimeException | IOException ignored) { /* fallback */ }
        }
        return summaryService.parseCachedSummary(null, row.getServerContextJson());
    }

    private Summary toSummary(Feedback row) {
        String content = row.getContent() == null ? "" : row.getContent();
        if (content.length() > 180) content = content.substring(0, 180);
        boolean hasLogs = FeedbackController.LOG_STATUS_UPLOADED.equals(row.getLogStatus())
                || (row.getLogSizeBytes() != null && row.getLogSizeBytes() > 0L)
                || (row.getLogStatus() == null && Long.valueOf(1L).equals(row.getIncludeLogs()));
        return new Summary(row.getId(), row.getUsername(), content, row.getStatus(), row.getCreatedAt(),
                row.getAppVersion(), row.getPlatform(), hasLogs, row.getLogStatus(), row.getLogError(),
                row.getLogSizeBytes(), row.getErrorCount() == null ? 0 : row.getErrorCount(),
                row.getWarnCount() == null ? 0 : row.getWarnCount(), Boolean.TRUE.equals(row.getHasSessionLog()),
                row.getImageCount() == null ? 0 : row.getImageCount());
    }

    private List<String> legacyImages(Feedback row) {
        if (row.getImagesJson() == null) return Collections.emptyList();
        try {
            List<String> images = json.readValue(row.getImagesJson(), new TypeReference<List<String>>() {});
            return images == null ? Collections.emptyList() : images.stream().limit(FeedbackController.MAX_ISSUE_IMAGES)
                    .filter(FeedbackController::isFeedbackImage).collect(Collectors.toList());
        } catch (JsonProcessingException error) {
            return Collections.emptyList();
        }
    }

    private static boolean validStatus(String s) { return "new".equals(s) || "in_progress".equals(s) || "closed".equals(s); }
    private static boolean validPlatform(String p) { return "macos".equals(p) || "windows".equals(p) || "linux".equals(p); }

    @Value public static class Summary {
        String id, username, content, status; Long createdAt; String appVersion, platform;
        boolean hasLogs; String logStatus, logError; Long logSizeBytes;
        int errorCount, warnCount; boolean hasSessionLog; int imageCount;
    }

    @Value public static class FeedbackPage { List<Summary> items; long total; }

    @Value public static class Detail {
        Summary entry;
        String userId, solution, contact, appVersion, platform, arch, osVersion, deviceId, clientIp, userAgent, logStatus, logError;
        Long logSizeBytes;
        boolean hasLogs, hasSessionLog;
        String sessionId;
        boolean truncated;
        int omittedLines;
        Map<String, String> omittedTimeRange;
        List<String> images;
        Map<String, Object> environmentSummary;
        FeedbackManifestSummaryService.ErrorSummary errorSummary;
        Map<String, Object> manifestMeta;
        List<ServerDiagnosticEventService.DiagnosticEvent> serverEvents;
    }

    @Data public static class StatusUpdate { private String status; }
}
