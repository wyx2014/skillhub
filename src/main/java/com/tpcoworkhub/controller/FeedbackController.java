package com.tpcoworkhub.controller;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.entity.CoworkClientSession;
import com.tpcoworkhub.entity.Feedback;
import com.tpcoworkhub.entity.FeedbackAttachment;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.mapper.CoworkClientSessionMapper;
import com.tpcoworkhub.mapper.FeedbackAttachmentMapper;
import com.tpcoworkhub.mapper.FeedbackMapper;
import com.tpcoworkhub.service.ClientPresenceService;
import com.tpcoworkhub.service.FallbackModelService;
import com.tpcoworkhub.service.FeedbackLogParserService;
import com.tpcoworkhub.service.FeedbackStorageService;
import com.tpcoworkhub.service.UsersService;
import lombok.Data;
import lombok.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/tpcoworkapi/feedback")
public class FeedbackController {
    private static final Logger log = LoggerFactory.getLogger(FeedbackController.class);

    private static final int MAX_IMAGE_BYTES = FeedbackStorageService.MAX_IMAGE_BYTES;
    private static final int MAX_IMAGE_DATA_LENGTH = 2_800_000;
    private static final int MAX_ATTACHMENT_DATA_LENGTH = 12_000_000;
    private static final int MAX_LEGACY_LOG_BASE64_LENGTH = 1_400_000;
    private static final int MAX_LEGACY_LOG_BYTES = 1024 * 1024;
    static final int MAX_ISSUE_IMAGES = 5;

    public static final String LOG_STATUS_NOT_REQUESTED = "not_requested";
    public static final String LOG_STATUS_PENDING = "pending";
    public static final String LOG_STATUS_UPLOADED = "uploaded";
    public static final String LOG_STATUS_FAILED = "failed";

