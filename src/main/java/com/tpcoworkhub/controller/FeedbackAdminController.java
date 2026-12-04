package com.tpcoworkhub.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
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
import com.tpcoworkhub.service.FeedbackLogParserService;
import com.tpcoworkhub.service.FeedbackStorageService;
import com.tpcoworkhub.service.UsersService;
import lombok.Data;
import lombok.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/tpcoworkapi/admin/feedback")
public class FeedbackAdminController {
    private static final int STREAM_BUFFER_SIZE = 8192;

    private final FeedbackMapper feedback;
    private final FeedbackAttachmentMapper attachments;
    private final UsersService users;
    private final FeedbackStorageService storage;
    private final FeedbackLogParserService parser;
    private final ObjectMapper json;

    @Autowired
    public FeedbackAdminController(FeedbackMapper feedback,
                                   @Autowired(required = false) FeedbackAttachmentMapper attachments,
                                   UsersService users,
                                   @Autowired(required = false) FeedbackStorageService storage,
                                   @Autowired(required = false) FeedbackLogParserService parser,
                                   ObjectMapper json) {
        this.feedback = feedback;
        this.attachments = attachments;
        this.users = users;
        this.storage = storage;
        this.parser = parser != null ? parser : new FeedbackLogParserService(json);
        this.json = json;
    }

    public FeedbackAdminController(FeedbackMapper feedback, UsersService users, ObjectMapper json) {
        this(feedback, null, users, null, new FeedbackLogParserService(json), json);
    }

    @ModelAttribute
    public void preventCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @GetMapping
    public Result<FeedbackPage> list(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                     @RequestParam String type,
                                     @RequestParam(defaultValue = "") String status,
                                     @RequestParam(defaultValue = "") String search,
                                     @RequestParam(defaultValue = "") String version,
                                     @RequestParam(defaultValue = "") String platform,
                                     @RequestParam(required = false) Boolean hasLogs,
                                     @RequestParam(required = false) Boolean hasErrors,
                                     @RequestParam(defaultValue = "1") int page) {
        requireAdmin(principal);
        String query = search.trim();
        String normalizedVersion = version.trim().isEmpty() ? "" : safeVersionFilter(version);
        String normalizedPlatform = platform.trim().toLowerCase(Locale.ROOT);
        if (!"issue".equals(type) && !"feature".equals(type)
                || !status.isEmpty() && !validStatus(status)
                || !normalizedPlatform.isEmpty() && !validPlatform(normalizedPlatform)
                || query.length() > 200 || normalizedVersion.length() > 64 || page < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }

        LambdaQueryWrapper<Feedback> wrapper = Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getId, Feedback::getUsername, Feedback::getFeedbackType, Feedback::getContent,
                        Feedback::getStatus, Feedback::getCreatedAt, Feedback::getAppVersion, Feedback::getPlatform,
                        Feedback::getIncludeLogs, Feedback::getLogStatus, Feedback::getLogError,
                        Feedback::getLogSizeBytes, Feedback::getErrorCount, Feedback::getWarnCount,
                        Feedback::getHasSessionLog, Feedback::getImageCount)
                .eq(Feedback::getFeedbackType, type)
                .eq(!status.isEmpty(), Feedback::getStatus, status)
                .eq(!normalizedVersion.isEmpty(), Feedback::getAppVersion, normalizedVersion)
                .eq(!normalizedPlatform.isEmpty(), Feedback::getPlatform, normalizedPlatform)
                .and(!query.isEmpty(), filter -> filter.like(Feedback::getContent, query)
                        .or().like(Feedback::getUsername, query)
                        .or().like(Feedback::getId, query));

        if (Boolean.TRUE.equals(hasLogs)) {
            wrapper.and(f -> f.eq(Feedback::getLogStatus, FeedbackController.LOG_STATUS_UPLOADED)
                    .or().gt(Feedback::getLogSizeBytes, 0L)
                    .or(legacy -> legacy.isNull(Feedback::getLogStatus).eq(Feedback::getIncludeLogs, 1L)));
        } else if (Boolean.FALSE.equals(hasLogs)) {
            wrapper.and(f -> f.ne(Feedback::getLogStatus, FeedbackController.LOG_STATUS_UPLOADED)
                    .or().isNull(Feedback::getLogStatus))
                    .and(f -> f.isNull(Feedback::getLogSizeBytes).or().le(Feedback::getLogSizeBytes, 0L));
        }

