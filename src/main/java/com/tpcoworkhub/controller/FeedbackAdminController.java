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
import com.tpcoworkhub.service.FeedbackManifestSummaryService;
import com.tpcoworkhub.service.FeedbackStorageService;
import com.tpcoworkhub.service.UsersService;
import lombok.Data;
import lombok.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/tpcoworkapi/admin/feedback")
public class FeedbackAdminController {
    private final FeedbackMapper feedback;
    private final FeedbackAttachmentMapper attachments;
    private final UsersService users;
    private final FeedbackStorageService storage;
    private final FeedbackManifestSummaryService summaryService;
    private final ObjectMapper json;

    @Autowired
    public FeedbackAdminController(FeedbackMapper feedback,
                                   @Autowired(required = false) FeedbackAttachmentMapper attachments,
                                   UsersService users,
                                   @Autowired(required = false) FeedbackStorageService storage,
                                   @Autowired(required = false) FeedbackManifestSummaryService summaryService,
                                   ObjectMapper json) {
        this.feedback = feedback;
        this.attachments = attachments;
        this.users = users;
        this.storage = storage;
        this.summaryService = summaryService != null ? summaryService : new FeedbackManifestSummaryService(json);
        this.json = json;
    }

    public FeedbackAdminController(FeedbackMapper feedback, UsersService users, ObjectMapper json) {
        this(feedback, null, users, null, new FeedbackManifestSummaryService(json), json);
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
        Feedback row = feedback.selectOne(Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getId, Feedback::getUsername, Feedback::getUserId, Feedback::getFeedbackType,
                        Feedback::getStatus, Feedback::getContent, Feedback::getSolution, Feedback::getContact,
                        Feedback::getImagesJson, Feedback::getIncludeLogs, Feedback::getAppVersion, Feedback::getPlatform,
                        Feedback::getDeviceId, Feedback::getArch, Feedback::getOsVersion, Feedback::getClientIp,
                        Feedback::getUserAgent, Feedback::getLogStatus, Feedback::getLogError, Feedback::getLogSizeBytes,
                        Feedback::getHasSessionLog, Feedback::getErrorCount, Feedback::getWarnCount, Feedback::getImageCount,
                        Feedback::getDiagnosticsSummaryJson, Feedback::getServerContextJson, Feedback::getCreatedAt)
                .eq(Feedback::getId, id));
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
                summary.getErrorSummary(), summary.getManifestMeta()));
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

    /** Streams the raw diagnostic ZIP synchronously via Resource + Content-Length (no async timeout). */
    @GetMapping("/{id}/logs")
    public ResponseEntity<Resource> downloadLogs(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                                 @PathVariable String id) {
        requireAdmin(principal);
        Path diskPath = resolveLatestLogDiskPath(id);
        Resource resource;
        long contentLength;
        if (diskPath != null) {
            try { contentLength = Files.size(diskPath); } catch (IOException e) { throw new ResponseStatusException(HttpStatus.NOT_FOUND); }
            resource = new FileSystemResource(diskPath.toFile());
        } else {
            byte[] legacy = loadLegacyArchiveBytes(id);
            if (legacy == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            contentLength = legacy.length;
            resource = new ByteArrayResource(legacy);
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/zip")).contentLength(contentLength)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"feedback-logs.zip\"")
                .header("X-Content-Type-Options", "nosniff")
                .body(resource);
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

    private Path resolveLatestLogDiskPath(String feedbackId) {
        if (attachments == null || storage == null) return null;
        List<FeedbackAttachment> rows = attachments.selectList(Wrappers.<FeedbackAttachment>lambdaQuery()
                .eq(FeedbackAttachment::getFeedbackId, feedbackId)
                .eq(FeedbackAttachment::getKind, FeedbackStorageService.KIND_LOG_ARCHIVE)
                .orderByDesc(FeedbackAttachment::getCreatedAt, FeedbackAttachment::getId).last("LIMIT 1"));
        if (rows == null || rows.isEmpty()) return null;
        try {
            Path p = storage.resolveSafePath(rows.get(0).getStoragePath());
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
    }

    @Data public static class StatusUpdate { private String status; }
}