    private static final Set<String> VALID_LOG_STATUSES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            LOG_STATUS_NOT_REQUESTED, LOG_STATUS_PENDING, LOG_STATUS_UPLOADED, LOG_STATUS_FAILED
    )));

    @Autowired
    private FeedbackMapper feedbackMapper;

    @Autowired(required = false)
    private FeedbackAttachmentMapper attachmentMapper;

    @Autowired(required = false)
    private UsersService usersService;

    @Autowired(required = false)
    private CoworkClientSessionMapper sessionMapper;

    @Autowired(required = false)
    private FallbackModelService fallbackModelService;

    @Autowired(required = false)
    private FeedbackStorageService storageService;

    @Autowired(required = false)
    private FeedbackLogParserService logParserService;

    @Autowired
    private ObjectMapper objectMapper;

    @ModelAttribute
    public void preventCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Result<Void>> handleMaxUploadSize(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(Result.error(413, "上传附件超过大小限制"));
    }

    @Data
    public static class FeedbackRequest {
        private String username;
        private String content;
        private List<String> images;
        private Boolean includeLogs;
        private String appVersion;
        private String platform;
    }

    @Data
    public static class Submission {
        private String requestId;
        private String content;
        private String solution;
        private String contact;
        private String appVersion;
        private String platform;
        private String arch;
        private String osVersion;
        private String deviceId;
        private Boolean includeLogs;
        private Boolean includeSession;
        private List<String> images;
        private String logArchive;
    }

    @Data
    public static class IssueAttachments {
        private List<String> images;
        private String logArchive;
    }

    @Value
    public static class IssueSummary {
        String id;
        String content;
        String status;
        Long createdAt;
    }

    @Value
    public static class IssuePage {
        List<IssueSummary> items;
        long total;
    }

    @Value
    public static class UploadResult {
        String id;
        String logStatus;
        Long logSizeBytes;
        int imageCount;
        boolean hasSessionLog;
        int errorCount;
    }

    @GetMapping("/issues")
    public Result<IssuePage> listIssues(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                        @RequestParam(defaultValue = "1") int page,
                                        HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        Users current = requireExistingUser(principal);
        if (page < 1 || page > 10000) return Result.error(400, "页码无效");
        Page<Feedback> results = feedbackMapper.selectPage(new Page<>(page, 20), Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getId, Feedback::getContent, Feedback::getStatus, Feedback::getCreatedAt)
                .eq(Feedback::getUserId, current.getId())
                .eq(Feedback::getFeedbackType, "issue")
                .orderByDesc(Feedback::getCreatedAt, Feedback::getId));
        List<IssueSummary> rows = results.getRecords().stream()
                .map(row -> new IssueSummary(row.getId(), row.getContent(), row.getStatus(), row.getCreatedAt()))
                .collect(Collectors.toList());
        return Result.success(new IssuePage(rows, results.getTotal()));
    }

    @PostMapping("/issues")
    public Result<String> submitIssue(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                      @RequestBody Submission submission,
                                      HttpServletRequest request) throws JsonProcessingException {
        return submit(principal, submission, "issue", request);
    }

    /**
     * Multipart binary upload endpoint for up to 50 MiB diagnostic ZIPs and up to 5 screenshots.
     * Updates log archive and screenshots independently without clearing the other side.
     */
    @PostMapping(value = "/issues/{id}/attachments/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Result<UploadResult>> uploadIssueAttachments(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestParam(value = "logArchive", required = false) MultipartFile logArchive,
            @RequestParam(value = "images", required = false) List<MultipartFile> images,
            @RequestParam(value = "includeLogs", required = false) Boolean includeLogs,
            @RequestParam(value = "includeSession", required = false) Boolean includeSession,
            @RequestParam(value = "logStatus", required = false) String logStatus,
            @RequestParam(value = "logError", required = false) String logError) {
        Users current = requireExistingUser(principal);
        if (storageService == null || attachmentMapper == null) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Result.error(500, "附件存储服务不可用"));
        }

        Feedback existing = feedbackMapper.selectOne(Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getId, Feedback::getUserId, Feedback::getFeedbackType,
                        Feedback::getIncludeLogs, Feedback::getLogStatus, Feedback::getLogError,
                        Feedback::getLogSizeBytes, Feedback::getHasSessionLog,
                        Feedback::getErrorCount, Feedback::getWarnCount, Feedback::getImageCount,
                        Feedback::getServerContextJson)
                .eq(Feedback::getId, id)
                .eq(Feedback::getUserId, current.getId())
                .eq(Feedback::getFeedbackType, "issue"));
        if (existing == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Result.error(404, "上报不存在"));
        }

        String normalizedLogStatus = blankToNull(logStatus);
        if (normalizedLogStatus != null && !VALID_LOG_STATUSES.contains(normalizedLogStatus)) {
            return ResponseEntity.badRequest().body(Result.error(400, "日志状态无效"));
        }
        String sanitizedLogError = truncate(blankToNull(logError), 500);

        boolean hasLogPart = logArchive != null;
        boolean hasImagesPart = images != null && !images.isEmpty();

        if (hasImagesPart && images.size() > MAX_ISSUE_IMAGES) {
            return ResponseEntity.badRequest().body(Result.error(400, "截图最多5张，每张不超过2 MB"));
        }

        List<String> createdStoragePaths = new ArrayList<>();
        List<String> pathsToDeleteAfterCommit = new ArrayList<>();

        String effectiveLogStatus = existing.getLogStatus();
        String effectiveLogError = existing.getLogError();
        Long effectiveLogSize = existing.getLogSizeBytes();
        Long effectiveIncludeLogs = existing.getIncludeLogs();
        boolean effectiveHasSession = Boolean.TRUE.equals(existing.getHasSessionLog());
        int effectiveErrorCount = existing.getErrorCount() == null ? 0 : existing.getErrorCount();
        int effectiveWarnCount = existing.getWarnCount() == null ? 0 : existing.getWarnCount();
        int effectiveImageCount = existing.getImageCount() == null ? 0 : existing.getImageCount();
        String diagnosticsSummaryJson = null;

        try {
            long now = System.currentTimeMillis();

            // 1. Validate & store diagnostic ZIP if supplied.
            FeedbackAttachment newLogAttachment = null;
            if (hasLogPart) {
                if (logArchive.isEmpty()) {
                    throw new FeedbackStorageService.AttachmentException(400, "日志压缩包无效");
                }
                String attachmentId = UUID.randomUUID().toString();
                FeedbackStorageService.StoredFile stored;
                try (InputStream in = logArchive.getInputStream()) {
                    stored = storageService.storeLogArchive(id, attachmentId, in);
                }
                createdStoragePaths.add(stored.getStoragePath());

                String filename = FeedbackStorageService.sanitizeFilename(
                        logArchive.getOriginalFilename(), "diagnostics.zip");
                newLogAttachment = buildAttachmentEntity(attachmentId, id, FeedbackStorageService.KIND_LOG_ARCHIVE,
                        filename, stored, now);

                effectiveLogStatus = LOG_STATUS_UPLOADED;
                effectiveLogError = null;
                effectiveLogSize = stored.getByteSize();
                effectiveIncludeLogs = 1L;

                if (logParserService != null) {
                    FeedbackLogParserService.DiagnosticsSummary summary =
                            logParserService.parseSummary(stored.getAbsolutePath(), existing.getServerContextJson());
                    diagnosticsSummaryJson = objectMapper.writeValueAsString(summary);
                    effectiveErrorCount = summary.getErrorSummary().getErrorCount();
                    effectiveWarnCount = summary.getErrorSummary().getWarnCount();
                    effectiveHasSession = summary.getSessionSummary().isHasSession();
                } else {
                    effectiveHasSession = Boolean.TRUE.equals(includeSession);
                }
            } else if (normalizedLogStatus != null || sanitizedLogError != null || includeLogs != null) {
                if (normalizedLogStatus != null) {
                    effectiveLogStatus = normalizedLogStatus;
                    if (LOG_STATUS_FAILED.equals(normalizedLogStatus)) {
                        effectiveLogError = sanitizedLogError;
                        if (effectiveIncludeLogs == null || effectiveIncludeLogs == 0L) {
                            effectiveIncludeLogs = 1L;
                        }
                    } else if (LOG_STATUS_NOT_REQUESTED.equals(normalizedLogStatus)) {
                        effectiveLogError = null;
                        effectiveIncludeLogs = 0L;
                    } else {
                        effectiveLogError = sanitizedLogError;
                    }
                } else if (sanitizedLogError != null) {
                    effectiveLogError = sanitizedLogError;
                }
                if (includeLogs != null) {
                    effectiveIncludeLogs = Boolean.TRUE.equals(includeLogs) ? 1L : 0L;
                    if (!Boolean.TRUE.equals(includeLogs) && normalizedLogStatus == null && effectiveLogSize == null) {
                        effectiveLogStatus = LOG_STATUS_NOT_REQUESTED;
                    }
                }
            }

            // 2. Validate & store screenshots if supplied (never touches existing logs).
            List<FeedbackAttachment> newImageAttachments = new ArrayList<>();
            if (hasImagesPart) {
                for (int i = 0; i < images.size(); i++) {
                    MultipartFile file = images.get(i);
                    if (file == null || file.isEmpty()) {
                        throw new FeedbackStorageService.AttachmentException(400, "截图仅支持 PNG、JPEG 或 WebP");
                    }
                    String attachmentId = UUID.randomUUID().toString();
                    FeedbackStorageService.StoredFile stored;
                    try (InputStream in = file.getInputStream()) {
                        stored = storageService.storeImage(id, attachmentId, in);
                    }
                    createdStoragePaths.add(stored.getStoragePath());
                    String fallbackName = "screenshot-" + (i + 1) + "." + stored.getExtension();
                    String filename = FeedbackStorageService.sanitizeFilename(file.getOriginalFilename(), fallbackName);
                    FeedbackAttachment imgAtt = buildAttachmentEntity(attachmentId, id,
                            FeedbackStorageService.KIND_IMAGE, filename, stored, now);
                    newImageAttachments.add(imgAtt);
                }
                effectiveImageCount = newImageAttachments.size();
            }

            // 3. Replace only the uploaded kind(s) in feedback_attachments; keep untouched kinds intact.
            if (newLogAttachment != null) {
                List<FeedbackAttachment> oldLogs = attachmentMapper.selectList(Wrappers.<FeedbackAttachment>lambdaQuery()
                        .eq(FeedbackAttachment::getFeedbackId, id)
                        .eq(FeedbackAttachment::getKind, FeedbackStorageService.KIND_LOG_ARCHIVE));
                if (oldLogs != null) {
                    for (FeedbackAttachment old : oldLogs) {
                        pathsToDeleteAfterCommit.add(old.getStoragePath());
                    }
                }
                attachmentMapper.delete(Wrappers.<FeedbackAttachment>lambdaQuery()
                        .eq(FeedbackAttachment::getFeedbackId, id)
                        .eq(FeedbackAttachment::getKind, FeedbackStorageService.KIND_LOG_ARCHIVE));
                attachmentMapper.insert(newLogAttachment);
            }

            if (hasImagesPart) {
                List<FeedbackAttachment> oldImages = attachmentMapper.selectList(Wrappers.<FeedbackAttachment>lambdaQuery()
                        .eq(FeedbackAttachment::getFeedbackId, id)
                        .eq(FeedbackAttachment::getKind, FeedbackStorageService.KIND_IMAGE));
                if (oldImages != null) {
                    for (FeedbackAttachment old : oldImages) {
                        pathsToDeleteAfterCommit.add(old.getStoragePath());
                    }
                }
                attachmentMapper.delete(Wrappers.<FeedbackAttachment>lambdaQuery()
                        .eq(FeedbackAttachment::getFeedbackId, id)
                        .eq(FeedbackAttachment::getKind, FeedbackStorageService.KIND_IMAGE));
                for (FeedbackAttachment imgAtt : newImageAttachments) {
                    attachmentMapper.insert(imgAtt);
                }
            }

            // 4. Non-destructively update only relevant columns on feedback row.
            LambdaUpdateWrapper<Feedback> update = Wrappers.<Feedback>lambdaUpdate()
                    .eq(Feedback::getId, id)
                    .eq(Feedback::getUserId, current.getId())
                    .eq(Feedback::getFeedbackType, "issue");
            boolean hasFeedbackUpdates = false;
            if (newLogAttachment != null) {
                update.set(Feedback::getLogArchive, null)
                        .set(Feedback::getIncludeLogs, effectiveIncludeLogs)
                        .set(Feedback::getLogStatus, effectiveLogStatus)
                        .set(Feedback::getLogError, null)
                        .set(Feedback::getLogSizeBytes, effectiveLogSize)
                        .set(Feedback::getHasSessionLog, effectiveHasSession)
                        .set(Feedback::getErrorCount, effectiveErrorCount)
                        .set(Feedback::getWarnCount, effectiveWarnCount);
                if (diagnosticsSummaryJson != null) {
                    update.set(Feedback::getDiagnosticsSummaryJson, diagnosticsSummaryJson);
                }
                hasFeedbackUpdates = true;
            } else if (normalizedLogStatus != null || sanitizedLogError != null || includeLogs != null) {
                update.set(Feedback::getIncludeLogs, effectiveIncludeLogs)
                        .set(Feedback::getLogStatus, effectiveLogStatus)
                        .set(Feedback::getLogError, effectiveLogError);
                hasFeedbackUpdates = true;
            }
            if (hasImagesPart) {
                update.set(Feedback::getImagesJson, "[]")
                        .set(Feedback::getImageCount, effectiveImageCount);
                hasFeedbackUpdates = true;
            }
            if (hasFeedbackUpdates) {
                feedbackMapper.update(null, update);
            }

            for (String stalePath : pathsToDeleteAfterCommit) {
                storageService.deleteQuietly(stalePath);
            }

            return ResponseEntity.ok(Result.success(new UploadResult(
                    id,
                    effectiveLogStatus == null ? LOG_STATUS_NOT_REQUESTED : effectiveLogStatus,
                    effectiveLogSize,
                    effectiveImageCount,
                    effectiveHasSession,
                    effectiveErrorCount
            )));
        } catch (FeedbackStorageService.AttachmentException error) {
            cleanupFiles(createdStoragePaths);
            HttpStatus status = error.getStatusCode() == 413 ? HttpStatus.PAYLOAD_TOO_LARGE : HttpStatus.BAD_REQUEST;
            return ResponseEntity.status(status).body(Result.error(error.getStatusCode(), error.getMessage()));
        } catch (IOException error) {
            cleanupFiles(createdStoragePaths);
            log.warn("Failed to persist feedback attachments for issue {}: {}", id, error.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Result.error(500, "保存附件失败"));
        } catch (RuntimeException error) {
            cleanupFiles(createdStoragePaths);
            throw error;
        }
    }

    /**
     * Backward-compatible JSON attachment endpoint. Only updates the fields explicitly supplied
     * so uploading screenshots and uploading log archives independently do not wipe each other.
     */
    @PutMapping("/issues/{id}/attachments")
    public Result<String> attachIssueEvidence(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                              @PathVariable String id, @RequestBody IssueAttachments attachments)
            throws JsonProcessingException {
        Users current = requireExistingUser(principal);
        if (attachments == null) {
            return Result.error(400, "请提供附件内容");
        }
        boolean hasImagesField = attachments.getImages() != null;
        boolean hasArchiveField = attachments.getLogArchive() != null;
        List<String> images = hasImagesField ? attachments.getImages() : Collections.emptyList();
        String archive = attachments.getLogArchive();

        String validationError = attachmentError(images, archive);
        if (validationError != null) return Result.error(400, validationError);

        if (!hasImagesField && !hasArchiveField) {
            long exists = feedbackMapper.selectCount(Wrappers.<Feedback>lambdaQuery()
                    .eq(Feedback::getId, id)
                    .eq(Feedback::getUserId, current.getId())
                    .eq(Feedback::getFeedbackType, "issue"));
            return exists == 0 ? Result.error(404, "上报不存在") : Result.success(id);
        }

        // Verify ownership before writing any files to disk when disk storage is active.
        Feedback existing = null;
        if (storageService != null && attachmentMapper != null) {
            existing = feedbackMapper.selectOne(Wrappers.<Feedback>lambdaQuery()
                    .select(Feedback::getId, Feedback::getServerContextJson)
                    .eq(Feedback::getId, id)
                    .eq(Feedback::getUserId, current.getId())
                    .eq(Feedback::getFeedbackType, "issue"));
            if (existing == null) {
                return Result.error(404, "上报不存在");
            }
        }

        List<String> createdStoragePaths = new ArrayList<>();
        List<String> staleStoragePaths = new ArrayList<>();
        try {
            LambdaUpdateWrapper<Feedback> update = Wrappers.<Feedback>lambdaUpdate()
                    .eq(Feedback::getId, id)
                    .eq(Feedback::getUserId, current.getId())
                    .eq(Feedback::getFeedbackType, "issue");

            long now = System.currentTimeMillis();
            if (hasImagesField) {
                if (storageService != null && attachmentMapper != null) {
                    List<FeedbackAttachment> newImgAtts = new ArrayList<>();
                    for (int i = 0; i < images.size(); i++) {
                        byte[] decoded = decodeDataUrlImage(images.get(i));
                        String attachmentId = UUID.randomUUID().toString();
                        FeedbackStorageService.StoredFile stored = storageService.storeImageBytes(id, attachmentId, decoded);
                        createdStoragePaths.add(stored.getStoragePath());
                        newImgAtts.add(buildAttachmentEntity(attachmentId, id, FeedbackStorageService.KIND_IMAGE,
                                "screenshot-" + (i + 1) + "." + stored.getExtension(), stored, now));
                    }
                    List<FeedbackAttachment> oldImgs = attachmentMapper.selectList(Wrappers.<FeedbackAttachment>lambdaQuery()
                            .eq(FeedbackAttachment::getFeedbackId, id)
                            .eq(FeedbackAttachment::getKind, FeedbackStorageService.KIND_IMAGE));
                    if (oldImgs != null) {
                        for (FeedbackAttachment old : oldImgs) staleStoragePaths.add(old.getStoragePath());
                    }
                    attachmentMapper.delete(Wrappers.<FeedbackAttachment>lambdaQuery()
                            .eq(FeedbackAttachment::getFeedbackId, id)
                            .eq(FeedbackAttachment::getKind, FeedbackStorageService.KIND_IMAGE));
                    for (FeedbackAttachment att : newImgAtts) {
                        attachmentMapper.insert(att);
                    }
                    update.set(Feedback::getImagesJson, "[]")
                            .set(Feedback::getImageCount, newImgAtts.size());
                } else {
                    update.set(Feedback::getImagesJson, objectMapper.writeValueAsString(images))
                            .set(Feedback::getImageCount, images.size());
                }
            }

            if (hasArchiveField) {
                byte[] decodedArchive = decodeLogArchive(archive);
                if (decodedArchive == null) {
                    return Result.error(400, "日志压缩包无效");
                }
                String serverCtx = existing == null ? null : existing.getServerContextJson();
                if (storageService != null && attachmentMapper != null) {
                    String attachmentId = UUID.randomUUID().toString();
                    FeedbackStorageService.StoredFile stored =
                            storageService.storeLogArchiveBytes(id, attachmentId, decodedArchive);
                    createdStoragePaths.add(stored.getStoragePath());
                    FeedbackAttachment logAtt = buildAttachmentEntity(attachmentId, id,
                            FeedbackStorageService.KIND_LOG_ARCHIVE, "diagnostics.zip", stored, now);

                    List<FeedbackAttachment> oldLogs = attachmentMapper.selectList(Wrappers.<FeedbackAttachment>lambdaQuery()
                            .eq(FeedbackAttachment::getFeedbackId, id)
                            .eq(FeedbackAttachment::getKind, FeedbackStorageService.KIND_LOG_ARCHIVE));
                    if (oldLogs != null) {
                        for (FeedbackAttachment old : oldLogs) staleStoragePaths.add(old.getStoragePath());
                    }
                    attachmentMapper.delete(Wrappers.<FeedbackAttachment>lambdaQuery()
                            .eq(FeedbackAttachment::getFeedbackId, id)
                            .eq(FeedbackAttachment::getKind, FeedbackStorageService.KIND_LOG_ARCHIVE));
                    attachmentMapper.insert(logAtt);

                    update.set(Feedback::getLogArchive, null)
                            .set(Feedback::getIncludeLogs, 1L)
                            .set(Feedback::getLogStatus, LOG_STATUS_UPLOADED)
                            .set(Feedback::getLogError, null)
                            .set(Feedback::getLogSizeBytes, stored.getByteSize());
                    if (logParserService != null) {
                        FeedbackLogParserService.DiagnosticsSummary summary =
                                logParserService.parseSummary(stored.getAbsolutePath(), serverCtx);
                        update.set(Feedback::getDiagnosticsSummaryJson, objectMapper.writeValueAsString(summary))
                                .set(Feedback::getErrorCount, summary.getErrorSummary().getErrorCount())
                                .set(Feedback::getWarnCount, summary.getErrorSummary().getWarnCount())
                                .set(Feedback::getHasSessionLog, summary.getSessionSummary().isHasSession());
                    }
                } else {
                    update.set(Feedback::getLogArchive, archive)
                            .set(Feedback::getIncludeLogs, 1L)
                            .set(Feedback::getLogStatus, LOG_STATUS_UPLOADED)
                            .set(Feedback::getLogError, null)
                            .set(Feedback::getLogSizeBytes, (long) decodedArchive.length);
                    if (logParserService != null) {
                        FeedbackLogParserService.DiagnosticsSummary summary =
                                logParserService.parseSummaryFromBytes(decodedArchive, serverCtx);
                        update.set(Feedback::getDiagnosticsSummaryJson, objectMapper.writeValueAsString(summary))
                                .set(Feedback::getErrorCount, summary.getErrorSummary().getErrorCount())
                                .set(Feedback::getWarnCount, summary.getErrorSummary().getWarnCount())
                                .set(Feedback::getHasSessionLog, summary.getSessionSummary().isHasSession());
                    }
                }
            }

            int updated = feedbackMapper.update(null, update);
            if (updated == 0 && existing == null && feedbackMapper.selectCount(Wrappers.<Feedback>lambdaQuery()
                    .eq(Feedback::getId, id)
                    .eq(Feedback::getUserId, current.getId())
                    .eq(Feedback::getFeedbackType, "issue")) == 0) {
                return Result.error(404, "上报不存在");
            }
            for (String stale : staleStoragePaths) {
                storageService.deleteQuietly(stale);
            }
            return Result.success(id);
        } catch (FeedbackStorageService.AttachmentException error) {
            cleanupFiles(createdStoragePaths);
            return Result.error(error.getStatusCode(), error.getMessage());
        } catch (IOException error) {
            cleanupFiles(createdStoragePaths);
            log.warn("Failed to save legacy JSON attachments for issue {}: {}", id, error.getMessage());
            return Result.error(500, "保存附件失败");
        }
    }

    @PostMapping("/feature-requests")
    public Result<String> submitFeature(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                        @RequestBody Submission submission,
                                        HttpServletRequest request) throws JsonProcessingException {
        return submit(principal, submission, "feature", request);
    }

    private Result<String> submit(AuthUser principal, Submission submission, String type,
                                  HttpServletRequest request) throws JsonProcessingException {
        Users current = requireExistingUser(principal);
        if (submission == null) {
            return Result.error(400, "请填写有效的描述");
        }
        String content = blankToNull(submission.getContent());
        String solution = blankToNull(submission.getSolution());
        String contact = blankToNull(submission.getContact());
        boolean feature = "feature".equals(type);
        if (content == null || content.length() > (feature ? 2000 : 4000)) {
            return Result.error(400, "请填写有效的描述");
        }
        if (feature && (solution == null || solution.length() > 2000)) {
            return Result.error(400, "请填写期望的解决方案");
        }
        if (contact != null && contact.length() > 250) return Result.error(400, "联系方式不能超过250字");
        List<String> images = submission.getImages() == null ? Collections.emptyList() : submission.getImages();
        String archive = submission.getLogArchive();
        if (feature && (!images.isEmpty() || archive != null)) return Result.error(400, "产品需求不支持附件");
        String validationError = attachmentError(images, archive);
        if (validationError != null) return Result.error(400, validationError);
        UUID requestId;
        try {
            requestId = UUID.fromString(submission.getRequestId());
        } catch (IllegalArgumentException | NullPointerException error) {
            return Result.error(400, "无效的提交编号");
        }

        String rawUserAgent = request == null ? null : request.getHeader("User-Agent");
        String userAgent = truncate(blankToNull(rawUserAgent), 512);
        String appVersion = ClientPresenceService.normalizeVersion(ClientPresenceService.firstNonBlank(
                submission.getAppVersion(),
                request == null ? null : request.getHeader(ClientPresenceService.HEADER_VERSION),
                request == null ? null : request.getHeader(ClientPresenceService.HEADER_APP_VERSION),
                ClientPresenceService.extractVersionFromUserAgent(rawUserAgent)));
        String resolvedPlatform = ClientPresenceService.normalizePlatform(
                ClientPresenceService.firstNonBlank(
                        submission.getPlatform(),
                        request == null ? null : request.getHeader(ClientPresenceService.HEADER_PLATFORM)),
                request == null ? null : request.getHeader(ClientPresenceService.HEADER_SEC_CH_UA_PLATFORM),
                rawUserAgent);
        String platform = "unknown".equals(resolvedPlatform) ? null : resolvedPlatform;
        String arch = ClientPresenceService.normalizeArch(ClientPresenceService.firstNonBlank(
                submission.getArch(),
                request == null ? null : request.getHeader(ClientPresenceService.HEADER_ARCH),
                ClientPresenceService.extractArchFromUserAgent(rawUserAgent)));
        String osVersion = truncate(blankToNull(submission.getOsVersion()), 128);
        String deviceId = truncate(blankToNull(ClientPresenceService.firstNonBlank(
                submission.getDeviceId(),
                request == null ? null : request.getHeader(ClientPresenceService.HEADER_DEVICE_ID))), 128);
        String clientIp = ClientPresenceService.extractClientIp(request);

        String identity = current.getId() + ":" + type + ":" + requestId;
        Feedback feedback = new Feedback();
        feedback.setId(UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString());
        feedback.setUserId(current.getId());
        feedback.setUsername(current.getUsername());
        feedback.setFeedbackType(type);
        feedback.setStatus("new");
        feedback.setContent(content);
        feedback.setSolution(feature ? solution : null);
        feedback.setContact(contact);
        feedback.setAppVersion(appVersion);
        feedback.setPlatform(platform);
        feedback.setDeviceId(deviceId);
        feedback.setArch(arch);
        feedback.setOsVersion(osVersion);
        feedback.setClientIp(clientIp);
        feedback.setUserAgent(userAgent);
        feedback.setImagesJson(objectMapper.writeValueAsString(images));
        feedback.setImageCount(images.size());
        feedback.setLogArchive(archive);
        feedback.setErrorCount(0);
        feedback.setWarnCount(0);
        feedback.setHasSessionLog(false);

        String serverContextJson = feature ? null : captureServerContextJson(current.getId(), deviceId);
        feedback.setServerContextJson(serverContextJson);

        if (archive != null) {
            byte[] decodedArchive = decodeLogArchive(archive);
            feedback.setIncludeLogs(1L);
            feedback.setLogStatus(LOG_STATUS_UPLOADED);
            feedback.setLogSizeBytes(decodedArchive == null ? null : (long) decodedArchive.length);
            if (decodedArchive != null && logParserService != null) {
                try {
                    FeedbackLogParserService.DiagnosticsSummary summary =
                            logParserService.parseSummaryFromBytes(decodedArchive, serverContextJson);
                    feedback.setDiagnosticsSummaryJson(objectMapper.writeValueAsString(summary));
                    feedback.setErrorCount(summary.getErrorSummary().getErrorCount());
                    feedback.setWarnCount(summary.getErrorSummary().getWarnCount());
                    feedback.setHasSessionLog(summary.getSessionSummary().isHasSession());
                } catch (IOException ignored) {
                    // Preserve submission even if optional light summary parsing encounters an error.
                }
            }
        } else if (!feature && Boolean.TRUE.equals(submission.getIncludeLogs())) {
            feedback.setIncludeLogs(1L);
            feedback.setLogStatus(LOG_STATUS_PENDING);
        } else {
            feedback.setIncludeLogs(0L);
            feedback.setLogStatus(LOG_STATUS_NOT_REQUESTED);
        }

        feedback.setCreatedAt(System.currentTimeMillis());
        try {
            feedbackMapper.insert(feedback);
        } catch (DuplicateKeyException duplicate) {
            // The user may retry after the service saved the first submission.
            if (feedbackMapper.selectById(feedback.getId()) == null) throw duplicate;
        }
        return Result.success(feedback.getId());
    }

    /**
     * Legacy feedback endpoint, now gated by AuthInterceptor and DB user lookup,
     * with strict image validation and authenticated user binding.
     */
    @PostMapping
    public Result<Void> submit(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                               @RequestBody FeedbackRequest request,
                               HttpServletRequest httpRequest) throws JsonProcessingException {
        Users current = requireExistingUser(principal);
        if (request == null) {
            return Result.error(400, "反馈内容不能为空");
        }
        String content = request.getContent() == null ? "" : request.getContent().trim();
        if (content.isEmpty()) {
            return Result.error(400, "反馈内容不能为空");
        }
        if (content.length() > 300) {
            return Result.error(400, "反馈内容不能超过300字");
        }
        List<String> images = request.getImages() == null ? Collections.emptyList() : request.getImages();
        if (images.size() > 4) {
            return Result.error(400, "最多上传4张图片");
        }
        if (images.stream().anyMatch(image -> !isFeedbackImage(image))) {
            return Result.error(400, "截图仅支持 PNG、JPEG 或 WebP");
        }

        String rawUserAgent = httpRequest == null ? null : httpRequest.getHeader("User-Agent");
        String appVersion = ClientPresenceService.normalizeVersion(ClientPresenceService.firstNonBlank(
                request.getAppVersion(),
                httpRequest == null ? null : httpRequest.getHeader(ClientPresenceService.HEADER_VERSION),
                ClientPresenceService.extractVersionFromUserAgent(rawUserAgent)));
        String resolvedPlatform = ClientPresenceService.normalizePlatform(
                ClientPresenceService.firstNonBlank(
                        request.getPlatform(),
                        httpRequest == null ? null : httpRequest.getHeader(ClientPresenceService.HEADER_PLATFORM)),
                httpRequest == null ? null : httpRequest.getHeader(ClientPresenceService.HEADER_SEC_CH_UA_PLATFORM),
                rawUserAgent);

        Feedback feedback = new Feedback();
        feedback.setUserId(current.getId());
        feedback.setUsername(current.getUsername());
        feedback.setFeedbackType("issue");
        feedback.setStatus("new");
        feedback.setContent(content);
        feedback.setImagesJson(objectMapper.writeValueAsString(images));
        feedback.setImageCount(images.size());
        feedback.setIncludeLogs(Boolean.TRUE.equals(request.getIncludeLogs()) ? 1L : 0L);
        feedback.setLogStatus(LOG_STATUS_NOT_REQUESTED);
        feedback.setErrorCount(0);
        feedback.setWarnCount(0);
        feedback.setHasSessionLog(false);
        feedback.setAppVersion(appVersion);
        feedback.setPlatform("unknown".equals(resolvedPlatform) ? null : resolvedPlatform);
        feedback.setClientIp(ClientPresenceService.extractClientIp(httpRequest));
        feedback.setUserAgent(truncate(blankToNull(rawUserAgent), 512));
        feedback.setCreatedAt(System.currentTimeMillis());
        feedbackMapper.insert(feedback);
        return Result.success();
    }

    private Users requireExistingUser(AuthUser principal) {
        if (usersService == null) {
            Users fallback = new Users();
            fallback.setId(principal.getId());
            fallback.setUsername(principal.getUsername());
            fallback.setRole(principal.getRole());
            return fallback;
        }
        Users current = usersService.getById(principal.getId());
        if (current == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录或登录已过期");
        }
        return current;
    }

    private String captureServerContextJson(String userId, String deviceId) {
        if (sessionMapper == null && fallbackModelService == null) {
            return null;
        }
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("capturedAt", System.currentTimeMillis());

        if (sessionMapper != null) {
            try {
                CoworkClientSession matched = null;
                if (deviceId != null) {
                    matched = sessionMapper.selectOne(Wrappers.<CoworkClientSession>lambdaQuery()
                            .eq(CoworkClientSession::getUserId, userId)
                            .eq(CoworkClientSession::getDeviceId, deviceId));
                }
                if (matched == null) {
                    List<CoworkClientSession> recent = sessionMapper.selectList(Wrappers.<CoworkClientSession>lambdaQuery()
                            .eq(CoworkClientSession::getUserId, userId)
                            .orderByDesc(CoworkClientSession::getLastSeenAt)
                            .last("LIMIT 1"));
                    if (recent != null && !recent.isEmpty()) {
                        matched = recent.get(0);
                    }
                }
                if (matched != null) {
                    Map<String, Object> sessionMap = new LinkedHashMap<>();
                    sessionMap.put("deviceId", matched.getDeviceId());
                    sessionMap.put("source", matched.getSource());
                    sessionMap.put("status", matched.getStatus());
                    sessionMap.put("appVersion", matched.getAppVersion());
                    sessionMap.put("platform", matched.getPlatform());
                    sessionMap.put("arch", matched.getArch());
                    sessionMap.put("clientIp", matched.getClientIp());
                    sessionMap.put("onlineSince", matched.getOnlineSince());
                    sessionMap.put("lastSeenAt", matched.getLastSeenAt());
                    context.put("session", sessionMap);
                }
            } catch (RuntimeException error) {
                log.debug("Unable to snapshot cowork_client_sessions for user {}: {}", userId, error.getMessage());
            }
        }

        if (fallbackModelService != null) {
            try {
                FallbackModelService.Settings fallback = fallbackModelService.settings();
                if (fallback != null) {
                    Map<String, Object> fbMap = new LinkedHashMap<>();
                    fbMap.put("enabled", fallback.isEnabled());
                    fbMap.put("revision", fallback.getRevision());
                    fbMap.put("providerName", fallback.getProviderName());
                    fbMap.put("defaultModel", fallback.getDefaultModel());
                    context.put("fallback", fbMap);
                }
            } catch (RuntimeException error) {
                log.debug("Unable to snapshot model_fallback state: {}", error.getMessage());
            }
        }

        try {
            return objectMapper.writeValueAsString(context);
        } catch (JsonProcessingException error) {
            return null;
        }
    }

    private FeedbackAttachment buildAttachmentEntity(String id, String feedbackId, String kind,
                                                     String filename, FeedbackStorageService.StoredFile stored,
                                                     long createdAt) {
        FeedbackAttachment entity = new FeedbackAttachment();
        entity.setId(id);
        entity.setFeedbackId(feedbackId);
        entity.setKind(kind);
        entity.setFilename(filename);
        entity.setContentType(stored.getContentType());
        entity.setByteSize(stored.getByteSize());
        entity.setSha256(stored.getSha256());
        entity.setStoragePath(stored.getStoragePath());
        entity.setCreatedAt(createdAt);
        return entity;
    }

    private void cleanupFiles(List<String> storagePaths) {
        if (storageService == null || storagePaths == null) {
            return;
        }
        for (String path : storagePaths) {
            storageService.deleteQuietly(path);
        }
    }

    private static String attachmentError(List<String> images, String archive) {
        if (images.size() > MAX_ISSUE_IMAGES
                || images.stream().anyMatch(image -> image == null || image.length() > MAX_IMAGE_DATA_LENGTH)) {
            return "截图最多5张，每张不超过2 MB";
        }
        if (images.stream().mapToInt(String::length).sum() + (archive == null ? 0L : archive.length()) > MAX_ATTACHMENT_DATA_LENGTH) {
            return "附件总大小超过限制";
        }
        if (images.stream().anyMatch(image -> !isFeedbackImage(image))) return "截图仅支持 PNG、JPEG 或 WebP";
        if (archive != null && decodeLogArchive(archive) == null) return "日志压缩包无效";
        return null;
    }

    /**
     * Decodes and safely validates a legacy inline Base64 ZIP archive (allowing ZIP comments
     * and ZIP64 while rejecting corrupted archives, path traversal, and Zip Bombs).
     */
    static byte[] decodeLogArchive(String archive) {
        if (archive == null || archive.length() > MAX_LEGACY_LOG_BASE64_LENGTH) return null;
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(archive);
        } catch (IllegalArgumentException error) {
            return null;
        }
        if (bytes.length < 22 || bytes.length > MAX_LEGACY_LOG_BYTES
                || bytes[0] != 'P' || bytes[1] != 'K' || bytes[2] != 3 || bytes[3] != 4) {
            return null;
        }
        Path temp = null;
        try {
            temp = Files.createTempFile("feedback-inline-zip-", ".zip");
            Files.write(temp, bytes);
            new FeedbackStorageService(temp.getParent()).validateZipFile(temp);
            return bytes;
        } catch (RuntimeException | IOException error) {
            return null;
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // Best-effort cleanup of validation scratch file.
                }
            }
        }
    }

    static byte[] decodeDataUrlImage(String image) {
        if (image == null || image.length() > MAX_IMAGE_DATA_LENGTH) return null;
        int comma = image.indexOf(',');
        if (comma < 0) return null;
        String type = image.substring(0, comma);
        if (!"data:image/png;base64".equals(type) && !"data:image/jpeg;base64".equals(type)
                && !"data:image/webp;base64".equals(type)) return null;
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(image.substring(comma + 1));
        } catch (IllegalArgumentException error) {
            return null;
        }
        if (bytes.length < 12 || bytes.length > MAX_IMAGE_BYTES) return null;
        FeedbackStorageService.ImageFormat detected = FeedbackStorageService.detectImageFormat(bytes);
        if (detected == null) return null;
        if ("data:image/png;base64".equals(type) && !"image/png".equals(detected.getContentType())) return null;
        if ("data:image/jpeg;base64".equals(type) && !"image/jpeg".equals(detected.getContentType())) return null;
        if ("data:image/webp;base64".equals(type) && !"image/webp".equals(detected.getContentType())) return null;
        return bytes;
    }

    static boolean isFeedbackImage(String image) {
        return decodeDataUrlImage(image) != null;
    }

    private static String blankToNull(String value) {
        String trimmed = value == null ? "" : value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) return value;
        return value.substring(0, maxLength);
    }
}