        if (Boolean.TRUE.equals(hasErrors)) {
            wrapper.gt(Feedback::getErrorCount, 0);
        } else if (Boolean.FALSE.equals(hasErrors)) {
            wrapper.and(f -> f.isNull(Feedback::getErrorCount).or().eq(Feedback::getErrorCount, 0));
        }

        wrapper.orderByDesc(Feedback::getCreatedAt, Feedback::getId);

        Page<Feedback> results = feedback.selectPage(new Page<>(page, 20), wrapper);
        List<Summary> rows = results.getRecords().stream()
                .map(row -> toSummary(row, true))
                .collect(Collectors.toList());
        return Result.success(new FeedbackPage(rows, results.getTotal()));
    }

    @GetMapping("/{id}")
    public Result<Detail> detail(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                 @PathVariable String id) {
        requireAdmin(principal);
        // Explicitly exclude legacy log_archive LOB column from detail metadata queries.
        Feedback row = feedback.selectOne(Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getId, Feedback::getUsername, Feedback::getUserId, Feedback::getFeedbackType,
                        Feedback::getStatus, Feedback::getContent, Feedback::getSolution, Feedback::getContact,
                        Feedback::getImagesJson, Feedback::getIncludeLogs, Feedback::getAppVersion,
                        Feedback::getPlatform, Feedback::getDeviceId, Feedback::getArch, Feedback::getOsVersion,
                        Feedback::getClientIp, Feedback::getUserAgent, Feedback::getLogStatus, Feedback::getLogError,
                        Feedback::getLogSizeBytes, Feedback::getHasSessionLog, Feedback::getErrorCount,
                        Feedback::getWarnCount, Feedback::getImageCount, Feedback::getDiagnosticsSummaryJson,
                        Feedback::getServerContextJson, Feedback::getCreatedAt)
                .eq(Feedback::getId, id));
        if (row == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);

        List<FeedbackAttachment> diskAttachments = loadAttachments(id);
        FeedbackAttachment logAttachment = findLogAttachment(diskAttachments);
        List<FeedbackAttachment> imageAttachments = findImageAttachments(diskAttachments);

        List<String> imageUrls;
        if (!imageAttachments.isEmpty()) {
            imageUrls = imageAttachments.stream()
                    .map(att -> "/tpcoworkapi/admin/feedback/" + id + "/attachments/" + att.getId())
                    .collect(Collectors.toList());
        } else {
            imageUrls = legacyImages(row);
        }

        boolean hasLogs = false;
        Long logSizeBytes = row.getLogSizeBytes();
        String logStatus = row.getLogStatus();
        byte[] legacyZipBytes = null;

        if (logAttachment != null) {
            hasLogs = true;
            logSizeBytes = logAttachment.getByteSize();
            if (logStatus == null) {
                logStatus = FeedbackController.LOG_STATUS_UPLOADED;
            }
        } else if (FeedbackController.LOG_STATUS_UPLOADED.equals(logStatus)
                || (logSizeBytes != null && logSizeBytes > 0L)) {
            hasLogs = true;
        } else if (logStatus == null && Long.valueOf(1L).equals(row.getIncludeLogs())) {
            // Backward-compatible fallback for pre-migration rows storing Base64 ZIP in feedback.log_archive.
            legacyZipBytes = loadLegacyArchiveBytes(id);
            if (legacyZipBytes != null) {
                hasLogs = true;
                logSizeBytes = (long) legacyZipBytes.length;
                logStatus = FeedbackController.LOG_STATUS_UPLOADED;
            }
        }

        FeedbackLogParserService.DiagnosticsSummary summary = resolveSummary(row, logAttachment, legacyZipBytes);
        boolean hasSessionLog = Boolean.TRUE.equals(row.getHasSessionLog())
                || (summary.getSessionSummary() != null && summary.getSessionSummary().isHasSession());
        int errorCount = row.getErrorCount() != null && row.getErrorCount() > 0
                ? row.getErrorCount()
                : (summary.getErrorSummary() != null ? summary.getErrorSummary().getErrorCount() : 0);
        int warnCount = row.getWarnCount() != null && row.getWarnCount() > 0
                ? row.getWarnCount()
                : (summary.getErrorSummary() != null ? summary.getErrorSummary().getWarnCount() : 0);
        int imageCount = !imageUrls.isEmpty() ? imageUrls.size() : (row.getImageCount() == null ? 0 : row.getImageCount());

        Summary entry = new Summary(
                row.getId(),
                row.getUsername(),
                row.getContent(),
                row.getStatus(),
                row.getCreatedAt(),
                row.getAppVersion(),
                row.getPlatform(),
                hasLogs,
                logStatus,
                row.getLogError(),
                logSizeBytes,
                errorCount,
                warnCount,
                hasSessionLog,
                imageCount
        );

        return Result.success(new Detail(
                entry,
                row.getUserId(),
                row.getSolution(),
                row.getContact(),
                row.getAppVersion(),
                row.getPlatform(),
                row.getArch(),
                row.getOsVersion(),
                row.getDeviceId(),
                row.getClientIp(),
                row.getUserAgent(),
                logStatus,
                row.getLogError(),
                logSizeBytes,
                hasLogs,
                hasSessionLog,
                imageUrls,
                summary.getEnvironmentSummary(),
                summary.getErrorSummary(),
                summary.getSessionSummary(),
                summary.getEntries(),
                summary.getManifestMeta()
        ));
    }

    @GetMapping("/{id}/attachments/{attachmentId}")
    public ResponseEntity<Resource> downloadImageAttachment(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @PathVariable String attachmentId) {
        requireAdmin(principal);
        if (attachments == null || storage == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        FeedbackAttachment att = attachments.selectOne(Wrappers.<FeedbackAttachment>lambdaQuery()
                .eq(FeedbackAttachment::getId, attachmentId)
                .eq(FeedbackAttachment::getFeedbackId, id)
                .eq(FeedbackAttachment::getKind, FeedbackStorageService.KIND_IMAGE));
        if (att == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        Path path;
        try {
            path = storage.resolveSafePath(att.getStoragePath());
        } catch (FeedbackStorageService.AttachmentException error) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        if (!Files.isRegularFile(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        MediaType mediaType = MediaType.APPLICATION_OCTET_STREAM;
        try {
            if (att.getContentType() != null && !att.getContentType().trim().isEmpty()) {
                mediaType = MediaType.parseMediaType(att.getContentType());
            }
        } catch (IllegalArgumentException ignored) {
            // Fall back to octet-stream if stored content-type is unexpected.
        }
        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .body(new FileSystemResource(path.toFile()));
    }

    @GetMapping("/{id}/logs/timeline")
    public Result<FeedbackLogParserService.TimelinePage> logTimeline(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestParam(defaultValue = "") String levels,
            @RequestParam(defaultValue = "") String modules,
            @RequestParam(defaultValue = "") String processes,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "100") int pageSize) {
        requireAdmin(principal);
        if (page < 1 || pageSize < 1 || pageSize > 500 || q.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        ArchiveSource source = resolveLogArchiveSource(id);
        if (source == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        try {
            FeedbackLogParserService.TimelinePage result = parser.queryTimeline(
                    source.diskPath,
                    source.legacyBytes,
                    splitCsv(levels),
                    splitCsv(modules),
                    splitCsv(processes),
                    q,
                    page,
                    pageSize
            );
            return Result.success(result);
        } catch (IOException error) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "无法读取诊断日志");
        }
    }

    @GetMapping("/{id}/logs/session")
    public Result<FeedbackLogParserService.SessionView> logSession(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id) {
        requireAdmin(principal);
        ArchiveSource source = resolveLogArchiveSource(id);
        if (source == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        try {
            return Result.success(parser.parseSession(source.diskPath, source.legacyBytes));
        } catch (IOException error) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "无法解析会话记录");
        }
    }

    @GetMapping("/{id}/logs/entry")
    public Result<FeedbackLogParserService.EntryContent> logEntry(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestParam String path,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "300") int limit) {
        requireAdmin(principal);
        if (!FeedbackStorageService.isSafeZipEntryPath(path) || offset < 0 || limit < 1 || limit > 1000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        ArchiveSource source = resolveLogArchiveSource(id);
        if (source == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        try {
            FeedbackLogParserService.EntryContent content = parser.readEntry(
                    source.diskPath, source.legacyBytes, path, offset, limit);
            if (content == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            return Result.success(content);
        } catch (FeedbackStorageService.AttachmentException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, error.getMessage());
        } catch (IOException error) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "无法读取压缩包文件");
        }
    }

    @GetMapping("/{id}/logs")
    public ResponseEntity<StreamingResponseBody> downloadLogs(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id) {
        requireAdmin(principal);
        ArchiveSource source = resolveLogArchiveSource(id);
        if (source == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }

        long contentLength;
        StreamingResponseBody body;
        if (source.diskPath != null) {
            try {
                contentLength = Files.size(source.diskPath);
            } catch (IOException error) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            final Path fileToStream = source.diskPath;
            body = new StreamingResponseBody() {
                @Override
                public void writeTo(OutputStream outputStream) throws IOException {
                    byte[] buffer = new byte[STREAM_BUFFER_SIZE];
                    try (InputStream in = Files.newInputStream(fileToStream)) {
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            outputStream.write(buffer, 0, read);
                        }
                    }
                }
            };
        } else {
            final byte[] legacyBytes = source.legacyBytes;
            contentLength = legacyBytes.length;
            body = new StreamingResponseBody() {
                @Override
                public void writeTo(OutputStream outputStream) throws IOException {
                    outputStream.write(legacyBytes);
                }
            };
        }

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .contentLength(contentLength)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"feedback-logs.zip\"")
                .header("X-Content-Type-Options", "nosniff")
                .body(body);
    }

    @PutMapping("/{id}/status")
    public Result<Void> updateStatus(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                     @PathVariable String id, @RequestBody StatusUpdate change) {
        requireAdmin(principal);
        if (change == null || !validStatus(change.getStatus())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        int updated = feedback.update(null, Wrappers.<Feedback>lambdaUpdate()
                .eq(Feedback::getId, id).set(Feedback::getStatus, change.getStatus()));
        if (updated == 0 && feedback.selectOne(Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getId).eq(Feedback::getId, id)) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return Result.success();
    }

    private void requireAdmin(AuthUser principal) {
        Users current = users.getById(principal.getId());
        if (current == null || !"admin".equalsIgnoreCase(current.getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    private List<FeedbackAttachment> loadAttachments(String feedbackId) {
        if (attachments == null) {
            return Collections.emptyList();
        }
        List<FeedbackAttachment> rows = attachments.selectList(Wrappers.<FeedbackAttachment>lambdaQuery()
                .eq(FeedbackAttachment::getFeedbackId, feedbackId)
                .orderByAsc(FeedbackAttachment::getCreatedAt, FeedbackAttachment::getId));
        return rows == null ? Collections.emptyList() : rows;
    }

    private static FeedbackAttachment findLogAttachment(List<FeedbackAttachment> list) {
        for (FeedbackAttachment att : list) {
            if (FeedbackStorageService.KIND_LOG_ARCHIVE.equals(att.getKind())) {
                return att;
            }
        }
        return null;
    }

    private static List<FeedbackAttachment> findImageAttachments(List<FeedbackAttachment> list) {
        List<FeedbackAttachment> out = new ArrayList<>();
        for (FeedbackAttachment att : list) {
            if (FeedbackStorageService.KIND_IMAGE.equals(att.getKind())) {
                out.add(att);
            }
        }
        return out;
    }

    private ArchiveSource resolveLogArchiveSource(String feedbackId) {
        if (attachments != null && storage != null) {
            FeedbackAttachment logAtt = attachments.selectOne(Wrappers.<FeedbackAttachment>lambdaQuery()
                    .eq(FeedbackAttachment::getFeedbackId, feedbackId)
                    .eq(FeedbackAttachment::getKind, FeedbackStorageService.KIND_LOG_ARCHIVE)
                    .orderByDesc(FeedbackAttachment::getCreatedAt)
                    .last("LIMIT 1"));
            if (logAtt != null) {
                try {
                    Path path = storage.resolveSafePath(logAtt.getStoragePath());
                    if (Files.isRegularFile(path)) {
                        return new ArchiveSource(path, null);
                    }
                } catch (FeedbackStorageService.AttachmentException ignored) {
                    // Fall through to legacy check.
                }
            }
        }
        byte[] legacyBytes = loadLegacyArchiveBytes(feedbackId);
        if (legacyBytes != null) {
            return new ArchiveSource(null, legacyBytes);
        }
        return null;
    }

    private byte[] loadLegacyArchiveBytes(String feedbackId) {
        Feedback row = feedback.selectOne(Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getLogArchive).eq(Feedback::getId, feedbackId));
        return row == null ? null : FeedbackController.decodeLogArchive(row.getLogArchive());
    }

    private FeedbackLogParserService.DiagnosticsSummary resolveSummary(Feedback row,
                                                                       FeedbackAttachment logAttachment,
                                                                       byte[] legacyZipBytes) {
        if (row.getDiagnosticsSummaryJson() != null && !row.getDiagnosticsSummaryJson().trim().isEmpty()) {
            return parser.parseCachedSummary(row.getDiagnosticsSummaryJson(), row.getServerContextJson());
        }
        if (logAttachment != null && storage != null) {
            try {
                Path path = storage.resolveSafePath(logAttachment.getStoragePath());
                if (Files.isRegularFile(path)) {
                    return parser.parseSummary(path, row.getServerContextJson());
                }
            } catch (RuntimeException | IOException ignored) {
                // Fall back to empty summary on unreadable archive.
            }
        }
        if (legacyZipBytes != null) {
            try {
                return parser.parseSummaryFromBytes(legacyZipBytes, row.getServerContextJson());
            } catch (IOException ignored) {
                // Fall back to empty summary.
            }
        }
        return parser.parseCachedSummary(null, row.getServerContextJson());
    }

    private Summary toSummary(Feedback row, boolean truncateContent) {
        String content = row.getContent() == null ? "" : row.getContent();
        if (truncateContent && content.length() > 180) {
            content = content.substring(0, 180);
        }
        boolean hasLogs = FeedbackController.LOG_STATUS_UPLOADED.equals(row.getLogStatus())
                || (row.getLogSizeBytes() != null && row.getLogSizeBytes() > 0L)
                || (row.getLogStatus() == null && Long.valueOf(1L).equals(row.getIncludeLogs()));
        return new Summary(
                row.getId(),
                row.getUsername(),
                content,
                row.getStatus(),
                row.getCreatedAt(),
                row.getAppVersion(),
                row.getPlatform(),
                hasLogs,
                row.getLogStatus(),
                row.getLogError(),
                row.getLogSizeBytes(),
                row.getErrorCount() == null ? 0 : row.getErrorCount(),
                row.getWarnCount() == null ? 0 : row.getWarnCount(),
                Boolean.TRUE.equals(row.getHasSessionLog()),
                row.getImageCount() == null ? 0 : row.getImageCount()
        );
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

    private static Set<String> splitCsv(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String token : raw.split(",")) {
            String trimmed = token.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static String safeVersionFilter(String raw) {
        String normalized = ClientPresenceService.normalizeVersion(raw);
        return normalized == null ? raw.trim() : normalized;
    }

    private static boolean validStatus(String status) {
        return "new".equals(status) || "in_progress".equals(status) || "closed".equals(status);
    }

    private static boolean validPlatform(String platform) {
        return "macos".equals(platform) || "windows".equals(platform) || "linux".equals(platform);
    }

    private static class ArchiveSource {
        final Path diskPath;
        final byte[] legacyBytes;

        ArchiveSource(Path diskPath, byte[] legacyBytes) {
            this.diskPath = diskPath;
            this.legacyBytes = legacyBytes;
        }
    }

    @Value
    public static class Summary {
        String id;
        String username;
        String content;
        String status;
        Long createdAt;
        String appVersion;
        String platform;
        boolean hasLogs;
        String logStatus;
        String logError;
        Long logSizeBytes;
        int errorCount;
        int warnCount;
        boolean hasSessionLog;
        int imageCount;
    }

    @Value
    public static class FeedbackPage {
        List<Summary> items;
        long total;
    }

    @Value
    public static class Detail {
        Summary entry;
        String userId;
        String solution;
        String contact;
        String appVersion;
        String platform;
        String arch;
        String osVersion;
        String deviceId;
        String clientIp;
        String userAgent;
        String logStatus;
        String logError;
        Long logSizeBytes;
        boolean hasLogs;
        boolean hasSessionLog;
        List<String> images;
        Map<String, Object> environmentSummary;
        FeedbackLogParserService.ErrorSummary errorSummary;
        FeedbackLogParserService.SessionSummary sessionSummary;
        List<FeedbackLogParserService.ArchiveEntry> entries;
        Map<String, Object> manifestMeta;
    }

    @Data
    public static class StatusUpdate {
        private String status;
    }
}
